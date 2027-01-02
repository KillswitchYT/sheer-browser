package com.killswitch.sheer

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.killswitch.sheer.ui.ScrollWatch
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/**
 * One open page. The Gecko session is only made the first time the page is wanted, so a tab restored from the last run costs nothing
 * until it is opened. A tab with no session is the start page.
 */
/** [incognito] tabs keep nothing: no history, no cookies, not even the list of open tabs on the next start. */
class BTab(val id: Int, url: String, title: String, val incognito: Boolean = false) {
    var url by mutableStateOf(url)
    var title by mutableStateOf(title)
    var progress by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var secure by mutableStateOf(false)
    var crashed by mutableStateOf(false)
    var session by mutableStateOf<GeckoSession?>(null)

    /** The tab whose link opened this one (-1 when the person opened it themselves). Back with nothing left to go back to closes this tab and returns there. */
    var openerId = -1

    /** The tab group this tab belongs to (0 for none). Private tabs are never grouped. */
    var group by mutableIntStateOf(0)

    /** When this tab was last in front, in milliseconds. A tab nobody opened for two weeks is listed as inactive. */
    var lastUsed = System.currentTimeMillis()

    /** Asking sites for their computer version of the page. */
    var desktop by mutableStateOf(false)

    /** When the page process last stopped under this tab, to tell a one-off from a loop. */
    var lastStop = 0L

    /** Stays the same across restarts (the id does not). Names the file where this tab's page state is kept. */
    var key = java.util.UUID.randomUUID().toString().take(8)

    /** What the engine last said about this page: back list, scroll position, text typed in forms. It brings the page back the way it was. */
    var live: GeckoSession.SessionState? = null

    /** True when [live] has changed since it was written to disk. */
    var stateDirty = false

    /** True from the moment the engine is told to load until the first real address comes back. The engine's own first blank page is not the tab's address then. */
    var waiting = false

    /** The last real web address this tab was on. The fallback when a blank one would be written down. */
    var good = ""

    /** What the engine says about translating this page. Null until it has looked at the page. */
    var translation by mutableStateOf<PageTranslation?>(null)
    var translateBusy by mutableStateOf(false)
    var translateError by mutableStateOf<String?>(null)

    /** The video, audio and streams this page has loaded so far (see [Media]). Emptied when a new page starts. */
    val media = mutableStateListOf<MediaItem>()
}

/** A named group of tabs, with a colour picked by its number. [collapsed] only hides its tabs in the list. */
class TabGroup(val id: Int, name: String) {
    var name by mutableStateOf(name)
    var collapsed by mutableStateOf(false)
}

/** All open tabs and the one being shown. Lives as long as the process, so the pages survive the screen being rebuilt. */
class Browser(private val app: Context) {
    val tabs = mutableStateListOf<BTab>()
    val groups = mutableStateListOf<TabGroup>()
    var selectedId by mutableIntStateOf(-1)
    /** Trackers the engine has stopped, all time. Private tabs are not counted. */
    var blocked by mutableIntStateOf(Settings.str(app, "blocked").toIntOrNull() ?: 0)

    /** A tab that was closed: enough to bring it back the way it was. Kept in memory only, never written to disk. */
    class ClosedTab(val url: String, val title: String, val live: GeckoSession.SessionState?, val desktop: Boolean, val index: Int, val group: Int)
    private val closedStack = ArrayList<ClosedTab>()
    var closedCount by mutableIntStateOf(0)
    /** Set when a tab was just closed from the tab list: the shell offers "Undo" for a few seconds. */
    var undoOffer by mutableStateOf<ClosedTab?>(null)
    private var nextId = 1

    /** True while the app is on screen. Set by the activity. A page process that stops while the app is away is not a crash. */
    var foreground = true
        set(v) {
            if (!v && field) leftAt = SystemClock.elapsedRealtime()
            field = v
        }
    private var leftAt = 0L

