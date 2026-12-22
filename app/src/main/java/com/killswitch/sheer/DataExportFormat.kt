package com.killswitch.sheer

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The files the data export writes. Plain Kotlin (no Android types) so tools/ExportTest.kt runs it on a normal JVM.
 * History and addresses are CSV, bookmarks are the HTML bookmark file every browser imports, saved logins stay in [LoginCsv].
 */
object DataExportFormat {
    class HistoryRow(val url: String, val title: String, val lastVisit: Long, val visits: Int)
    class BookmarkRow(val url: String, val title: String, val added: Long, val folder: String)

    /**
     * A spreadsheet runs a cell that starts with = + - or @ as a formula, so a page title could run something when the file is opened there.
     * A quote in front stops that and is the usual fix.
     */
    fun safeCell(s: String): String = if (s.isNotEmpty() && s[0] in "=+-@\t\r") "'$s" else s

    private fun cell(s: String) = LoginCsv.field(safeCell(s))

    private fun iso(ms: Long): String = if (ms <= 0) "" else java.time.Instant.ofEpochMilli(ms).toString()

    fun historyCsv(rows: List<HistoryRow>): String {
        val sb = StringBuilder("url,title,last_visit,visits\r\n")
        for (r in rows) sb.append(cell(r.url)).append(',').append(cell(r.title)).append(',').append(cell(iso(r.lastVisit))).append(',').append(cell(r.visits.toString())).append("\r\n")
        return sb.toString()
    }

    fun addressesCsv(rows: List<AutofillCodec.Addr>): String {
        val sb = StringBuilder("name,given_name,additional_name,family_name,organization,street_address,address_level1,address_level2,address_level3,postal_code,country,tel,email\r\n")
        for (a in rows) {
            sb.append(listOf(a.name, a.given, a.additional, a.family, a.org, a.street, a.level1, a.level2, a.level3, a.postal, a.country, a.tel, a.email).joinToString(",") { cell(it) })
                .append("\r\n")
        }
        return sb.toString()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** The bookmark file Firefox, Chrome and Edge import: bookmarks outside any folder first, then one block per folder. */
    fun bookmarksHtml(rows: List<BookmarkRow>): String {
        fun item(r: BookmarkRow, pad: String) = "$pad<DT><A HREF=\"${esc(r.url)}\" ADD_DATE=\"${r.added / 1000}\">${esc(r.title.ifBlank { r.url })}</A>\n"
        val sb = StringBuilder()
        sb.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        rows.filter { it.folder.isEmpty() }.forEach { sb.append(item(it, "    ")) }
        rows.filter { it.folder.isNotEmpty() }.groupBy { it.folder }.forEach { (name, list) ->
            sb.append("    <DT><H3>").append(esc(name)).append("</H3>\n    <DL><p>\n")
            list.forEach { sb.append(item(it, "        ")) }
            sb.append("    </DL><p>\n")
        }
        sb.append("</DL><p>\n")
        return sb.toString()
    }

    /** One ZIP holding [files] (name, content). Not encrypted. */
    fun zip(files: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun fileName(what: String, date: String, ext: String) = "Sheer $what $date.$ext"
}
