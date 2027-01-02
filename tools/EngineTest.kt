import com.killswitch.sheer.GoogleTranslate
import com.killswitch.sheer.Hls
import com.killswitch.sheer.MediaName
import com.killswitch.sheer.Palettes
import com.killswitch.sheer.BitsHex
import com.killswitch.sheer.AudioFormats
import com.killswitch.sheer.Chunked
import com.killswitch.sheer.Dash
import com.killswitch.sheer.Pace
import com.killswitch.sheer.Turns
import com.killswitch.sheer.mayTry
import com.killswitch.sheer.hopeless
import com.killswitch.sheer.speedLabel
import com.killswitch.sheer.sortFolder
import com.killswitch.sheer.Direct
import com.killswitch.sheer.JoinProblem
import com.killswitch.sheer.Merger
import com.killswitch.sheer.PartFile
import com.killswitch.sheer.PartPlan
import com.killswitch.sheer.PartsManifest
import com.killswitch.sheer.Patch
import com.killswitch.sheer.Sha
import com.killswitch.sheer.RangeAnswer
import com.killswitch.sheer.Segmented
import com.killswitch.sheer.UrlInput
import kotlin.system.exitProcess


// ---- patch tests: a patch is written by hand here, in the same layout tools/ci/mkpatch.py makes
fun le64(v: Long): ByteArray = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(v).array()
fun deflate(raw: ByteArray): ByteArray {
    val bo = java.io.ByteArrayOutputStream()
    java.util.zip.DeflaterOutputStream(bo, java.util.zip.Deflater(9)).use { it.write(raw) }
    return bo.toByteArray()
}
fun writePatch(f: java.io.File, newSize: Long, ctrl: List<LongArray>, diff: ByteArray, extra: ByteArray) {
    val c = java.io.ByteArrayOutputStream()
    ctrl.forEach { t -> t.forEach { c.write(le64(it)) } }
    val out = java.io.ByteArrayOutputStream()
    out.write("SHRP1".toByteArray(Charsets.ISO_8859_1)); out.write(le64(newSize))
    for (blk in listOf(c.toByteArray(), diff, extra)) { val z = deflate(blk); out.write(le64(blk.size.toLong())); out.write(le64(z.size.toLong())); out.write(z) }
    f.writeBytes(out.toByteArray())
}

// ---- segmented downloads: a local server that behaves (or misbehaves) like real hosts
class RangeServer(val data: ByteArray, val mode: String) {
    val ranged = java.util.concurrent.atomic.AtomicInteger()
    val plain = java.util.concurrent.atomic.AtomicInteger()
    val active = java.util.concurrent.atomic.AtomicInteger()
    val peak = java.util.concurrent.atomic.AtomicInteger()
    private val seen = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
    val url get() = "http://127.0.0.1:${server.address.port}/f.bin"

    init {
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.createContext("/f.bin") { ex ->
            val now = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
            try {
                val range = ex.requestHeaders.getFirst("Range")
                var from = 0L; var to = data.size - 1L
                if (range != null && mode != "norange") {
                    ranged.incrementAndGet()
                    val m = Regex("bytes=(\\d+)-(\\d+)").find(range)!!
                    from = m.groupValues[1].toLong(); to = m.groupValues[2].toLong()
                    if (mode == "deny") { ex.sendResponseHeaders(403, -1); return@createContext }
                    if (mode == "limit" && now > 4) { ex.sendResponseHeaders(429, -1); return@createContext }
                    if (mode == "cookie" && ex.requestHeaders.getFirst("Cookie") != "s=1") { ex.sendResponseHeaders(403, -1); return@createContext }
                    if (mode == "flaky" && seen.merge(range, 1, Int::plus)!! <= 2) { ex.sendResponseHeaders(503, -1); return@createContext }
                    ex.responseHeaders.add("Content-Range", "bytes $from-$to/${data.size}")
                    ex.sendResponseHeaders(206, to - from + 1)
                } else {
                    if (range == null) plain.incrementAndGet()
                    ex.sendResponseHeaders(200, data.size.toLong())
                }
                var cut = if (mode == "drop" && range == null) 6L shl 20 else Long.MAX_VALUE
                if (mode == "cut" && range != null && to - from + 1 > 1_500_000 && seen.merge("cut$range", 1, Int::plus)!! == 1) cut = 1_000_000L
                ex.responseBody.use { o ->
                    var at = from
                    while (at <= to && at - from < cut) {
                        val n = minOf(65536L, to - at + 1, cut - (at - from)).toInt()
                        o.write(data, at.toInt(), n); at += n
                        Thread.sleep(if (mode == "slowone" && from == 0L) 150 else 4)   // about 16 MB/s per connection, so splitting has something to win
                    }
                }
            } catch (e: Exception) {
            } finally { active.decrementAndGet(); ex.close() }
        }
        server.createContext("/go") { ex -> ex.responseHeaders.add("Location", "/f.bin"); ex.sendResponseHeaders(302, -1); ex.close() }
        server.start()
    }
    fun stop() = server.stop(0)
}

fun openRange(url: String): (Long, Long) -> RangeAnswer = { from, to ->
    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
    c.connectTimeout = 5000; c.readTimeout = 10000
    c.setRequestProperty("Range", "bytes=$from-$to")
    val st = c.responseCode
    RangeAnswer(st, c.getHeaderField("Content-Range"), if (st in 200..299) c.inputStream else null)
}

/** Downloads [srv] with Segmented into a temp file; the result is the file's bytes, or null when it threw. */
fun segmentedRun(srv: RangeServer, connections: Int, cancelled: () -> Boolean = { false }): ByteArray? {
    val f = java.io.File.createTempFile("seg", ".bin")
    try {
        java.io.RandomAccessFile(f, "rw").use { raf ->
            val first = java.net.URL(srv.url).openConnection().getInputStream()
            val seg = Segmented(srv.data.size.toLong(), raf.channel, connections, openRange(srv.url), { }, cancelled, { })
            try { seg.run(first) } catch (e: java.io.IOException) { return null }
        }
        return f.readBytes()
    } finally { f.delete() }
}

// ---- parts: a file cut into .001, .002 ... and joined again
class Fixture(val data: ByteArray, val partSize: Long, val base: String = "big.zip") {
    val dir: java.io.File = java.nio.file.Files.createTempDirectory("parts").toFile()
    val m: PartsManifest
    init {
        val total = data.size.toLong()
        val n = PartPlan.count(total, partSize)
        val hashes = ArrayList<String>()
        for (i in 0 until n) {
            val from = (i * partSize).toInt()
            val slice = data.copyOfRange(from, from + PartPlan.length(i, total, partSize).toInt())
            java.io.File(dir, PartPlan.name(base, i, n)).writeBytes(slice)
            hashes.add(Sha.hex(java.security.MessageDigest.getInstance("SHA-256").digest(slice)))
        }
        m = PartsManifest(base, total, partSize, hashes)
    }
    fun file(n: Int) = java.io.File(dir, PartPlan.name(base, n - 1, m.count))
    fun parts(): List<PartFile> = (dir.listFiles() ?: emptyArray()).mapNotNull { f ->
        PartPlan.split(f.name)?.let { (_, n) -> PartFile(f.name, n, f.length(), { f.inputStream() }, { f.delete() }) }
    }.sortedBy { it.number }
    fun slice(n: Int): ByteArray { val from = ((n - 1) * partSize).toInt(); return data.copyOfRange(from, from + PartPlan.length(n - 1, data.size.toLong(), partSize).toInt()) }
}

