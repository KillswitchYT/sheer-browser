package com.killswitch.sheer

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.BitSet

/**
 * One part of a big download, fetched in small chunks that are ticked off in [done] as each one finishes. So it can be paused, killed
 * or fail and carry on later while losing only the chunks that were in flight. Several connections each take the lowest chunk nobody
 * has yet and write it in place. The site must answer Range requests (the caller has checked); one that does not is a failure.
 *
 * Pure Java classes only, so tools/EngineTest.kt can run it against a local server.
 */
class Chunked(
    private val total: Long,
    private val out: FileChannel,
    private val connections: Int,
    /** Finished chunks. Shared with the caller, which saves it. Only touched while holding the BitSet's own lock. */
    private val done: BitSet,
    /** Asks for bytes [from]..[to] (both included). Throws IOException when the site cannot be reached. */
    private val open: (from: Long, to: Long) -> RangeAnswer,
    private val onBytes: (Long) -> Unit,
    /** A chunk was just ticked off: a good moment for the caller to save [done]. */
    private val onChunk: () -> Unit,
    private val cancelled: () -> Boolean,
    private val track: (Closeable) -> Unit,
    /** Where this part starts inside what the site serves. */
    private val origin: Long = 0L,
) {
    companion object {
        const val CHUNK = 2L shl 20
        const val MAX_TRIES = 4
        const val BUF = 64 * 1024

        fun count(total: Long): Int = ((total + CHUNK - 1) / CHUNK).toInt()

        fun length(i: Int, total: Long): Long = minOf(CHUNK, total - i * CHUNK)

        /** Bytes in the chunks that are ticked off. */
        fun bytesDone(done: BitSet, total: Long): Long = synchronized(done) {
            var n = 0L
            var i = done.nextSetBit(0)
            while (i >= 0 && i < count(total)) {
                n += length(i, total)
                i = done.nextSetBit(i + 1)
            }
            n
        }
    }

    /** The site said no in a way that retrying will not fix. */
    private class Fatal(message: String) : IOException(message)

    private val lock = Any()
    private val claimed = BitSet()
    private val chunks = count(total)
    @Volatile private var failure: IOException? = null

    private fun stopped() = failure != null || cancelled()

    fun run() {
        val workers = List(maxOf(connections, 1)) { Thread { worker() }.apply { isDaemon = true } }
        workers.forEach { it.start() }
        workers.forEach { it.join() }
        if (cancelled()) throw IOException("cancelled")
        failure?.let { throw it }
        if (synchronized(done) { done.nextClearBit(0) } < chunks) throw IOException("incomplete")
    }

    private fun worker() {
        // An exception that escapes a thread kills the whole app, so nothing gets out of here.
        try {
            while (true) {
                val i = claim() ?: return
                if (!fetch(i)) return
            }
        } catch (e: Throwable) {
            fail(IOException(e.message ?: "download error"))
        }
    }

    private fun fail(e: IOException) {
        synchronized(lock) { if (failure == null) failure = e }
    }

    private fun claim(): Int? = synchronized(lock) {
        if (stopped()) return null
        var i = synchronized(done) { done.nextClearBit(0) }
        while (i < chunks && claimed.get(i)) i = synchronized(done) { done.nextClearBit(i + 1) }
        if (i >= chunks) return null
        claimed.set(i)
        return i
    }

    /** One chunk, resuming inside it after a failure. False when the whole part should stop. */
    private fun fetch(i: Int): Boolean {
        val start = i * CHUNK
        val len = length(i, total)
        var got = 0L
        var tries = 0
        val buf = ByteArray(BUF)
        while (got < len) {
            if (stopped()) return false
            val at = origin + start + got
            try {
                val a = open(at, origin + start + len - 1)
                val body = a.body
                if (a.status != 206 || body == null || !Segmented.startsAt(a.contentRange, at)) {
                    body?.close()
                    if (a.status == 200 || a.status == 206) throw Fatal("this site does not let a file be fetched in parts")
                    if (a.status in 400..499 && a.status != 408 && a.status != 429) throw Fatal("HTTP ${a.status}")
                    throw IOException("HTTP ${a.status}")
                }
                track(body)
                body.use { input ->
                    while (got < len) {
                        if (stopped()) throw IOException("cancelled")
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), len - got).toInt())
                        if (n < 0) break
                        put(buf, n, start + got)
                        got += n
                        onBytes(n.toLong())
                    }
                }
                if (got < len) throw IOException("the chunk ended early")
            } catch (e: Fatal) {
                fail(e)
                return false
            } catch (e: IOException) {
                if (stopped()) return false
                if (++tries >= MAX_TRIES) {
                    fail(e)
                    return false
                }
                try {
                    Thread.sleep(300L * tries)
                } catch (x: InterruptedException) {
                    return false
                }
            }
        }
        synchronized(done) { done.set(i) }
        onChunk()
        return true
    }

    private fun put(buf: ByteArray, n: Int, at: Long) {
        val bb = ByteBuffer.wrap(buf, 0, n)
        var pos = at
        while (bb.hasRemaining()) pos += out.write(bb, pos)
    }
}
