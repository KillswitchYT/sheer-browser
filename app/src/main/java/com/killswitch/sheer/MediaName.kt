package com.killswitch.sheer

/** File names for saved media: the title of what was playing, then the site, then the extension ("Funny cat - example.com.mp4"). */
object MediaName {
    private val illegal = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]")
    private val separators = listOf(" | ", " - ", " \u2013 ", " \u2014 ", " \u00b7 ", " :: ")

    fun site(pageUrl: String): String =
        pageUrl.substringAfter("://", pageUrl).substringBefore('/').substringBefore('?').substringAfter('@').substringBefore(':').lowercase()
            .removePrefix("www.").removePrefix("m.").ifEmpty { "video" }

    /** The page title without the site's own name tacked on the end ("Cool clip - YouTube" becomes "Cool clip"), safe to use in a file name. */
    fun title(raw: String, host: String): String {
        var t = raw.trim()
        val label = host.substringBefore('.')
        val hostKey = key(host)
        for (sep in separators) {
            val at = t.lastIndexOf(sep)
            if (at <= 0) continue
            val tail = key(t.substring(at + sep.length))
            if (tail.isNotEmpty() && (hostKey.contains(tail) || (label.length >= 3 && tail.contains(key(label))))) {
                t = t.substring(0, at).trim()
                break
            }
        }
        t = t.replace(illegal, " ").replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ')
        if (t.length > 100) t = t.take(100).trimEnd('.', ' ')
        return t.ifEmpty { "video" }
    }

    fun of(rawTitle: String, pageUrl: String, ext: String): String {
        val host = site(pageUrl)
        return title(rawTitle, host) + " - " + host + "." + ext.lowercase().trimStart('.')
    }

    private fun key(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }
}
