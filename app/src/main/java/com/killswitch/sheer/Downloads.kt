package com.killswitch.sheer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.Choice
import com.killswitch.sheer.ui.PageAsks
import com.killswitch.sheer.ui.sizeLabel
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.InputStream
import java.nio.channels.FileChannel
import java.net.URLConnection
import java.net.URLDecoder

/** Saves what a page hands over as a file in the phone's Downloads folder. No download service and no notification; running downloads are listed in [Transfers]. */
object Downloads {
    /** Where extra connections can ask for pieces of a file, and how big the whole file is. */
    class Fast(val url: String, val referer: String?, val total: Long, val incognito: Boolean)

    /** Through the engine's network stack, which shares connections anyway. */
    internal const val CONNECTIONS = 8

    internal fun connections(app: Context): Int = DownloadPrefs.parts(app).let { if (Net.directAllowed(app)) it else minOf(it, CONNECTIONS) }

    /** A link or button on a page that sends a file. Asks first (unless switched off), because the site already started sending. */
    fun save(browser: Browser, app: Context, response: WebResponse, referer: String? = null, incognito: Boolean = false) {
        val body = response.body
        if (body == null) {
            browser.toast("Nothing to download")
            return
        }
        val name = fileName(response.headers, response.uri)
        val source = hostOf(response.uri)
        val size = length(response.headers)
        val mime = mimeType(response.headers, name)
        val fast = fastFor(app, response.headers, response.uri, referer, size, incognito)
        // A size, a site that takes ranges and Android 10+ (the folder it saves into): the file can be fetched in chunks that survive a
        // pause, a failure, a killed app or an expired link. With "Fast downloads" off it stays one plain stream, which is also the way
        // around a site whose link works only once.
        val chunky = Build.VERSION.SDK_INT >= 29 && size >= Segmented.MIN_FILE && canRange(response.headers, response.uri)
        val resumable = chunky && Settings.fastDownloads(app)
        val earlier = if (chunky) PartsJobs.same(app, name, size) else null
        val close = { Thread { runCatching { body.close() } }.start() }
        val go = {
            Keep.askOnce(browser, app)
            if (resumable) {
                // Chunks are fetched with new Range requests, so the stream the page opened is not needed.
                close()
                startWhole(browser, app, response.uri, referer, name, mime, size, source, incognito)
            } else {
                browser.toast("Downloading $name")
                val transfer = Transfers.start(name, source, size)
                Thread { write(browser, app, name, mime, body, source, transfer, fast) { Net.fetch(app, response.uri, referer, incognito = incognito).body } }.start()
            }
        }
        // Part of this file is already here: always say so, even when questions are switched off, or it would start over next to it.
        if (!Settings.askDownload(app) && earlier == null) {
            go()
            return
        }
        val what = (if (size > 0) sizeLabel(size) + " from " else "From ") + source + if (earlier != null) "\nPart of this file is already saved." else ""
        // Cutting into parts needs a size to cut, a site that takes ranges, and Android 10+ for the folder it saves into.
        val cutting = chunky && size > PartPlan.GB
        if (!cutting && earlier == null) {
            PageAsks.show(
                Ask("Download this file?", "$name\n$what", "Download", "Cancel") { yes, _, _ ->
                    if (yes) go() else close()
                },
            )
            return
        }
        val rows = arrayListOf(Choice("whole", "Download"))
        if (cutting) rows.add(Choice("parts", "Download as parts"))
        if (earlier != null) rows.add(Choice("resume", resumeLabel(earlier)))
        PageAsks.show(
            Ask("Download this file?", "$name\n$what", no = "Cancel", choices = rows) { yes, _, picked ->
                when (if (yes) picked.firstOrNull() else null) {
                    "whole" -> go()
                    // The parts are fetched with new Range requests, so the stream the page opened is not needed.
                    "parts" -> {
                        close()
                        askPartSize(browser, app, response.uri, referer, name, mime, size, source, incognito)
                    }
                    "resume" -> {
                        close()
                        Keep.askOnce(browser, app)
                        if (earlier != null) {
                            earlier.url = response.uri
                            earlier.referer = referer
                            earlier.incognito = incognito
                            PartsJobs.save(app, earlier)
                            browser.toast("Continuing $name")
                            PartsRunner.resumeAll(browser, app, earlier)
                        }
                    }
                    else -> close()
                }
            },
        )
    }

    private fun resumeLabel(job: PartsJob): String {
        if (!job.whole) return "Refresh download link and continue (${job.parts.count { it.done }} of ${job.count} parts done)"
        val have = job.parts.sumOf { if (it.done) it.length else Chunked.bytesDone(it.chunks, it.length) }
        return "Refresh download link (${have * 100 / job.total}% already saved)"
    }

