package com.killswitch.sheer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.BitwardenAsks
import com.killswitch.sheer.ui.PageAsks
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Moving data from Firefox. Firefox for Android keeps its data private and has no export, so the route is files made on a PC where Firefox
 * Sync has brought everything over: a bookmarks HTML file, the places.sqlite database (bookmarks and history), and a logins CSV (which goes to
 * Bitwarden, never to Sheer). Cookies, open tabs and extensions do not move.
 */
object Importer {
    private const val TAG = "SheerImport"
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "import-io").also { it.isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    internal fun say(title: String, message: String) { main.post { PageAsks.show(Ask(title, message) { _, _, _ -> }) } }

    internal fun work(what: String, block: () -> Unit) {
        io.execute {
            try { block() } catch (t: Throwable) {
                Log.w(TAG, "$what failed", t)
                say("The import did not work", t.message ?: t.javaClass.simpleName)
            }
        }
    }

    internal fun pick(browser: Browser, then: (Uri) -> Unit) {
        val p = browser.filePicker
        if (p == null) { say("Cannot open files", "The file picker is not ready. Try again in a moment."); return }
        p(arrayOf("*/*"), false) { uris -> uris.firstOrNull()?.let(then) }
    }

    private fun readBytes(c: Context, uri: Uri): ByteArray =
        c.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("Could not open that file")

    fun bookmarksHtml(c: Context, browser: Browser) {
        val ctx = c.applicationContext
        pick(browser) { uri ->
            work("bookmarks html") {
                val marks = FirefoxImport.bookmarksHtml(String(readBytes(ctx, uri), Charsets.UTF_8), System.currentTimeMillis())
                if (marks.isEmpty()) { say("No bookmarks found", "That does not look like Firefox's bookmarks file. In Firefox on the PC: Bookmarks, Manage bookmarks, Import and Backup, Export Bookmarks to HTML."); return@work }
                val list = marks.map { Bookmarks.Mark(it.url, it.title, it.addedMs) }
                Bookmarks.addAll(ctx, list) { n -> say("Bookmarks imported", "$n new bookmarks added" + (if (n < list.size) ", ${list.size - n} were already here" else "") + ". Sheer keeps bookmarks in one list, so folders are not kept.") }
            }
        }
    }

    /** Bookmarks and history from Firefox's places.sqlite (close Firefox on the PC first so the file is complete). */
    fun places(c: Context, browser: Browser) {
        val ctx = c.applicationContext
        pick(browser) { uri ->
            work("places.sqlite") {
                val copy = File(ctx.cacheDir, "places-import.sqlite")
                val marks = ArrayList<Bookmarks.Mark>()
                val visits = ArrayList<History.Visit>()
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { inp -> copy.outputStream().use { out -> inp.copyTo(out) } } ?: throw IOException("Could not open that file")
                    val db = try { SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY) } catch (e: Exception) { throw IOException("That is not a Firefox places.sqlite file") }
                    db.use { d ->
                        try {
                            d.rawQuery("SELECT p.url, b.title, b.dateAdded FROM moz_bookmarks b JOIN moz_places p ON p.id = b.fk WHERE b.type = 1 AND (p.url LIKE 'http://%' OR p.url LIKE 'https://%')", null).use { q ->
                                val seen = HashSet<String>()
                                while (q.moveToNext()) {
                                    val url = q.getString(0) ?: continue
                                    if (seen.add(url)) marks.add(Bookmarks.Mark(url, q.getString(1) ?: "", (q.getLong(2) / 1000).takeIf { it > 0 } ?: System.currentTimeMillis()))
                                }
                            }
                            d.rawQuery("SELECT url, title, last_visit_date, visit_count FROM moz_places WHERE visit_count > 0 AND last_visit_date IS NOT NULL AND (url LIKE 'http://%' OR url LIKE 'https://%') ORDER BY last_visit_date DESC LIMIT 30000", null).use { q ->
                                while (q.moveToNext()) {
                                    val url = q.getString(0) ?: continue
                                    visits.add(History.Visit(url, q.getString(1) ?: "", q.getLong(2) / 1000, q.getInt(3)))
                                }
                            }
                        } catch (e: android.database.sqlite.SQLiteException) { throw IOException("That file has no Firefox bookmarks or history tables") }
                    }
                } finally {
                    copy.delete(); File(copy.path + "-wal").delete(); File(copy.path + "-shm").delete(); File(copy.path + "-journal").delete()
                }
                if (marks.isEmpty() && visits.isEmpty()) { say("Nothing found", "The file had no bookmarks and no history. If you copied it while Firefox was open, close Firefox on the PC and copy it again."); return@work }
                Bookmarks.addAll(ctx, marks) { nb ->
                    History.addAll(ctx, visits) { nh ->
                        say("Imported from Firefox", "$nb new bookmarks (of ${marks.size}) and $nh pages of history (of ${visits.size}). Anything already here was left alone.")
                    }
                }
            }
        }
    }

    /** A logins CSV from Firefox goes to the Bitwarden vault. Sheer itself never stores passwords. */
    fun passwords(c: Context, browser: Browser) {
        val ctx = c.applicationContext
        if (!Bitwarden.hasAccount()) { say("No Bitwarden account", "Add your Bitwarden account in Settings, Passwords first. Imported passwords go into your vault."); return }
        if (!Bitwarden.unlocked()) { BitwardenAsks.unlock(ctx, "Unlock Bitwarden to import") { ok -> if (ok) passwords(ctx, browser) }; return }
        pick(browser) { uri ->
            work("logins csv") {
                val list = FirefoxImport.logins(String(readBytes(ctx, uri), Charsets.UTF_8))
                if (list == null) { say("Not a logins file", "That file has no url, username and password columns. In Firefox on the PC: Passwords (about:logins), the three dots, Export logins."); return@work }
                if (list.isEmpty()) { say("Nothing to import", "The file has no logins with a web address and a password."); return@work }
                main.post {
                    PageAsks.show(
                        Ask("Import ${list.size} logins?", "They go into your Bitwarden vault. Ones already there are skipped. The file holds your passwords as plain text: delete it from your phone and PC afterwards.", "Import", "Cancel") { yes, _, _ ->
                            if (yes) Bitwarden.importLogins(ctx, list) { added, skipped, failed, problem ->
                                say(
                                    "Logins imported",
                                    "$added added to Bitwarden" + (if (skipped > 0) ", $skipped were already there" else "") + (if (failed > 0) ", $failed could not be added" else "") + "." +
                                        (if (problem != null) "\n\nStopped early: $problem\nRun it again, what is already in the vault is skipped." else "") + "\n\nDelete the CSV file now.",
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}
