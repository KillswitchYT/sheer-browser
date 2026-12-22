package com.killswitch.sheer

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * Reading a file the person picked to import: a Sheer export ZIP, or one of its files, or a bookmarks or logins file from another browser.
 * Plain Kotlin (no Android types): tools/ImportTest.kt runs it on a normal JVM. Everything in it is untrusted input, so sizes are capped and every
 * value is checked before anything reaches a store.
 */
object ImportPack {
    const val MAX_FILE = 48L * 1024 * 1024
    private const val MAX_ENTRY = 32L * 1024 * 1024
    private const val MAX_TOTAL = 64L * 1024 * 1024
    private const val MAX_ENTRIES = 12
    private const val MAX_ROWS = 200_000

    class Pack(
        val history: List<DataExportFormat.HistoryRow>?,
        val bookmarks: List<DataExportFormat.BookmarkRow>?,
        val logins: List<FirefoxImport.Login>?,
        val addresses: List<AutofillCodec.Addr>?,
        val settings: SettingsCodec.Parsed?,
    ) {
        fun isEmpty() = history == null && bookmarks == null && logins == null && addresses == null && settings == null
    }

    private fun text(b: ByteArray) = String(b, Charsets.UTF_8).removePrefix("\uFEFF")

    /** Undoes the quote that the export puts in front of a cell that starts with = + - or @. */
    fun unguard(s: String): String = if (s.length >= 2 && s[0] == '\'' && s[1] in "=+-@\t\r") s.substring(1) else s

    private fun header(rows: List<List<String>>): List<String> = rows.firstOrNull()?.map { it.trim().lowercase() }.orEmpty()

    fun history(csv: String): List<DataExportFormat.HistoryRow>? {
        val rows = FirefoxImport.csv(csv)
        val h = header(rows)
        if (h.take(4) != listOf("url", "title", "last_visit", "visits")) return null
        val now = System.currentTimeMillis()
        val out = ArrayList<DataExportFormat.HistoryRow>()
        for (r in rows.drop(1)) {
            if (out.size >= MAX_ROWS) break
            if (r.size < 4) continue
            val url = unguard(r[0]).trim()
            if (!FirefoxImport.webUrl(url)) continue
            val last = try { java.time.Instant.parse(r[2].trim()).toEpochMilli() } catch (e: Exception) { 0L }
            out.add(DataExportFormat.HistoryRow(url, unguard(r[1]).take(500), if (last in 1..now + 86_400_000L) last else now, (r[3].trim().toIntOrNull() ?: 1).coerceIn(1, 1_000_000)))
        }
        return out
    }

    fun addresses(csv: String): List<AutofillCodec.Addr>? {
        val rows = FirefoxImport.csv(csv)
        if (header(rows).take(3) != listOf("name", "given_name", "additional_name")) return null
        val now = System.currentTimeMillis()
        val out = ArrayList<AutofillCodec.Addr>()
        for (r in rows.drop(1)) {
            if (out.size >= AutofillCodec.MAX_ADDRESSES) break
            fun f(i: Int) = unguard(r.getOrElse(i) { "" }).trim().take(300)
            val a = AutofillCodec.Addr(java.util.UUID.randomUUID().toString(), f(0), f(1), f(2), f(3), f(4), f(5), f(6), f(7), f(8), f(9), f(10), f(11), f(12), now, now)
            if (!a.isEmpty()) out.add(a)
        }
        return out
    }

    /** Logins as the Firefox layout (url, username, password), which is also what the export writes. The site is cut down to its origin. */
    fun logins(csv: String): List<FirefoxImport.Login>? =
        FirefoxImport.logins(csv)?.mapNotNull { l -> originOf(l.url)?.let { FirefoxImport.Login(it, l.name, l.username, l.password) } }

    fun originOf(url: String): String? = try {
        val u = java.net.URI(url.trim())
        val s = u.scheme?.lowercase()
        if ((s == "http" || s == "https") && !u.host.isNullOrEmpty()) "$s://${u.rawAuthority}" else null
    } catch (e: Exception) {
        null
    }

    /** What the file is, by its content (and its name when the content could be several things). Null when Sheer cannot import it. */
    fun single(name: String, bytes: ByteArray): Pack? {
        val t = text(bytes)
        val head = t.take(400).trimStart()
        val n = name.lowercase()
        var h: List<DataExportFormat.HistoryRow>? = null
        var b: List<DataExportFormat.BookmarkRow>? = null
        var l: List<FirefoxImport.Login>? = null
        var a: List<AutofillCodec.Addr>? = null
        var s: SettingsCodec.Parsed? = null
        when {
            head.startsWith("{") -> s = SettingsCodec.parse(t)
            head.startsWith("<!DOCTYPE NETSCAPE", true) || (n.endsWith(".html") || n.endsWith(".htm")) -> b = bookmarks(t)
            head.lowercase().startsWith("url,title,last_visit") || head.lowercase().startsWith("\"url\",\"title\",\"last_visit\"") -> h = history(t)
            head.lowercase().startsWith("name,given_name") || head.lowercase().startsWith("\"name\",\"given_name\"") -> a = addresses(t)
            else -> l = logins(t)
        }
        val p = Pack(h?.takeIf { it.isNotEmpty() }, b?.takeIf { it.isNotEmpty() }, l?.takeIf { it.isNotEmpty() }, a?.takeIf { it.isNotEmpty() }, s?.takeIf { it.size > 0 })
        return if (p.isEmpty()) null else p
    }

    fun bookmarks(html: String): List<DataExportFormat.BookmarkRow> =
        FirefoxImport.bookmarksInFolders(html, System.currentTimeMillis()).map { DataExportFormat.BookmarkRow(it.url, it.title, it.addedMs, it.folder) }

    /** A ZIP made by "Export everything", or any ZIP holding those files. Reads by name, caps every size, never writes a file anywhere. */
    fun zip(bytes: ByteArray): Pack? {
        val files = HashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                var e = z.nextEntry
                var count = 0
                while (e != null) {
                    if (++count > MAX_ENTRIES) return null
                    if (!e.isDirectory) {
                        val buf = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(65536)
                        var size = 0L
                        while (true) {
                            val r = z.read(chunk)
                            if (r < 0) break
                            size += r
                            total += r
                            if (size > MAX_ENTRY || total > MAX_TOTAL) return null
                            buf.write(chunk, 0, r)
                        }
                        files[e.name.substringAfterLast('/').lowercase()] = buf.toByteArray()
                    }
                    e = z.nextEntry
                }
            }
        } catch (e: Exception) {
            return null
        }
        fun pick(word: String, vararg ext: String) = files.entries.firstOrNull { (k, _) -> word in k && ext.any { k.endsWith(it) } }?.value
        val p = Pack(
            pick("history", ".csv")?.let { history(text(it)) }?.takeIf { it.isNotEmpty() },
            pick("bookmarks", ".html", ".htm")?.let { bookmarks(text(it)) }?.takeIf { it.isNotEmpty() },
            pick("logins", ".csv")?.let { logins(text(it)) }?.takeIf { it.isNotEmpty() },
            pick("addresses", ".csv")?.let { addresses(text(it)) }?.takeIf { it.isNotEmpty() },
            pick("settings", ".json")?.let { SettingsCodec.parse(text(it)) }?.takeIf { it.size > 0 },
        )
        return if (p.isEmpty()) null else p
    }

    /** [bytes] is a ZIP when it starts with the ZIP signature, otherwise one file. */
    fun read(name: String, bytes: ByteArray): Pack? =
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2].toInt() == 3 && bytes[3].toInt() == 4) zip(bytes) else single(name, bytes)
}