    private fun startWhole(browser: Browser, app: Context, url: String, referer: String?, name: String, mime: String, size: Long, source: String, incognito: Boolean) {
        val job = PartsJob(System.currentTimeMillis().toString(36), url, referer, name, mime, size, size, source, whole = true, incognito = incognito)
        PartsJobs.add(app, job)
        browser.toast("Downloading $name")
        PartsRunner.resumeAll(browser, app, job)
    }

    private fun askPartSize(browser: Browser, app: Context, url: String, referer: String?, name: String, mime: String, size: Long, source: String, incognito: Boolean) {
        val rows = ArrayList<Choice>()
        for (gb in listOf(1L, 2L, 4L)) {
            val bytes = gb * PartPlan.GB
            if (bytes >= size) continue
            rows.add(Choice(gb.toString(), "$gb GB  \u2022  ${PartPlan.count(size, bytes)} parts" + if (gb == 4L) "  (fits a FAT32 USB drive)" else ""))
        }
        rows.add(Choice("custom", "Custom size"))
        PageAsks.show(
            Ask("Split into parts", "$name\n${sizeLabel(size)}. How big should each part be?", no = "Cancel", choices = rows) { yes, _, picked ->
                val pick = if (yes) picked.firstOrNull() else null
                when {
                    pick == null -> {}
                    pick == "custom" -> askCustom(browser, app, url, referer, name, mime, size, source, "", "GB", incognito)
                    else -> startParts(browser, app, url, referer, name, mime, size, source, (pick.toLongOrNull() ?: 2L) * PartPlan.GB, incognito)
                }
            },
        )
    }

    private fun askCustom(
        browser: Browser, app: Context, url: String, referer: String?, name: String, mime: String, size: Long, source: String,
        typed: String, unit: String, incognito: Boolean) {
        PageAsks.show(
            Ask("Custom part size", "Type a number and pick a unit.", "Split", "Cancel", input = typed, units = listOf("MB", "GB"), unit = unit) { ok, text, picked ->
                if (ok) {
                    val u = picked.firstOrNull() ?: "GB"
                    val bytes = PartPlan.bytes(text, u)
                    val again = { askCustom(browser, app, url, referer, name, mime, size, source, text, u, incognito) }
                    when {
                        bytes == null -> {
                            browser.toast("Type a number first")
                            again()
                        }
                        bytes < PartPlan.MIN_PART -> {
                            browser.toast("Parts must be at least 100 MB")
                            again()
                        }
                        bytes >= size -> {
                            browser.toast("That is as big as the whole file. Pick something smaller")
                            again()
                        }
                        else -> startParts(browser, app, url, referer, name, mime, size, source, bytes, incognito)
                    }
                }
            },
        )
    }

    private fun startParts(browser: Browser, app: Context, url: String, referer: String?, name: String, mime: String, size: Long, source: String, bytes: Long, incognito: Boolean) {
        val job = PartsJob(System.currentTimeMillis().toString(36), url, referer, name, mime, size, maxOf(bytes, PartPlan.smallest(size)), source, incognito = incognito)
        Keep.askOnce(browser, app)
        PartsJobs.add(app, job)
        browser.toast("Downloading ${job.count} parts")
        PartsRunner.resumeAll(browser, app, job)
    }

    private fun canRange(h: Map<String, String>?, url: String): Boolean =
        (url.startsWith("http://") || url.startsWith("https://")) && header(h, "accept-ranges")?.contains("bytes", ignoreCase = true) == true

    /** Many connections only when the site announced the size, says it takes ranges, and the file is big enough to win from it. */
    internal fun fastFor(app: Context, h: Map<String, String>?, url: String, referer: String?, total: Long, incognito: Boolean): Fast? {
        if (!Settings.fastDownloads(app) || total < Segmented.MIN_FILE) return null
        if (!canRange(h, url)) return null
        return Fast(url, referer, total, incognito)
    }

    private fun fastCopy(app: Context, first: InputStream, ch: FileChannel, t: Transfer, f: Fast): Long {
        t.open.add(first)
        val meter = Meter(t, f.total)
        val direct = Net.direct(app, f.referer, false, f.incognito)
        val open = { from: Long, to: Long -> Net.ranged(app, direct, f.url, f.referer, from, to, f.total, f.incognito) }
        Segmented(f.total, ch, connections(app), open, { meter.add(it); DownloadPrefs.pace.spent(it.toInt()) }, { t.cancelled }, { t.open.add(it) }).run(first)
        return f.total
    }

    /** An image from the long-press menu: fetched with the engine's own network stack (same cookies), then saved. */
    fun saveUrl(browser: Browser, app: Context, url: String) {
        browser.toast("Downloading image")
        GeckoWebExecutor(Gecko.runtime(app)).fetch(WebRequest.Builder(url).build()).then(
            object : GeckoResult.OnValueListener<WebResponse, Void> {
                override fun onValue(value: WebResponse?): GeckoResult<Void>? {
                    val body = value?.body
                    if (value == null || body == null || value.statusCode !in 200..299) {
                        browser.toast("Download failed")
                        return null
                    }
                    val name = fileName(value.headers, url)
                    val source = hostOf(url)
                    val transfer = Transfers.start(name, source, length(value.headers))
                    Thread { write(browser, app, name, mimeType(value.headers, name), body, source, transfer) }.start()
                    return null
                }
            },
            object : GeckoResult.OnExceptionListener<Void> {
                override fun onException(exception: Throwable): GeckoResult<Void>? {
                    browser.toast("Download failed")
                    return null
                }
            },
        )
    }