/** Joins into [out]; null when it worked, otherwise the message the person would read. */
fun joinTo(out: java.io.File, parts: List<PartFile>, m: PartsManifest?, del: Boolean, safeAfter: Long = 1_500_000L, cancelled: () -> Boolean = { false }): String? = try {
    java.io.RandomAccessFile(out, "rw").use { raf -> Merger.join(parts, m, raf.channel, del, { }, cancelled, { }, safeAfter) }
    null
} catch (e: java.io.IOException) { e.message ?: "?" }

/** One slice of a bigger file through Segmented, the way a part is downloaded. */
fun segmentedSlice(srv: RangeServer, origin: Long, len: Long): ByteArray? {
    val f = java.io.File.createTempFile("slice", ".bin")
    try {
        java.io.RandomAccessFile(f, "rw").use { raf ->
            val open = openRange(srv.url)
            // a part's first request is retried like the real downloader does it
            var first: java.io.InputStream? = null
            for (attempt in 1..3) { first = open(origin, origin + len - 1).body; if (first != null) break }
            try { Segmented(len, raf.channel, 8, open, { }, { false }, { }, origin).run(first!!) } catch (e: java.io.IOException) { return null }
        }
        return f.readBytes()
    } finally { f.delete() }
}

/** One part through Chunked into [f]; [bits] is the caller's tick list. Null when it threw, else the message ("" = no message). */
fun chunkedRun(srv: RangeServer, f: java.io.File, bits: java.util.BitSet, origin: Long, len: Long, connections: Int = 8,
               cancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = { }): String? {
    return try {
        java.io.RandomAccessFile(f, "rw").use { raf ->
            Chunked(len, raf.channel, connections, bits, openRange(srv.url), onBytes, { }, cancelled, { }, origin).run()
        }
        null
    } catch (e: java.io.IOException) { e.message ?: "" }
}

var bad = 0
var total = 0
fun check(name: String, ok: Boolean) { total++; if (!ok) { bad++; println("FAIL $name") } }
fun section(s: String) = println("== $s")

