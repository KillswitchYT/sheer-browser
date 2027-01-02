package com.killswitch.sheer

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.Choice
import com.killswitch.sheer.ui.PageAsks
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicReferenceArray
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Saves what the media finder saw. A plain file is streamed to Downloads. A stream (HLS) is read piece by piece, six pieces at a time,
 * the pieces are put back together in order, and the result is saved as MP4. Named "title - site.ext".
 */
object MediaDownload {
    /** How many pieces may be fetched ahead of the one being written, so the cache folder stays small. */
    private const val WINDOW = 48

    private val videoTypes = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime", "webm" to "video/webm", "mkv" to "video/x-matroska",
        "flv" to "video/x-flv", "avi" to "video/x-msvideo", "ts" to "video/mp2t", "wmv" to "video/x-ms-wmv", "3gp" to "video/3gpp",
        "mpg" to "video/mpeg", "mpeg" to "video/mpeg", "ogv" to "video/ogg", "f4v" to "video/mp4",
    )
    private val audioTypes = mapOf(
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/ogg", "wav" to "audio/wav",
        "flac" to "audio/flac", "aac" to "audio/aac", "wma" to "audio/x-ms-wma", "amr" to "audio/amr", "ac3" to "audio/ac3",
        "m4b" to "audio/mp4", "weba" to "audio/webm", "aiff" to "audio/x-aiff", "mid" to "audio/midi",
    )

    fun extensionOf(url: String, mime: String): String {
        val tail = url.substringBefore('#').substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        if (videoTypes.containsKey(tail) || audioTypes.containsKey(tail)) return tail
        val m = mime.lowercase()
        return when {
            m == "video/webm" || m == "audio/webm" -> "webm"
            m == "video/quicktime" -> "mov"
            m == "video/x-matroska" -> "mkv"
            m == "video/x-flv" -> "flv"
            m == "audio/mpeg" || m == "audio/mp3" -> "mp3"
            m == "audio/mp4" || m == "audio/x-m4a" -> "m4a"
            m.startsWith("audio/ogg") || m == "application/ogg" -> "ogg"
            m == "audio/aac" || m == "audio/aacp" -> "aac"
            m.startsWith("audio/wav") || m == "audio/x-wav" -> "wav"
            m == "audio/flac" -> "flac"
            (m.startsWith("audio/") || m.startsWith("video/")) && (m.substringAfter('/') in videoTypes || m.substringAfter('/') in audioTypes) -> m.substringAfter('/')
            m.startsWith("audio/") -> "m4a"
            else -> "mp4"
        }
    }

    fun mimeOf(ext: String): String = videoTypes[ext] ?: audioTypes[ext] ?: "application/octet-stream"

    /** A plain video or audio file. */
    fun file(browser: Browser, app: Context, title: String, pageUrl: String, item: MediaItem, incognito: Boolean) {
        val site = MediaName.site(pageUrl)
        val found = extensionOf(item.url, item.mime)
        // An MP4 that holds only sound is an M4A.
        val name = MediaName.of(title, pageUrl, if (found == "mp4" && item.mime.startsWith("audio/")) "m4a" else found)
        Keep.askOnce(browser, app)
        val transfer = Transfers.start(name, site, item.size)
        Transfers.progress(transfer, -1f, "Connecting", 0, 0)
        browser.toast("Downloading $name")
        Thread {
            if (!turn(app, transfer)) return@Thread
            try {
                val r = Net.fetch(app, item.url, item.page.ifEmpty { pageUrl }, incognito = incognito)
                if (r.statusCode !in 200..299) throw IOException("HTTP ${r.statusCode}")
                val body = r.body ?: throw IOException("the site sent nothing")
                Transfers.progress(transfer, -1f, "", 0, 0)
                val ext = name.substringAfterLast('.')
                if (mimeOf(ext).startsWith("audio/") && ext !in AudioFormats.COMMON) {
                    // An unusual format: fetch it first, so it can be converted before it is saved.
                    val work = File(app.cacheDir, "media-" + System.nanoTime())
                    try {
                        work.mkdirs()
                        val raw = File(work, "in.$ext")
                        val total = Downloads.length(r.headers)
                        body.use { input -> raw.outputStream().use { copy(input, it, total, transfer) } }
                        saveSound(browser, app, title, pageUrl, site, raw, ext, work, transfer)
                    } finally {
                        work.deleteRecursively()
                    }
                    return@Thread
                }
                val fast = Downloads.fastFor(app, r.headers, item.url, item.page.ifEmpty { pageUrl }, Downloads.length(r.headers), incognito)
                Downloads.write(browser, app, name, mimeOf(name.substringAfterLast('.')), body, site, transfer, fast) { Net.fetch(app, item.url, item.page.ifEmpty { pageUrl }, incognito = incognito).body }
            } catch (e: Exception) {
                Log.w("SheerMedia", "file failed: ${e.message}")
                Transfers.fail(transfer, e.message.orEmpty())
            } finally {
                DownloadPrefs.turns.leave()
            }
        }.start()
    }

    /** A stream, in the quality of [variant] (null when the stream has only one). */
    fun stream(browser: Browser, app: Context, title: String, pageUrl: String, item: MediaItem, variant: Hls.Variant?, incognito: Boolean) {
        val site = MediaName.site(pageUrl)
        val planned = MediaName.of(title, pageUrl, "mp4")
        Keep.askOnce(browser, app)
        val transfer = Transfers.start(planned, site, -1L)
        Transfers.progress(transfer, -1f, "Reading the stream", 0, 0)
        browser.toast("Downloading $planned")
        Thread {
            if (!turn(app, transfer)) return@Thread
            val work = File(app.cacheDir, "media-" + System.nanoTime())
            try {
                var tried = 0
                while (true) {
                    try {
                        work.mkdirs()
                        runStream(browser, app, title, pageUrl, site, item, variant, transfer, work, incognito)
                        break
                    } catch (e: Exception) {
                        // A stream starts over from the beginning, so "no limit" stops at 10 here.
                        val limit = DownloadPrefs.retries(app).let { if (it <= 0) 10 else it }
                        if (transfer.cancelled || hopeless(e.message.orEmpty()) || !mayTry(DownloadPrefs.retry(app), ++tried, limit)) throw e
                        Transfers.progress(transfer, -1f, "Retrying", 0, 0)
                        work.deleteRecursively()
                        DownloadPrefs.pause(app) { transfer.cancelled }
                        if (transfer.cancelled) throw e
                    }
                }
            } catch (e: Exception) {
                Log.w("SheerMedia", "stream failed: ${e.message}")
                Transfers.fail(transfer, if (transfer.cancelled) "" else e.message.orEmpty())
                if (transfer.cancelled) browser.toast("Download canceled")
            } finally {
                work.deleteRecursively()
                DownloadPrefs.turns.leave()
            }
        }.start()
    }

    private fun playlist(app: Context, url: String, referer: String, incognito: Boolean): Hls.Media {
        val text = Net.text(app, url, referer, true, incognito)
        val m = if (Dash.isDash(text)) Dash.media(text, url) else Hls.media(text, url)
        if (m.protected) throw IOException("Protected stream (DRM)")
        if (!m.finished) throw IOException("A live stream")
        if (m.segments.isEmpty()) throw IOException("Nothing to save in this stream")
        return m
    }

    private fun runStream(
        browser: Browser, app: Context, title: String, pageUrl: String, site: String,
        item: MediaItem, variant: Hls.Variant?, transfer: Transfer, work: File, incognito: Boolean) {
        val referer = item.page.ifEmpty { pageUrl }
        val videoList = playlist(app, variant?.url ?: item.url, referer, incognito)
        val audioUrl = variant?.audioGroup?.let { item.audio[it] }
        val audioList = audioUrl?.let { playlist(app, it, referer, incognito) }

        val parts = videoList.segments.size + (audioList?.segments?.size ?: 0) + (if (videoList.init != null) 1 else 0) + (if (audioList?.init != null) 1 else 0)
        val progress = Progress(transfer, parts)
        val videoFile = File(work, "video")
        gather(app, videoList, referer, videoFile, progress, transfer, work, incognito)
        var audioFile: File? = null
        if (audioList != null) {
            audioFile = File(work, "audio")
            gather(app, audioList, referer, audioFile, progress, transfer, work, incognito)
        }

        Transfers.progress(transfer, -1f, "Putting it together", progress.bytes.get(), 0)
        val joined = File(work, "joined.mp4")
        var ready: File
        var ext = "mp4"
        if (audioFile != null) {
            if (!mux(listOf(videoFile, audioFile), joined, videoList.seconds, transfer)) throw IOException("Could not join the video and the sound")
            ready = joined
        } else if (videoList.init != null) {
            ready = videoFile
        } else if ((DownloadPrefs.rewrapTs(app) || containerOf(videoFile) != "ts") && mux(listOf(videoFile), joined, videoList.seconds, transfer)) {
            ready = joined
        } else {
            if (transfer.cancelled) throw IOException("cancelled")
            ready = videoFile
            ext = containerOf(videoFile)
        }
        if (transfer.cancelled) throw IOException("cancelled")
        val inside = AudioConvert.probe(ready)
        val sound = if (inside != null && !inside.video) inside.audio else null
        // A fragmented MP4 of sound is rewrapped, so every player takes it.
        if (sound != null && ready === videoFile && videoList.init != null && mux(listOf(videoFile), joined, videoList.seconds, transfer)) ready = joined
        if (sound != null) ext = soundExtension(ready, sound)
        if (ready === joined) {
            videoFile.delete()
            audioFile?.delete()
        }
        if (sound != null && ext !in AudioFormats.COMMON) {
            saveSound(browser, app, title, pageUrl, site, ready, ext, work, transfer)
            return
        }
        Transfers.progress(transfer, -1f, "Saving", 0, 0)
        val name = MediaName.of(title, pageUrl, ext)
        Downloads.write(browser, app, name, mimeOf(ext), ready.inputStream(), site, transfer)
    }

    /** The name ending for a file that holds only sound, from what the file is and what is in it. */
    private fun soundExtension(f: File, codec: String): String = when (containerOf(f)) {
        "mp4" -> "m4a"
        "webm" -> "weba"
        else -> {
            val first = f.inputStream().use { it.read() }
            when {
                first == 0x47 -> "ts" // still in a transport stream
                codec == "audio/mpeg" -> "mp3"
                codec == "audio/mp4a-latm" -> "aac"
                else -> "ts"
            }
        }
    }

    /** Asks what to turn an unusual audio file into and waits, so never on the main thread. Null: keep it as it is. */
    private fun askFormat(ext: String): String? {
        val answer = ArrayBlockingQueue<String>(1)
        Handler(Looper.getMainLooper()).post {
            val formats = listOf(Choice("mp3", "MP3"), Choice("m4a", "M4A"), Choice("wav", "WAV"))
            PageAsks.show(
                Ask("Convert this audio?", "It is a .$ext file.", no = "Keep as it is", choices = formats) { yes, _, picked ->
                    answer.offer(if (yes) picked.firstOrNull().orEmpty() else "")
                },
            )
        }
        return answer.poll(10, TimeUnit.MINUTES)?.ifEmpty { null }
    }

    /** Saves a sound file in an unusual format, converted first if the person wants that. */
    private fun saveSound(browser: Browser, app: Context, title: String, pageUrl: String, site: String, raw: File, ext: String, work: File, transfer: Transfer) {
        Transfers.progress(transfer, -1f, "Waiting for your answer", 0, 0)
        var file = raw
        var end = ext
        val target = askFormat(ext)
        if (transfer.cancelled) throw IOException("cancelled")
        if (target != null) {
            val out = File(work, "converted.$target")
            try {
                Transfers.progress(transfer, 0f, "Converting", 0, 0)
                AudioConvert.convert(raw, target, out, { transfer.cancelled }) { Transfers.progress(transfer, it, "Converting", 0, 0) }
                file = out
                end = target
            } catch (e: Exception) {
                if (transfer.cancelled) throw IOException("cancelled")
                Log.w("SheerMedia", "convert failed: ${e.message}")
                browser.toast("Could not convert it, so it is saved as it was")
            }
        }
        val name = MediaName.of(title, pageUrl, end)
        Downloads.write(browser, app, name, mimeOf(end), file.inputStream(), site, transfer)
    }

    private fun copy(input: InputStream, out: OutputStream, total: Long, transfer: Transfer) {
        val buf = ByteArray(64 * 1024)
        var done = 0L
        var shown = 0L
        while (true) {
            if (transfer.cancelled) throw IOException("cancelled")
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            DownloadPrefs.pace.spent(n)
            done += n
            if (done - shown >= 256 * 1024) {
                shown = done
                Transfers.progress(transfer, if (total > 0) done.toFloat() / total else -1f, "", done, 0)
            }
        }
        if (total > 0 && done < total) throw IOException("the download ended early")
    }

    /** Waits for Wi-Fi, battery and a free place in the queue. False when cancelled meanwhile; true needs a turns.leave(). */
    private fun turn(app: Context, t: Transfer): Boolean {
        DownloadPrefs.hold(app) { t.cancelled }
        val go = DownloadPrefs.turns.enter({ DownloadPrefs.atOnce(app) }, { t.cancelled }) { Transfers.progress(t, -1f, "Waiting for its turn", 0, 0) }
        if (!go) Transfers.fail(t)
        return go
    }

    /** What a file that could not be rewrapped really is, going by its first bytes. */
    private fun containerOf(f: File): String {
        val head = ByteArray(8)
        val n = f.inputStream().use { it.read(head) }
        return when {
            n == 8 && String(head, 4, 4) == "ftyp" -> "mp4"
            n >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> "webm"
            else -> "ts"
        }
    }

    /** Counts what has been fetched and tells the Downloads tab a few times a second. Only the thread that writes calls [tick]. */
    private class Progress(val t: Transfer, val total: Int) {
        val bytes = AtomicLong(0)
        val done = AtomicInteger(0)
        private var mark = SystemClock.elapsedRealtime()
        private var markBytes = 0L
        private var smooth = 0L

        fun tick() {
            val now = SystemClock.elapsedRealtime()
            if (now - mark < 250) return
            val b = bytes.get()
            val rate = (b - markBytes) * 1000 / (now - mark)
            smooth = if (smooth == 0L) rate else (smooth * 6 + rate * 4) / 10
            mark = now
            markBytes = b
            val d = done.get()
            Transfers.progress(t, d.toFloat() / total, "Part $d of $total", b, smooth)
        }
    }

    /** Fetches every piece of [list] with a few workers at once and writes them to [out] in order. */
    private fun gather(app: Context, list: Hls.Media, referer: String, out: File, p: Progress, t: Transfer, work: File, incognito: Boolean) {
        val direct = Net.direct(app, referer, true, incognito)
        val pieces = ArrayList<Hls.Segment>()
        list.init?.let { pieces.add(it) }
        pieces.addAll(list.segments)
        val files = AtomicReferenceArray<File>(pieces.size)
        val finished = LinkedBlockingQueue<Int>()
        val next = AtomicInteger(0)
        val written = AtomicInteger(0)
        val failure = AtomicReference<Exception?>(null)
        val keys = ConcurrentHashMap<String, ByteArray>()
        val folder = File(work, "pieces-" + out.name).apply { mkdirs() }

        val gaps = AtomicInteger()
        val workers = (1..minOf(DownloadPrefs.parts(app), pieces.size)).map {
            Thread {
                while (!t.cancelled && failure.get() == null) {
                    val i = next.getAndIncrement()
                    if (i >= pieces.size) break
                    while (i - written.get() >= WINDOW && !t.cancelled && failure.get() == null) Thread.sleep(40)
                    try {
                        val f = File(folder, "p$i")
                        piece(app, direct, pieces[i], referer, f, keys, t, p, incognito)
                        files.set(i, f)
                        p.done.incrementAndGet()
                        finished.add(i)
                    } catch (e: Exception) {
                        // "Join with missing pieces": leave a gap, unless so much is missing that it is not the video any more.
                        if (DownloadPrefs.joinMissing(app) && !t.cancelled && gaps.incrementAndGet() <= pieces.size / 10 + 1) {
                            files.set(i, File(folder, "p$i").apply { writeBytes(ByteArray(0)) })
                            finished.add(i)
                        } else {
                            failure.compareAndSet(null, e)
                        }
                    }
                }
            }.also { it.start() }
        }

        try {
            val ready = BooleanArray(pieces.size)
            out.outputStream().buffered().use { sink ->
                for (i in pieces.indices) {
                    while (!ready[i]) {
                        if (t.cancelled) throw IOException("cancelled")
                        failure.get()?.let { throw it }
                        val got = finished.poll(300, TimeUnit.MILLISECONDS)
                        if (got != null) ready[got] = true
                        p.tick()
                    }
                    val f = files.get(i)
                    f.inputStream().use { it.copyTo(sink) }
                    f.delete()
                    written.incrementAndGet()
                    p.tick()
                }
            }
        } finally {
            failure.compareAndSet(null, IOException("stopped"))
            workers.forEach { it.join(2000) }
            folder.deleteRecursively()
        }
    }

    /** One piece, tried three times, decrypted when the playlist says it is encrypted. */
    private fun piece(app: Context, direct: Direct, seg: Hls.Segment, referer: String, dest: File, keys: ConcurrentHashMap<String, ByteArray>, t: Transfer, p: Progress, incognito: Boolean) {
        var last: Exception? = null
        var attempt = 0
        var busy = 0
        while (attempt < 3) {
            attempt++
            if (t.cancelled) throw IOException("cancelled")
            try {
                val range = if (seg.rangeLength > 0 && seg.rangeStart >= 0) "bytes=${seg.rangeStart}-${seg.rangeStart + seg.rangeLength - 1}" else null
                val want = if (range != null) 206 else 200
                val r = direct.fetch(seg.url, range, { it.status == want && it.body != null }) {
                    val e = Net.fetch(app, seg.url, referer, range, true, incognito)
                    RangeAnswer(e.statusCode, null, e.body)
                }
                // Too many requests at once is not a broken piece: wait a little and ask again.
                if ((r.status == 429 || r.status == 503) && busy < 20) {
                    r.body?.close()
                    attempt--
                    Thread.sleep(250L * minOf(++busy, 8))
                    continue
                }
                if (r.status !in 200..299) throw IOException("HTTP ${r.status}")
                val raw = r.body ?: throw IOException("the site sent nothing")
                t.open.add(raw)
                try {
                    var input: InputStream = raw
                    val key = seg.key
                    if (key != null && key.method == "AES-128") input = decrypting(app, key, seg, referer, keys, raw, incognito)
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (t.cancelled) throw IOException("cancelled")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            DownloadPrefs.pace.spent(n)
                            p.bytes.addAndGet(n.toLong())
                        }
                    }
                } finally {
                    t.open.remove(raw)
                    runCatching { raw.close() }
                }
                return
            } catch (e: Exception) {
                last = e
                dest.delete()
                if (t.cancelled) throw e
                Thread.sleep(400L * attempt)
            }
        }
        throw last ?: IOException("a piece failed")
    }

    private fun decrypting(app: Context, key: Hls.Key, seg: Hls.Segment, referer: String, keys: ConcurrentHashMap<String, ByteArray>, input: InputStream, incognito: Boolean): InputStream {
        val uri = key.uri ?: throw IOException("no key address")
        val bytes = keys[uri] ?: Net.bytes(app, uri, referer, true, 64, incognito).also { keys[uri] = it }
        if (bytes.size != 16) throw IOException("the key is not 16 bytes")
        val iv = key.iv ?: Hls.ivFromSequence(maxOf(seg.sequence, 0L))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(bytes, "AES"), IvParameterSpec(iv))
        return CipherInputStream(input, cipher)
    }

    /**
     * Puts the video and audio tracks of [inputs] into one MP4 with the phone's own muxer. False when the phone's decoder library cannot
     * read or write them, in which case the caller falls back (a plain .ts file) or gives up.
     */
    private fun mux(inputs: List<File>, out: File, seconds: Double, t: Transfer): Boolean {
        val extractors = ArrayList<MediaExtractor>()
        var muxer: MediaMuxer? = null
        try {
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val tracks = HashMap<MediaExtractor, HashMap<Int, Int>>()
            for (f in inputs) {
                val ex = MediaExtractor()
                extractors.add(ex)
                ex.setDataSource(f.absolutePath)
                val map = HashMap<Int, Int>()
                for (i in 0 until ex.trackCount) {
                    val format = ex.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                        map[i] = muxer.addTrack(format)
                        ex.selectTrack(i)
                    }
                }
                tracks[ex] = map
            }
            if (tracks.values.all { it.isEmpty() }) return false
            muxer.start()
            val buf = ByteBuffer.allocate(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val length = seconds * 1_000_000.0
            var tick = SystemClock.elapsedRealtime()
            while (true) {
                if (t.cancelled) return false
                var pick: MediaExtractor? = null
                var earliest = Long.MAX_VALUE
                for (ex in extractors) {
                    if (ex.sampleTrackIndex < 0) continue
                    val at = ex.sampleTime
                    if (at in 0 until earliest) { earliest = at; pick = ex }
                }
                val ex = pick ?: break
                val size = ex.readSampleData(buf, 0)
                if (size < 0) break
                val target = tracks[ex]?.get(ex.sampleTrackIndex)
                if (target != null) {
                    val key = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, size, ex.sampleTime, key)
                    muxer.writeSampleData(target, buf, info)
                }
                ex.advance()
                val now = SystemClock.elapsedRealtime()
                if (now - tick > 300 && length > 0) {
                    tick = now
                    Transfers.progress(t, (earliest / length).toFloat().coerceIn(0f, 1f), "Making an MP4", 0, 0)
                }
            }
            muxer.stop()
            return true
        } catch (e: Exception) {
            Log.w("SheerMedia", "mux failed: ${e.message}")
            return false
        } finally {
            runCatching { muxer?.release() }
            extractors.forEach { runCatching { it.release() } }
        }
    }
}