    internal fun hostOf(u: String): String = runCatching { Uri.parse(u).host }.getOrNull().orEmpty().removePrefix("www.")

    /** The size the site announced, or -1. A compressed answer announces the compressed size, which says nothing about the file. */
    internal fun length(h: Map<String, String>?): Long {
        val enc = header(h, "content-encoding")?.trim()?.lowercase().orEmpty()
        if (enc.isNotEmpty() && enc != "identity") return -1L
        return header(h, "content-length")?.trim()?.toLongOrNull()?.takeIf { it > 0 } ?: -1L
    }

    internal fun write(browser: Browser, app: Context, name: String, mime: String, body: InputStream, source: String, transfer: Transfer, fast: Fast? = null, again: (() -> InputStream?)? = null) {
        var source0 = body
        var tried = 0
        while (true) try {
            source0.use { input ->
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val res = app.contentResolver
                    val uri = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("no place to save")
                    try {
                        val size = if (fast != null) {
                            // Pieces arrive in any order, so this needs a file that can be written anywhere, not a stream.
                            val pfd = res.openFileDescriptor(uri, "rw") ?: throw IllegalStateException("no place to save")
                            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { os -> fastCopy(app, input, os.channel, transfer, fast) }
                        } else {
                            res.openOutputStream(uri)!!.use { out -> Transfers.pump(transfer, input, out) }
                        }
                        res.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                        // The phone may have renamed it ("name (1).pdf") if there already was one.
                        val shown = res.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
                        DownloadLog.add(app, shown, mime, size, uri.toString(), source)
                        Transfers.finish(transfer, size)
                    } catch (e: Exception) {
                        res.delete(uri, null, null)
                        throw e
                    }
                } else {
                    val dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IllegalStateException("no folder")
                    val f = File(dir, name)
                    try {
                        val size = if (fast != null) {
                            java.io.RandomAccessFile(f, "rw").use { raf -> fastCopy(app, input, raf.channel, transfer, fast) }
                        } else {
                            f.outputStream().use { out -> Transfers.pump(transfer, input, out) }
                        }
                        DownloadLog.add(app, name, mime, size, Uri.fromFile(f).toString(), source)
                        Transfers.finish(transfer, size)
                    } catch (e: Exception) {
                        f.delete()
                        throw e
                    }
                }
            }
            return
        } catch (e: Exception) {
            // "Restart links that can't resume": ask for the file again and write it from the start.
            if (!transfer.cancelled && again != null && DownloadPrefs.restart(app) && DownloadPrefs.mayRetry(app, ++tried)) {
                DownloadPrefs.pause(app) { transfer.cancelled }
                val next = if (transfer.cancelled) null else runCatching { again() }.getOrNull()
                if (next != null) {
                    source0 = next
                    continue
                }
            }
            Transfers.fail(transfer, if (transfer.cancelled) "" else why(browser, app, name, e, transfer.done))
            if (transfer.cancelled) browser.toast("Download canceled")
            return
        }
    }

    /** The short reason for a failed row. The full story (where it stopped, whether the app was away) goes to Settings > About > Recent stops. */
    private fun why(browser: Browser, app: Context, name: String, e: Throwable, done: Long): String {
        val msg = e.message.orEmpty().ifBlank { e.javaClass.simpleName }
        CrashLog.event(app, "download ${name.take(40)} stopped at ${done / 1000} KB, ${if (browser.foreground) "app on screen" else "app in background"}: ${e.javaClass.simpleName}: ${msg.take(120)}")
        return msg.take(120)
    }

    internal fun header(h: Map<String, String>?, key: String): String? = h?.entries?.firstOrNull { it.key.equals(key, true) }?.value

    private fun fileName(h: Map<String, String>?, uri: String): String {
        val cd = header(h, "content-disposition").orEmpty()
        var n: String? = Regex("filename\\*=(?:UTF-8|utf-8)''([^;]+)").find(cd)?.groupValues?.get(1)
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        if (n == null) n = Regex("filename=\"?([^\";]+)\"?").find(cd)?.groupValues?.get(1)
        if (n.isNullOrBlank()) n = Uri.parse(uri).lastPathSegment
        val clean = (n ?: "download").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().trimStart('.')
        return clean.ifEmpty { "download" }.take(120)
    }

    private fun mimeType(h: Map<String, String>?, name: String): String {
        val ct = header(h, "content-type")?.substringBefore(';')?.trim().orEmpty()
        if (ct.isNotEmpty() && ct != "application/octet-stream") return ct
        return URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"
    }
}