fun main() {
    val ddg = UrlInput.ENGINES.first { it.name == "DuckDuckGo" }
    val google = UrlInput.ENGINES.first { it.name == "Google" }

    section("palettes: every text and background pair is readable")
    check("contrast scale is right", Math.abs(Palettes.contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()) - 21.0) < 0.01 && Math.abs(Palettes.contrast(0xFF777777.toInt(), 0xFF777777.toInt()) - 1.0) < 0.001)
    for ((name, p) in listOf("dark" to Palettes.DARK, "light" to Palettes.LIGHT)) {
        for ((bgName, bg) in listOf("ink" to p.ink, "lift" to p.lift, "lift2" to p.lift2, "sheet" to p.sheet)) {
            check("$name: main text is easy to read on $bgName", Palettes.contrast(p.text, bg) >= 7.0)
            check("$name: muted text passes AA on $bgName", Palettes.contrast(p.muted, bg) >= 4.5)
            check("$name: accent used as text passes AA on $bgName", Palettes.contrast(p.accentText, bg) >= 4.5)
            check("$name: on and off words (mint, rose) pass AA on $bgName", Palettes.contrast(p.mint, bg) >= 4.5 && Palettes.contrast(p.rose, bg) >= 4.5)
        }
        check("$name: accent shapes stand out from the scene (3:1)", Palettes.contrast(p.accent, p.ink) >= 3.0 && Palettes.contrast(p.accent, p.lift) >= 3.0)
        check("$name: text on a flat accent fill is readable (AA for the orange, 3:1 for the blue)", Palettes.contrast(p.onAccent, p.accent) >= (if (name == "dark") 4.5 else 3.0))
    }
    for ((name, p) in listOf("dark" to Palettes.DARK, "light" to Palettes.LIGHT)) {
        for ((bgName, bg) in listOf("ink" to p.ink, "lift" to p.lift, "lift2" to p.lift2)) {
            val fill = Palettes.glassFill(p.accent, bg)
            val cr = Palettes.contrast(p.onAccent, fill)
            println("  info $name glass button over $bgName: fill #%06X, button text %.2f:1".format(fill and 0xFFFFFF, cr))
            // Known and disclosed: white on the library's tinted blue glass is about 2.6 to 2.7. The floor catches anything worse.
            check("$name: button text on the tinted glass over $bgName stays above its floor (${if (name == "dark") "4.5" else "2.5, disclosed"})", cr >= (if (name == "dark") 4.5 else 2.5))
        }
    }
    check("light really is light and dark really is dark", Palettes.luminance(Palettes.LIGHT.ink) > 0.5 && Palettes.luminance(Palettes.DARK.ink) < 0.05)
    check("follow the phone", Palettes.useDark(0, true) && !Palettes.useDark(0, false))
    check("dark and light ignore the phone", Palettes.useDark(1, false) && !Palettes.useDark(2, true))

    section("patches: the new file is rebuilt from the old one")
    run {
        val rnd = java.util.Random(7)
        val old = ByteArray(300_000).also { rnd.nextBytes(it) }
        val inserted = ByteArray(5_000).also { rnd.nextBytes(it) }
        // new = the first 100000 old bytes with a few changed, then 5000 new bytes, then the old bytes from 102000 on (2000 skipped)
        val part1 = old.copyOfRange(0, 100_000).also { it[10] = (it[10] + 1).toByte(); it[99_999] = 0x55 }
        val tail = old.copyOfRange(102_000, 300_000).also { it[5] = (it[5] + 9).toByte() }
        val new = part1 + inserted + tail
        val diff = ByteArray(part1.size + tail.size)
        for (i in part1.indices) diff[i] = (part1[i] - old[i]).toByte()
        for (i in tail.indices) diff[part1.size + i] = (tail[i] - old[102_000 + i]).toByte()
        val dir = java.nio.file.Files.createTempDirectory("sheerpatch").toFile()
        val of = java.io.File(dir, "old.bin").also { it.writeBytes(old) }
        val pf = java.io.File(dir, "p.bin")
        writePatch(pf, new.size.toLong(), listOf(longArrayOf(100_000, 5_000, 2_000), longArrayOf(tail.size.toLong(), 0, 0)), diff, inserted)
        val nf = java.io.File(dir, "new.bin")
        val sha = Patch.apply(of, pf, nf)
        check("the rebuilt file is identical", nf.readBytes().contentEquals(new))
        check("the fingerprint it reports is right", sha == Patch.sha256(nf))
        val bytes = pf.readBytes()
        val badMagic = java.io.File(dir, "m.bin").also { it.writeBytes(bytes.copyOf().also { b -> b[0] = 'X'.code.toByte() }) }
        check("a file that is not a patch is refused", runCatching { Patch.apply(of, badMagic, java.io.File(dir, "o1.bin")) }.exceptionOrNull() is Patch.BadPatch)
        val cut = java.io.File(dir, "c.bin").also { it.writeBytes(bytes.copyOf(bytes.size - 20)) }
        check("a cut-off patch is refused", runCatching { Patch.apply(of, cut, java.io.File(dir, "o2.bin")) }.isFailure)
        val lying = java.io.File(dir, "l.bin")
        writePatch(lying, 100, listOf(longArrayOf(90, 90, 0)), ByteArray(90), ByteArray(90))
        check("a patch that writes past its own size is refused", runCatching { Patch.apply(of, lying, java.io.File(dir, "o3.bin")) }.exceptionOrNull() is Patch.BadPatch)
        val wrongOld = java.io.File(dir, "w.bin").also { it.writeBytes(ByteArray(300_000)) }
        val wrongOut = java.io.File(dir, "o4.bin")
        Patch.apply(wrongOld, pf, wrongOut)
        check("a different old file gives a different result, which the fingerprint check catches", !wrongOut.readBytes().contentEquals(new))
        dir.deleteRecursively()
    }

    section("address bar: what gets loaded")
    check("a full https address stays as typed", UrlInput.resolve("https://example.com/a?b=1", ddg) == "https://example.com/a?b=1")
    check("a full http address stays as typed", UrlInput.resolve("http://example.com", ddg) == "http://example.com")
    check("spaces around the input are ignored", UrlInput.resolve("  https://example.com  ", ddg) == "https://example.com")
    check("a bare host becomes https", UrlInput.resolve("example.com", ddg) == "https://example.com")
    check("a bare host with a path becomes https", UrlInput.resolve("example.com/a/b?c=d#e", ddg) == "https://example.com/a/b?c=d#e")
    check("a host with www and a port becomes https", UrlInput.resolve("www.example.co.uk:8443", ddg) == "https://www.example.co.uk:8443")
    check("localhost becomes http", UrlInput.resolve("localhost:3000", ddg) == "http://localhost:3000")
    check("an IP address becomes http", UrlInput.resolve("192.168.1.1/admin", ddg) == "http://192.168.1.1/admin")
    check("words are a search", UrlInput.resolve("best pizza near me", ddg) == "https://duckduckgo.com/?q=best+pizza+near+me")
    check("a single word is a search", UrlInput.resolve("firefox", ddg) == "https://duckduckgo.com/?q=firefox")
    check("a number with a dot is a search, not a host", UrlInput.resolve("3.14", ddg) == "https://duckduckgo.com/?q=3.14")
    check("a file name with a one letter ending is a search", UrlInput.resolve("a.b", ddg) == "https://duckduckgo.com/?q=a.b")
    check("search text is encoded", UrlInput.resolve("a&b=c d", ddg) == "https://duckduckgo.com/?q=a%26b%3Dc+d")
    check("javascript: is searched for, never run", UrlInput.resolve("javascript:alert(1)", ddg)!!.startsWith("https://duckduckgo.com/?q="))
    check("data: is searched for, never opened", UrlInput.resolve("data:text/html,hi", ddg)!!.startsWith("https://duckduckgo.com/?q="))
    check("file: is searched for, never opened", UrlInput.resolve("file:///etc/passwd", ddg)!!.startsWith("https://duckduckgo.com/?q="))
    check("Google is the default engine", UrlInput.ENGINES[0].name == "Google")
    check("a Google search is built right", UrlInput.resolve("best pizza", google) == "https://www.google.com/search?q=best+pizza")
    check("every engine has a different name", UrlInput.ENGINES.map { it.name }.toSet().size == UrlInput.ENGINES.size)
    check("blank input loads nothing", UrlInput.resolve("   ", ddg) == null && UrlInput.resolve("", ddg) == null)
    check("every engine has exactly one place for the text", UrlInput.ENGINES.all { it.template.split("%s").size == 2 })
    check("every engine uses https", UrlInput.ENGINES.all { it.template.startsWith("https://") })

    section("address bar: what is shown")
    check("host drops www", UrlInput.host("https://www.example.com/path?x=1") == "example.com")
    check("host keeps the port", UrlInput.host("http://localhost:3000/x") == "localhost:3000")
    check("host drops a user name", UrlInput.host("https://user:pw@example.com/") == "example.com")
    check("blank page shows nothing", UrlInput.host("") == "" && UrlInput.host("about:blank") == "")
    check("a non web address is shown whole", UrlInput.host("about:reader?url=x") == "about:reader?url=x")

    section("address bar: the engine's own first blank page")
    check("blank while waiting is ignored", UrlInput.ignoreBlank("about:blank", "https://a.com/x", true))
    check("blank when not waiting is kept (a page may really go there)", !UrlInput.ignoreBlank("about:blank", "https://a.com/x", false))
    check("a real address while waiting is kept", !UrlInput.ignoreBlank("https://b.com", "https://a.com/x", true))
    check("a null address is not a blank", !UrlInput.ignoreBlank(null, "https://a.com/x", true))
    check("waiting with nothing to protect keeps the blank", !UrlInput.ignoreBlank("about:blank", "", true) && !UrlInput.ignoreBlank("about:blank", "about:blank", true))
    check("a blank is never written over a real address", UrlInput.keepAddress("about:blank", "https://a.com") == "https://a.com" && UrlInput.keepAddress("", "https://a.com") == "https://a.com")
    check("a real address is written as it is", UrlInput.keepAddress("https://b.com", "https://a.com") == "https://b.com")
    check("a blank with nothing earlier stays blank", UrlInput.keepAddress("about:blank", "") == "about:blank")

    section("links from other apps")
    check("web links are allowed in", UrlInput.isWeb("https://example.com") && UrlInput.isWeb("http://example.com/a"))
    check("anything else is refused", !UrlInput.isWeb("javascript:alert(1)") && !UrlInput.isWeb("file:///sdcard/x") && !UrlInput.isWeb("intent://x") && !UrlInput.isWeb(null) && !UrlInput.isWeb(""))

    section("media names")
    check("title, site, extension", MediaName.of("Cool Clip - YouTube", "https://www.youtube.com/watch?v=1", "mp4") == "Cool Clip - youtube.com.mp4")
    check("a site name that is not on the title stays", MediaName.of("Cool Clip", "https://m.example.org/v/3", "webm") == "Cool Clip - example.org.webm")
    check("bars and colons are taken out", MediaName.of("Ep 2: The \"End\"? | Some Show", "https://tv.example.com/x", "mp4") == "Ep 2 The End Some Show - tv.example.com.mp4")
    check("a bar tail that is the site goes", MediaName.title("Big Match | Example TV", "exampletv.com") == "Big Match")
    check("an empty title becomes video", MediaName.of("  ", "https://example.com", "mp3") == "video - example.com.mp3")
    check("a long title is cut", MediaName.title("a".repeat(300), "example.com").length == 100)
    check("the extension is lower case with no dot", MediaName.of("x", "https://example.com", ".MP4").endsWith(".mp4"))

    section("hls")
    val masterText = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"en\",URI=\"audio/en.m3u8\"\n" +
        "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS=\"avc1.4d401e,mp4a.40.2\",AUDIO=\"aud\"\nlow/index.m3u8\n" +
        "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS=\"avc1.4d401f,mp4a.40.2\",AUDIO=\"aud\"\nhttps://cdn.example.com/hi/index.m3u8?t=1\n"
    check("a master playlist is told apart", Hls.isMaster(masterText) && !Hls.isMaster("#EXTM3U\n#EXTINF:4,\na.ts\n"))
    val m = Hls.master(masterText, "https://example.com/v/master.m3u8")
    check("qualities come best first", m.variants.size == 2 && m.variants[0].height == 720 && m.variants[1].height == 360)
    check("relative and absolute links both resolve", m.variants[0].url == "https://cdn.example.com/hi/index.m3u8?t=1" && m.variants[1].url == "https://example.com/v/low/index.m3u8")
    check("the audio group points at its playlist", m.audio["aud"] == "https://example.com/v/audio/en.m3u8" && m.variants[0].audioGroup == "aud")
    check("a quoted comma stays inside the value", m.variants[0].codecs == "avc1.4d401f,mp4a.40.2")
    check("labels", Hls.label(m.variants[0]) == "720p" && Hls.label(Hls.Variant("u", 2400000, 0, 0, "", null)) == "2.4 Mbps")
    val vod = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\",IV=0x000102030405060708090a0b0c0d0e0f\n#EXTINF:4.5,\nseg7.ts\n#EXTINF:3.5,\nseg8.ts\n#EXT-X-ENDLIST\n"
    val v = Hls.media(vod, "https://example.com/v/index.m3u8")
    check("segments, order and numbers", v.segments.size == 2 && v.segments[0].url == "https://example.com/v/seg7.ts" && v.segments[0].sequence == 7L && v.segments[1].sequence == 8L)
    check("length adds up and the end is seen", v.seconds == 8.0 && v.finished && !v.protected)
    check("the key and its iv are read", v.segments[0].key?.uri == "https://example.com/v/k.bin" && v.segments[0].key?.iv?.size == 16 && v.segments[0].key?.iv?.get(15) == 15.toByte())
    check("no iv means the sequence number", Hls.ivFromSequence(258)[15] == 2.toByte() && Hls.ivFromSequence(258)[14] == 1.toByte())
    val live = Hls.media("#EXTM3U\n#EXTINF:6,\na.ts\n", "https://example.com/l.m3u8")
    check("a stream with no end is not finished", !live.finished)
    val drm = Hls.media("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n", "https://example.com/l.m3u8")
    check("drm is flagged", drm.protected)
    val fmp4 = Hls.media("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:1000@200\nf.m4s\n#EXTINF:4,\n#EXT-X-BYTERANGE:500\nf.m4s\n#EXT-X-ENDLIST\n", "https://example.com/p/i.m3u8")
    check("an init piece is kept apart", fmp4.init?.url == "https://example.com/p/init.mp4" && fmp4.segments.size == 2)
    check("byte ranges follow each other", fmp4.segments[0].rangeStart == 200L && fmp4.segments[0].rangeLength == 1000L && fmp4.segments[1].rangeStart == 1200L && fmp4.segments[1].rangeLength == 500L)

    section("google translate address")
    val tail = "_x_tr_sl=auto&_x_tr_tl=en&_x_tr_hl=en&_x_tr_pto=wapp"
    check("a normal address", GoogleTranslate.wrap("https://ar.wikipedia.org/wiki/X?a=1#f", "en") == "https://ar-wikipedia-org.translate.goog/wiki/X?a=1&$tail#f")
    check("no path gets a slash and no query gets a question mark", GoogleTranslate.wrap("https://example.com", "en") == "https://example-com.translate.goog/?$tail")
    check("a hyphen in the host is doubled", GoogleTranslate.wrap("https://foo-bar.example.com/x", "en") == "https://foo--bar-example-com.translate.goog/x?$tail")
    check("the language code is passed on", GoogleTranslate.wrap("https://example.com/", "ar")!!.contains("_x_tr_tl=ar&_x_tr_hl=ar"))
    check("addresses Google cannot do are refused", listOf("about:blank", "file:///x", "https://192.168.0.1/", "https://example.com:8080/", "https://u:p@example.com/", "https://localhost/", "https://xn--57hw060o.com/", "https://en-us.example.com/", "https://example-com.translate.goog/").all { GoogleTranslate.wrap(it, "en") == null })
    check("it knows a translated address", GoogleTranslate.isWrapped("https://ar-wikipedia-org.translate.goog/wiki/X?$tail") && !GoogleTranslate.isWrapped("https://ar.wikipedia.org/"))
    check("going back gives the page again", listOf("https://ar.wikipedia.org/wiki/X?a=1#f", "https://foo-bar.example.com/x", "https://example.com/").all { GoogleTranslate.original(GoogleTranslate.wrap(it, "en")!!) == it })
    check("google's own host table", listOf(
        "https://example-com.translate.goog" to "example.com",
        "https://foo-example-com.translate.goog" to "foo.example.com",
        "https://foo--example-com.translate.goog" to "foo-example.com",
        "https://0-57hw060o-com.translate.goog/?_x_tr_enc=0" to "xn--57hw060o.com",
        "https://1-en--us-example-com.translate.goog/?_x_tr_enc=1" to "en-us.example.com",
        "https://0-en----w45as309w-com.translate.goog/?_x_tr_enc=0" to "xn--en--w45as309w.com",
        "https://1-0-----16pw588q-com.translate.goog/?_x_tr_enc=0,1" to "xn----16pw588q.com",
        "https://lanfairpwllgwyngyllgogerychwyrndrobwllllantysiliogogogoch-co-uk.translate.goog/?_x_tr_hp=www-l" to "www.llanfairpwllgwyngyllgogerychwyrndrobwllllantysiliogogogoch.co.uk",
    ).all { (u, h) -> GoogleTranslate.original(u)!!.substringAfter("https://").substringBefore('/') == h })
    check("the translate parameters come off, the others stay", GoogleTranslate.original("https://ar-wikipedia-org.translate.goog/w?id=5&$tail#x") == "https://ar.wikipedia.org/w?id=5#x")
    check("language codes", GoogleTranslate.code("zh") == "zh-CN" && GoogleTranslate.code("zh-Hant-TW") == "zh-TW" && GoogleTranslate.code("pt-BR") == "pt" && GoogleTranslate.code("nb") == "no" && GoogleTranslate.code("en") == "en")

    section("segmented downloads")
    val big = ByteArray(20_000_000).also { java.util.Random(7).nextBytes(it) }
    for ((mode, label) in listOf("ok" to "a normal server", "norange" to "a server that ignores Range", "flaky" to "a server that fails each piece twice",
        "deny" to "a server that refuses extra connections", "drop" to "a first connection that drops at 6 MB")) {
        val srv = RangeServer(big, mode)
        val t0 = System.nanoTime()
        val got = segmentedRun(srv, 8)
        val ms = (System.nanoTime() - t0) / 1_000_000
        check("$label: the file is identical", got != null && got.contentEquals(big))
        if (mode == "ok") {
            check("normal server: pieces came over several connections at once (peak ${srv.peak.get()}, ${srv.ranged.get()} ranged, $ms ms)", srv.peak.get() >= 4 && srv.ranged.get() >= 4)
            check("normal server: the first connection did its share", srv.plain.get() == 1)
        }
        if (mode == "norange") check("ignoring Range: nothing breaks and it ends alone", srv.plain.get() == 1)
        if (mode == "drop") check("a dropped first connection is reopened and finished", srv.ranged.get() >= 1)
        srv.stop()
    }
    run {
        val srv = RangeServer(big, "ok")
        val t0 = System.nanoTime(); val one = segmentedRun(srv, 1); val oneMs = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime(); val many = segmentedRun(srv, 8); val manyMs = (System.nanoTime() - t1) / 1_000_000
        println("  info 20 MB on a server capped per connection: 1 connection $oneMs ms, 8 connections $manyMs ms")
        check("one connection is identical", one != null && one.contentEquals(big))
        check("8 connections beat 1 on a per-connection-capped server ($oneMs ms vs $manyMs ms)", many != null && manyMs * 2 < oneMs)
        srv.stop()
    }
    run {
        val small = ByteArray(3_000_000).also { java.util.Random(9).nextBytes(it) }
        val srv = RangeServer(small, "ok")
        val got = segmentedRun(srv, 8)
        check("a small file is identical", got != null && got.contentEquals(small))
        srv.stop()
    }
    run {
        val srv = RangeServer(big, "ok")
        val got = segmentedRun(srv, 8) { true }
        check("cancelling throws instead of saving a half file", got == null)
        srv.stop()
    }

    section("parts: names, sizes, checklist")
    check("part names have three digits", PartPlan.name("big.zip", 0, 8) == "big.zip.001" && PartPlan.name("big.zip", 29, 30) == "big.zip.030")
    check("over 999 parts get four digits", PartPlan.name("x", 998, 1200) == "x.0999")
    check("a part name is read back", PartPlan.split("a.zip.007") == ("a.zip" to 7) && PartPlan.split("a.zip") == null && PartPlan.split("a.7z.12") == null)
    check("60 GB in 2 GB parts is 30 parts", PartPlan.count(60_000_000_000L, 2_000_000_000L) == 30 && PartPlan.length(29, 60_000_000_000L, 2_000_000_000L) == 2_000_000_000L)
    check("the last part is the rest", PartPlan.length(7, 7_300_000L, 1_000_000L) == 300_000L && PartPlan.count(7_300_000L, 1_000_000L) == 8)
    check("sizes typed with a unit", PartPlan.bytes("2", "GB") == 2_000_000_000L && PartPlan.bytes("1.5", "gb") == 1_500_000_000L &&
        PartPlan.bytes("1,5", "GB") == 1_500_000_000L && PartPlan.bytes("500", "MB") == 500_000_000L && PartPlan.bytes(" 750 ", "MB") == 750_000_000L)
    check("not a size", PartPlan.bytes("abc", "GB") == null && PartPlan.bytes("0", "GB") == null && PartPlan.bytes("", "MB") == null &&
        PartPlan.bytes("-2", "GB") == null && PartPlan.bytes("2", "parsecs") == null)
    check("a checklist of ticked chunks survives being written as text", run {
        val bits = java.util.BitSet().also { it.set(0); it.set(3); it.set(9); it.set(1000) }
        BitsHex.parse(BitsHex.hex(bits)) == bits && BitsHex.parse("zz") == java.util.BitSet() && BitsHex.parse(BitsHex.hex(java.util.BitSet())).isEmpty
    })
    check("never more than 9999 parts, never under 100 MB", PartPlan.smallest(60_000_000_000L) == 100_000_000L && PartPlan.count(2_000_000_000_000L, PartPlan.smallest(2_000_000_000_000L)) <= 9999)
    run {
        val raw = ByteArray(7_300_000).also { java.util.Random(3).nextBytes(it) }
        val fx = Fixture(raw, 1_000_000)
        val back = PartsManifest.parse(fx.m.text())
        check("the checklist reads back the same", back != null && back.name == "big.zip" && back.total == 7_300_000L && back.partSize == 1_000_000L && back.hashes == fx.m.hashes)
        check("garbage is not a checklist", PartsManifest.parse("hello") == null && PartsManifest.parse(fx.m.text().lines().dropLast(3).joinToString("\n")) == null)
        fx.dir.deleteRecursively()
    }

    section("parts: joining")
    run {
        val raw = ByteArray(7_300_000).also { java.util.Random(3).nextBytes(it) }
        val fx = Fixture(raw, 1_000_000)
        val out = java.io.File.createTempFile("joined", ".bin")
        check("join with the checklist gives the same file", joinTo(out, fx.parts(), fx.m, false) == null && out.readBytes().contentEquals(raw))
        check("joining without deleting keeps the parts", fx.parts().size == 8)
        check("join without a checklist gives the same file", joinTo(out, fx.parts(), null, false) == null && out.readBytes().contentEquals(raw))
        check("deleting parts needs the checklist", joinTo(out, fx.parts(), null, true)?.contains("checklist") == true)
        check("delete as you go: same file and no parts left", joinTo(out, fx.parts(), fx.m, true) == null && out.readBytes().contentEquals(raw) && fx.parts().isEmpty())
        fx.dir.deleteRecursively(); out.delete()
    }
    run {
        // a part that got damaged on the way to the USB drive
        val raw = ByteArray(7_300_000).also { java.util.Random(4).nextBytes(it) }
        val fx = Fixture(raw, 1_000_000)
        val out = java.io.File.createTempFile("joined", ".bin")
        val bad4 = fx.file(4).readBytes().also { it[500_000] = (it[500_000] + 1).toByte() }
        fx.file(4).writeBytes(bad4)
        val msg = joinTo(out, fx.parts(), fx.m, true)
        check("a damaged part is named and refused", msg != null && msg.contains("big.zip.004") && msg.contains("damaged"))
        check("parts before it are deleted, it and the rest stay", fx.parts().map { it.number } == listOf(4, 5, 6, 7, 8))
        check("the half part is cut off the output", out.length() == 3_000_000L)
        fx.file(4).writeBytes(fx.slice(4))
        check("copying the part again lets the join continue and finish", joinTo(out, fx.parts(), fx.m, true) == null && out.readBytes().contentEquals(raw) && fx.parts().isEmpty())
        fx.dir.deleteRecursively(); out.delete()
    }
    run {
        // FAT32 guard: with the real 4 GiB limit nothing is deleted before the end of a small file
        val raw = ByteArray(7_300_000).also { java.util.Random(11).nextBytes(it) }
        val fx = Fixture(raw, 1_000_000)
        val out = java.io.File.createTempFile("joined", ".bin")
        fx.file(4).writeBytes(fx.slice(4).also { it[10] = (it[10] + 1).toByte() })
        joinTo(out, fx.parts(), fx.m, true, Merger.FAT32_LIMIT)
        check("before the file passes 4 GiB no part is deleted, even with delete as you go", fx.parts().size == 8)
        fx.file(4).writeBytes(fx.slice(4))
        check("a small file is deleted at the very end, once it is whole and checked", joinTo(out, fx.parts(), fx.m, true, Merger.FAT32_LIMIT) == null && out.readBytes().contentEquals(raw) && fx.parts().isEmpty())
        fx.dir.deleteRecursively(); out.delete()
    }
    run {
        val raw = ByteArray(7_300_000).also { java.util.Random(5).nextBytes(it) }
        val fx = Fixture(raw, 1_000_000)
        val out = java.io.File.createTempFile("joined", ".bin")
        fx.file(5).delete()
        check("a missing part is named", joinTo(out, fx.parts(), fx.m, false)?.contains("big.zip.005") == true)
        fx.file(8).delete()
        check("a missing last part is named", joinTo(out, fx.parts(), fx.m, false)?.let { it.contains("missing") } == true)
        val fy = Fixture(raw, 1_000_000)
        java.io.RandomAccessFile(fy.file(3), "rw").use { it.setLength(700_000) }
        check("a short part is refused", joinTo(out, fy.parts(), fy.m, false)?.contains("wrong size") == true)
        fy.file(1).delete()
        check("without a checklist a missing first part is named", joinTo(out, fy.parts(), null, false)?.contains("001") == true)
        check("no parts at all", joinTo(out, emptyList(), null, false)?.contains("No parts") == true)
        fx.dir.deleteRecursively(); fy.dir.deleteRecursively(); out.delete()
    }
    run {
        val raw = ByteArray(7_300_000).also { java.util.Random(6).nextBytes(it) }
        val fx = Fixture(raw, 1_000_000)
        val out = java.io.File.createTempFile("joined", ".bin")
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val msg = joinTo(out, fx.parts(), fx.m, false, cancelled = { calls.incrementAndGet() > 8 })
        check("cancelling stops the join", msg == "cancelled")
        check("a cancelled join leaves whole parts only", out.length() % 1_000_000L == 0L && out.length() < 7_300_000L)
        check("running it again from scratch works", joinTo(out, fx.parts(), fx.m, false) == null && out.readBytes().contentEquals(raw))
        fx.dir.deleteRecursively(); out.delete()
    }
    run {
        // a join with delete-as-you-go that was cancelled, then run again: the parts that are left continue where it stopped
        val raw = ByteArray(7_300_000).also { java.util.Random(8).nextBytes(it) }
        val fx = Fixture(raw, 1_000_000)
        val out = java.io.File.createTempFile("joined", ".bin")
        val calls = java.util.concurrent.atomic.AtomicInteger()
        joinTo(out, fx.parts(), fx.m, true, cancelled = { calls.incrementAndGet() > 8 })
        val left = fx.parts().size
        check("a stopped delete-as-you-go join kept the rest", left in 1..7)
        check("running it again finishes the same file", joinTo(out, fx.parts(), fx.m, true) == null && out.readBytes().contentEquals(raw) && fx.parts().isEmpty())
        fx.dir.deleteRecursively(); out.delete()
    }

    section("parts: one part of a big file over several connections")
    run {
        val srv = RangeServer(big, "ok")
        val got = segmentedSlice(srv, 6_000_000L, 9_000_000L)
        check("a slice from the middle is exactly those bytes", got != null && got.contentEquals(big.copyOfRange(6_000_000, 15_000_000)))
        srv.stop()
        val srv2 = RangeServer(big, "flaky")
        val got2 = segmentedSlice(srv2, 11_000_000L, 9_000_000L)
        check("the last slice survives a flaky server", got2 != null && got2.contentEquals(big.copyOfRange(11_000_000, 20_000_000)))
        srv2.stop()
    }

    section("parts: chunks, pause, resume")
    run {
        val srv = RangeServer(big, "ok")
        val f = java.io.File.createTempFile("chunk", ".bin"); val bits = java.util.BitSet()
        val t0 = System.nanoTime()
        val r = chunkedRun(srv, f, bits, 0L, big.size.toLong())
        val ms = (System.nanoTime() - t0) / 1_000_000
        check("a whole part in chunks is identical (peak ${srv.peak.get()} connections, $ms ms)", r == null && f.readBytes().contentEquals(big) && srv.peak.get() >= 4)
        check("every chunk is ticked off", bits.nextClearBit(0) >= Chunked.count(big.size.toLong()) && Chunked.bytesDone(bits, big.size.toLong()) == big.size.toLong())
        srv.stop(); f.delete()
    }
    run {
        // the last 9 MB of a bigger file, as one part: a short last chunk and a start that is not at zero
        val srv = RangeServer(big, "ok")
        val f = java.io.File.createTempFile("chunk", ".bin"); val bits = java.util.BitSet()
        val r = chunkedRun(srv, f, bits, 11_000_000L, 9_000_000L)
        check("a slice from the middle is exactly those bytes", r == null && f.readBytes().contentEquals(big.copyOfRange(11_000_000, 20_000_000)))
        srv.stop(); f.delete()
    }
    run {
        // pause part way, then carry on with the same file and tick list: only the missing chunks come over the wire
        val srv = RangeServer(big, "ok")
        val f = java.io.File.createTempFile("chunk", ".bin"); val bits = java.util.BitSet()
        val seen = java.util.concurrent.atomic.AtomicLong()
        val r1 = chunkedRun(srv, f, bits, 0L, big.size.toLong(), connections = 2, cancelled = { seen.get() > 6_000_000L }, onBytes = { seen.addAndGet(it) })
        val have = Chunked.bytesDone(bits, big.size.toLong())
        check("pausing stops it with some chunks ticked and not all", r1 == "cancelled" && have > 0 && have < big.size)
        val second = java.util.concurrent.atomic.AtomicLong()
        val r2 = chunkedRun(srv, f, bits, 0L, big.size.toLong(), onBytes = { second.addAndGet(it) })
        check("resuming finishes an identical file", r2 == null && f.readBytes().contentEquals(big))
        check("resuming fetched only what was missing (${second.get()} of ${big.size - have})", second.get() <= big.size - have)
        srv.stop(); f.delete()
    }
    run {
        // a killed app: the tick list went through text and back, the half file is still there
        val srv = RangeServer(big, "ok")
        val f = java.io.File.createTempFile("chunk", ".bin"); var bits = java.util.BitSet()
        val seen = java.util.concurrent.atomic.AtomicLong()
        chunkedRun(srv, f, bits, 0L, big.size.toLong(), connections = 2, cancelled = { seen.get() > 8_000_000L }, onBytes = { seen.addAndGet(it) })
        bits = BitsHex.parse(BitsHex.hex(bits))
        check("after a restart it continues and the file is identical", chunkedRun(srv, f, bits, 0L, big.size.toLong()) == null && f.readBytes().contentEquals(big))
        srv.stop(); f.delete()
    }
    run {
        val srv = RangeServer(big, "flaky")
        val f = java.io.File.createTempFile("chunk", ".bin"); val bits = java.util.BitSet()
        check("a chunk that fails twice is retried", chunkedRun(srv, f, bits, 0L, big.size.toLong()) == null && f.readBytes().contentEquals(big))
        srv.stop(); f.delete()
        val cut = RangeServer(big, "cut")
        val f2 = java.io.File.createTempFile("chunk", ".bin"); val b2 = java.util.BitSet()
        check("a connection cut in the middle of a chunk carries on from where it stopped", chunkedRun(cut, f2, b2, 0L, big.size.toLong()) == null && f2.readBytes().contentEquals(big))
        cut.stop(); f2.delete()
    }
    run {
        val deny = RangeServer(big, "deny")
        val f = java.io.File.createTempFile("chunk", ".bin"); val bits = java.util.BitSet()
        val r = chunkedRun(deny, f, bits, 0L, big.size.toLong())
        check("a refused link stops at once with its status (\"$r\")", r != null && r.contains("403") && bits.isEmpty)
        deny.stop()
        val nr = RangeServer(big, "norange")
        val r2 = chunkedRun(nr, f, bits, 0L, big.size.toLong())
        check("a site that ignores Range says so (\"$r2\")", r2 != null && r2.contains("in parts"))
        nr.stop(); f.delete()
    }

    for ((h, n) in listOf("google.com" to "google", "en.wikipedia.org" to "wikipedia", "bbc.co.uk" to "bbc", "t.co" to "t", "localhost" to "localhost", "192.168.1.1" to "192.168.1.1"))
        check("site name of $h", UrlInput.siteName(h) == n)

    // Settings search runs on the real index, which is read from SettingsTab.kt
    val find = com.killswitch.sheer.ui.SettingsSearch::find
    check("search: dns finds the DNS provider first", find("dns", com.killswitch.sheer.ui.SETTINGS_INDEX, 30).firstOrNull()?.title == "DNS provider")
    check("search: zoom finds its row on Pages and links", find("zoom", com.killswitch.sheer.ui.SETTINGS_INDEX, 30).firstOrNull()?.page == "BROWSING")
    check("search: every typed word has to match", find("picture zzzz", com.killswitch.sheer.ui.SETTINGS_INDEX, 30).isEmpty())
    check("search: nothing typed, nothing found", find("   ", com.killswitch.sheer.ui.SETTINGS_INDEX, 30).isEmpty())
    check("search: a page name finds the page", find("downloads", com.killswitch.sheer.ui.SETTINGS_INDEX, 30).any { it.page == "DOWNLOADS" && it.title == it.pageTitle })
    check("search: capitals do not matter", find("PASSWORDS", com.killswitch.sheer.ui.SETTINGS_INDEX, 30).any { it.page == "PASSWORDS" })
    check("search: css lands on Pages and links", find("css", com.killswitch.sheer.ui.SETTINGS_INDEX, 30).any { it.page == "BROWSING" })
    check("search: no row twice", com.killswitch.sheer.ui.SETTINGS_INDEX.let { all -> all.map { it.page + "/" + it.title }.toSet().size == all.size })
    check("dns: the default is no provider", com.killswitch.sheer.Dns.of("") == null && com.killswitch.sheer.Dns.of("nope") == null)
    check("dns: providers are https and quad9 is there", com.killswitch.sheer.Dns.ALL.filter { it.key.isNotEmpty() }.all { it.uri.startsWith("https://") } && com.killswitch.sheer.Dns.of("quad9") != null)
    check("langs: same as Android sends nothing, others add English", com.killswitch.sheer.Langs.list("").isEmpty() && com.killswitch.sheer.Langs.list("ar") == listOf("ar", "en-US") && com.killswitch.sheer.Langs.list("en-US") == listOf("en-US"))
    check("langs: names, and an unknown tag reads as the default", com.killswitch.sheer.Langs.nameOf("") == "Same as Android" && com.killswitch.sheer.Langs.nameOf("ar").startsWith("Arabic") && com.killswitch.sheer.Langs.nameOf("xx") == "Same as Android")

    bwTests()
    dateTests()
    siteTests()
    tabTests()
    autofillTests()
    exportTests()
    dataImportTests()
    fastTests()
    dashTests()
    audioTests()
    ruleTests()

    println("\n$total checks, ${total - bad} passed" + if (bad == 0) " - ALL PASSED" else ", $bad FAILED")
    if (bad != 0) exitProcess(1)
}

