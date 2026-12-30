package com.killswitch.sheer

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.BitSet

/**
 * One part of a big download, fetched in small chunks that are ticked off in [done] as each one finishes. So it can be paused, killed
 * or fail and carry on later while losing only the chunks that were in flight. Several connections each take the lowest chunk nobody
 * has yet and write it in place. A connection with nothing left to take splits the longest stretch still being read. One that keeps
 * failing steps aside while others are working, so a site that only allows a few connections still gets the whole file. The site must answer Range requests (the caller has checked); one that does not is a failure.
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
        /** A stretch is only split when both halves are at least this long. Longer than one read, so a split never cuts into one. */
        const val MIN_SPLIT = 256L * 1024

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

    /** A stretch of one chunk that one connection reads. [end] moves down when another connection takes over the back of it. */
    private class Piece(val chunk: Int, val from: Long, var end: Long) {
        var got = 0L
        val left: Long get() = end - from - got
    }

    private val lock = Any()
    private val chunks = count(total)
    private var next = 0
    private val queue = ArrayDeque<Piece>()
    private val busy = ArrayList<Piece>()
    /** Unfinished pieces of each chunk. A chunk is ticked off when this reaches zero. */
    private val pieces = IntArray(chunks)
    private var live = 0
    @Volatile private var failure: IOException? = null

    private fun stopped() = failure != null || cancelled()

    fun run() {
        val workers = List(maxOf(connections, 1)) { Thread { worker() }.apply { isDaemon = true } }
        live = workers.size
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
                val p = claim() ?: return
                if (!fetch(p)) return
            }
        } catch (e: Throwable) {
            fail(IOException(e.message ?: "download error"))
        }
    }

    private fun fail(e: IOException) {
        synchronized(lock) { if (failure == null) failure = e }
    }

    private fun claim(): Piece? = synchronized(lock) {
        if (stopped()) return null
        val p = queue.removeFirstOrNull() ?: fresh() ?: split()
        if (p == null) live-- else busy.add(p)
        p
    }

    private fun fresh(): Piece? {
        while (next < chunks) {
            val i = next++
            if (synchronized(done) { done.get(i) }) continue
            pieces[i] = 1
            return Piece(i, i * CHUNK, i * CHUNK + length(i, total))
        }
        return null
    }

    /** Nothing left to hand out: take the back half of what has the most to go, so one slow connection does not hold up the end. */
    private fun split(): Piece? {
        val slow = busy.maxByOrNull { it.left } ?: return null
        if (slow.left < 2 * MIN_SPLIT) return null
        val p = Piece(slow.chunk, slow.end - slow.left / 2, slow.end)
        slow.end = p.from
        pieces[p.chunk]++
        return p
    }

    /** Hands [p] back for another connection, unless this is the last one working. */
    private fun stepAside(p: Piece): Boolean = synchronized(lock) {
        if (live <= 1) return false
        live--
        busy.remove(p)
        queue.add(p)
        true
    }

    /** One piece, resuming inside it after a failure. False when this connection should stop. */
    private fun fetch(p: Piece): Boolean {
        var tries = 0
        val buf = ByteArray(BUF)
        while (true) {
            val from = p.from + p.got
            val end = synchronized(lock) { p.end }
            if (from >= end) break
            if (stopped()) return false
            try {
                val at = origin + from
                val a = open(at, origin + end - 1)
                val body = a.body
                if (a.status != 206 || body == null || !Segmented.startsAt(a.contentRange, at)) {
                    body?.close()
                    if (a.status == 200 || a.status == 206) throw Fatal("this site does not let a file be fetched in parts")
                    if (a.status in 400..499 && a.status != 408 && a.status != 429) throw Fatal("HTTP ${a.status}")
                    // "Too busy" usually means too many connections at once.
                    if ((a.status == 429 || a.status == 503) && stepAside(p)) return false
                    throw IOException("HTTP ${a.status}")
                }
                track(body)
                body.use { input ->
                    while (true) {
                        if (stopped()) throw IOException("cancelled")
                        val want = synchronized(lock) { p.end - p.from - p.got }
                        if (want <= 0) break
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), want).toInt())
                        if (n < 0) break
                        put(buf, n, p.from + p.got)
                        synchronized(lock) { p.got += n }
                        onBytes(n.toLong())
                    }
                }
                if (synchronized(lock) { p.left } > 0) throw IOException("the chunk ended early")
            } catch (e: Fatal) {
                if (stepAside(p)) return false
                fail(e)
                return false
            } catch (e: IOException) {
                if (stopped()) return false
                if (++tries >= MAX_TRIES) {
                    if (stepAside(p)) return false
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
        val whole = synchronized(lock) {
            busy.remove(p)
            --pieces[p.chunk] == 0
        }
        if (whole) {
            synchronized(done) { done.set(p.chunk) }
            onChunk()
        }
        return true
    }

    private fun put(buf: ByteArray, n: Int, at: Long) {
        val bb = ByteBuffer.wrap(buf, 0, n)
        var pos = at
        while (bb.hasRemaining()) pos += out.write(bb, pos)
    }
}
