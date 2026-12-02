package com.killswitch.sheer

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.io.File

/** A big download that is being saved as numbered parts. */
class PartsJob(
    val id: String,
    var url: String,
    var referer: String?,
    val name: String,
    val mime: String,
    val total: Long,
    val partSize: Long,
    val source: String,
) {
    /** SHA-256 of every finished part, in order. Its size is how many parts are done. */
    val hashes = ArrayList<String>()
    val count: Int get() = PartPlan.count(total, partSize)
}

/** The parts downloads, kept in small files so an app that was killed (or a link that expired) can carry on from the part it was on. */
object PartsJobs {
    private val main = Handler(Looper.getMainLooper())
    private val running = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Goes up after every change, so the Downloads tab knows to read the list again. */
    var version by mutableIntStateOf(0)
        private set

    fun changed() { main.post { version++ } }

    private fun dir(c: Context) = File(c.filesDir, "partjobs").also { it.mkdirs() }

    fun save(c: Context, j: PartsJob) {
        val text = buildString {
            append("id=").append(j.id).append('\n')
            append("url=").append(j.url).append('\n')
            append("referer=").append(j.referer ?: "").append('\n')
            append("name=").append(j.name).append('\n')
            append("mime=").append(j.mime).append('\n')
            append("total=").append(j.total).append('\n')
            append("part=").append(j.partSize).append('\n')
            append("source=").append(j.source).append('\n')
            append("hashes=").append(j.hashes.joinToString(",")).append('\n')
        }
        val tmp = File(dir(c), j.id + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(File(dir(c), j.id + ".job"))
        changed()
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
        )
        m["hashes"]?.split(',')?.filter { it.length == 64 }?.let { j.hashes.addAll(it) }
        j
    } catch (e: Exception) {
        null
    }

    fun all(c: Context): List<PartsJob> =
        (dir(c).listFiles { f -> f.name.endsWith(".job") } ?: emptyArray()).mapNotNull { read(it) }.sortedBy { it.id }

    /** The ones nothing is working on right now: stopped, cancelled or left by a killed app. */
    fun stopped(c: Context): List<PartsJob> = all(c).filter { it.id !in running }

    /** An unfinished download of the same file, so starting it again can continue it, even from a new link. */
    fun same(c: Context, name: String, total: Long): PartsJob? =
        stopped(c).firstOrNull { it.name == name && it.total == total && it.hashes.size < it.count }

    fun remove(c: Context, id: String) {
        File(dir(c), "$id.job").delete()
        changed()
    }

    /** False when it is already running. */
    fun mark(id: String): Boolean = running.add(id)

    fun unmark(id: String) {
        running.remove(id)
        changed()
    }
}
