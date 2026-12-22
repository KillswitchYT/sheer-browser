package com.killswitch.sheer

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/**
 * Cutting a big download into numbered files (name.zip.001, .002 ...). That is the plain split format: exact slices of the file, so
 * 7-Zip, PeaZip, HJSplit and `cat` rebuild it too. Pure Java classes only, so tools/EngineTest.kt can run all of it.
 */
object PartPlan {
    /** 1 GB here is 1,000,000,000 bytes, so a 4 GB part still fits a FAT32 drive (its files stop at 4,294,967,295 bytes). */
    const val GB = 1_000_000_000L
    const val MIN_PART = 100_000_000L

    fun count(total: Long, partSize: Long): Int = ((total + partSize - 1) / partSize).toInt()

    fun length(i: Int, total: Long, partSize: Long): Long = minOf(partSize, total - i * partSize)

    /** The file name of part [i] (counting from 0): at least three digits, more when there are over 999 parts. */
    fun name(base: String, i: Int, count: Int): String = base + "." + (i + 1).toString().padStart(maxOf(3, count.toString().length), '0')

    /** "a.zip.007" is part 7 of "a.zip". */
    fun split(file: String): Pair<String, Int>? {
        val m = Regex("^(.+)\\.(\\d{3,})$").matchEntire(file) ?: return null
        val n = m.groupValues[2].toIntOrNull() ?: return null
        return m.groupValues[1] to n
    }

    /** A typed number and a unit ("MB" or "GB") to bytes. Null when it is not a number. */
    fun bytes(number: String, unit: String): Long? {
        val v = number.trim().replace(',', '.').toDoubleOrNull() ?: return null
        val times = when (unit.uppercase()) {
            "MB" -> 1_000_000.0
            "GB" -> GB.toDouble()
            else -> return null
        }
        return (v * times).toLong().takeIf { it > 0 }
    }

    /** The smallest part size that keeps a file at 9999 parts or fewer, and never under [MIN_PART]. */
    fun smallest(total: Long): Long = maxOf(MIN_PART, (total + 9998) / 9999)
}

/** A BitSet as text, for the job file. */
object BitsHex {
    fun hex(b: java.util.BitSet): String = synchronized(b) { b.toByteArray().joinToString("") { "%02x".format(it) } }

    fun parse(s: String): java.util.BitSet = try {
        java.util.BitSet.valueOf(ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
    } catch (e: NumberFormatException) {
        java.util.BitSet()
    }
}

object Sha {
    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    fun of(input: InputStream, cancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {}): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        while (true) {
            if (cancelled()) throw IOException("cancelled")
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
            onBytes(n.toLong())
        }
        return hex(md.digest())
    }
}

/**
 * The small text file that travels with the parts: the real name, the sizes and a SHA-256 for every part. The joiner uses it to
 * catch a part that got damaged on the way to the USB drive. Plain text, so a person can read it too.
 */
class PartsManifest(val name: String, val total: Long, val partSize: Long, val hashes: List<String>) {
    val count: Int get() = PartPlan.count(total, partSize)

    fun text(): String = buildString {
        append("sheer-parts 1\n")
        append("name: ").append(name).append('\n')
        append("size: ").append(total).append('\n')
        append("part: ").append(partSize).append('\n')
        append("parts: ").append(count).append('\n')
        hashes.forEachIndexed { i, h -> append(h).append("  ").append(PartPlan.name(name, i, count)).append('\n') }
    }

    companion object {
        const val EXT = ".sheer-parts"

        fun fileName(name: String) = name + EXT

        fun parse(text: String): PartsManifest? {
            val lines = text.lines()
            if (lines.firstOrNull()?.trim() != "sheer-parts 1") return null
            var name: String? = null
            var total = -1L
            var part = -1L
            val hashes = ArrayList<String>()
            val hashLine = Regex("^([0-9a-f]{64})  .+$")
            for (raw in lines.drop(1)) {
                val l = raw.trimEnd('\r')
                when {
                    l.startsWith("name: ") -> name = l.removePrefix("name: ")
                    l.startsWith("size: ") -> total = l.removePrefix("size: ").trim().toLongOrNull() ?: -1L
                    l.startsWith("part: ") -> part = l.removePrefix("part: ").trim().toLongOrNull() ?: -1L
                    else -> hashLine.matchEntire(l)?.let { hashes.add(it.groupValues[1]) }
                }
            }
            if (name.isNullOrEmpty() || total <= 0 || part <= 0) return null
            val m = PartsManifest(name, total, part, hashes)
            return if (hashes.size == m.count) m else null
        }
    }
}

