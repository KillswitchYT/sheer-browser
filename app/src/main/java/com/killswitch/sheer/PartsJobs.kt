package com.killswitch.sheer

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.Closeable
import java.io.File
import java.util.BitSet
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** One part of a download in parts. It is its own item: it has its own progress, pause and resume. */
class PartRun(val job: PartsJob, val index: Int) {
    companion object {
        const val IDLE = 0
        const val WAITING = 1
        const val RUNNING = 2
        const val CHECKING = 3
        const val PAUSING = 4
        const val FAILED = 5

        /** Stands in for the SHA-256 of a whole file: reading a 4 GB file back just to hash it is not worth it, and nothing checks it. */
        val UNHASHED = "0".repeat(64)
    }

    val length: Long = PartPlan.length(index, job.total, job.partSize)
    val name: String get() = if (job.whole) job.name else PartPlan.name(job.name, index, job.count)

    // Saved in the job file.
    /** The chunks that are finished. */
    val chunks = BitSet()
    /** SHA-256 once the whole part is finished and checked. A part with a hash is done. */
    var hash by mutableStateOf<String?>(null)
    /** The half-written file in Downloads (hidden until the part is done). */
    var uri: String? = null
    /** Stopped by the person (or by a restart): it does not start on its own. */
    var paused by mutableStateOf(false)
    /** Where the finished file of a whole-file download ended up (not saved: only needed in the run that finishes it). */
    var sealedUri: String? = null

    // What is going on right now.
    var phase by mutableIntStateOf(IDLE)
    var bytes by mutableLongStateOf(0L)
    var speed by mutableLongStateOf(0L)
    /** Why it failed. */
    var note by mutableStateOf("")
    @Volatile var stop = false
    val open = CopyOnWriteArrayList<Closeable>()
    val active = AtomicBoolean(false)

    val done: Boolean get() = hash != null
}

/** A big file being saved as numbered parts. */
class PartsJob(
    val id: String,
    var url: String,
    var referer: String?,
    val name: String,
    val mime: String,
    val total: Long,
    val partSize: Long,
    val source: String,
    /** One file saved straight into Downloads under its own name, in chunks that survive a pause, a kill or an expired link. Not cut into parts. */
    val whole: Boolean = false,
    /** Started from a private tab: asked for without the normal cookies. */
    var incognito: Boolean = false,
) {
    val count: Int = PartPlan.count(total, partSize)
    val parts: List<PartRun> = List(count) { PartRun(this, it) }

    /** Thrown away (or finished): nothing may save it again. */
    @Volatile var removed = false

    /** The person paused something, so finishing one part does not start the next on its own. */
    @Volatile var halted = false

    val finished: Boolean get() = parts.all { it.done }
}

/** Every parts download, kept in small files so a killed app, a cancelled part or an expired link can carry on where it stopped. */
object PartsJobs {
    val jobs = mutableStateListOf<PartsJob>()
    private var loaded = false
    private val io = Any()

    private fun dir(c: Context) = File(c.filesDir, "partjobs").also { it.mkdirs() }

    @Synchronized
    fun ensureLoaded(c: Context) {
        if (loaded) return
        loaded = true
        val found = (dir(c).listFiles { f -> f.name.endsWith(".job") } ?: emptyArray()).mapNotNull { read(it) }.sortedBy { it.id }
        for (j in found) for (p in j.parts) {
            // Nothing runs after a restart, so what was unfinished shows as paused until the person resumes it.
            if (!p.done) p.paused = true
            p.bytes = if (p.done) p.length else Chunked.bytesDone(p.chunks, p.length)
        }
        jobs.addAll(found)
    }

    fun add(c: Context, j: PartsJob) {
        ensureLoaded(c)
        jobs.add(j)
        save(c, j)
    }

    fun forget(c: Context, j: PartsJob) {
        j.removed = true
        jobs.remove(j)
        File(dir(c), j.id + ".job").delete()
    }

    /** An unfinished download of the same file, so starting it again can continue it, even from a new link. */
    fun same(c: Context, name: String, total: Long): PartsJob? {
        ensureLoaded(c)
        return jobs.firstOrNull { it.name == name && it.total == total && !it.finished && !it.removed }
    }

    fun save(c: Context, j: PartsJob) {
        if (j.removed) return
        synchronized(io) {
            val text = buildString {
                append("id=").append(j.id).append('\n')
                append("url=").append(j.url).append('\n')
                append("referer=").append(j.referer ?: "").append('\n')
                append("name=").append(j.name).append('\n')
                append("mime=").append(j.mime).append('\n')
                append("total=").append(j.total).append('\n')
                append("part=").append(j.partSize).append('\n')
                append("source=").append(j.source).append('\n')
                append("whole=").append(if (j.whole) 1 else 0).append('\n')
                append("private=").append(if (j.incognito) 1 else 0).append('\n')
                for (p in j.parts) {
                    append("p").append(p.index).append('=').append(if (p.paused) 1 else 0).append('|')
                    append(p.hash ?: "-").append('|').append(p.uri ?: "-").append('|')
                    append(if (p.done) "" else BitsHex.hex(p.chunks)).append('\n')
                }
            }
            val tmp = File(dir(c), j.id + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(File(dir(c), j.id + ".job"))
        }
    }

    private fun read(f: File): PartsJob? = try {
        val m = HashMap<String, String>()
        f.readLines().forEach { l ->
            val i = l.indexOf('=')
            if (i > 0) m[l.substring(0, i)] = l.substring(i + 1)
        }
        val j = PartsJob(
            m["id"] ?: return null, m["url"] ?: return null, m["referer"]?.ifEmpty { null }, m["name"] ?: return null,
            m["mime"] ?: "application/octet-stream", m["total"]?.toLong() ?: return null, m["part"]?.toLong() ?: return null, m["source"] ?: "",
            m["whole"] == "1",
            m["private"] == "1",
        )
        // Jobs saved by 0.1.40 only listed the hashes of the finished parts.
        m["hashes"]?.split(',')?.filter { it.length == 64 }?.forEachIndexed { i, h -> j.parts.getOrNull(i)?.hash = h }
        for (p in j.parts) {
            val v = m["p${p.index}"] ?: continue
            val f4 = v.split('|', limit = 4)
            if (f4.size < 4) continue
            p.paused = f4[0] == "1"
            p.hash = f4[1].takeIf { it.length == 64 }
            p.uri = f4[2].takeIf { it != "-" }
            if (!p.done) p.chunks.or(BitsHex.parse(f4[3]))
        }
        j
    } catch (e: Exception) {
        null
    }
}