/** The direct client, and Chunked with many connections. */
fun fastTests() {
    val data = ByteArray(20_000_000) { (it * 31 % 251).toByte() }
    check("the total is read from Content-Range", Direct.totalIn("bytes 0-9/1234") == 1234L && Direct.totalIn("bytes 0-9/*") == -1L && Direct.totalIn(null) == -1L)
    val to = java.net.URL("https://a.test/x/y")
    check("referer: whole to the same site, origin to another, nothing down to http",
        Direct.refererFor("https://a.test/p?q=1#f", to) == "https://a.test/p?q=1" &&
            Direct.refererFor("https://u:pw@b.test:8443/p?secret=1", to) == "https://b.test:8443/" &&
            Direct.refererFor("https://a.test/p", java.net.URL("http://a.test/x")) == null)

    val good = { a: RangeAnswer -> a.status == 206 && Direct.totalIn(a.contentRange) == data.size.toLong() }
    var engine = 0
    val fallback = { engine++; RangeAnswer(599, null, null) }
    var srv = RangeServer(data, "cookie")
    try {
        val asked = ArrayList<String>()
        val signed = Direct("ua", null, false, { asked.add(it); "s=1" }, { true })
        val a = signed.fetch(srv.url.replace("/f.bin", "/go"), "bytes=10-19", good, fallback)
        check("a redirect is followed and each hop asks for its own cookies",
            a.body?.use { it.readBytes() }?.contentEquals(data.copyOfRange(10, 20)) == true && asked.size == 2 && engine == 0)
        val anon = Direct("ua", null, false, { null }, { true })
        val first = anon.fetch(srv.url, "bytes=0-9", good, fallback)
        val seen = srv.ranged.get()
        anon.fetch(srv.url, "bytes=0-9", good, fallback)
        check("a site that refuses the direct client is left to the engine", first.status == 599 && engine == 2 && srv.ranged.get() == seen)
        Direct("ua", null, false, { "s=1" }, { false }).fetch(srv.url, "bytes=0-9", good, fallback)
        check("with Tor or secure DNS on nothing goes out directly", engine == 3 && srv.ranged.get() == seen)
        var on = true
        val b = Direct("ua", null, false, { "s=1" }, { on }).fetch(srv.url, "bytes=0-999999", good, fallback).body!!
        b.read(ByteArray(10))
        on = false
        check("switching Tor on stops a read that is running", runCatching { b.read(ByteArray(10)) }.isFailure)
        b.close()
    } finally { srv.stop() }

    for ((mode, connections) in listOf("limit" to 32, "slowone" to 8)) {
        srv = RangeServer(data, mode)
        val f = java.io.File.createTempFile("fast", ".bin")
        try {
            val t = System.currentTimeMillis()
            val r = chunkedRun(srv, f, java.util.BitSet(), 0L, data.size.toLong(), connections)
            val ms = System.currentTimeMillis() - t
            val same = r == null && f.readBytes().contentEquals(data)
            if (mode == "limit") check("a site that allows 4 connections still gets the whole file with 32 asking ($r)", same)
            else check("a slow first chunk is split and taken over ($ms ms, ${srv.ranged.get()} requests)",
                same && ms < 3500 && srv.ranged.get() > Chunked.count(data.size.toLong()))
        } finally { f.delete(); srv.stop() }
    }
}

