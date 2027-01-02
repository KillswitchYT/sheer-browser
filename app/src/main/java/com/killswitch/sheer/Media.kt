package com.killswitch.sheer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension

/** One video, audio file or stream a page loaded, as reported by the media finder extension. */
class MediaItem(val kind: Int, val url: String, val mime: String, val size: Long, val page: String) {
    /** HLS with several qualities: the choices, once the playlist has been read. */
    var variants by mutableStateOf<List<Hls.Variant>?>(null)

    /** The separate audio playlists of those qualities, by group. */
    var audio: Map<String, String> = emptyMap()

    /** HLS that is one single stream with no choices: how long it is. */
    var single by mutableStateOf(false)
    var seconds by mutableStateOf(0.0)

    /** Why this cannot be saved (live, protected, unreadable), shown instead of a button. */
    var problem by mutableStateOf<String?>(null)

    /** A quality that already shows up under its master playlist is not listed twice. */
    var hidden by mutableStateOf(false)
}

/** Collects what the media finder extension sees and hands it to the tab it belongs to. */
object Media {
    const val ID = "media@sheer.killswitch"
    const val URI = "resource://android/assets/extensions/sheermedia/"
    private const val APP = "sheerMedia"
    const val FILE = 0
    const val HLS = 1

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var browser: Browser? = null

    fun start(context: Context, b: Browser) {
        app = context.applicationContext
        browser = b
    }

    /** Where the built-in extension's own pages live (moz-extension://...), once the engine has told us. Empty until then. */
    @Volatile var baseUrl: String = ""
        private set

    /** The address of one of the extension's pages (Reader view, the reading list, the QR scanner), or null before the engine is ready. */
    fun pageUrl(path: String): String? = baseUrl.takeIf { it.isNotEmpty() }?.let { it + path }

    fun listen(ext: WebExtension) {
        ext.metaData?.baseUrl?.let { if (it.isNotEmpty()) baseUrl = it }
        // The page tools ask which features are switched on (cookie banner reduction), one short reply each time.
        ext.setMessageDelegate(
            object : WebExtension.MessageDelegate {
                override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                    val c = app ?: return null
                    val reply: Any = JSONObject().put("cookieBanners", Settings.cookieBanners(c))
                    return GeckoResult.fromValue(reply)
                }
            },
            "sheerPrefs",
        )
        ext.setMessageDelegate(
            object : WebExtension.MessageDelegate {
                override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                    try {
                        found(message as? JSONObject)
                    } catch (e: Exception) {
                        Log.w("SheerMedia", "bad message", e)
                    }
                    return null
                }
            },
            APP,
        )
        // The downloader asks for cookies over this port (see EngineCookies).
        ext.setMessageDelegate(
            object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    EngineCookies.connected(port)
                }
            },
            "sheerCookies",
        )
        Log.i("SheerMedia", "listening")
    }

    /** True when there is something to offer: not hidden and not unsavable. */
    fun ready(i: MediaItem): Boolean = !i.hidden && i.problem == null

    private fun found(m: JSONObject?) {
        val b = browser ?: return
        if (m == null) return
        val kind = when (m.optString("kind")) {
            "file" -> FILE
            "hls" -> HLS
            "dash" -> HLS // read and saved the same way
            else -> return
        }
        val url = m.optString("url")
        if (url.isEmpty()) return
        val page = m.optString("page")
        val item = MediaItem(kind, url, m.optString("mime"), m.optLong("size", -1L), page)
        main.post {
            val tab = tabFor(b, page) ?: return@post
            if (tab.media.size >= 40 || tab.media.any { it.url == url }) return@post
            if (kind == HLS && tab.media.any { owns(it, url) }) item.hidden = true
            tab.media.add(item)
            Log.i("SheerMedia", "found kind=$kind on ${MediaName.site(page)}")
            if (kind == HLS && !item.hidden) read(tab, item)
        }
    }

    private fun strip(u: String): String = u.substringBefore('#')

    private fun pathOf(u: String): String = u.substringBefore('#').substringBefore('?')

    private fun owns(master: MediaItem, url: String): Boolean = master.variants?.any { pathOf(it.url) == pathOf(url) } == true

    /** The tab a request belongs to: the one showing that page, or failing that one on the same site. */
    private fun tabFor(b: Browser, page: String): BTab? {
        val cur = b.current
        if (page.isEmpty()) return cur
        // The tab on screen wins when it is on the same site: matching the address first let another tab of that site take the file.
        val site = MediaName.site(page)
        if (cur != null && MediaName.site(cur.url) == site) return cur
        return b.tabs.firstOrNull { strip(it.url) == strip(page) } ?: b.tabs.firstOrNull { MediaName.site(it.url) == site }
    }

    /** Reads an HLS playlist or DASH manifest once, to see whether it offers qualities or is a single stream, and whether it can be saved at all. */
    private fun read(tab: BTab, item: MediaItem) {
        val c = app ?: return
        Thread {
            try {
                val referer = item.page.ifEmpty { tab.url }
                val text = Net.text(c, item.url, referer, true, tab.incognito)
                val dash = if (Dash.isDash(text)) Dash.read(text, item.url) else null
                if (dash != null || Hls.isMaster(text)) {
                    val master = dash?.master ?: Hls.master(text, item.url)
                    main.post {
                        item.seconds = dash?.seconds ?: 0.0
                        if (dash?.protected == true) {
                            item.problem = "Protected stream (DRM). It can't be saved."
                        } else if (dash?.live == true) {
                            item.problem = "A live stream. Live streams can't be saved yet."
                        } else if (master.variants.isEmpty()) {
                            item.problem = "This stream lists nothing to save."
                        } else {
                            item.audio = master.audio
                            item.variants = master.variants
                            tab.media.forEach { o -> if (o !== item && o.kind == HLS && owns(item, o.url)) o.hidden = true }
                        }
                    }
                } else {
                    val v = Hls.media(text, item.url)
                    main.post {
                        item.seconds = v.seconds
                        item.single = true
                        item.problem = when {
                            v.protected -> "Protected stream (DRM). It can't be saved."
                            !v.finished -> "A live stream. Live streams can't be saved yet."
                            v.segments.isEmpty() -> "This stream lists nothing to save."
                            else -> null
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("SheerMedia", "could not read ${MediaName.site(item.url)}: ${e.message}")
                main.post { item.problem = "Could not read this stream." }
            }
        }.start()
    }
}
