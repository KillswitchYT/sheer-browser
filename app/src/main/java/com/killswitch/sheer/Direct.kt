package com.killswitch.sheer

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Download requests over Android's own HTTP client instead of the engine. The engine puts everything for one site on a single
 * HTTP/2 connection (six at most on HTTP/1.1), so many "connections" through it are really one. This client speaks HTTP/1.1, so
 * each request in flight has a TCP connection of its own.
 *
 * It knows nothing of the engine's proxy or DNS settings, so [allowed] must say no while Tor mode or secure DNS is on. Certificates
 * are checked by Android as usual: never add a trust manager or a hostname verifier here. Pure Java classes only, so
 * tools/EngineTest.kt can run it.
 */
class Direct(
    private val userAgent: String,
    private val referer: String?,
    /** Playlist pieces also send an Origin header, as a player on the page would. */
    private val withOrigin: Boolean,
    /** The browser's cookies for one address, or null. Asked again for every redirect, so no host is sent another's. */
    private val cookies: (String) -> String?,
    private val allowed: () -> Boolean,
    private val timeoutMs: Int = 60_000,
) {
    private val jar = ConcurrentHashMap<String, String>()
    @Volatile private var off = false
    @Volatile private var worked = false
    private val errors = AtomicInteger()

    /**
     * The direct answer when it is [good], else the [engine]'s. A site that turns the first direct requests down (a login this client
     * cannot show, a link that works once) is left to the engine from then on. A site that has already served one, or that only says
     * it is busy, gets its answer passed on, so the caller can carry on with fewer connections.
     */
    fun fetch(url: String, range: String?, good: (RangeAnswer) -> Boolean, engine: () -> RangeAnswer): RangeAnswer {
        if (!off && allowed()) {
            try {
                val a = ask(url, range)
                if (good(a)) {
                    worked = true
                    return a
                }
                a.body?.close()
                if (worked || a.status == 429 || a.status >= 500) return RangeAnswer(a.status, a.contentRange, null)
                off = true
            } catch (e: IOException) {
                if (worked) throw e
                if (errors.incrementAndGet() >= 3) off = true
            }
        }
        return engine()
    }

    private fun ask(url: String, range: String?): RangeAnswer {
        var at = url
        for (hop in 0..MAX_REDIRECTS) {
            if (!at.startsWith("http://") && !at.startsWith("https://")) throw IOException("not a web address")
            val u = URL(at)
            val c = u.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = timeoutMs
                c.readTimeout = timeoutMs
                c.setRequestProperty("User-Agent", userAgent)
                c.setRequestProperty("Accept", "*/*")
                // Android asks for gzip on its own otherwise, and a range of a packed file is a range of something else.
                c.setRequestProperty("Accept-Encoding", "identity")
                if (range != null) c.setRequestProperty("Range", range)
                refererFor(referer, u)?.let { c.setRequestProperty("Referer", it) }
                if (withOrigin) originOf(referer)?.let { c.setRequestProperty("Origin", it) }
                val cookie = jar.getOrPut(at) { cookies(at).orEmpty() }
                if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
                val code = c.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val next = URL(u, c.getHeaderField("Location") ?: throw IOException("redirect to nowhere")).toString()
                    if (u.protocol == "https" && !next.startsWith("https://")) throw IOException("redirect to an unprotected address")
                    c.disconnect()
                    at = next
                    continue
                }
                val contentRange = c.getHeaderField("Content-Range")
                if (code !in 200..299) {
                    c.disconnect()
                    return RangeAnswer(code, contentRange, null)
                }
                val length = c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: Long.MAX_VALUE
                return RangeAnswer(code, contentRange, Body(c, c.inputStream, length))
            } catch (e: IOException) {
                c.disconnect()
                throw e
            } catch (e: RuntimeException) {
                // A header value the client refuses, such as a cookie with a line break in it.
                c.disconnect()
                throw IOException(e.message ?: "request failed")
            }
        }
        throw IOException("too many redirects")
    }

    /**
     * Closing a half-read answer drops its connection, which is safe from another thread (closing the stream is not); a finished one
     * is kept for the next request.
     */
    private inner class Body(private val c: HttpURLConnection, input: InputStream, private var left: Long) : FilterInputStream(input) {
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            // Tor mode or secure DNS was switched on while this was running.
            if (!allowed()) throw IOException("the connection settings changed")
            val n = super.read(b, off, len)
            if (n < 0) left = 0 else left -= n
            return n
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun close() {
            if (left <= 0L) super.close() else c.disconnect()
        }
    }

    companion object {
        const val MAX_REDIRECTS = 10

        /** The browser's usual rule: the whole address to the same site, only the origin to another, nothing from https to http. */
        fun refererFor(referer: String?, to: URL): String? {
            val from = webUrl(referer) ?: return null
            if (from.protocol == "https" && to.protocol != "https") return null
            val same = from.protocol == to.protocol && from.host.equals(to.host, ignoreCase = true) && port(from) == port(to)
            return if (same) originOf(referer) + from.file.ifEmpty { "/" } else originOf(referer) + "/"
        }

        fun originOf(url: String?): String? {
            val u = webUrl(url) ?: return null
            val port = if (u.port < 0 || u.port == u.defaultPort) "" else ":" + u.port
            return u.protocol + "://" + u.host + port
        }

        /** The whole file's size from "bytes 0-99/12345", or -1. */
        fun totalIn(contentRange: String?): Long = contentRange?.substringAfterLast('/', "")?.trim()?.toLongOrNull() ?: -1L

        private fun port(u: URL) = if (u.port < 0) u.defaultPort else u.port

        private fun webUrl(s: String?): URL? {
            if (s == null || (!s.startsWith("http://") && !s.startsWith("https://"))) return null
            return try {
                URL(s)
            } catch (e: IOException) {
                null
            }
        }
    }
}
