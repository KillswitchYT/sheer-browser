package com.killswitch.sheer

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.BaseColumns
import android.provider.MediaStore
import com.killswitch.sheer.ui.sizeLabel
import java.io.IOException
import java.io.InputStream

/**
 * Saves a big file as numbered parts, one part at a time (name.zip.001, .002 ...), each fetched with Range requests (several
 * connections at once, like any big download) into Downloads/<name> parts/. It never needs room for the whole file: when the phone is
 * nearly full it waits, so the person can move the finished parts to a USB drive, and it carries on by itself.
 */
object PartsDownload {
    /** Room to keep free besides the part being written. */
    private const val RESERVE = 300_000_000L

    fun start(browser: Browser, app: Context, job: PartsJob) {
        if (!PartsJobs.mark(job.id)) return
        PartsJobs.changed()
        val t = Transfers.start(job.name, job.source, job.total)
        Thread { run(browser, app, job, t) }.start()
    }

    private fun folder(job: PartsJob) = "${Environment.DIRECTORY_DOWNLOADS}/${job.name} parts/"

    private fun run(browser: Browser, app: Context, job: PartsJob, t: Transfer) {
        try {
            var before = 0L
            for (i in 0 until job.hashes.size) before += PartPlan.length(i, job.total, job.partSize)
            for (i in job.hashes.size until job.count) {
                val len = PartPlan.length(i, job.total, job.partSize)
                waitForSpace(app, t, len, before)
                job.hashes.add(onePart(app, job, t, i, len, before))
                PartsJobs.save(app, job)
                before += len
            }
            writeInfo(app, job)
            PartsJobs.remove(app, job.id)
            Transfers.finish(t, job.total)
            browser.toast("All ${job.count} parts are in Downloads, folder \"${job.name} parts\"")
        } catch (e: Exception) {
            if (!t.cancelled) {
                val why = "stopped at part ${job.hashes.size + 1} of ${job.count}: ${reason(e)}"
                browser.toast("Download $why")
                Transfers.fail(t, why)
            } else {
                Transfers.fail(t)
            }
        } finally {
            PartsJobs.unmark(job.id)
        }
    }

    private fun reason(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            Regex("HTTP (401|403|404|410)").containsMatchIn(m) -> "the link no longer works (it may have expired). Start the download again from the page and choose to continue it"
            m.contains("in parts") -> m
            m.isEmpty() -> "the connection broke. Resume it from the list"
            else -> "$m. Resume it from the list"
        }
    }

    /** Pauses while the phone has too little room for the next part. The person moves finished parts away and it goes on. */
    private fun waitForSpace(app: Context, t: Transfer, need: Long, before: Long) {
        val where = (app.getExternalFilesDir(null) ?: app.filesDir).path
        var told = false
        while (StatFs(where).availableBytes < need + RESERVE) {
            if (t.cancelled) throw IOException("cancelled")
            if (!told) {
                told = true
                Transfers.progress(t, -1f, "Waiting for space. Move finished parts to your USB drive", before, 0)
            }
            Thread.sleep(3000)
        }
    }

    private fun ranged(app: Context, job: PartsJob, from: Long, to: Long): RangeAnswer {
        val r = Net.fetch(app, job.url, job.referer, "bytes=$from-$to")
        return RangeAnswer(r.statusCode, Downloads.header(r.headers, "content-range"), r.body)
    }

    /** The first request of a part, tried a few times, because a part is worth a gigabyte or two of progress. */
    private fun openFirst(app: Context, job: PartsJob, from: Long, len: Long, t: Transfer): InputStream {
        var last: IOException? = null
        for (attempt in 1..3) {
            if (t.cancelled) throw IOException("cancelled")
            try {
                val a = ranged(app, job, from, from + len - 1)
                val b = a.body
                if (a.status == 206 && b != null && Segmented.startsAt(a.contentRange, from)) return b
                b?.close()
                if (a.status == 200 || a.status == 206) throw IOException("this site does not let a file be fetched in parts")
                last = IOException("HTTP ${a.status}")
                if (a.status in 400..499 && a.status != 408 && a.status != 429) break
            } catch (e: IOException) {
                last = e
                if (e.message?.contains("in parts") == true) break
            }
            Thread.sleep(500L * attempt)
        }
        throw last ?: IOException("could not connect")
    }

    private fun onePart(app: Context, job: PartsJob, t: Transfer, i: Int, len: Long, before: Long): String {
        val res = app.contentResolver
        val dir = folder(job)
        val name = PartPlan.name(job.name, i, job.count)
        clear(res, dir, name)
        val uri = res.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            },
        ) ?: throw IOException("no place to save")
        try {
            val label = "Part ${i + 1} of ${job.count}"
            Transfers.progress(t, -1f, label, before, 0)
            val start = i * job.partSize
            val first = openFirst(app, job, start, len, t)
            t.open.add(first)
            val meter = Meter(t, len, before, label)
            val open = { from: Long, to: Long -> ranged(app, job, from, to) }
            val pfd = res.openFileDescriptor(uri, "rw") ?: throw IOException("no place to save")
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { os ->
                val connections = if (Settings.fastDownloads(app)) Downloads.CONNECTIONS else 1
                Segmented(len, os.channel, connections, open, { meter.add(it) }, { t.cancelled }, { t.open.add(it) }, start).run(first)
            }
            Transfers.progress(t, -1f, "Checking part ${i + 1}", before + len, 0)
            val hash = res.openInputStream(uri)?.use { Sha.of(it, { t.cancelled }) } ?: throw IOException("could not read the part back")
            res.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return hash
        } catch (e: Exception) {
            runCatching { res.delete(uri, null, null) }
            throw e
        }
    }

    /** Removes a file of this name from the folder, hidden half-written ones included, so the part keeps its exact number in its name. */
    private fun clear(res: ContentResolver, dir: String, name: String) {
        try {
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(dir, name))
                if (Build.VERSION.SDK_INT >= 30) putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            val ids = ArrayList<Long>()
            res.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(BaseColumns._ID), args, null)?.use { c ->
                while (c.moveToNext()) ids.add(c.getLong(0))
            }
            ids.forEach { res.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, it), null, null) }
        } catch (e: Exception) {
        }
    }

    private fun writeInfo(app: Context, job: PartsJob) {
        val dir = folder(job)
        put(app, dir, PartsManifest.fileName(job.name), PartsManifest(job.name, job.total, job.partSize, job.hashes).text())
        put(app, dir, "HOW TO JOIN.txt", howTo(job), "text/plain")
    }

    private fun put(app: Context, dir: String, name: String, text: String, mime: String = "application/octet-stream") {
        val res = app.contentResolver
        clear(res, dir, name)
        val uri = res.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
            },
        ) ?: return
        res.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
    }

    private fun howTo(job: PartsJob): String {
        val first = PartPlan.name(job.name, 0, job.count)
        return """
            ${job.name} was saved as ${job.count} parts of up to ${sizeLabel(job.partSize)} each (${job.total} bytes in all).

            Keep all the parts together in one folder, with the ${PartsManifest.fileName(job.name)} file next to them.
            That file holds a SHA-256 for every part, so a part that got damaged while copying is caught.

            Join on the phone: Sheer > Downloads > Join parts, then pick the folder that holds the parts.

            Join on Windows: open 7-Zip File Manager, click $first, then File > Combine files.
            (A zip, 7z or rar can also be opened straight from $first with 7-Zip.)

            Join on Linux or macOS, in the folder with the parts:
              cat "${job.name}".0* > "${job.name}"

            The joined file is the same as the original, byte for byte.
        """.trimIndent()
    }
}
