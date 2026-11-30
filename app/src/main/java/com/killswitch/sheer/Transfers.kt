package com.killswitch.sheer

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong

/** A download that is still coming in, or just failed. [total] is -1 when the site did not say how big the file is. */
class Transfer(val id: Long, val name: String, val source: String, val total: Long) {
    var done by mutableLongStateOf(0L)
    var speed by mutableLongStateOf(0L)

    /** 0 running, 1 failed, 2 finished (shown for a moment, then the row slides into the list of saved files). */
    var state by mutableIntStateOf(0)
    @Volatile var cancelled = false
    @Volatile var input: InputStream? = null
}

/** Everything being downloaded right now, for the Downloads tab to draw with progress bars. */
object Transfers {
    val list = mutableStateListOf<Transfer>()
    private val main = Handler(Looper.getMainLooper())
    private val ids = AtomicLong(1)

    fun start(name: String, source: String, total: Long): Transfer {
        val t = Transfer(ids.getAndIncrement(), name, source, total)
        main.post { list.add(0, t) }
        return t
    }

    /** Stops the copy loop and closes the stream, so a read that is waiting on a slow site gives up at once. */
    fun cancel(t: Transfer) {
        t.cancelled = true
        Thread { runCatching { t.input?.close() } }.start()
    }

    fun dismiss(t: Transfer) { main.post { list.remove(t) } }

    fun finish(t: Transfer, size: Long) {
        main.post { t.done = size; t.state = 2 }
        main.postDelayed({ list.remove(t) }, 800)
    }

    fun fail(t: Transfer) {
        main.post {
            if (t.cancelled) {
                list.remove(t)
            } else {
                t.state = 1
            }
        }
    }

    /** Copies [input] to [out] and reports progress about four times a second. Throws when the person cancels, so the half file gets cleaned up. */
    fun pump(t: Transfer, input: InputStream, out: OutputStream): Long {
        t.input = input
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
