package com.killswitch.sheer

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Fetching from a background thread with the engine's own network stack (its cookies, its way of talking to servers). */
object Net {
    private val main = Handler(Looper.getMainLooper())
    private var executor: GeckoWebExecutor? = null

    private fun origin(url: String): String? {
        val scheme = url.substringBefore("://", "")
        if (scheme.isEmpty()) return null
        return scheme + "://" + url.substringAfter("://").substringBefore('/')
    }

    /** Waits for the response head. Throws on a network error or when it takes longer than 45 seconds; the body is read by the caller. */
    fun fetch(app: Context, url: String, referer: String?, range: String? = null, withOrigin: Boolean = false): WebResponse {
        val latch = CountDownLatch(1)
        val box = arrayOfNulls<Any>(2)
        main.post {
            try {
                val exec = executor ?: GeckoWebExecutor(Gecko.runtime(app)).also { executor = it }
                val b = WebRequest.Builder(url)
                if (!referer.isNullOrEmpty()) {
                    b.referrer(referer)
                    if (withOrigin) origin(referer)?.let { b.header("Origin", it) }
                }
                if (range != null) b.header("Range", range)
                exec.fetch(b.build()).then(
                    object : GeckoResult.OnValueListener<WebResponse, Void> {
                        override fun onValue(value: WebResponse?): GeckoResult<Void>? { box[0] = value; latch.countDown(); return null }
                    },
                    object : GeckoResult.OnExceptionListener<Void> {
                        override fun onException(exception: Throwable): GeckoResult<Void>? { box[1] = exception; latch.countDown(); return null }
                    },
                )
            } catch (e: Throwable) {
                box[1] = e
                latch.countDown()
            }
        }
        if (!latch.await(45, TimeUnit.SECONDS)) throw IOException("no answer from the site")
        (box[1] as? Throwable)?.let { throw IOException(it.message ?: "network error", it) }
        return box[0] as? WebResponse ?: throw IOException("empty answer")
    }

    /** Reads at most [limit] bytes. (InputStream.readNBytes only exists on newer Android versions.) */
    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = input.read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** A small text file such as a playlist or a key. Capped so a wrong address cannot fill the memory. */
    fun text(app: Context, url: String, referer: String?, withOrigin: Boolean): String {
        val r = fetch(app, url, referer, null, withOrigin)
        if (r.statusCode !in 200..299) throw IOException("HTTP ${r.statusCode}")
        val body = r.body ?: throw IOException("empty answer")
        return body.use { readLimited(it, 4 * 1024 * 1024) }.toString(Charsets.UTF_8)
    }

    fun bytes(app: Context, url: String, referer: String?, withOrigin: Boolean, limit: Int): ByteArray {
        val r = fetch(app, url, referer, null, withOrigin)
        if (r.statusCode !in 200..299) throw IOException("HTTP ${r.statusCode}")
        val body = r.body ?: throw IOException("empty answer")
        return body.use { readLimited(it, limit) }
    }
}
