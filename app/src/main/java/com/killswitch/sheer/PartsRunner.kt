package com.killswitch.sheer

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.StatFs
import android.provider.BaseColumns
import android.provider.MediaStore
import com.killswitch.sheer.ui.sizeLabel
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Runs the parts of a [PartsJob]. Every part is its own download with its own pause and resume (in [Chunked] pieces, so pausing keeps
 * what is finished). The parts that are not paused go one after another; the person can start or pause any part at any time. Files
 * go into Downloads/<name> parts/ and are hidden until a part is whole and checked. When the phone is nearly full a part waits, so
 * finished parts can be moved to a USB drive, and it carries on by itself.
 */
object PartsRunner {
    /** Room to keep free besides the rest of the part being written. */
    private const val RESERVE = 300_000_000L

    private val lastSave = ConcurrentHashMap<String, Long>()

    /** Starts everything that is not finished, one part after another. Clears failures. */
    fun resumeAll(browser: Browser, app: Context, job: PartsJob) {
        job.halted = false
        for (p in job.parts) if (!p.done) {
            p.paused = false
            clearFailure(p)
        }
        advance(browser, app, job)
    }

    fun pauseAll(app: Context, job: PartsJob) {
        for (p in job.parts) if (!p.done) pause(app, p)
    }

    fun pause(app: Context, p: PartRun) {
        if (p.done) return
        p.job.halted = true
        p.paused = true
        if (p.active.get()) {
            p.phase = PartRun.PAUSING
            stopRun(p)
        } else {
            clearFailure(p)
            PartsJobs.save(app, p.job)
        }
    }

    /** Starts this part now, even when another one is running. */
    fun resume(browser: Browser, app: Context, p: PartRun) {
        if (p.done || p.active.get()) return
        p.job.halted = false
        p.paused = false
        clearFailure(p)
        start(browser, app, p)
    }

    /** Throws the whole download away: stops its parts and deletes the half-written ones. Finished parts stay in Downloads. */
    fun remove(app: Context, job: PartsJob) {
        job.removed = true
        for (p in job.parts) if (p.active.get()) stopRun(p) else dropPartial(app, p)
        PartsJobs.forget(app, job)
    }

    private fun clearFailure(p: PartRun) {
        if (p.phase == PartRun.FAILED) {
            p.phase = PartRun.IDLE
            p.note = ""
        }
    }

    private fun stopRun(p: PartRun) {
        p.stop = true
        // Closing the streams wakes a read that is waiting on a slow site.
        p.open.forEach { runCatching { it.close() } }
    }

    private fun dropPartial(app: Context, p: PartRun) {
        p.uri?.let { runCatching { app.contentResolver.delete(Uri.parse(it), null, null) } }
        p.uri = null
    }

    private fun advance(browser: Browser, app: Context, job: PartsJob) {
        if (job.removed || job.halted || job.parts.any { it.active.get() || it.phase == PartRun.FAILED }) return
        job.parts.firstOrNull { !it.done && !it.paused }?.let { start(browser, app, it) }
    }

    private fun start(browser: Browser, app: Context, p: PartRun) {
        if (p.job.removed || !p.active.compareAndSet(false, true)) return
        p.stop = false
        p.phase = PartRun.RUNNING
        Keep.ensure()
        Thread { runPart(browser, app, p) }.start()
    }

    private fun folder(job: PartsJob) =
        if (job.whole) "${Environment.DIRECTORY_DOWNLOADS}/" else "${Environment.DIRECTORY_DOWNLOADS}/${job.name} parts/"

    private fun runPart(browser: Browser, app: Context, p: PartRun) {
        val job = p.job
        try {
            p.note = ""
            waitForSpace(app, p)
            DownloadPrefs.hold(app) { p.stop }
            if (!DownloadPrefs.turns.enter({ DownloadPrefs.atOnce(app) }, { p.stop }) { p.note = "Waiting for its turn" }) throw IOException("cancelled")
            try {
                var tried = 0
                while (true) {
                    try {
                        p.note = ""
                        p.phase = PartRun.RUNNING
                        download(app, p)
                        break
                    } catch (e: Exception) {
                        if (p.stop || job.removed || hopeless(e.message.orEmpty()) || !DownloadPrefs.mayRetry(app, ++tried)) throw e
                        p.note = "Retrying"
                        p.speed = 0
                        DownloadPrefs.pause(app) { p.stop }
                        if (p.stop) throw e
                    }
                }
            } finally {
                DownloadPrefs.turns.leave()
            }
            p.phase = PartRun.CHECKING
            seal(app, p)
            p.bytes = p.length
        } catch (e: Exception) {
            p.bytes = Chunked.bytesDone(p.chunks, p.length)
            if (p.stop || job.removed) {
                p.phase = PartRun.IDLE
            } else {
                p.phase = PartRun.FAILED
                p.note = reason(e)
                CrashLog.event(app, "part ${p.name.take(40)} stopped at ${p.bytes / 1000} KB, ${if (browser.foreground) "app on screen" else "app in background"}: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
                browser.toast("${p.name} stopped: ${p.note}")
            }
        } finally {
            p.speed = 0
            p.open.clear()
            p.active.set(false)
            if (job.removed) dropPartial(app, p) else PartsJobs.save(app, job)
        }
        if (job.removed || !p.done) return
        if (job.finished) completed(browser, app, job) else advance(browser, app, job)
    }

    private fun reason(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            Regex("HTTP (401|403|404|410)").containsMatchIn(m) ->
                "the link no longer works (it may have expired). Tap Refresh link, start the download again on the page and choose Refresh download link"
            m.contains("in parts") -> m
            m.isEmpty() -> "the connection broke (${e.javaClass.simpleName})"
            else -> m
        }
    }

