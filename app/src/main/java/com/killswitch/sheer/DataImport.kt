package com.killswitch.sheer

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.Choice
import com.killswitch.sheer.ui.PageAsks
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Bringing data in from a file: a Sheer export (the ZIP, or any one file from it) or a bookmarks or logins file from another browser.
 *
 * The person picks the file, sees what is in it with counts, and picks what to bring in (nothing is ticked at the start). Then the screen lock is
 * asked, every time, and only then is anything written. A phone with no screen lock gets no imports at all, because an import can add logins and
 * change settings. The file is untrusted: see [ImportPack] and [SettingsCodec] for the checks. Anything already here is left alone.
 */
object DataImport {
    private val main = Handler(Looper.getMainLooper())

    fun start(c: Context, browser: Browser) {
        val app = c.applicationContext
        if (!PrivateLock.available(app)) {
            Importer.say("Set a screen lock first", "Importing is refused on a phone with no PIN, pattern or fingerprint, because an import can add logins and change settings.")
            return
        }
        Importer.pick(browser) { uri ->
            Importer.work("import") {
                val bytes = app.contentResolver.openInputStream(uri)?.use { readCapped(it) } ?: throw IOException("Could not open that file")
                val pack = ImportPack.read(uri.lastPathSegment.orEmpty(), bytes)
                if (pack == null) {
                    Importer.say("Nothing to import", "Sheer found no history, bookmarks, logins, addresses or settings in that file. Pick a ZIP from Export everything, or one of its files.")
                    return@work
                }
                val rows = ArrayList<Choice>()
                pack.history?.let { rows.add(Choice("history", "History, ${it.size} pages")) }
                pack.bookmarks?.let { rows.add(Choice("bookmarks", "Bookmarks, ${it.size}")) }
                pack.logins?.let { rows.add(Choice("logins", "Saved logins, ${it.size}")) }
                pack.addresses?.let { rows.add(Choice("addresses", "Saved addresses, ${it.size}")) }
                pack.settings?.let { rows.add(Choice("settings", "Settings, ${it.size}")) }
                main.post {
                    PageAsks.show(
                        Ask(
                            "What do you want to import?",
                            "Tick what to bring in. Nothing is ticked yet. What you already have stays as it is. Next you confirm with your fingerprint or screen lock.",
                            "Import", "Cancel", choices = rows, multiple = true,
                        ) { yes, _, picked ->
                            if (yes) {
                                if (picked.isEmpty()) Importer.say("Nothing chosen", "Nothing was imported.") else confirmAndApply(app, pack, picked.toSet())
                            }
                        },
                    )
                }
            }
        }
    }

    private fun readCapped(s: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(65536)
        var total = 0L
        while (true) {
            val r = s.read(buf)
            if (r < 0) break
            total += r
            if (total > ImportPack.MAX_FILE) throw IOException("That file is too big to import (the limit is 48 MB)")
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    private fun confirmAndApply(app: Context, pack: ImportPack.Pack, what: Set<String>) {
        PrivateLock.confirmFront("Import into Sheer") { ok ->
            if (ok) Importer.work("import") { apply(app, pack, what) }
        }
    }

    /** Waits for a store that answers on the main thread. Runs on the import thread, never on the main one. */
    private fun waitFor(start: (done: (Int) -> Unit) -> Unit): Int {
        var result = 0
        val latch = CountDownLatch(1)
        start { n -> result = n; latch.countDown() }
        latch.await(120, TimeUnit.SECONDS)
        return result
    }

    private fun apply(app: Context, pack: ImportPack.Pack, what: Set<String>) {
        val lines = ArrayList<String>()
        pack.history?.takeIf { "history" in what }?.let { rows ->
            val list = rows.map { History.Visit(it.url, it.title, it.lastVisit, it.visits) }
            val n = waitFor { done -> History.addAll(app, list, done) }
            lines.add("History: $n new" + skipped(rows.size, n))
        }
        pack.bookmarks?.takeIf { "bookmarks" in what }?.let { rows ->
            val n = waitFor { done -> Bookmarks.importRows(app, rows, done) }
            lines.add("Bookmarks: $n new" + skipped(rows.size, n))
        }
        pack.logins?.takeIf { "logins" in what }?.let { rows ->
            val n = LocalLogins.importAll(rows)
            lines.add("Saved logins: $n new" + skipped(rows.size, n))
        }
        pack.addresses?.takeIf { "addresses" in what }?.let { rows ->
            val n = Autofill.importAddresses(rows)
            lines.add("Saved addresses: $n new" + skipped(rows.size, n))
        }
        var restart = false
        pack.settings?.takeIf { "settings" in what }?.let { s ->
            Settings.applyImported(app, s)
            main.post {
                Gecko.reapplyAll(app)
                Gecko.applyTextSize(app)
                Gecko.applyForceZoom(app)
                Gecko.applyLanguage(app)
                Gecko.applyColorScheme(app)
            }
            lines.add("Settings: ${s.size} set")
            restart = true
        }
        Importer.say("Import done", lines.joinToString("\n") + (if (restart) "\n\nClose Sheer and open it again so every setting takes effect." else ""))
    }

    private fun skipped(total: Int, added: Int) = if (added < total) ", ${total - added} already here" else ""
}
