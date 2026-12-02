package com.killswitch.sheer

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** What a request for part of a file came back with. */
class RangeAnswer(val status: Int, val contentRange: String?, val body: InputStream?)

/**
 * One file over several connections at once. Many servers cap each connection, and one mobile connection rarely fills the line.
 * The connection the page already opened keeps reading from the start. The extra ones take pieces from the far end with Range
 * requests and write them in place, so nothing is joined afterwards. When the first connection reaches the pieces the others own it
 * waits for them. If the site refuses ranges or the helpers give up, it keeps going to the end alone, so this is never worse than a
 * plain download. A first connection that drops is reopened from where it stopped.
 *
 * Pure Java classes only, so tools/EngineTest.kt can run it against a local server.
 */
class Segmented(
    private val total: Long,
    private val out: FileChannel,
    private val connections: Int,
    /** Asks for bytes [from]..[to] (both included). Throws IOException when the site cannot be reached. */
    private val open: (from: Long, to: Long) -> RangeAnswer,
    /** Called from any thread for every block that was written. */
    private val onBytes: (Long) -> Unit,
    private val cancelled: () -> Boolean,
    /** Every stream opened here is handed over, so cancelling can close it and wake a read that waits on a slow site. */
    private val track: (Closeable) -> Unit,
    /** Where this file starts inside what the site serves: 0 for a whole file, the part's start for one part of a bigger one. */
    private val origin: Long = 0L,
) {
    companion object {
        const val PIECE = 4L shl 20
        const val MIN_PIECE = 1L shl 20
        /** Pieces start at least this far ahead of the first connection, so the two never write the same bytes. */
        const val MARGIN = 1L shl 20
        const val MAX_TRIES = 3
        const val BUF = 64 * 1024

        /** Under this size, extra connections cost more than they win. */
        const val MIN_FILE = 8L shl 20

        fun startsAt(contentRange: String?, from: Long): Boolean =
            contentRange != null && contentRange.trim().startsWith("bytes $from-", ignoreCase = true)
    }

    private class Piece(val start: Long, val end: Long) {
        @Volatile var got = 0L
        @Volatile var tries = 0
        val length: Long get() = end - start + 1
    }

    private val lock = Any()
    private val pieces = ArrayList<Piece>()
    private val retry = ArrayDeque<Piece>()

    /** Everything from here up belongs to the extra connections. */
    @Volatile private var top = total
    @Volatile private var reached = 0L
    @Volatile private var noRanges = false
    @Volatile private var aborted = false

    private fun stopped() = aborted || noRanges || cancelled()

    private fun ask(from: Long, to: Long) = open(origin + from, origin + to)

    fun run(first: InputStream) {
        val helpers = List(maxOf(connections - 1, 0)) { Thread { helper() }.apply { isDaemon = true } }
        helpers.forEach { it.start() }
        var input: InputStream = first
        var pos = 0L
        var drops = 0
        var alone = false
        val buf = ByteArray(BUF)
        try {
            while (pos < total) {
                if (cancelled()) throw IOException("cancelled")
                val limit = if (alone) total else top
                if (pos >= limit) {
                    helpers.forEach { it.join() }
                    if (cancelled()) throw IOException("cancelled")
                    if (done()) return
                    alone = true
                    continue
                }
                val n = try {
                    input.read(buf, 0, minOf(buf.size.toLong(), limit - pos).toInt())
                } catch (e: IOException) {
                    -1
                }
                if (n < 0) {
                    if (cancelled()) throw IOException("cancelled")
                    if (++drops > MAX_TRIES) throw IOException("the connection kept dropping")
                    runCatching { input.close() }
                    input = reopen(pos) ?: throw IOException("the connection dropped")
                    continue
                }
                put(buf, n, pos)
                pos += n
                reached = pos
                onBytes(n.toLong())
            }
            helpers.forEach { it.join() }
            if (cancelled()) throw IOException("cancelled")
            // Finished alone: the first connection wrote every byte itself, whatever the helpers managed.
            if (!alone && !done()) throw IOException("incomplete")
        } finally {
            aborted = true
            runCatching { input.close() }
        }
    }

    private fun done(): Boolean = synchronized(lock) { retry.isEmpty() && pieces.all { it.got >= it.length } }

    /** Continues the first connection from [from] after it dropped. Null when the site will not do that. */
    private fun reopen(from: Long): InputStream? = try {
        val a = ask(from, total - 1)
        val b = a.body
        if (a.status == 206 && b != null && startsAt(a.contentRange, origin + from)) {
            track(b)
            b
        } else {
            b?.close()
            null
        }
    } catch (e: IOException) {
        null
    }

    private fun helper() {
        // An exception that escapes a thread kills the whole app, so nothing gets out of here.
        try {
            while (!stopped()) {
                val p = claim() ?: return
                if (!fetch(p)) return
            }
        } catch (e: Throwable) {
            aborted = aborted || e is Error
        }
    }

    private fun claim(): Piece? = synchronized(lock) {
        if (stopped()) return null
        retry.removeFirstOrNull()?.let { return it }
        val floor = reached + MARGIN
        if (top - floor < MIN_PIECE) return null
        val p = Piece(maxOf(floor, top - PIECE), top - 1)
        pieces.add(p)
        top = p.start
        return p
    }

    private fun giveBack(p: Piece) {
        synchronized(lock) { retry.addLast(p) }
    }

    /** Downloads one piece, resuming inside it after a failure. False when this helper should stop: the piece went back in the queue. */
    private fun fetch(p: Piece): Boolean {
        while (!stopped()) {
            if (p.got >= p.length) return true
            if (p.tries >= MAX_TRIES) break
            val from = p.start + p.got
            try {
                val a = ask(from, p.end)
                val body = a.body
                if (a.status != 206 || body == null || !startsAt(a.contentRange, origin + from)) {
                    body?.close()
                    // A site that answers a range with the whole file (or something else) will not do pieces at all.
                    if (a.status == 200 || a.status == 206) noRanges = true
                    throw IOException("HTTP ${a.status}")
                }
                track(body)
                body.use { copy(it, p) }
                if (p.got >= p.length) return true
                throw IOException("the piece ended early")
            } catch (e: Exception) {
                if (stopped()) break
                p.tries++
                if (p.tries < MAX_TRIES && !pause(250L * p.tries)) break
            }
        }
        giveBack(p)
        return false
    }

    private fun pause(ms: Long): Boolean = try {
        Thread.sleep(ms)
        true
    } catch (e: InterruptedException) {
        false
    }

    private fun copy(input: InputStream, p: Piece) {
        val buf = ByteArray(BUF)
        while (true) {
            if (aborted || cancelled()) throw IOException("cancelled")
            val room = p.length - p.got
            if (room <= 0) return
            val n = input.read(buf, 0, minOf(buf.size.toLong(), room).toInt())
            if (n < 0) return
            put(buf, n, p.start + p.got)
            p.got += n
            onBytes(n.toLong())
        }
    }

    private fun put(buf: ByteArray, n: Int, at: Long) {
        val bb = ByteBuffer.wrap(buf, 0, n)
        var pos = at
        while (bb.hasRemaining()) pos += out.write(bb, pos)
    }
}
