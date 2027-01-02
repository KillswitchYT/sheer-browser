package com.killswitch.sheer

/** The parts of the download settings that need no Android, so tools/EngineTest.kt can run them. */

/** Holds readers back so that everything together stays under the speed limit. */
class Pace(private val now: () -> Long = { System.nanoTime() }, private val sleep: (Long) -> Unit = { Thread.sleep(it) }) {
    /** 0 means no limit. */
    @Volatile var bytesPerSecond = 0L
    /** Looked at about once a second while data flows: it returns only when downloading may go on. */
    @Volatile var gate: (() -> Unit)? = null
    private var next = 0L
    private var looked = 0L

    fun spent(n: Int) {
        val g = gate
        if (g != null) {
            val t = now()
            val due = synchronized(this) { (t - looked >= 1_000_000_000L).also { if (it) looked = t } }
            if (due) g()
        }
        val rate = bytesPerSecond
        if (rate <= 0) return
        val wait = synchronized(this) {
            val t = now()
            if (next < t) next = t
            next += n * 1_000_000_000L / rate
            next - t
        }
        if (wait >= 1_000_000) sleep(wait / 1_000_000)
    }
}

/** At most [enter]'s max downloads at a time; the rest wait for their turn. */
class Turns(private val nap: () -> Unit = { Thread.sleep(300) }) {
    private var running = 0

    /** False when [cancelled] while still waiting. [max] of 0 means no limit. Every true needs one [leave]. */
    fun enter(max: () -> Int, cancelled: () -> Boolean, waiting: () -> Unit = {}): Boolean {
        var told = false
        while (true) {
            if (cancelled()) return false
            synchronized(this) {
                val m = max()
                if (m <= 0 || running < m) {
                    running++
                    return true
                }
            }
            if (!told) {
                told = true
                waiting()
            }
            nap()
        }
    }

    fun leave() = synchronized(this) { if (running > 0) running-- }
}

/** Whether attempt number [tried] (1 is the first retry) is allowed. [limit] of 0 means for ever. */
fun mayTry(on: Boolean, tried: Int, limit: Int): Boolean = on && (limit <= 0 || tried <= limit)

/** Failures that trying again cannot mend. */
fun hopeless(message: String): Boolean = Regex("HTTP (401|403|404|410)").containsMatchIn(message) || message.contains("in parts")

/** "1.2 MB/s", or "9.6 Mbit/s" for those who count in bits. */
fun speedLabel(bytesPerSecond: Long, bits: Boolean): String {
    var v = if (bits) bytesPerSecond * 8.0 else bytesPerSecond.toDouble()
    val step = if (bits) 1000.0 else 1024.0
    val units = if (bits) listOf("bit/s", "Kbit/s", "Mbit/s", "Gbit/s") else listOf("B/s", "KB/s", "MB/s", "GB/s")
    var i = 0
    while (v >= step && i < units.lastIndex) {
        v /= step
        i++
    }
    return if (i == 0 || v >= 100) "${v.toLong()} ${units[i]}" else String.format(java.util.Locale.US, "%.1f %s", v, units[i])
}

/** The folder under Download a finished file of this type is sorted into. */
fun sortFolder(mime: String, name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        mime.startsWith("video/") -> "Video"
        mime.startsWith("audio/") -> "Audio"
        mime.startsWith("image/") -> "Images"
        ext == "apk" || ext == "apks" || ext == "xapk" -> "Apps"
        ext in setOf("zip", "rar", "7z", "tar", "gz", "xz", "zst", "bz2", "iso") -> "Archives"
        ext in setOf("pdf", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "md", "csv") -> "Documents"
        else -> "Other"
    }
}
