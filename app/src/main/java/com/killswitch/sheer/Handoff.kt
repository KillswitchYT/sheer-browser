package com.killswitch.sheer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.PageAsks
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession

/**
 * Links that belong to another app: mailto, tel, geo, market, intent: links, an app's own address (whatsapp:, spotify:), and a
 * web address that an installed app claims (YouTube, Maps). What happens is a setting: ask first (default), open it, or never.
 * Only a link the person tapped is ever handed over; a page cannot start an app by itself. Everything else loads as usual.
 */
object Handoff {
    private val ENGINE = setOf(
        "about", "data", "file", "ftp", "http", "https", "javascript", "resource", "view-source", "ws", "wss", "blob",
        "chrome", "moz-extension", "moz-icon", "jar",
    )
    private val NAMES = mapOf(
        "mailto" to "your email app", "tel" to "the phone app", "sms" to "your messages app", "smsto" to "your messages app",
        "geo" to "a maps app", "market" to "the Play Store",
    )

    /** host -> (package, label) of an app that claims it, or null. Main thread only. */
    private val claimed = HashMap<String, Pair<String, String>?>()
    private var browsers: Set<String>? = null

    /** An address to let through once, after the person said "no, keep it in Sheer" to an app link. */
    private var passUri: String? = null

    /** Null: load it as usual. Otherwise the answer for the engine (deny: Sheer stays where it is). */
    fun check(browser: Browser, app: Context, tab: BTab, r: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
        val uri = r.uri
        if (uri == passUri) { passUri = null; return null }
        val scheme = uri.substringBefore(':', "").lowercase()
        if (scheme.isEmpty()) return null
        val mode = Settings.linkApps(app)
        val site = UrlInput.host(tab.url).ifEmpty { "This page" }
        val deny = GeckoResult.fromValue(AllowOrDeny.DENY)
        if (scheme == "magnet" && Torrents.enabled(app)) {
            Torrents.offer(browser, app, uri, null)
            return deny
        }

        if (scheme == "http" || scheme == "https") {
            if (mode == 2 || !r.hasUserGesture || r.isRedirect) return null
            val host = UrlInput.host(uri).lowercase().removePrefix("m.")
            if (host.isEmpty() || host == UrlInput.host(tab.url).lowercase().removePrefix("m.")) return null
            val (pkg, label) = appFor(app, uri, host) ?: return null
            val open = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg)
            if (mode == 1) {
                if (launch(browser, app, open, null)) return deny
                return null
            }
            PageAsks.show(Ask(title = "Open in $label?", message = "$site is linking to $host, which $label can open.", yes = "Open", no = "Stay in Sheer") { yes, _, _ ->
                if (!(yes && launch(browser, app, open, null))) { passUri = uri; tab.session?.loadUri(uri) }
            })
            return deny
        }
        if (scheme in ENGINE) return null
        if (scheme == "content") return deny
        if (!r.hasUserGesture) return deny // a page cannot start an app on its own

        val intent: Intent
        var fallback: String? = null
        if (scheme == "intent") {
            intent = try { Intent.parseUri(uri, Intent.URI_INTENT_SCHEME) } catch (e: Exception) { return deny }
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.component = null
            intent.selector = null
            intent.flags = 0
            fallback = intent.getStringExtra("browser_fallback_url")?.takeIf { UrlInput.isWeb(it) }
        } else {
            intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        }
        if (mode == 2) {
            browser.toast("Links to other apps are turned off in Settings")
            return deny
        }
        if (mode == 1) {
            launch(browser, app, intent, fallback)
            return deny
        }
        val what = NAMES[scheme] ?: "another app"
        PageAsks.show(Ask(title = "Open $what?", message = "$site wants to open a link in $what.", yes = "Open", no = "Not now") { yes, _, _ ->
            if (yes) launch(browser, app, intent, fallback)
        })
        return deny
    }

    /** Starts the app. False when nothing could open it (a given fallback web address is then loaded in the page). */
    private fun launch(browser: Browser, app: Context, i: Intent, fallback: String?): Boolean {
        return try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(i)
            true
        } catch (e: Exception) {
            val page = browser.current
            if (fallback != null && page != null) { passUri = fallback; page.session?.loadUri(fallback) } else browser.toast("No app can open this link")
            false
        }
    }

    /** An installed app, other than a browser or Sheer, that opens this web address. Asked once per site. */
    private fun appFor(app: Context, uri: String, host: String): Pair<String, String>? {
        if (claimed.containsKey(host)) return claimed[host]
        val pm = app.packageManager
        var skip = browsers
        if (skip == null) {
            skip = try {
                pm.queryIntentActivities(
                    Intent(Intent.ACTION_VIEW, Uri.parse("http://www.example.com/")).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_ALL,
                ).map { it.activityInfo.packageName }.toSet()
            } catch (e: Exception) {
                emptySet()
            }
            browsers = skip
        }
        val hit = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_ALL)
                .firstOrNull { it.activityInfo.packageName !in skip && it.activityInfo.packageName != app.packageName }
        } catch (e: Exception) {
            null
        }
        val res = hit?.let { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        claimed[host] = res
        return res
    }
}
