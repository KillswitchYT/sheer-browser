package com.killswitch.sheer.ui

import android.os.Looper
import java.util.Locale

/**
 * Looks at what the UI thread is doing, 200 times a second, while the page scroll test runs: idle, waiting for the renderer, or busy in
 * recomposition, layout or drawing, and in which methods. Only for finding what costs the UI thread its 10 to 12 ms a frame.
 */
object UiSampler {
    class Result(private val total: Int, private val idle: Int, private val sync: Int, private val phases: Map<String, Int>, private val leaves: Map<String, Int>) {
        private fun pct(n: Int) = if (total == 0) 0 else n * 100 / total

        /** One line: where the UI thread's time went. */
        fun line(): String {
            val parts = ArrayList<String>()
            parts.add("idle ${pct(idle)}%")
            parts.add("waiting for the renderer ${pct(sync)}%")
            for ((k, v) in phases.entries.sortedByDescending { it.value }) parts.add("$k ${pct(v)}%")
            return parts.joinToString(", ")
        }

        /** The methods the busy samples were in, busiest first. */
        fun top(n: Int): String =
            leaves.entries.sortedByDescending { it.value }.take(n).joinToString("\n") { String.format(Locale.US, "%d%%  %s", pct(it.value), it.key) }
    }

    private val main: Thread = Looper.getMainLooper().thread
    private val lock = Any()
    @Volatile private var running = false
    private var worker: Thread? = null
    private var total = 0
    private var idle = 0
    private var sync = 0
    private val phases = HashMap<String, Int>()
    private val leaves = HashMap<String, Int>()

    fun start() {
        synchronized(lock) {
            total = 0
            idle = 0
            sync = 0
            phases.clear()
            leaves.clear()
        }
        running = true
        worker = Thread {
            while (running) {
                try {
                    take(main.stackTrace)
                    Thread.sleep(5)
                } catch (e: InterruptedException) {
                    return@Thread
                } catch (e: Throwable) {
                    // A sample that fails is skipped. Nothing here may take the app down.
                }
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
    }

    fun stop(): Result {
        running = false
        worker?.let {
            it.interrupt()
            runCatching { it.join(500) }
        }
        worker = null
        synchronized(lock) { return Result(total, idle, sync, HashMap(phases), HashMap(leaves)) }
    }

    private fun take(st: Array<StackTraceElement>) {
        if (st.isEmpty()) return
        synchronized(lock) {
            total++
            if (st[0].methodName == "nativePollOnce") {
                idle++
                return
            }
            var recompose = false
            var layout = false
            var draw = false
            for (e in st) {
                val c = e.className
                val m = e.methodName
                if (m == "nSyncAndDrawFrame" || m == "syncAndDrawFrame") {
                    sync++
                    return
                }
                if (c.contains("Recomposer") || c.contains("ComposerImpl") || m == "recompose") recompose = true
                if (c.contains("MeasureAndLayoutDelegate") || m == "onMeasure" || m == "onLayout" || m == "measureAndLayout") layout = true
                if (m == "performDraw" || m == "updateDisplayListIfDirty" || m == "dispatchDraw" || m == "drawLayer" || m == "draw") draw = true
            }
            val phase = if (recompose) "recomposing" else if (layout) "layout" else if (draw) "drawing" else "other"
            phases[phase] = (phases[phase] ?: 0) + 1
            for (e in st) {
                val c = e.className
                if (c.startsWith("androidx.compose.") || c.startsWith("com.killswitch.") || c.startsWith("org.mozilla.") ||
                    c.startsWith("android.view.") || c.startsWith("android.graphics.") || c.startsWith("com.kyant.") || c.startsWith("android.widget.")
                ) {
                    val key = c.substringAfterLast('.').substringBefore('$') + "." + e.methodName
                    leaves[key] = (leaves[key] ?: 0) + 1
                    return
                }
            }
            val key = st[0].className.substringAfterLast('.').substringBefore('$') + "." + st[0].methodName
            leaves[key] = (leaves[key] ?: 0) + 1
        }
    }
}
