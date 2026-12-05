package com.killswitch.sheer

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.FrameMetrics
import android.view.Window
import java.io.File
import java.util.Locale

/**
 * Times every frame that Sheer's own window draws (the bars, the glass and the page texture), so the phone can say how smooth the app
 * really is. It only counts. Nothing is stored and nothing leaves the phone. It cannot see the engine's own work inside a page.
 */
object FrameMeter {
    private val lock = Any()
    private var frames = 0
    private var slow = 0      // took longer than one screen refresh
    private var veryslow = 0  // took longer than two
    private var worstMs = 0.0
    private var totalMs = 0.0
    private var budgetMs = 1000.0 / 60.0
    private var uiMs = 0.0      // waiting for the UI thread, input, animation, layout and building the frame
    private var handMs = 0.0    // handing the frame to the renderer and issuing its GPU work
    private var swapMs = 0.0    // waiting for the screen buffer
    private var gpuMs = 0.0     // time the GPU itself spent (Android 12 and later)
    private var attached: Window? = null
    private var thread: HandlerThread? = null
    private var display: Display? = null

    private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        // The very first frame builds the whole screen and always looks slow, so it is not counted.
        if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) != 1L) {
            val ms = m.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0
            val ui = (m.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION) + m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) +
                m.getMetric(FrameMetrics.ANIMATION_DURATION) + m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) +
                m.getMetric(FrameMetrics.DRAW_DURATION)) / 1_000_000.0
            val hand = (m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION)) / 1_000_000.0
            val swap = m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION) / 1_000_000.0
            val gpu = if (Build.VERSION.SDK_INT >= 31) m.getMetric(FrameMetrics.GPU_DURATION) / 1_000_000.0 else 0.0
            synchronized(lock) {
                uiMs += ui; handMs += hand; swapMs += swap; gpuMs += gpu
                if (frames % 30 == 0) display?.refreshRate?.let { if (it >= 30f) budgetMs = 1000.0 / it }
                frames++
                totalMs += ms
                if (ms > worstMs) worstMs = ms
                if (ms > budgetMs) slow++
                if (ms > budgetMs * 2) veryslow++
            }
        }
    }

    fun attach(a: Activity) {
        if (attached === a.window) return
        detach()
        val t = HandlerThread("sheer-frames").also { it.start() }
        thread = t
        @Suppress("DEPRECATION")
        val d = a.windowManager.defaultDisplay
        display = d
        val hz = d.refreshRate
        synchronized(lock) { budgetMs = 1000.0 / (if (hz >= 30f) hz else 60f) }
        a.window.addOnFrameMetricsAvailableListener(listener, Handler(t.looper))
        attached = a.window
    }

    fun detach() {
        attached?.let { runCatching { it.removeOnFrameMetricsAvailableListener(listener) } }
        attached = null
        thread?.quitSafely()
        thread = null
    }

    fun reset() = synchronized(lock) {
        frames = 0; slow = 0; veryslow = 0; worstMs = 0.0; totalMs = 0.0
        uiMs = 0.0; handMs = 0.0; swapMs = 0.0; gpuMs = 0.0
        display?.refreshRate?.let { if (it >= 30f) budgetMs = 1000.0 / it }
    }

    /** The numbers so far, for the Auto test. */
    class Sample(val frames: Int, val gpuMs: Double, val uiMs: Double)

    fun sample(): Sample = synchronized(lock) {
        val n = if (frames == 0) 1.0 else frames.toDouble()
        Sample(frames, gpuMs / n, uiMs / n)
    }

    fun report(): String = synchronized(lock) {
        if (frames == 0) {
            "Nothing counted yet. Tap Reset smoothness counter, scroll a page for about ten seconds, then open this again."
        } else {
            val n = frames.toDouble()
            String.format(
                Locale.US,
                "%d frames counted at %.0f Hz.\n\nAverage: %.1f ms\nWorst: %.0f ms\nSlower than one screen refresh (%.1f ms): %d%%\nSlower than two refreshes: %d%%\n\n" +
                    "Where an average frame goes:\nUI thread: %.1f ms\nRenderer hand-off: %.1f ms\nWaiting for the screen: %.1f ms\nGPU: %.1f ms\n\n" +
                    "Lower is smoother. Counts Sheer's own window, not the engine's work inside a page.",
                frames, 1000.0 / budgetMs, totalMs / frames, worstMs, budgetMs, slow * 100 / frames, veryslow * 100 / frames,
                uiMs / n, handMs / n, swapMs / n, gpuMs / n,
            )
        }
    }

    /** What Android has compiled for Sheer so far. Every update throws it away, and the phone only redoes it while idle and charging. */
    fun compiledReport(c: Context): String {
        val info = c.packageManager.getPackageInfo(c.packageName, 0)
        val minutes = (System.currentTimeMillis() - info.lastUpdateTime) / 60000
        val age = if (minutes < 120) "$minutes minutes ago" else "${minutes / 60} hours ago"
        val oat = File(File(c.applicationInfo.sourceDir).parentFile, "oat")
        val files = runCatching { oat.walkTopDown().filter { it.isFile }.toList() }.getOrDefault(emptyList())
        fun mb(b: Long) = String.format(Locale.US, "%.1f MB", b / 1048576.0)
        val odex = files.filter { it.name.endsWith(".odex") }.sumOf { it.length() }
        val vdex = files.filter { it.name.endsWith(".vdex") }.sumOf { it.length() }
        // What this running process really loaded, from the kernel's own list of mapped files. It does not depend on being allowed to
        // read the files, and the executable part of the .odex is the compiled code.
        var live = 0L
        val seen = linkedSetOf<String>()
        runCatching {
            File("/proc/self/maps").forEachLine { l ->
                if (c.packageName !in l) return@forEachLine
                val f = l.trim().split(Regex("\\s+"), limit = 6)
                val path = f.getOrNull(5) ?: return@forEachLine
                if (!path.endsWith(".odex") && !path.endsWith(".vdex") && !path.endsWith(".art")) return@forEachLine
                seen.add(path.substringAfterLast('/'))
                val r = f[0].split('-')
                if (path.endsWith(".odex") && f[1].contains('x')) live += java.lang.Long.parseUnsignedLong(r[1], 16) - java.lang.Long.parseUnsignedLong(r[0], 16)
            }
        }
        val verdict = when {
            live >= 1_000_000L -> "Compiled code is in use."
            odex >= 1_000_000L -> "Compiled code is on disk, but this run started without it. Swipe Sheer away from recents and open it again."
            files.isEmpty() && seen.isEmpty() -> "Could not read the compiled code on this phone."
            else -> "Nothing is compiled. Sheer's own code runs interpreted and is compiled on the fly while you use it, which is slow."
        }
        return "Installed $age.\n\nOn disk: compiled ${mb(odex)}, checked ${mb(vdex)}\nIn use now: compiled ${mb(live)}\nFiles in use: ${seen.joinToString().ifEmpty { "none" }}\n\n$verdict\n\n" +
            "Every update starts again from nothing. Android compiles the app while the phone is idle and charging."
    }
}