/** One finished part. [open] reads it, [delete] removes it once its bytes are safely in the big file. */
class PartFile(val name: String, val number: Int, val size: Long, val open: () -> InputStream, val delete: () -> Unit)

/** Something the person can fix, such as a missing or damaged part. The message is written for them. */
class JoinProblem(message: String) : IOException(message)

object Merger {
    /** The most a FAT32 file can hold is 4 GiB minus one byte. */
    const val FAT32_LIMIT = 4L shl 30

    /**
     * Compares the parts with each other and with the checklist, before a byte is written. Plain words for what is wrong, or null when
     * all is well. [outHas] is how many bytes the output already holds: it only matters when an earlier run deleted the first parts.
     */
    fun problem(parts: List<PartFile>, m: PartsManifest?, outHas: Long): String? {
        if (parts.isEmpty()) return "No parts found. They are the files that end in .001, .002 and so on."
        val first = parts.first().number
        fun label(n: Int) = (if (m != null) PartPlan.name(m.name, n - 1, m.count) else PartPlan.name(parts.first().name.substringBeforeLast('.'), n - 1, 0))
        for (i in 1 until parts.size) {
            if (parts[i].number != first + i) return "Part ${label(first + i)} is missing."
        }
        if (m == null) return if (first != 1) "Part ${label(1)} is missing." else null
        if (first > m.count) return "These parts do not belong to the checklist (it lists ${m.count} parts)."
        val last = parts.last().number
        if (last < m.count) return "Part ${label(last + 1)} is missing (the checklist lists ${m.count} parts)."
        if (last > m.count) return "There are more parts than the checklist lists (${m.count})."
        for (p in parts) {
            val want = PartPlan.length(p.number - 1, m.total, m.partSize)
            if (p.size != want) return "${p.name} has the wrong size (${p.size} bytes, it should be $want). It was not copied completely."
        }
        if (first > 1 && outHas < (first - 1) * m.partSize) return "Parts before ${label(first)} are gone and the joined file does not hold them."
        return null
    }

    /**
     * Writes the parts one after another into [out], checking every part against the checklist as it goes. With [deleteAfter] (only
     * with a checklist) parts are deleted once their bytes are safely written, so the drive needs room for the big file plus a part or
     * so, not two copies. Nothing is deleted before the file has grown past [safeAfter] (4 GiB by default): a FAT32 drive cannot hold
     * more than that, and it must not be found out after the parts are gone. If a run stops halfway, the parts that are left still
     * match the file, so running it again continues.
     */
    fun join(
        parts: List<PartFile>,
        m: PartsManifest?,
        out: FileChannel,
        deleteAfter: Boolean,
        onBytes: (Long) -> Unit,
        cancelled: () -> Boolean,
        status: (String) -> Unit = {},
        safeAfter: Long = FAT32_LIMIT,
    ) {
        problem(parts, m, out.size())?.let { throw JoinProblem(it) }
        if (deleteAfter && m == null) throw JoinProblem("Deleting parts as they join needs the .sheer-parts checklist next to them.")
        var offset = if (m != null) (parts.first().number - 1) * m.partSize else 0L
        out.truncate(offset)
        val buf = ByteArray(1 shl 20)
        val waiting = ArrayList<PartFile>()
        for (p in parts) {
            if (cancelled()) throw IOException("cancelled")
            status(p.name)
            val md = MessageDigest.getInstance("SHA-256")
            val start = offset
            var got = 0L
            p.open().use { input ->
                while (true) {
                    if (cancelled()) {
                        out.truncate(start)
                        throw IOException("cancelled")
                    }
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                    val bb = ByteBuffer.wrap(buf, 0, n)
                    var at = offset
                    while (bb.hasRemaining()) at += out.write(bb, at)
                    offset += n
                    got += n
                    onBytes(n.toLong())
                }
            }
            if (got != p.size) {
                out.truncate(start)
                throw JoinProblem("${p.name} could not be read to the end. Copy it again.")
            }
            if (m != null && Sha.hex(md.digest()) != m.hashes[p.number - 1]) {
                out.truncate(start)
                throw JoinProblem("${p.name} is damaged: it does not match what was saved when it was downloaded. Copy that part again from the phone.")
            }
            if (deleteAfter) {
                waiting.add(p)
                if (offset > safeAfter) {
                    out.force(true)
                    waiting.forEach { it.delete() }
                    waiting.clear()
                }
            }
        }
        out.force(true)
        if (m != null && offset != m.total) throw JoinProblem("The joined file came out $offset bytes, it should be ${m.total}.")
        waiting.forEach { it.delete() }
    }
}
