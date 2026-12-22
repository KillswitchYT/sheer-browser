package com.killswitch.sheer

import java.net.URLEncoder

/** What to load for whatever was typed in the address bar. Plain Kotlin on purpose: tools/EngineTest.kt runs it on a normal JVM. */
object UrlInput {
    class Engine(val name: String, val template: String, val suggest: String? = null)

    /** The first one is the default. */
    val ENGINES = listOf(
        Engine("Google", "https://www.google.com/search?q=%s", "https://suggestqueries.google.com/complete/search?client=firefox&q=%s"),
        Engine("DuckDuckGo", "https://duckduckgo.com/?q=%s", "https://duckduckgo.com/ac/?type=list&q=%s"),
        Engine("Brave Search", "https://search.brave.com/search?q=%s", "https://search.brave.com/api/suggest?q=%s"),
        Engine("Startpage", "https://www.startpage.com/do/search?q=%s"),
    )

    private val WEB = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)
    private val HOST = Regex("^([A-Za-z0-9-]+\\.)+[A-Za-z][A-Za-z0-9-]+(:\\d{1,5})?([/?#]\\S*)?$")
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?([/?#]\\S*)?$")
    private val LOCAL = Regex("^localhost(:\\d{1,5})?([/?#]\\S*)?$", RegexOption.IGNORE_CASE)
    private val HOSTPART = Regex("^https?://([^/?#]+)", RegexOption.IGNORE_CASE)

    /**
     * A web address stays as typed, a bare host becomes https (an IP address or localhost becomes http, they have no certificate),
     * and anything else is a search. Other schemes (javascript:, data:, file:) are searched for, never run. Null for blank input.
     */
    fun resolve(input: String, engine: Engine): String? {
        val t = input.trim()
        if (t.isEmpty()) return null
        if (WEB.matches(t)) return t
        if (' ' !in t) {
            if (LOCAL.matches(t) || IPV4.matches(t)) return "http://$t"
            if (HOST.matches(t)) return "https://$t"
        }
        return engine.template.replace("%s", URLEncoder.encode(t, "UTF-8"))
    }

    /** The quiet line for the address bar: the host without "www.", or the text itself when it is not a web page. */
    fun host(url: String): String {
        if (url.isBlank() || url == "about:blank") return ""
        val m = HOSTPART.find(url) ?: return url
        var h = m.groupValues[1].substringAfterLast('@')
        if (h.startsWith("www.", ignoreCase = true)) h = h.substring(4)
        return h
    }

    /** A short name for a site's tile: "en.wikipedia.org" is "wikipedia". An IP address stays whole. */
    fun siteName(host: String): String {
        val p = host.substringBefore(':').split('.')
        if (p.size < 2 || p.all { part -> part.all { it.isDigit() } }) return host
        val second = p.size > 2 && p[p.size - 2] in listOf("co", "com", "org", "net", "edu", "gov", "ac")
        return p[p.size - if (second) 3 else 2]
    }

    /** Only web addresses may be opened from outside the app (a link tapped in another app). */
    fun isWeb(url: String?): Boolean = url != null && WEB.matches(url.trim())

    /**
     * A homepage must be a web address. A bare host becomes https (an IP address or localhost becomes http). A search phrase, javascript:,
     * data: and file: are refused (null), because a homepage that runs code or reads local files would open on every new tab.
     */
    fun homepage(input: String): String? {
        val t = input.trim()
        if (t.isEmpty() || ' ' in t) return null
        if (WEB.matches(t)) return t
        if (LOCAL.matches(t) || IPV4.matches(t)) return "http://$t"
        if (HOST.matches(t)) return "https://$t"
        return null
    }

    private fun blank(u: String?): Boolean = u == null || u.isEmpty() || u == "about:blank"

    /**
     * The engine opens every new page on an empty about:blank of its own and only then loads the address it was given (Mozilla bug
     * 1447406; Firefox for Android ignores it too). While a tab is waiting for its real page, that blank must not replace the address,
     * or a tab that is left (or killed) before the page arrives is saved as about:blank for good.
     */
    fun ignoreBlank(incoming: String?, current: String, waiting: Boolean): Boolean =
        waiting && incoming == "about:blank" && !blank(current)

    /** What to write down for a tab: its address, unless that is a blank one and a real page was seen before. */
    fun keepAddress(url: String, lastReal: String): String = if (blank(url) && !blank(lastReal)) lastReal else url
}
