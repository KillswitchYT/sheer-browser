package com.killswitch.sheer

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** A download that is still coming in, or just failed. [total] is -1 when the site did not say how big the file is. */
class Transfer(val id: Long, val name: String, val source: String, val total: Long) {
    val startedAt = SystemClock.elapsedRealtime()
    var done by mutableLongStateOf(0L)
    var speed by mutableLongStateOf(0L)

    /** 0 running, 1 failed, 2 finished (shown for a moment, then the row slides into the list of saved files). */
    var state by mutableIntStateOf(0)
    /** Set by streams made of many pieces: how far along they are (0..1), and what is happening ("Part 12 of 340"). -1 and empty mean "go by bytes". */
    var fraction by mutableFloatStateOf(-1f)
    var label by mutableStateOf("")
    @Volatile var cancelled = false

    /** Everything open for this download, so cancelling can close it all and wake up reads that are waiting on a slow site. */
    val open = CopyOnWriteArrayList<Closeable>()
}

/** Everything being downloaded right now, for the Downloads tab to draw with progress bars. */
object Transfers {
    val list = mutableStateListOf<Transfer>()
    private val main = Handler(Looper.getMainLooper())
    private val ids = AtomicLong(1)

    fun start(name: String, source: String, total: Long): Transfer {
        val t = Transfer(ids.getAndIncrement(), name, source, total)
        main.post { list.add(0, t) }
        Keep.ensure()
        return t
    }

    /** Stops the copy loop and closes the stream, so a read that is waiting on a slow site gives up at once. */
    fun cancel(t: Transfer) {
        t.cancelled = true
        Thread { t.open.forEach { runCatching { it.close() } } }.start()
    }

    fun dismiss(t: Transfer) { main.post { list.remove(t) } }

    /** For pieces of a download: shows progress without needing a byte total. */
    fun progress(t: Transfer, fraction: Float, label: String, bytes: Long, speed: Long) {
        main.post { t.fraction = fraction; t.label = label; t.done = bytes; t.speed = speed }
    }

    fun finish(t: Transfer, size: Long) {
        main.post { t.done = size; t.fraction = 1f; t.state = 2 }
        main.postDelayed({ list.remove(t) }, 800)
    }

    fun fail(t: Transfer, reason: String = "") {
        main.post {
            if (!t.cancelled) Keep.app?.let { Finished.tell(it, t.name, false) }
            if (t.cancelled) {
                list.remove(t)
            } else {
                t.label = reason
                t.state = 1
            }
        }
    }

    /** Copies [input] to [out] and reports progress about four times a second. Throws when the person cancels, so the half file gets cleaned up. */
    fun pump(t: Transfer, input: InputStream, out: OutputStream): Long {
        t.open.add(input)
        val buf = ByteArray(64 * 1024)
        var sum = 0L
        var mark = SystemClock.elapsedRealtime()
        var markBytes = 0L
        var smooth = 0L
        while (true) {
            if (t.cancelled) throw IOException("cancelled")
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            sum += n
            DownloadPrefs.pace.spent(n)
            val now = SystemClock.elapsedRealtime()
            if (now - mark >= 250) {
                val rate = (sum - markBytes) * 1000 / (now - mark)
                smooth = if (smooth == 0L) rate else (smooth * 6 + rate * 4) / 10
                mark = now
                markBytes = sum
                val d = sum
                val s = smooth
                main.post { t.done = d; t.speed = s }
            }
        }
        // A closed stream can end quietly instead of throwing; a cancelled download must never be saved as if it were whole.
        if (t.cancelled) throw IOException("cancelled")
        return sum
    }
}

/** Progress of one download that several connections feed at once. Safe to call from any thread. */
class Meter(private val t: Transfer, private val total: Long, private val base: Long = 0L, label: String = "") {
    /** What the row says while this runs ("Part 3 of 30"). */
    @Volatile var label: String = label

    private val sum = AtomicLong()
    private val mark = AtomicLong(SystemClock.elapsedRealtime())
    @Volatile private var markBytes = 0L
    @Volatile private var smooth = 0L

    fun add(n: Long) {
        val s = sum.addAndGet(n)
        val now = SystemClock.elapsedRealtime()
        val m = mark.get()
        if (now - m < 250 || !mark.compareAndSet(m, now)) return
        val rate = (s - markBytes) * 1000 / (now - m)
        smooth = if (smooth == 0L) rate else (smooth * 6 + rate * 4) / 10
        markBytes = s
        Transfers.progress(t, -1f, label, base + minOf(s, total), smooth)
    }
}
