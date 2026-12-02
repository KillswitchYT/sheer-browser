package com.killswitch.sheer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.killswitch.sheer.ui.Ask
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
    class Fast(val url: String, val referer: String?, val total: Long)

    private const val CONNECTIONS = 8

    /** A link or button on a page that sends a file. Asks first (unless switched off), because the site already started sending. */
    fun save(browser: Browser, app: Context, response: WebResponse, referer: String? = null) {
        val body = response.body
        if (body == null) {
            browser.toast("Nothing to download")
            return
        }
        val name = fileName(response.headers, response.uri)
        val source = hostOf(response.uri)
        val size = length(response.headers)
        val mime = mimeType(response.headers, name)
        val fast = fastFor(app, response.headers, response.uri, referer, size)
        val go = {
            browser.toast("Downloading $name")
            val transfer = Transfers.start(name, source, size)
            Thread { write(browser, app, name, mime, body, source, transfer, fast) }.start()
        }
        if (!Settings.askDownload(app)) {
            go()
            return
        }
        val what = (if (size > 0) sizeLabel(size) + " from " else "From ") + source
        PageAsks.show(
            Ask("Download this file?", "$name\n$what", "Download", "Cancel") { yes, _, _ ->
                if (yes) go() else Thread { runCatching { body.close() } }.start()
            },
        )
    }

    /** Many connections only when the site announced the size, says it takes ranges, and the file is big enough to win from it. */
    internal fun fastFor(app: Context, h: Map<String, String>?, url: String, referer: String?, total: Long): Fast? {
        if (!Settings.fastDownloads(app) || total < Segmented.MIN_FILE) return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        if (header(h, "accept-ranges")?.contains("bytes", ignoreCase = true) != true) return null
        return Fast(url, referer, total)
    }

    private fun fastCopy(app: Context, first: InputStream, ch: FileChannel, t: Transfer, f: Fast): Long {
        t.open.add(first)
        val meter = Meter(t, f.total)
        val open = { from: Long, to: Long ->
            val r = Net.fetch(app, f.url, f.referer, "bytes=$from-$to")
            RangeAnswer(r.statusCode, header(r.headers, "content-range"), r.body)
        }
        Segmented(f.total, ch, CONNECTIONS, open, { meter.add(it) }, { t.cancelled }, { t.open.add(it) }).run(first)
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

    internal fun write(browser: Browser, app: Context, name: String, mime: String, body: InputStream, source: String, transfer: Transfer, fast: Fast? = null) {
        try {
            body.use { input ->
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
            browser.toast("Saved to Downloads: $name")
        } catch (e: Exception) {
            Transfers.fail(transfer)
            browser.toast(if (transfer.cancelled) "Download canceled" else "Download failed")
        }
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