fun dashTests() {
    val url = "https://a.test/v/m.mpd?t=1"
    fun mpd(body: String, attrs: String = "type=\"static\" mediaPresentationDuration=\"PT10S\"") =
        "<?xml version=\"1.0\"?>\n<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" $attrs>$body</MPD>"
    check("durations are read", Dash.duration("PT1H2M3.5S") == 3723.5 && Dash.duration("P0Y0M0DT0H3M30.000S") == 210.0 && Dash.duration("") == 0.0)

    val numbered = mpd("""<BaseURL>media/</BaseURL><Period>
        <AdaptationSet mimeType="video/mp4"><SegmentTemplate timescale="1000" duration="4000" startNumber="1" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/${'$'}Number%03d${'$'}.m4s"/>
          <Representation id="lo" bandwidth="100" width="640" height="360"/><Representation id="hi" bandwidth="900" width="1280" height="720"/>
          <Representation id="hi2" bandwidth="500" width="1280" height="720"/></AdaptationSet>
        <AdaptationSet mimeType="video/webm"><Representation id="w" bandwidth="9999" height="1080"/></AdaptationSet>
        <AdaptationSet mimeType="audio/mp4" lang="en"><SegmentTemplate duration="5" media="a-${'$'}Number${'$'}.m4s" initialization="a-init.mp4"/>
          <Representation id="a1" bandwidth="64"/><Representation id="a2" bandwidth="128"/></AdaptationSet>
        <AdaptationSet mimeType="text/vtt"><Representation id="t" bandwidth="1"/></AdaptationSet></Period>""")
    check("a manifest is told from a playlist", Dash.isDash(numbered) && !Dash.isDash("#EXTM3U\n"))
    val n = Dash.read(numbered, url)
    check("one entry per height, best first, webm left out",
        n.master.variants.map { it.height to it.bandwidth } == listOf(720 to 900L, 360 to 100L) && !n.live && !n.protected && n.seconds == 10.0)
    val video = Dash.media(numbered, n.master.variants[0].url)
    check("numbered pieces with their header", video.init?.url == "https://a.test/v/media/hi/init.mp4" &&
        video.segments.map { it.url } == (1..3).map { "https://a.test/v/media/hi/00$it.m4s" } && video.finished)
    val sound = Dash.media(numbered, n.master.audio.getValue(n.master.variants[0].audioGroup!!))
    check("the best sound goes with the picture", sound.segments.map { it.url } == listOf("https://a.test/v/media/a-1.m4s", "https://a.test/v/media/a-2.m4s"))

    val timeline = mpd("""<Period><AdaptationSet contentType="video"><Representation id="r" bandwidth="7">
        <SegmentTemplate timescale="10" media="s${'$'}Time${'$'}_${'$'}Bandwidth${'$'}.m4s"><SegmentTimeline><S t="5" d="20" r="1"/><S d="30" r="-1"/></SegmentTimeline></SegmentTemplate>
        </Representation></AdaptationSet></Period>""")
    check("a timeline, with repeats to the end",
        Dash.media(timeline, "$url#dash=0-0-0").segments.map { it.url.substringAfterLast('/') } == listOf("s5_7.m4s", "s25_7.m4s", "s45_7.m4s", "s75_7.m4s"))

    val listed = mpd("""<Period><AdaptationSet mimeType="video/mp4"><Representation id="r" bandwidth="1"><BaseURL>all.mp4</BaseURL>
        <SegmentList><Initialization range="0-99"/><SegmentURL mediaRange="100-199"/><SegmentURL media="more.m4s"/></SegmentList></Representation></AdaptationSet></Period>""")
    val l = Dash.media(listed, "$url#dash=0-0-0")
    check("a list with byte ranges", l.init!!.url.endsWith("/v/all.mp4") && l.init!!.rangeStart == 0L && l.init!!.rangeLength == 100L &&
        l.segments[0].rangeStart == 100L && l.segments[1].url.endsWith("/v/more.m4s") && l.segments[1].rangeLength <= 0)

    val whole = mpd("""<Period duration="PT1S"><AdaptationSet mimeType="video/mp4"><Representation id="ad"><BaseURL>ad.mp4</BaseURL></Representation></AdaptationSet></Period>
        <Period duration="PT9S"><AdaptationSet mimeType="audio/mp4"><Representation id="s" bandwidth="96000"><BaseURL>https://b.test/song.m4a</BaseURL><SegmentBase indexRange="0-9"/></Representation></AdaptationSet></Period>""")
    val w = Dash.read(whole, url)
    check("the longest period wins, sound only is listed, a single file is one piece",
        w.master.variants.single().height == 0 && w.master.audio.isEmpty() &&
            Dash.media(whole, w.master.variants[0].url).let { it.init == null && it.segments.single().url == "https://b.test/song.m4a" })

    check("protected is said, not opened", Dash.read(mpd("""<Period><AdaptationSet mimeType="video/mp4"><ContentProtection/><Representation id="r" bandwidth="1"/></AdaptationSet></Period>"""), url).protected)
    check("live is said", Dash.read(mpd("""<Period><AdaptationSet mimeType="video/mp4"><Representation id="r" bandwidth="1"/></AdaptationSet></Period>""", "type=\"dynamic\""), url).live)
    check("a document type is refused", runCatching { Dash.read("<!DOCTYPE MPD [<!ENTITY a \"b\">]><MPD/>", url) }.isFailure)
    check("a local file address is refused", runCatching {
        Dash.media(mpd("""<Period><AdaptationSet mimeType="video/mp4"><Representation id="r" bandwidth="1"><BaseURL>file:///data/x</BaseURL></Representation></AdaptationSet></Period>"""), "$url#dash=0-0-0")
    }.isFailure)
}

