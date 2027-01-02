package com.killswitch.sheer

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import com.frostwire.jlibtorrent.TorrentInfo
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.PageAsks
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * The app's side of torrents. libtorrent opens its own connections, which Tor mode cannot carry, so while Tor mode is on the engine
 * is shut down altogether. All engine calls run on one worker thread.
 */
object Torrents {
    val rows = mutableStateListOf<TorrentRow>()
    /** The rows now, for the notification, readable from any thread. */
    @Volatile var latest: List<TorrentRow> = emptyList()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var engine: TorrentEngine? = null
    private var ticking = false
    private val done = HashSet<String>()

    private const val MAX_FILE = 16 * 1024 * 1024

    fun enabled(c: Context) = Settings.int(c, "ton", 1) == 1

    private fun stateDir(c: Context) = File(c.filesDir, "torrents")

    /** Android 11 and up let an app write its own files in Download; older ones keep them in the app's folder. */
    fun saveDir(c: Context): File =
        if (Build.VERSION.SDK_INT >= 30) File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Sheer torrents")
        else File(c.getExternalFilesDir(null) ?: c.filesDir, "torrents")

    fun options(c: Context): TorrentOptions {
        fun n(key: String, def: Int) = Settings.int(c, key, def)
        return TorrentOptions(
            downKBs = n("tdown", 0), upKBs = n("tup", 0), connections = n("tconn", 500), activeDownloads = n("tmax", 2),
            port = if (n("trandom", 1) == 1) 0 else n("tport", 6881),
            dht = n("tdht", 1) == 1, lsd = n("tlsd", 1) == 1, pex = n("tpex", 1) == 1, utp = n("tutp", 0) == 1,
            upnp = n("tupnp", 1) == 1, natpmp = n("tnatpmp", 1) == 1,
            sequential = n("tseq", 0) == 1, seed = n("tseed", 0) == 1, encryption = n("tenc", 0),
            allTrackers = n("talltr", 1) == 1, checkTrackerCertificates = n("tcert", 1) == 1,
            clientName = Settings.str(c, "tname"),
            extraTrackers = Settings.str(c, "ttrackers").split(' ', '\n', ',').map { it.trim() }
                .filter { it.startsWith("udp://") || it.startsWith("http://") || it.startsWith("https://") },
        )
    }

    /** Why a torrent cannot be started now, or null. */
    private fun refusal(c: Context): String? = when {
        !enabled(c) -> "Torrents are off in Settings"
        Tor.on(c) -> "Torrents are off while Tor mode is on: they would show your real address"
        else -> null
    }

    fun looksLikeTorrent(url: String, headers: Map<String, String>): Boolean {
        val type = Downloads.header(headers, "content-type").orEmpty().lowercase()
        val disposition = Downloads.header(headers, "content-disposition").orEmpty().lowercase()
        return type.contains("bittorrent") || url.substringBefore('?').lowercase().endsWith(".torrent") ||
            Regex("filename\\*?=.*\\.torrent").containsMatchIn(disposition)
    }

    fun magnetName(magnet: String): String {
        val raw = magnet.substringAfter("dn=", "").substringBefore('&')
        val name = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        return name.ifBlank { "A magnet link" }
    }

    /** Asks before anything is fetched. Give a magnet link or the contents of a .torrent file. */
    fun offer(browser: Browser, app: Context, magnet: String?, file: ByteArray?) {
        refusal(app)?.let {
            browser.toast(it)
            return
        }
        worker.execute {
            try {
                val name = if (magnet != null) magnetName(magnet) else TorrentInfo.bdecode(file!!).name()
                main.post {
                    PageAsks.show(
                        Ask("Download this torrent?", name, "Download", "Cancel") { yes, _, _ ->
                            if (yes) add(browser, app, magnet, file)
                        },
                    )
                }
            } catch (e: Throwable) {
                browser.toast("That is not a torrent file")
            }
        }
    }

    /** Reads a .torrent from a page's answer or another app, then asks. */
    fun offerStream(browser: Browser, app: Context, open: () -> InputStream?) {
        Thread {
            try {
                val bytes = open()?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_FILE) throw IOException("too big for a torrent file")
                    }
                    out.toByteArray()
                } ?: throw IOException("nothing to read")
                offer(browser, app, null, bytes)
            } catch (e: Throwable) {
                browser.toast("Could not read that torrent file")
            }
        }.start()
    }

    fun offerUri(browser: Browser, app: Context, uri: Uri) = offerStream(browser, app) { app.contentResolver.openInputStream(uri) }

    private fun ensure(c: Context): TorrentEngine {
        val e = engine ?: TorrentEngine(stateDir(c)).also { engine = it }
        if (!e.running) e.start(options(c))
        return e
    }

    private fun add(browser: Browser, app: Context, magnet: String?, file: ByteArray?) {
        worker.execute {
            try {
                val e = ensure(app)
                if (magnet != null) e.addMagnet(magnet, saveDir(app)) else e.addFile(file!!, saveDir(app))
                browser.toast("Torrent added. It is in Downloads.")
                main.post { watch(app) }
            } catch (e: Throwable) {
                Log.w("SheerTorrent", "add failed: ${e.javaClass.simpleName} ${e.message}")
                browser.toast("The torrent could not be added: ${e.message}")
            }
        }
    }

    private fun hasSaved(c: Context) = stateDir(c).list()?.any { it.endsWith(".resume") || it.endsWith(".magnet") } == true

    /** At app start: carry on with what was there. */
    fun restore(c: Context) {
        val app = c.applicationContext
        if (hasSaved(app)) main.post { watch(app) }
    }

    /** Once a second: keep the engine in step with the settings and the phone, and refresh the rows. */
    private fun watch(app: Context) {
        if (ticking) return
        ticking = true
        main.post(object : Runnable {
            override fun run() {
                val again = this
                worker.execute {
                    var list: List<TorrentRow> = emptyList()
                    try {
                        if (refusal(app) != null) {
                            engine?.shutDown()
                        } else {
                            val e = ensure(app)
                            e.hold(DownloadPrefs.blocked(app) != null)
                            list = e.rows()
                            // Nothing left: close the engine's ports until there is a torrent again.
                            if (list.isEmpty() && !hasSaved(app)) e.shutDown()
                        }
                    } catch (x: Throwable) {
                        Log.w("SheerTorrent", "tick: ${x.javaClass.simpleName} ${x.message}")
                    }
                    latest = list
                    main.post {
                        for (r in list) {
                            if (r.finished && done.add(r.id) && rows.any { it.id == r.id && !it.finished }) Finished.tell(app, r.name, true)
                        }
                        rows.clear()
                        rows.addAll(list)
                        if (list.any { busy(it) }) Keep.ensure()
                        if (list.isEmpty() && !hasSaved(app)) ticking = false else main.postDelayed(again, 1000)
                    }
                }
            }
        })
    }

    fun busy(r: TorrentRow) = !r.paused && !r.finished && r.state != "Queued"

    fun applySettings(c: Context) {
        worker.execute { runCatching { engine?.apply(options(c)) } }
    }

    fun pause(id: String) = worker.execute { runCatching { engine?.pause(id) } }
    fun resume(id: String) = worker.execute { runCatching { engine?.resume(id) } }
    fun remove(id: String, files: Boolean) = worker.execute { runCatching { engine?.remove(id, files) } }
    fun pauseAll() = worker.execute { runCatching { engine?.let { e -> e.rows().filter { busy(it) }.forEach { e.pause(it.id) } } } }
}