    /** Pauses while the phone has too little room for the rest of this part. The person moves finished parts away and it goes on. */
    private fun waitForSpace(app: Context, p: PartRun) {
        val where = (app.getExternalFilesDir(null) ?: app.filesDir).path
        val need = p.length - Chunked.bytesDone(p.chunks, p.length) + RESERVE
        while (StatFs(where).availableBytes < need) {
            if (p.stop) throw IOException("cancelled")
            p.phase = PartRun.WAITING
            Thread.sleep(3000)
        }
    }

    private fun download(app: Context, p: PartRun) {
        val job = p.job
        val res = app.contentResolver
        val existing = p.uri?.let { u -> try { res.openFileDescriptor(Uri.parse(u), "rw") } catch (e: Exception) { null } }
        val fd: ParcelFileDescriptor = existing ?: fresh(app, p)
        p.bytes = Chunked.bytesDone(p.chunks, p.length)
        val rate = Rate(p, p.bytes)
        val connections = if (Settings.fastDownloads(app)) Downloads.connections(app) else 1
        val direct = Net.direct(app, job.referer, false, job.incognito)
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use { os ->
            Chunked(
                p.length, os.channel, connections, p.chunks,
                { from, to ->
                    if (connections > 1) Net.ranged(app, direct, job.url, job.referer, from, to, job.total, job.incognito)
                    else {
                        // "Fast downloads" off: one stream through the engine, as before.
                        val r = Net.fetch(app, job.url, job.referer, "bytes=$from-$to", incognito = job.incognito)
                        RangeAnswer(r.statusCode, Downloads.header(r.headers, "content-range"), r.body)
                    }
                }, { rate.add(it); DownloadPrefs.pace.spent(it.toInt()) }, { saveSoon(app, job) }, { p.stop }, { p.open.add(it) },
                p.index * job.partSize,
            ).run()
        }
    }

    /** A new hidden file for the part (the old half one is gone, or there never was one). The part starts from zero. */
    private fun fresh(app: Context, p: PartRun): ParcelFileDescriptor {
        val res = app.contentResolver
        synchronized(p.chunks) { p.chunks.clear() }
        // A whole file shares Downloads with everything else: never wipe a finished file of the same name, let Android rename the new one.
        if (!p.job.whole) clear(res, folder(p.job), p.name)
        val uri = res.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, p.name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (p.job.whole) p.job.mime else "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder(p.job))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                // A paused part may sit for days; Android would drop a hidden file after a week.
                put(MediaStore.MediaColumns.DATE_EXPIRES, (System.currentTimeMillis() + 60L * 24 * 3600 * 1000) / 1000)
            },
        ) ?: throw IOException("no place to save")
        p.uri = uri.toString()
        PartsJobs.save(app, p.job)
        return res.openFileDescriptor(uri, "rw") ?: throw IOException("no place to save")
    }

    /** All chunks are in: check the whole part, then show the file. */
    private fun seal(app: Context, p: PartRun) {
        val res = app.contentResolver
        val uri = Uri.parse(p.uri ?: throw IOException("the part file is gone"))
        val hash = if (p.job.whole) PartRun.UNHASHED
        else res.openInputStream(uri)?.use { Sha.of(it, { p.stop }) } ?: throw IOException("could not read the part back")
        res.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        if (p.job.whole) p.sealedUri = uri.toString()
        p.hash = hash
        p.uri = null
        synchronized(p.chunks) { p.chunks.clear() }
    }

    private fun completed(browser: Browser, app: Context, job: PartsJob) {
        synchronized(job) {
            if (job.removed) return
            job.removed = true
        }
        if (job.whole) {
            finishWhole(browser, app, job)
        } else {
            writeInfo(app, job)
            browser.toast("All ${job.count} parts are in Downloads, folder \"${job.name} parts\"")
        }
        PartsJobs.forget(app, job)
    }

    /** The file is whole and visible: list it in the Downloads tab like any other download. */
    private fun finishWhole(browser: Browser, app: Context, job: PartsJob) {
        val uri = job.parts[0].sealedUri.orEmpty()
        // Android renames a file whose name is taken, so ask what it is called now.
        val shown = runCatching {
            app.contentResolver.query(Uri.parse(uri), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: job.name
        DownloadLog.add(app, shown, job.mime, job.total, uri, job.source)
        browser.toast("Saved to Downloads: $shown")
    }

    private fun saveSoon(app: Context, job: PartsJob) {
        val now = SystemClock.elapsedRealtime()
        if (now - (lastSave[job.id] ?: 0L) < 3000) return
        lastSave[job.id] = now
        PartsJobs.save(app, job)
    }

    /** Bytes and speed of the running part, for its row. */
    private class Rate(private val p: PartRun, start: Long) {
        private val sum = AtomicLong(start)
        private val mark = AtomicLong(SystemClock.elapsedRealtime())
        @Volatile private var markBytes = start
        @Volatile private var smooth = 0L

        fun add(n: Long) {
            val s = sum.addAndGet(n)
            val now = SystemClock.elapsedRealtime()
            val m = mark.get()
            if (now - m < 250 || !mark.compareAndSet(m, now)) return
            val rate = (s - markBytes) * 1000 / (now - m)
            smooth = if (smooth == 0L) rate else (smooth * 6 + rate * 4) / 10
            markBytes = s
            p.bytes = minOf(s, p.length)
            p.speed = smooth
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
        val m = PartsManifest(job.name, job.total, job.partSize, job.parts.map { it.hash.orEmpty() })
        put(app, dir, PartsManifest.fileName(job.name), m.text())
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