    /**
     * The app came back to the front: load the page again if Android took its process away meanwhile, and if the page is still alive
     * make it draw again, because its picture may have been emptied while the app was out of sight (that is the black page).
     */
    fun resume() {
        val away = if (!foreground && leftAt != 0L) SystemClock.elapsedRealtime() - leftAt else 0L
        foreground = true
        val t = current ?: return
        if (t.session == null) {
            if (!t.crashed && t.url.isNotEmpty()) {
                ensure(t)
                if (away >= 90_000) CrashLog.event(app, "back after ${away / 1000} s: the page had gone, loaded again")
            }
        } else if (away > 0) wake(away)
    }

    /** Asks the engine to draw the page again now, a moment later and once more after that (the view may not be laid out on the first go). */
    private fun wake(away: Long) {
        var seen = false
        val go = Runnable { if (view?.repaintSurface() == true) seen = true }
        main.post(go)
        main.postDelayed(go, 350)
        main.postDelayed({
            go.run()
            if (away >= 90_000) CrashLog.event(app, "back after ${away / 1000} s: page alive, repaint asked, surface ${if (seen) "there" else "not found"}")
        }, 1200)
    }

    /** The view currently showing a page, so a session can be let go of before it is closed. */
    var view: GeckoView? = null

    val current: BTab? get() = tabs.firstOrNull { it.id == selectedId }

    /** Set by the activity: opens the system file picker for a page's file field (types, several allowed, what to do with the result). */
    var filePicker: ((Array<String>, Boolean, (List<android.net.Uri>) -> Unit) -> Unit)? = null

    /** Set by the activity: hides or shows the system bars and turns the screen to landscape for a fullscreen video. */
    var setImmersive: ((Boolean) -> Unit)? = null

    /** Set by the activity: asks Android for runtime permissions (camera, microphone, location) and says whether they were all given. */
    var askAndroid: ((List<String>, (Boolean) -> Unit) -> Unit)? = null

    /** Set by the activity: gives a finished PDF file and its name to Android's print dialog (which can also save it as a PDF). */
    var printer: ((java.io.File, String) -> Unit)? = null