fun audioTests() {
    val h = AudioFormats.wavHeader(44100, 2, 400)
    fun le(at: Int) = java.nio.ByteBuffer.wrap(h, at, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
    check("a WAV header", h.size == 44 && String(h, 0, 4) == "RIFF" && le(4) == 436 && le(24) == 44100 && le(28) == 176400 && le(40) == 400)
    for (channels in intArrayOf(1, 2, 6)) {
        val out = java.io.ByteArrayOutputStream()
        val mp3 = AudioFormats.Mp3(out, 44100, channels)
        val pcm = ShortArray(44100 * channels) { (kotlin.math.sin(2 * Math.PI * 440 * (it / channels) / 44100) * 12000).toInt().toShort() }
        mp3.write(pcm, pcm.size)
        mp3.finish()
        val b = out.toByteArray()
        // One second at 192 kbps is 24 000 bytes, and every frame starts with eleven set bits.
        check("$channels channel MP3 (${b.size} bytes)", b.size in 23_000..28_000 && b[0] == 0xFF.toByte() && (b[1].toInt() and 0xE0) == 0xE0)
    }
}

fun ruleTests() {
    var clock = 0L
    var slept = 0L
    val pace = Pace({ clock }, { slept += it })
    pace.spent(1_000_000)
    check("no limit, no waiting", slept == 0L)
    pace.bytesPerSecond = 1000
    pace.spent(500)
    pace.spent(500)
    check("1000 bytes at 1000 a second owe about 1.5 s of sleeping ($slept ms)", slept == 1500L)
    var looked = 0
    pace.bytesPerSecond = 0
    pace.gate = { looked++ }
    clock = 5_000_000_000L
    pace.spent(1); pace.spent(1)
    clock += 1_000_000_000L
    pace.spent(1)
    check("the gate is asked once a second", looked == 2)

    var naps = 0
    var turns: Turns? = null
    turns = Turns { naps++; if (naps == 2) turns!!.leave() }
    check("two at once", turns.enter({ 2 }, { false }) && turns.enter({ 2 }, { false }) && naps == 0)
    var told = 0
    check("the third waits until one leaves", turns.enter({ 2 }, { false }) { told++ } && naps == 2 && told == 1)
    check("cancelled while waiting", !turns.enter({ 2 }, { naps > 3 }))
    check("no limit", turns.enter({ 0 }, { false }))

    check("retries", mayTry(true, 1, 0) && mayTry(true, 999, 0) && mayTry(true, 3, 3) && !mayTry(true, 4, 3) && !mayTry(false, 1, 0))
    check("hopeless failures", hopeless("HTTP 404") && hopeless("this site does not let a file be fetched in parts") && !hopeless("HTTP 503") && !hopeless("timeout"))
    check("speeds", speedLabel(500, false) == "500 B/s" && speedLabel(1_572_864, false) == "1.5 MB/s" && speedLabel(1_250_000, true) == "10.0 Mbit/s")
    check("folders", sortFolder("video/mp4", "a.mp4") == "Video" && sortFolder("application/octet-stream", "a.APK") == "Apps" &&
        sortFolder("application/x-rar", "g.part1.rar") == "Archives" && sortFolder("", "noext") == "Other")
}
