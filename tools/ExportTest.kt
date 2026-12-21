import com.killswitch.sheer.AutofillCodec
import com.killswitch.sheer.DataExportFormat
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** The data export files: history and address CSV, the bookmarks HTML, the ZIP, and the spreadsheet formula guard. */
fun exportTests() {
    section("export: spreadsheet formula guard")
    check("a leading = gets a quote", DataExportFormat.safeCell("=1+1") == "'=1+1")
    check("a leading + gets a quote", DataExportFormat.safeCell("+49 12") == "'+49 12")
    check("a leading - gets a quote", DataExportFormat.safeCell("-2") == "'-2")
    check("a leading @ gets a quote", DataExportFormat.safeCell("@SUM(A1)") == "'@SUM(A1)")
    check("a leading tab gets a quote", DataExportFormat.safeCell("\tx") == "'\tx")
    check("an ordinary title is untouched", DataExportFormat.safeCell("Cats of the web") == "Cats of the web")
    check("an empty cell stays empty", DataExportFormat.safeCell("") == "")
    check("a = in the middle is untouched", DataExportFormat.safeCell("a=b") == "a=b")

    section("export: history csv")
    val h = DataExportFormat.historyCsv(
        listOf(
            DataExportFormat.HistoryRow("https://example.com/a?x=1,2", "He said \"hi\", twice", 1700000000000L, 3),
            DataExportFormat.HistoryRow("https://example.org/", "=HYPERLINK(\"http://evil\")", 0L, 1),
        ),
    )
    val lines = h.split("\r\n")
    check("history header", lines[0] == "url,title,last_visit,visits")
    check("history row quotes commas and quotes", lines[1] == "\"https://example.com/a?x=1,2\",\"He said \"\"hi\"\", twice\",\"2023-11-14T22:13:20Z\",\"3\"")
    check("history row guards a formula title", lines[2].startsWith("\"https://example.org/\",\"'=HYPERLINK("))
    check("a visit time of zero is an empty cell", lines[2].contains(",\"\",\"1\""))
    check("history with no rows is only the header", DataExportFormat.historyCsv(emptyList()) == "url,title,last_visit,visits\r\n")

    section("export: addresses csv")
    val a = AutofillCodec.Addr("a1", "Ada Lovelace", "Ada", "", "Lovelace", "", "1 Main St\nApt 2", "CA", "Town", "", "90001", "US", "+1 555", "a@example.com", 1L, 1L)
    val ac = DataExportFormat.addressesCsv(listOf(a))
    check("addresses header has 13 columns", ac.substringBefore("\r\n").split(",").size == 13)
    check("an address row keeps a newline inside its quotes", ac.contains("\"1 Main St\nApt 2\""))
    check("a phone number starting with + is guarded", ac.contains("\"'+1 555\""))
    check("addresses with no rows is only the header", DataExportFormat.addressesCsv(emptyList()).count { it == '\n' } == 1)

    section("export: bookmarks html")
    val b = DataExportFormat.bookmarksHtml(
        listOf(
            DataExportFormat.BookmarkRow("https://example.com/?a=1&b=2", "Tom & <Jerry> \"fun\"", 1700000000000L, ""),
            DataExportFormat.BookmarkRow("https://example.org/x", "", 1700000001000L, "Reading"),
            DataExportFormat.BookmarkRow("https://example.net/", "Net", 1700000002000L, "Reading"),
        ),
    )
    check("bookmarks start like the file every browser imports", b.startsWith("<!DOCTYPE NETSCAPE-Bookmark-file-1>"))
    check("an address is escaped inside the attribute", b.contains("HREF=\"https://example.com/?a=1&amp;b=2\""))
    check("a title is escaped", b.contains(">Tom &amp; &lt;Jerry&gt; &quot;fun&quot;</A>"))
    check("the time is in seconds", b.contains("ADD_DATE=\"1700000000\""))
    check("a blank title shows the address", b.contains(">https://example.org/x</A>"))
    check("a folder has one block with both bookmarks", b.split("<H3>Reading</H3>").size == 2 && b.substringAfter("<H3>Reading</H3>").count { it == '\n' } >= 5 && b.indexOf("example.org/x") < b.indexOf("example.net"))
    check("bookmarks outside a folder come before the folders", b.indexOf("example.com") < b.indexOf("<H3>Reading</H3>"))
    check("the list is closed", b.trimEnd().endsWith("</DL><p>"))
    check("no bookmarks gives an empty list", DataExportFormat.bookmarksHtml(emptyList()).contains("<DL><p>\n</DL><p>"))

    section("export: zip and file names")
    val z = DataExportFormat.zip(listOf("one.csv" to "a,b\r\n".toByteArray(), "two.html" to "<p>x</p>".toByteArray()))
    val names = ArrayList<String>()
    val body = HashMap<String, String>()
    ZipInputStream(ByteArrayInputStream(z)).use { zin ->
        var e = zin.nextEntry
        while (e != null) { names.add(e.name); body[e.name] = String(zin.readBytes()); e = zin.nextEntry }
    }
    check("the zip holds both files in order", names == listOf("one.csv", "two.html"))
    check("the zip keeps the content", body["one.csv"] == "a,b\r\n" && body["two.html"] == "<p>x</p>")
    check("an empty zip is still a valid zip", DataExportFormat.zip(emptyList()).size > 0)
    check("file name", DataExportFormat.fileName("history", "2026-12-21", "csv") == "Sheer history 2026-12-21.csv")
}