    /** Opens Android's folder picker (it is how a USB drive is reached). Calls back with the folder, or null when nothing was picked. */
    var folderPicker: (((Uri?) -> Unit) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    /** Writes the saved page states off the main thread. Daemon thread, and nothing may escape it. */
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "sheer-tabstate").apply { isDaemon = true } }
    private val stateDir get() = java.io.File(app.filesDir, "tabstate")
    private var lastSaved = ""

    init {
        restore()
        current?.let { if (it.url.isNotEmpty()) ensure(it) } // the tab that was open last time shows its page straight away
    }

    private fun restore() {
        java.io.File(app.cacheDir, "print").deleteRecursively() // a PDF made for printing is not kept past the next start
        try {
            val raw = Settings.str(app, "tabs")
            if (raw.isNotEmpty()) {
                val o = JSONObject(raw)
                val a = o.getJSONArray("t")
                val gr = o.optJSONArray("gr")
                if (gr != null) {
                    for (i in 0 until gr.length()) {
                        val g = gr.getJSONObject(i)
                        val id = g.optInt("i", 0)
                        if (id > 0 && groups.none { it.id == id }) groups.add(TabGroup(id, TabOrg.cleanName(g.optString("n")) ?: "Group $id").also { it.collapsed = g.optBoolean("c", false) })
                    }
                }
                for (i in 0 until a.length()) {
                    val t = a.getJSONObject(i)
                    val bt = BTab(nextId++, t.optString("u"), t.optString("n"))
                    bt.group = t.optInt("g", 0).takeIf { id -> groups.any { it.id == id } } ?: 0
                    bt.lastUsed = t.optLong("l", System.currentTimeMillis())
                    val k = t.optString("k").filter { it.isLetterOrDigit() }.take(16)
                    if (k.isNotEmpty()) bt.key = k
                    if (UrlInput.isWeb(bt.url)) bt.good = bt.url
                    tabs.add(bt)
                }
                if (tabs.isNotEmpty()) selectedId = tabs[o.optInt("s", 0).coerceIn(0, tabs.size - 1)].id
            }
        } catch (e: Exception) {
            tabs.clear()
        }
        if (tabs.isEmpty()) {
            val t = BTab(nextId++, "", "")
            tabs.add(t)
            selectedId = t.id
        }
    }

    private val saveLater = Runnable { save() }

    /** Saves a moment after the last change, so a crash or a kill never loses the open tabs. */
    private fun scheduleSave() {
        main.removeCallbacks(saveLater)
        main.postDelayed(saveLater, 1500)
    }

    /** Written a moment after every change, and when the app goes to the background. Only the address and title of each tab. */
    fun save() {
        val keep = tabs.filter { !it.incognito } // private tabs are never written down
        current?.lastUsed = System.currentTimeMillis()
        pruneGroups()
        val a = JSONArray()
        keep.forEach { a.put(JSONObject().put("u", UrlInput.keepAddress(it.url, it.good)).put("n", it.title).put("k", it.key).put("g", it.group).put("l", it.lastUsed)) }
        val gr = JSONArray()
        groups.forEach { gr.put(JSONObject().put("i", it.id).put("n", it.name).put("c", it.collapsed)) }
        val s = keep.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        val json = JSONObject().put("t", a).put("s", s).put("gr", gr).toString()
        if (json != lastSaved) {
            lastSaved = json
            Settings.setStr(app, "tabs", json)
        }
        Settings.setStr(app, "blocked", blocked.toString())
        saveStates(keep)
    }

    /** Writes the page state (back list, scroll position, form text) of every tab that changed, and removes the files of tabs that are gone. */
    private fun saveStates(keep: List<BTab>) {
        val writes = ArrayList<Pair<String, String>>()
        for (t in keep) {
            if (!t.stateDirty) continue
            t.stateDirty = false
            val text: String? = t.live?.toString()
            if (!text.isNullOrEmpty()) writes.add(t.key to text)
        }
        val alive = keep.map { it.key }.toSet()
        io.execute {
            try {
                val dir = stateDir
                dir.mkdirs()
                for ((k, text) in writes) {
                    val tmp = java.io.File(dir, "$k.tmp")
                    tmp.writeText(text)
                    tmp.renameTo(java.io.File(dir, "$k.json"))
                }
                dir.listFiles()?.forEach { f -> if (f.name.removeSuffix(".json") !in alive) f.delete() }
            } catch (e: Throwable) {
                // a page state that could not be written only means that page loads from its address next time
            }
        }
    }

    /** The state to bring this tab back with: what the engine last reported, else what was written to disk before the app stopped. */
    private fun stateFor(t: BTab): GeckoSession.SessionState? {
        t.live?.let { if (it.size > 0) return it }
        return try {
            val f = java.io.File(stateDir, t.key + ".json")
            val text = if (f.isFile) f.readText() else return null
            val st = GeckoSession.SessionState.fromString(text) ?: return null
            if (st.size > 0) st else null
        } catch (e: Throwable) {
            null
        }
    }

    /** Forget the saved page state, so the tab loads from its address (a typed address, a page that keeps stopping). */
    private fun forgetState(t: BTab) {
        t.live = null
        t.stateDirty = false
        val name = t.key + ".json"
        io.execute { try { java.io.File(stateDir, name).delete() } catch (e: Throwable) {} }
    }

    fun newTab(url: String? = null, incognito: Boolean = false, from: BTab? = null): BTab {
        // No address given: a normal tab opens the homepage when the person chose one, a private tab always the start page.
        val priv = incognito || Tor.active // in Tor mode every new tab is private
        val target = url ?: Settings.homepage(app).takeIf { it.isNotEmpty() && !priv }
        val t = BTab(nextId++, target.orEmpty(), "", priv)
        t.openerId = from?.id ?: -1
        if (!priv && from != null && !from.incognito) t.group = from.group // a link opened from a grouped tab joins its group
        tabs.add(t)
        selectedId = t.id
        if (target != null) ensure(t)
        scheduleSave()
        return t
    }

    /** A new tab whose session goes back to the engine, which loads the page into it (an extension opening a page). */
    fun sessionForNewTab(uri: String, incognito: Boolean): GeckoSession {
        val nt = BTab(nextId++, uri, "", incognito)
        nt.waiting = true
        val ns = makeSession(incognito)
        attach(nt, ns)
        nt.session = ns
        tabs.add(nt)
        selectedId = nt.id
        return ns
    }

    /** Extensions (uBlock Origin among them) keep track of which tab is the one in front. */
    private fun tellExtensions(old: GeckoSession?, new: GeckoSession?) {
        runCatching {
            val c = Gecko.runtime(app).webExtensionController
            if (old != null && old !== new) c.setTabActive(old, false)
            if (new != null) c.setTabActive(new, true)
        }
    }

    /** Hands text to Android's share sheet. */
    fun share(text: String) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
        app.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun copy(text: String, what: String) {
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Sheer", text))
        toast("$what copied")
    }

    /** A short message at the bottom of the screen. Safe to call from any thread. */
    fun toast(text: String) {
        main.post { android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

    fun saveImage(url: String) = Downloads.saveUrl(this, app, url)

    /** Is this page bookmarked? The answer arrives on the main thread. */
    fun isBookmarked(url: String, done: (Boolean) -> Unit) = Bookmarks.has(app, url, done)

    fun toggleBookmark(url: String, title: String, marked: Boolean) {
        if (marked) {
            Bookmarks.remove(app, url)
            toast("Bookmark removed")
        } else {
            Bookmarks.add(app, url, title)
            toast("Bookmark added")
        }
    }

    fun select(id: Int) {
        if (tabs.none { it.id == id }) return
        if (com.killswitch.sheer.ui.UiPrefs.fullscreen) current?.session?.exitFullScreen()
        val before = current?.session
        selectedId = id
        current?.lastUsed = System.currentTimeMillis()
        showCurrent()
        tellExtensions(before, current?.session)
        scheduleSave()
    }

    /** A tab that was restored (or whose page process stopped while it was in the background) gets its page when it is shown. */
    private fun showCurrent() {
        Thumbs.invalidate()
        val t = current ?: return
        if (t.session == null && t.url.isNotEmpty() && !t.crashed) ensure(t)
    }

    /** Makes a new, empty group. A name of null gives "Group 1", "Group 2"... */
    fun newGroup(name: String?): TabGroup {
        val g = TabGroup(TabOrg.nextGroupId(groups.map { it.id }), name ?: TabOrg.defaultName(groups.map { it.name }))
        groups.add(g)
        scheduleSave()
        return g
    }

    /** Puts a tab in a group (0 takes it out). A private tab stays out of every group. */
    fun setGroup(tabId: Int, groupId: Int) {
        val t = tabs.firstOrNull { it.id == tabId } ?: return
        if (t.incognito || (groupId != 0 && groups.none { it.id == groupId })) return
        t.group = groupId
        pruneGroups()
        scheduleSave()
    }

    fun renameGroup(id: Int, name: String) {
        groups.firstOrNull { it.id == id }?.name = TabOrg.cleanName(name) ?: return
        scheduleSave()
    }

    /** The group goes away and its tabs stay open. */
    fun ungroup(id: Int) {
        tabs.filter { it.group == id }.forEach { it.group = 0 }
        groups.removeAll { it.id == id }
        scheduleSave()
    }

    /** Closes every tab in the group. */
    fun closeGroup(id: Int) {
        tabs.filter { it.group == id }.map { it.id }.forEach { close(it) }
        groups.removeAll { it.id == id }
        scheduleSave()
    }

    /** Groups with no tab left are dropped. */
    private fun pruneGroups() {
        groups.removeAll { g -> tabs.none { it.group == g.id } }
    }

    /** Whether the tab has not been in front for two weeks (and is not in front now). */
    fun isInactive(t: BTab, now: Long): Boolean = TabOrg.isInactive(t.lastUsed, now, t.id == selectedId, t.incognito)

    /** Closes every inactive tab. */
    fun closeInactive() {
        val now = System.currentTimeMillis()
        tabs.filter { isInactive(it, now) }.map { it.id }.forEach { close(it) }
    }

    fun close(id: Int, offerUndo: Boolean = false) {
        val i = tabs.indexOfFirst { it.id == id }
        if (i < 0) return
        val t = tabs.removeAt(i)
        Thumbs.delete(t.key)
        if (!t.incognito && UrlInput.isWeb(t.url)) {
            val c = ClosedTab(t.url, t.title, t.live, t.desktop, i, t.group)
            closedStack.add(c)
            if (closedStack.size > 10) closedStack.removeAt(0)
            closedCount = closedStack.size
            if (offerUndo) undoOffer = c
        }
        dispose(t)
        if (tabs.isEmpty()) {
            val n = BTab(nextId++, "", "")
            tabs.add(n)
            selectedId = n.id
        } else if (t.id == selectedId) {
            // A tab that was opened from another one hands the screen back to it, not to its neighbour in the list.
            selectedId = (tabs.firstOrNull { it.id == t.openerId } ?: tabs[i.coerceAtMost(tabs.size - 1)]).id
            showCurrent()
        }
        scheduleSave()
    }

    /** Brings back the tab closed last, with its back list and scroll position. */
    fun reopenClosed(): Boolean {
        if (closedStack.isEmpty()) return false
        val c = closedStack.removeAt(closedStack.size - 1)
        closedCount = closedStack.size
        undoOffer = null
        val t = BTab(nextId++, c.url, c.title)
        t.live = c.live
        t.desktop = c.desktop
        // Back in its old slot, and in its old group if that group still has tabs.
        if (c.group != 0 && tabs.any { it.group == c.group }) t.group = c.group
        tabs.add(c.index.coerceIn(0, tabs.size), t)
        selectedId = t.id
        ensure(t)
        scheduleSave()
        return true
    }

    /** A copy of a tab right after it, with the same page and back list. The copy loads when it is opened. */
    fun duplicate(id: Int) {
        val i = tabs.indexOfFirst { it.id == id }
        if (i < 0) return
        val t = tabs[i]
        val n = BTab(nextId++, t.url, t.title, t.incognito)
        n.live = t.live
        n.desktop = t.desktop
        n.group = t.group
        tabs.add(i + 1, n)
        scheduleSave()
        toast("Tab duplicated")
    }

    /** Closes every other tab of the same kind (normal or private). Reopen closed tab brings them back one by one. */
    fun closeOthers(id: Int) {
        val keep = tabs.firstOrNull { it.id == id } ?: return
        tabs.filter { it.id != id && it.incognito == keep.incognito }.forEach { close(it.id) }
        select(id)
    }

    /** Forgets the closed tabs (Clear history does this). */
    fun forgetClosed() {
        closedStack.clear()
        closedCount = 0
        undoOffer = null
    }

    private fun dispose(t: BTab) {
        val s = t.session ?: return
        if (view?.session === s) view?.releaseSession()
        s.navigationDelegate = null
        s.progressDelegate = null
        s.contentDelegate = null
        s.scrollDelegate = null
        s.promptDelegate = null
        s.permissionDelegate = null
        s.historyDelegate = null
        s.contentBlockingDelegate = null
        if (PageMedia.tab === t) PageMedia.session?.let { PageMedia.deactivate(it) }
        s.mediaSessionDelegate = null
        s.close()
        t.session = null
    }

    /** Make the page behind this tab, the first time it is needed. */
    fun ensure(t: BTab): GeckoSession {
        t.session?.let { return it }
        val s = makeSession(t.incognito)
        attach(t, s)
        s.open(Gecko.runtime(app))
        if (t.desktop) applyDesktop(s, true)
        t.session = s
        if (t.url == "about:blank" && t.good.isNotEmpty()) t.url = t.good
        if (t.url.isNotEmpty()) {
            t.waiting = true
            // Bring the page back the way it was (back list, scroll position) when the engine's last report is known; else load the address.
            val state = if (t.incognito) null else stateFor(t)
            if (state != null) s.restoreState(state) else s.loadUri(t.url)
        }
        return s
    }

    private fun applyDesktop(s: GeckoSession, on: Boolean) {
        s.settings.userAgentMode = if (on) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        s.settings.viewportMode = if (on) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
    }

    /** Switch the page between the phone version and the computer version of the site. */
    fun toggleDesktop() {
        val t = current ?: return
        val s = t.session ?: return
        t.desktop = !t.desktop
        applyDesktop(s, t.desktop)
        s.reload()
    }

    /** A private session keeps its cookies and cache in memory only, and the engine forgets them when the last private page closes. */
    private fun makeSession(incognito: Boolean): GeckoSession =
        if (incognito) GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true).build()) else GeckoSession()

    fun closePrivate() { tabs.filter { it.incognito }.map { it.id }.forEach { close(it) } }

    /** Address bar: what was typed, turned into a page or a search. */
    fun go(input: String) {
        val typed = input.trim()
        if (typed.startsWith("magnet:?", ignoreCase = true) && Torrents.enabled(app)) {
            Torrents.offer(this, app, typed, null)
            return
        }
        val t = current ?: return
        val url = UrlInput.resolve(input, Settings.engineObj(app)) ?: return
        val had = t.session != null
        t.url = url
        t.good = if (UrlInput.isWeb(url)) url else ""
        t.title = ""
        forgetState(t) // a typed address must not be answered with the old page's saved state
        val s = ensure(t)
        if (had) s.loadUri(url)
        scheduleSave()
    }

    /** Opens one of the built-in extension's pages in a new tab. Back from it returns to the tab it came from. */
    fun openToolPage(path: String) {
        val u = Media.pageUrl(path)
        if (u == null) {
            toast("Not ready yet. Try again in a moment.")
            return
        }
        newTab(u, false, current)
    }

    /** The page in front as an article without the page around it. Not for private tabs: the reader would fetch the address outside them. */
    fun readerView(save: Boolean = false) {
        val t = current ?: return
        val page = t.good.ifEmpty { t.url }
        if (t.incognito) { toast("Reader view is not available in private tabs"); return }
        if (!UrlInput.isWeb(page)) { toast("Open a web page first"); return }
        openToolPage("reader.html?url=" + android.net.Uri.encode(page) + if (save) "&save=1" else "")
    }

    /** The application context, for the parts that answer to the engine (permission questions) and need to read saved settings. */
    val appContext: Context get() = app

    /**
     * Makes a PDF of the page with the engine, then opens Android's print dialog with it (print, or save as a PDF file). The PDF is copied on a
     * worker thread that catches everything, and the cache folder only ever holds the last one.
     */
    fun printPage(tab: BTab? = current) {
        val t = tab ?: return
        val s = t.session
        if (s == null || t.url.isEmpty()) {
            toast("Open a page first")
            return
        }
        toast("Preparing the page")
        try {
            s.saveAsPdf().accept(
                { stream ->
                    if (stream == null) {
                        toast("This page could not be made into a PDF")
                    } else {
                        Thread {
                            try {
                                val dir = java.io.File(app.cacheDir, "print")
                                dir.mkdirs()
                                dir.listFiles()?.forEach { it.delete() }
                                val name = t.title.ifBlank { UrlInput.host(t.url) }.replace(Regex("[^A-Za-z0-9 _.-]"), "").trim().take(60).ifBlank { "page" }
                                val file = java.io.File(dir, "$name.pdf")
                                stream.use { input ->
                                    file.outputStream().use { out ->
                                        val buf = ByteArray(16384)
                                        while (true) {
                                            val n = input.read(buf)
                                            if (n < 0) break
                                            out.write(buf, 0, n)
                                        }
                                    }
                                }
                                main.post { val p = printer; if (p != null) p(file, name) else toast("Printing is not available") }
                            } catch (e: Throwable) {
                                toast("Could not write the PDF")
                            }
                        }.start()
                    }
                },
                { _ -> toast("This page could not be made into a PDF") },
            )
        } catch (e: Throwable) {
            toast("This page could not be made into a PDF")
        }
    }

    /** Whether the person chose a homepage. The quick menu shows its Home row only then. */
    fun hasHome(): Boolean = Settings.homepage(app).isNotEmpty()

    /** Loads the chosen homepage into the tab in front. */
    fun goHome() {
        val h = Settings.homepage(app)
        if (h.isNotEmpty()) go(h)
    }

    /** A link from another app. */
    fun openIncoming(url: String) {
        if (!UrlInput.isWeb(url)) return
        newTab(url.trim())
    }

    fun hasOpener(t: BTab?): Boolean = t != null && tabs.any { it.id == t.openerId }

    fun back() { current?.session?.goBack() }
    fun forward() { current?.session?.goForward() }
    fun reload() { current?.session?.reload() }
    fun stop() { current?.session?.stop() }

    /** After the page process died: throw the session away and build a fresh one on the same address. */
    fun recover(t: BTab) {
        dispose(t)
        forgetState(t) // a plain load of the address, in case the saved state is what keeps stopping it
        t.crashed = false
        t.loading = false
        t.progress = 0
        if (t.url.isNotEmpty()) ensure(t)
    }

    /**
     * The process that draws a page died (a crash, or Android reclaiming memory). The first time, the page is quietly loaded again;
     * a second stop within 30 seconds shows the "page crashed" screen instead, so it can never loop. Every stop is written to the log
     * that Settings, About, Recent stops shows.
     */
    /**
     * The page process stopped. [killed] means Android took it to free memory, which is not a fault of the page: nothing is shown for it,
     * and while the app is out of sight nothing is reloaded either (it loads again when the app comes back, see [resume]). Only a real crash
     * in front of the person, twice in half a minute, shows the "page crashed" screen.
     */
    private fun stopped(t: BTab, how: String, killed: Boolean) {
        t.loading = false
        t.progress = 0
        CrashLog.event(app, "page process $how on ${if (t.incognito) "a private tab" else UrlInput.host(t.url).ifEmpty { "a blank tab" }}")
        val now = SystemClock.elapsedRealtime()
        val repeat = t.lastStop != 0L && now - t.lastStop < 30_000
        t.lastStop = if (foreground) now else 0L
        main.post { // not inside the engine's own callback
            dispose(t)
            if (t.id != selectedId) return@post // a background tab loads again when it is shown
            if (!foreground) return@post // the app is away: resume() brings the page back
            if (repeat) {
                forgetState(t)
                if (!killed) t.crashed = true // repeated kills in front stay quiet, the person can reload by hand
            } else if (t.url.isNotEmpty()) ensure(t)
        }
    }

    private fun attach(t: BTab, s: GeckoSession) {
        s.promptDelegate = PagePrompts(app, this, t)
        s.permissionDelegate = PagePermissions(this, t)
        s.printDelegate = object : GeckoSession.PrintDelegate {
            // The page itself asked to print (window.print()): it gets the same PDF and print dialog as the menu entry.
            override fun onPrint(session: GeckoSession) { main.post { printPage(t) } }
        }
        s.mediaSessionDelegate = SheerMedia(t)
        s.translationsSessionDelegate = Translate.delegate(t)
        // Tells the glass bars that the page is moving, so they can go easy on the GPU until it rests.
        s.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                if (t.id == selectedId) ScrollWatch.moved()
            }
        }
        // History is only recorded for normal tabs. A private tab gets no delegate at all, so there is nothing to record and links never
        // show as visited.
        if (!t.incognito) {
            s.contentBlockingDelegate = object : ContentBlocking.Delegate {
                override fun onContentBlocked(session: GeckoSession, event: ContentBlocking.BlockEvent) {
                    if (event.isBlocking && event.antiTrackingCategory != ContentBlocking.AntiTracking.NONE) {
                        blocked++
                        scheduleSave()
                    }
                }
            }
            s.historyDelegate = object : GeckoSession.HistoryDelegate {
                override fun onVisited(session: GeckoSession, url: String, lastVisitedURL: String?, flags: Int): GeckoResult<Boolean>? {
                    val top = flags and GeckoSession.HistoryDelegate.VISIT_TOP_LEVEL != 0
                    val hop = flags and (GeckoSession.HistoryDelegate.VISIT_REDIRECT_SOURCE or GeckoSession.HistoryDelegate.VISIT_REDIRECT_SOURCE_PERMANENT) != 0
                    val failed = flags and GeckoSession.HistoryDelegate.VISIT_UNRECOVERABLE_ERROR != 0
                    if (top && !hop && !failed && !Tor.active && UrlInput.isWeb(url)) History.record(app, url, "")
                    return GeckoResult.fromValue(true)
                }

                override fun getVisited(session: GeckoSession, urls: Array<String>): GeckoResult<BooleanArray>? {
                    val r = GeckoResult<BooleanArray>()
                    History.visited(app, urls) { r.complete(it) }
                    return r
                }
            }
        }
        s.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (url != null) {
                    if (UrlInput.ignoreBlank(url, t.url, t.waiting)) return // the engine's own first blank page, not where the person is
                    if (url != "about:blank") {
                        t.waiting = false
                        if (UrlInput.isWeb(url)) t.good = url
                    }
                    t.url = url
                    scheduleSave()
                }
            }

            // Links that belong to another app (mail, phone, an app's own address) are handed over or asked about; see Handoff.
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<org.mozilla.geckoview.AllowOrDeny>? =
                Handoff.check(this@Browser, app, t, request)

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { t.canBack = canGoBack }
            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { t.canForward = canGoForward }

            // A link that opens a new window (target=_blank, window.open): it becomes a new tab. Gecko opens the session we hand back.
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val nt = BTab(nextId++, uri, "", t.incognito)
                nt.waiting = true
                nt.openerId = t.id
                val ns = makeSession(t.incognito)
                attach(nt, ns)
                nt.session = ns
                tabs.add(nt)
                selectedId = nt.id
                return GeckoResult.fromValue(ns)
            }
        }
        s.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                t.loading = true; t.progress = 5; t.crashed = false
                t.translation = null; t.translateBusy = false; t.translateError = null
                t.media.clear()
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) { t.loading = false; t.progress = 0; if (success) Thumbs.later(this@Browser, t) }
            override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
                if (t.incognito) return // private tabs keep nothing
                val n = sessionState.size
                if (n == 0) return
                val at = sessionState[sessionState.currentIndex.coerceIn(0, n - 1)].uri
                if (at == null || at == "about:blank") return // the engine's own first blank page is not worth restoring
                t.live = sessionState
                t.stateDirty = true
                scheduleSave()
            }
            override fun onProgressChange(session: GeckoSession, progress: Int) { t.progress = progress }
            override fun onSecurityChange(session: GeckoSession, securityInfo: GeckoSession.ProgressDelegate.SecurityInformation) {
                t.secure = securityInfo.isSecure
            }
        }
        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                t.title = title.orEmpty()
                if (!t.incognito) { if (!Tor.active) History.setTitle(app, t.url, t.title); scheduleSave() }
            }
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                if (fullScreen && t.id != selectedId) return
                com.killswitch.sheer.ui.UiPrefs.fullscreen = fullScreen
                setImmersive?.invoke(fullScreen)
            }
            override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: GeckoSession.ContentDelegate.ContextElement) {
                PageActions.contextMenu(this@Browser, t, element)
            }
            override fun onExternalResponse(session: GeckoSession, response: org.mozilla.geckoview.WebResponse) {
                if (Torrents.enabled(app) && Torrents.looksLikeTorrent(response.uri, response.headers)) {
                    Torrents.offerStream(this@Browser, app) { response.body }
                } else {
                    Downloads.save(this@Browser, app, response, t.url, t.incognito)
                }
            }
            override fun onCrash(session: GeckoSession) { stopped(t, "crashed", killed = false) }
            override fun onKill(session: GeckoSession) { stopped(t, "was killed", killed = true) }
        }
    }
}
