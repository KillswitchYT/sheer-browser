package com.killswitch.sheer

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast

/**
 * Saving your data as files in Downloads: history, bookmarks, saved logins, saved addresses, or all of them in one ZIP.
 *
 * One door, [run]: it refuses on a phone with no screen lock (never "just do it"), asks for fingerprint, face, PIN or pattern, and only then reads
 * and writes anything. The files are NOT encrypted. Payment cards are never exported, and logins kept in Bitwarden are not Sheer's to export.
 */
object DataExport {
    enum class Kind(val label: String) {
        HISTORY("history"), BOOKMARKS("bookmarks"), LOGINS("saved logins"), ADDRESSES("saved addresses"), SETTINGS("settings"), EVERYTHING("data"),
    }

    private val main = Handler(Looper.getMainLooper())

    private fun toast(c: Context, text: String) { main.post { Toast.makeText(c, text, Toast.LENGTH_LONG).show() } }

    fun run(c: Context, kind: Kind) {
        val app = c.applicationContext
        if (Build.VERSION.SDK_INT < 29) { toast(app, "You need Android 10 or newer to export"); return }
        if (!PrivateLock.available(app)) {
            toast(app, "Set up a PIN, pattern or fingerprint in Android settings first. Sheer won't export without a screen lock.")
            return
        }
        PrivateLock.confirmFront("Export your " + kind.label) { ok -> if (ok) write(app, kind) }
    }

    private class Part(val name: String, val mime: String, val bytes: ByteArray, val rows: Int)

    private fun history(app: Context, date: String): Part? {
        val rows = History.query(app, "", Int.MAX_VALUE).map { DataExportFormat.HistoryRow(it.url, it.title, it.last, it.count) }
        return if (rows.isEmpty()) null else Part(DataExportFormat.fileName("history", date, "csv"), "text/csv", DataExportFormat.historyCsv(rows).toByteArray(Charsets.UTF_8), rows.size)
    }

    private fun bookmarks(app: Context, date: String): Part? {
        val names = Bookmarks.folders(app).associate { it.id to it.name }
        val rows = Bookmarks.query(app, "", Int.MAX_VALUE).map { DataExportFormat.BookmarkRow(it.url, it.title, it.added, names[it.folder].orEmpty()) }
        return if (rows.isEmpty()) null else Part(DataExportFormat.fileName("bookmarks", date, "html"), "text/html", DataExportFormat.bookmarksHtml(rows).toByteArray(Charsets.UTF_8), rows.size)
    }

    private fun logins(date: String): Part? {
        val entries = LocalLogins.all().map { LoginCsv.Entry(it.origin, it.username, it.password, it.id, it.created, it.used) }
        return if (entries.isEmpty()) null else Part(DataExportFormat.fileName("logins", date, "csv"), "text/csv", LoginCsv.build(entries).toByteArray(Charsets.UTF_8), entries.size)
    }

    private fun addresses(date: String): Part? {
        val rows = Autofill.allAddresses()
        return if (rows.isEmpty()) null else Part(DataExportFormat.fileName("addresses", date, "csv"), "text/csv", DataExportFormat.addressesCsv(rows).toByteArray(Charsets.UTF_8), rows.size)
    }

    private fun settings(app: Context, date: String): Part? {
        val (ints, strs) = Settings.exportable(app)
        if (ints.isEmpty() && strs.isEmpty()) return null
        return Part(DataExportFormat.fileName("settings", date, "json"), "application/json", SettingsCodec.encode(ints, strs).toByteArray(Charsets.UTF_8), ints.size + strs.size)
    }

    /** Reads and writes in the background. Only called after the person was confirmed. */
    private fun write(app: Context, kind: Kind) {
        Thread {
            try {
                val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                val parts = when (kind) {
                    Kind.HISTORY -> listOfNotNull(history(app, date))
                    Kind.BOOKMARKS -> listOfNotNull(bookmarks(app, date))
                    Kind.LOGINS -> listOfNotNull(logins(date))
                    Kind.ADDRESSES -> listOfNotNull(addresses(date))
                    Kind.SETTINGS -> listOfNotNull(settings(app, date))
                    Kind.EVERYTHING -> listOfNotNull(history(app, date), bookmarks(app, date), logins(date), addresses(date), settings(app, date))
                }
                if (parts.isEmpty()) { toast(app, "Nothing to export"); return@Thread }
                val out = if (kind == Kind.EVERYTHING) {
                    Part(DataExportFormat.fileName("export", date, "zip"), "application/zip", DataExportFormat.zip(parts.map { it.name to it.bytes }), parts.sumOf { it.rows })
                } else {
                    parts[0]
                }
                if (save(app, out)) toast(app, "Saved to Downloads as \"${out.name}\". It isn't encrypted, so delete it when you're done.") else toast(app, "Couldn't create the file")
            } catch (e: Throwable) {
                toast(app, "Couldn't write the file")
            }
        }.start()
    }

    private fun save(app: Context, p: Part): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, p.name)
            put(MediaStore.MediaColumns.MIME_TYPE, p.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val res = app.contentResolver
        val uri = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        res.openOutputStream(uri)?.use { it.write(p.bytes) } ?: return false
        res.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return true
    }
}
