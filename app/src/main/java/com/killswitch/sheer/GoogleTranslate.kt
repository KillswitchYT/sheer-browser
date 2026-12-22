package com.killswitch.sheer

/**
 * Google's web page translation, the same thing Google Search offers on its results. Google fetches the page itself, translates it and
 * serves it under a changed address (example.com becomes example-com.translate.goog). So it needs nothing installed and is instant, but
 * Google sees the address and the text of every page translated this way, and it cannot reach pages that need a login.
 * Plain text work with no Android in it, so it is tested on a plain JVM.
 */
object GoogleTranslate {
    private const val SUFFIX = ".translate.goog"
    private val ip = Regex("[0-9.]+")

    fun isWrapped(url: String): Boolean = hostOf(url)?.endsWith(SUFFIX) == true

    /** The address that shows [url] translated into [to], or null when Google cannot do this address (not web, an IP, a port, a login in it...). */
    fun wrap(url: String, to: String): String? {
        val scheme = url.substringBefore("://", "")
        if (scheme != "http" && scheme != "https") return null
        val rest = url.substringAfter("://")
        val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, end)
        if (authority.contains('@') || authority.contains(':')) return null
        val host = authority.lowercase()
        if (!host.contains('.') || ip.matches(host) || host.endsWith(SUFFIX)) return null
        if (!host.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' }) return null
        if (host.split('.').any { it.isEmpty() || it.startsWith("xn--") || it.startsWith("-") || it.endsWith("-") }) return null
        val label = host.replace("-", "--").replace('.', '-')
        // A name with two hyphens at the third and fourth place looks like a reserved one to DNS, and Google needs a special form for it.
        if (label.length > 63 || (label.length >= 4 && label[2] == '-' && label[3] == '-')) return null

        var tail = rest.substring(end)
        val fragment = if (tail.contains('#')) tail.substring(tail.indexOf('#')) else ""
        tail = tail.substringBefore('#')
        val path = tail.substringBefore('?').ifEmpty { "/" }
        val query = tail.substringAfter('?', "")
        val code = code(to)
        val added = "_x_tr_sl=auto&_x_tr_tl=$code&_x_tr_hl=$code&_x_tr_pto=wapp"
        return "https://" + label + SUFFIX + path + "?" + (if (query.isEmpty()) "" else "$query&") + added + fragment
    }

    /** The page behind a translated address, following Google's published rules for turning the host name back. Null when it is not one. */
    fun original(url: String): String? {
        val scheme = url.substringBefore("://", "")
        if (scheme != "http" && scheme != "https") return null
        val rest = url.substringAfter("://")
        val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val host = rest.substring(0, end).substringBefore(':').lowercase()
        if (!host.endsWith(SUFFIX)) return null
        var tail = rest.substring(end)
        val fragment = if (tail.contains('#')) tail.substring(tail.indexOf('#')) else ""
        tail = tail.substringBefore('#')
        val path = tail.substringBefore('?')
        val parts = tail.substringAfter('?', "").split('&').filter { it.isNotEmpty() }
        val params = parts.associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val kept = parts.filterNot { it.substringBefore('=').startsWith("_x_tr_") }
        return "https://" + decodeHost(host, params) + path + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + fragment
    }

    internal fun decodeHost(host: String, params: Map<String, String>): String {
        var prefix = host.substringBefore('.')
        val enc = params["_x_tr_enc"]?.split(',') ?: emptyList()
        params["_x_tr_hp"]?.let { prefix = it + prefix }
        if ("1" in enc && prefix.startsWith("1-")) prefix = prefix.substring(2)
        var idn = false
        if ("0" in enc && prefix.startsWith("0-")) {
            idn = true
            prefix = prefix.substring(2)
        }
        val out = prefix.replace(Regex("\\b-\\b"), ".").replace("--", "-")
        return if (idn) "xn--$out" else out
    }

    /** Google's code for a language tag: the language alone, with the two Chinese scripts kept apart. */
    fun code(tag: String): String {
        val t = tag.lowercase().replace('_', '-')
        return when {
            t == "zh" || t == "zh-cn" || t.startsWith("zh-hans") -> "zh-CN"
            t.startsWith("zh") -> "zh-TW"
            t.startsWith("nb") || t.startsWith("nn") -> "no"
            t == "fil" -> "tl"
            else -> t.substringBefore('-').ifEmpty { "en" }
        }
    }

    private fun hostOf(url: String): String? {
        if (!url.contains("://")) return null
        return url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':').lowercase()
    }
}
