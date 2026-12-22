import com.killswitch.sheer.AutofillCodec
import com.killswitch.sheer.DataExportFormat
import com.killswitch.sheer.ImportPack
import com.killswitch.sheer.LoginCsv
import com.killswitch.sheer.SettingsCodec

/** Settings files, and reading back what the export writes: every file type, the ZIP, the size caps, and what a hostile file cannot do. */
fun dataImportTests() {
    section("import: settings file")
    val enc = SettingsCodec.encode(mapOf("etp" to 1, "th" to 2, "tabs" to 9, "tormode" to 1), mapOf("dns" to "quad9", "home" to "https://example.com/", "bwdev" to "secret"))
    val back = SettingsCodec.parse(enc)!!
    check("settings survive encode and parse", back.ints["etp"] == 1 && back.ints["th"] == 2 && back.strings["dns"] == "quad9" && back.strings["home"] == "https://example.com/")
    check("open tabs are never written", !enc.contains("\"tabs\"") && back.ints["tabs"] == null)
    check("Tor mode is never written", !enc.contains("tormode") && back.ints["tormode"] == null)
    check("the Bitwarden device id is never written", !enc.contains("bwdev") && !enc.contains("secret"))
    check("something that is not JSON is not a settings file", SettingsCodec.parse("hello") == null)
    check("JSON without the mark is not a settings file", SettingsCodec.parse("""{"ints":{"etp":0}}""") == null)
    fun parse(ints: String, strings: String = "{}") = SettingsCodec.parse("""{"sheer_settings":1,"ints":$ints,"strings":$strings}""")!!
    check("an unknown key is skipped", parse("""{"etp":1,"evil":1,"tormode":1,"tabs":3}""").ints.keys == setOf("etp"))
    check("a text value for a number key is skipped", parse("""{"etp":"0","th":1}""").ints == mapOf("th" to 1))
    check("a fraction for a number key is skipped", parse("""{"etp":0.5,"th":1}""").ints == mapOf("th" to 1))
    check("a huge number is skipped", parse("""{"etp":99999999999,"th":1}""").ints == mapOf("th" to 1))
    check("a number below -1 is skipped", parse("""{"etp":-5}""").ints.isEmpty())
    check("a number for a text key is skipped", parse("{}", """{"dns":3,"home":4}""").strings.isEmpty())
    check("a known DNS provider is kept", parse("{}", """{"dns":"cloudflare"}""").strings["dns"] == "cloudflare")
    check("an unknown DNS provider is dropped", parse("{}", """{"dns":"http://evil.example/dns"}""").strings.isEmpty())
    check("a javascript home page is dropped", parse("{}", """{"home":"javascript:alert(1)"}""").strings.isEmpty())
    check("a home page with a space is dropped", parse("{}", """{"home":"https://a.example/ b"}""").strings.isEmpty())
    check("an empty home page is allowed", parse("{}", """{"home":""}""").strings["home"] == "")
    check("an unknown language is dropped", parse("{}", """{"lang":"xx-NOPE"}""").strings.isEmpty())
    check("a known language is kept", parse("{}", """{"lang":"fr"}""").strings["lang"] == "fr")
    check("a search engine line that is not https is dropped", parse("{}", "{\"cse\":\"Bad\\thttp://bad.example/s?q=%s\\nGood\\thttps://good.example/s?q=%s\"}").strings["cse"] == "Good\thttps://good.example/s?q=%s")
    check("settings size counts both kinds", parse("""{"etp":1,"th":0}""", """{"dns":""}""").size == 3)

    section("import: reading back what the export writes")
    val hist = listOf(DataExportFormat.HistoryRow("https://example.com/a?x=1,2", "He said \"hi\", twice", 1700000000000L, 3), DataExportFormat.HistoryRow("https://example.org/", "=SUM(A1)", 1700000001000L, 1))
    val histBack = ImportPack.history(DataExportFormat.historyCsv(hist))!!
    check("history comes back the same", histBack.size == 2 && histBack[0].url == hist[0].url && histBack[0].title == hist[0].title && histBack[0].lastVisit == 1700000000000L && histBack[0].visits == 3)
    check("the formula guard is taken off again", histBack[1].title == "=SUM(A1)")
    check("history with a javascript address skips that row", ImportPack.history("url,title,last_visit,visits\r\n\"javascript:alert(1)\",\"x\",\"\",\"1\"\r\n\"https://ok.example/\",\"ok\",\"\",\"2\"\r\n")!!.map { it.url } == listOf("https://ok.example/"))
    check("another csv is not history", ImportPack.history("url,username,password\r\nhttps://a.example,u,p\r\n") == null)
    check("a bad visit count becomes 1", ImportPack.history("url,title,last_visit,visits\r\n\"https://ok.example/\",\"ok\",\"\",\"lots\"\r\n")!![0].visits == 1)
    val addr = AutofillCodec.Addr("a1", "Ada Lovelace", "Ada", "", "Lovelace", "", "1 Main St\nApt 2", "CA", "Town", "", "90001", "US", "+1 555", "a@example.com", 1L, 1L)
    val addrBack = ImportPack.addresses(DataExportFormat.addressesCsv(listOf(addr)))!!
    check("an address comes back the same", addrBack.size == 1 && addrBack[0].street == "1 Main St\nApt 2" && addrBack[0].tel == "+1 555" && addrBack[0].email == "a@example.com")
    check("an address gets a new id", addrBack[0].id != "a1" && addrBack[0].id.length > 10)
    check("another csv is not addresses", ImportPack.addresses("url,title\r\nx,y\r\n") == null)
    val marks = listOf(
        DataExportFormat.BookmarkRow("https://example.com/?a=1&b=2", "Tom & <Jerry>", 1700000000000L, ""),
        DataExportFormat.BookmarkRow("https://example.org/x", "X", 1700000001000L, "Reading"),
        DataExportFormat.BookmarkRow("https://example.net/", "Net", 1700000002000L, "Reading"),
    )
    val marksBack = ImportPack.bookmarks(DataExportFormat.bookmarksHtml(marks))
    check("bookmarks come back with their folders", marksBack.size == 3 && marksBack.map { it.folder } == listOf("", "Reading", "Reading"))
    check("bookmark titles and addresses are unescaped", marksBack[0].url == "https://example.com/?a=1&b=2" && marksBack[0].title == "Tom & <Jerry>")
    check("bookmark times come back", marksBack[0].added == 1700000000000L)
    val ff = """<DL><p><DT><H3>Bookmarks Toolbar</H3><DL><p><DT><A HREF="https://a.example/">A</A><DT><H3>Sub</H3><DL><p><DT><A HREF="https://b.example/">B</A></DL><p><DT><A HREF="https://c.example/">C</A></DL><p><DT><A HREF="https://d.example/">D</A></DL><p>"""
    check("a folder inside a folder gives the closest name", ImportPack.bookmarks(ff).associate { it.title to it.folder } == mapOf("A" to "Bookmarks Toolbar", "B" to "Sub", "C" to "Bookmarks Toolbar", "D" to ""))
    check("a javascript bookmark is skipped", ImportPack.bookmarks("""<DL><DT><A HREF="javascript:alert(1)">x</A><DT><A HREF="https://ok.example/">ok</A></DL>""").map { it.title } == listOf("ok"))
    val manyFolders = (1..250).joinToString("") { """<DT><H3>F$it</H3><DL><DT><A HREF="https://f$it.example/">f$it</A></DL>""" }
    check("at most 200 different folders", ImportPack.bookmarks("<DL>$manyFolders</DL>").map { it.folder }.filter { it.isNotEmpty() }.toSet().size == 200)
    val lg = ImportPack.logins(LoginCsv.build(listOf(LoginCsv.Entry("https://example.com", "ada", "pw,1\"x", "id1", 1L, 1L))))!!
    check("a login comes back", lg.size == 1 && lg[0].url == "https://example.com" && lg[0].username == "ada" && lg[0].password == "pw,1\"x")
    check("a login's site is cut down to its origin", ImportPack.logins("url,username,password\r\nhttps://example.com/login?next=1,ada,pw\r\n")!![0].url == "https://example.com")
    check("a login for an address that is not a web page is skipped", ImportPack.logins("url,username,password\r\nftp://example.com/,ada,pw\r\n").orEmpty().isEmpty())

    section("import: origins")
    check("origin of a page", ImportPack.originOf("https://example.com/login?x=1") == "https://example.com")
    check("origin keeps a port", ImportPack.originOf("http://example.com:8080/x") == "http://example.com:8080")
    check("origin lowercases the scheme", ImportPack.originOf("HTTPS://example.com/") == "https://example.com")
    check("ftp has no origin", ImportPack.originOf("ftp://example.com/") == null)
    check("javascript has no origin", ImportPack.originOf("javascript:alert(1)") == null)
    check("nonsense has no origin", ImportPack.originOf("not a url") == null)

    section("import: whole files")
    val files = listOf(
        "Sheer history 2026-12-21.csv" to DataExportFormat.historyCsv(hist).toByteArray(),
        "Sheer bookmarks 2026-12-21.html" to DataExportFormat.bookmarksHtml(marks).toByteArray(),
        "Sheer logins 2026-12-21.csv" to LoginCsv.build(listOf(LoginCsv.Entry("https://example.com", "ada", "pw", "id1", 1L, 1L))).toByteArray(),
        "Sheer addresses 2026-12-21.csv" to DataExportFormat.addressesCsv(listOf(addr)).toByteArray(),
        "Sheer settings 2026-12-21.json" to enc.toByteArray(),
    )
    val full = ImportPack.read("Sheer export 2026-12-21.zip", DataExportFormat.zip(files))!!
    check("the zip gives all five kinds", full.history?.size == 2 && full.bookmarks?.size == 3 && full.logins?.size == 1 && full.addresses?.size == 1 && (full.settings?.size ?: 0) > 0)
    check("a zip with only one file gives only that kind", ImportPack.read("x.zip", DataExportFormat.zip(files.take(1)))!!.let { it.history != null && it.bookmarks == null && it.logins == null && it.settings == null })
    check("a zip with nothing known gives null", ImportPack.read("x.zip", DataExportFormat.zip(listOf("notes.txt" to "hi".toByteArray()))) == null)
    check("a damaged zip gives null", ImportPack.read("x.zip", byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 1, 2, 3)) == null)
    check("a zip with too many files gives null", ImportPack.read("x.zip", DataExportFormat.zip((1..13).map { "f$it.csv" to "a".toByteArray() })) == null)
    check("a zip bomb gives null", ImportPack.read("bomb.zip", DataExportFormat.zip(listOf("history.csv" to ByteArray(40 * 1024 * 1024)))) == null)
    check("a folder path in a zip name is ignored", ImportPack.read("x.zip", DataExportFormat.zip(listOf("../../etc/Sheer history.csv" to DataExportFormat.historyCsv(hist).toByteArray())))?.history?.size == 2)
    check("a single settings file is recognised", ImportPack.read("settings.json", enc.toByteArray())?.settings != null)
    check("a single history file is recognised", ImportPack.read("h.csv", DataExportFormat.historyCsv(hist).toByteArray())?.history?.size == 2)
    check("a single bookmarks file is recognised", ImportPack.read("b.html", DataExportFormat.bookmarksHtml(marks).toByteArray())?.bookmarks?.size == 3)
    check("a single addresses file is recognised", ImportPack.read("a.csv", DataExportFormat.addressesCsv(listOf(addr)).toByteArray())?.addresses?.size == 1)
    check("a single logins file is recognised", ImportPack.read("l.csv", "url,username,password\r\nhttps://a.example,u,p\r\n".toByteArray())?.logins?.size == 1)
    check("a file with a byte order mark still reads", ImportPack.read("h.csv", ("\uFEFF" + DataExportFormat.historyCsv(hist)).toByteArray())?.history?.size == 2)
    check("a file of nonsense gives null", ImportPack.read("x.bin", ByteArray(2000) { (it * 31).toByte() }) == null)
    check("an empty file gives null", ImportPack.read("x.csv", ByteArray(0)) == null)
}
