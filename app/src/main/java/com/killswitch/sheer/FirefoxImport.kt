package com.killswitch.sheer

/** Readers for the files a desktop Firefox exports. No Android types, so they are tested on a plain JVM (tools/EngineTest.kt). */
object FirefoxImport {
    class Mark(val url: String, val title: String, val addedMs: Long)
    class Login(val url: String, val name: String, val username: String, val password: String)

    private fun webUrl(u: String) = u.startsWith("http://", true) || u.startsWith("https://", true)

    private fun unescape(s: String): String {
        if (!s.contains('&')) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '&') {
                var semi = -1
                for (k in (i + 2)..minOf(i + 9, s.length - 1)) if (s[k] == ';') { semi = k; break }
                if (semi > 0) {
                    val e = s.substring(i + 1, semi)
                    val rep: String? = when {
                        e == "amp" -> "&"; e == "lt" -> "<"; e == "gt" -> ">"; e == "quot" -> "\""; e == "apos" -> "'"; e == "nbsp" -> " "
                        e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
                        e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) }
                        else -> null
                    }
                    if (rep != null) { sb.append(rep); i = semi + 1; continue }
                }
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    /** ADD_DATE is seconds in Firefox's export, but some tools write milliseconds or microseconds. Anything absent or silly becomes [fallback]. */
    private fun dateMs(raw: String?, fallback: Long): Long {
        val v = raw?.trim()?.toLongOrNull() ?: return fallback
        val ms = when { v <= 0 -> return fallback; v > 100_000_000_000_000L -> v / 1000; v > 100_000_000_000L -> v; else -> v * 1000 }
        return if (ms > fallback + 86_400_000L) fallback else ms
    }

    private fun attr(attrs: String, name: String): String? =
        Regex("(?:^|\\s)$name\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.get(1)

    private val tags = Regex("<[^>]*>")

    /**
     * Bookmarks from the Netscape HTML that Firefox, Chrome and Edge export. Folders are dropped: Sheer's list is flat.
     * Scans in one pass with indexOf (no regex over the whole file), so a huge or crafted file cannot make it crawl.
     */
    fun bookmarksHtml(html: String, now: Long): List<Mark> {
        val out = ArrayList<Mark>()
        val seen = HashSet<String>()
        var i = 0
        while (true) {
            val a = html.indexOf("<a", i, ignoreCase = true)
            if (a < 0) break
            if (a + 2 >= html.length || !html[a + 2].isWhitespace()) { i = a + 2; continue }
            val gt = html.indexOf('>', a + 2)
            if (gt < 0) break
            if (gt - a > 20000) { i = a + 2; continue }
            val end = html.indexOf("</a>", gt + 1, ignoreCase = true)
            if (end < 0) break
            i = end + 4
            val attrs = html.substring(a + 3, gt)
            val href = unescape(attr(attrs, "HREF") ?: continue).trim()
            if (!webUrl(href) || !seen.add(href)) continue
            val title = unescape(tags.replace(html.substring(gt + 1, minOf(end, gt + 1 + 4000)), "")).trim()
            out.add(Mark(href, title, dateMs(attr(attrs, "ADD_DATE"), now)))
        }
        return out
    }

    /** RFC 4180 CSV: quoted fields, doubled quotes, line breaks inside quotes, a leading BOM. */
    fun csv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val f = StringBuilder()
        var inQ = false
        var i = 0
        val t = if (text.startsWith("\uFEFF")) text.substring(1) else text
        fun endField() { row.add(f.toString()); f.setLength(0) }
        fun endRow() { endField(); if (!(row.size == 1 && row[0].isEmpty())) rows.add(row); row = ArrayList() }
        while (i < t.length) {
            val c = t[i]
            if (inQ) {
                if (c == '"') { if (i + 1 < t.length && t[i + 1] == '"') { f.append('"'); i++ } else inQ = false } else f.append(c)
            } else when (c) {
                '"' -> if (f.isEmpty()) inQ = true else f.append(c)
                ',' -> endField()
                '\r' -> { if (i + 1 < t.length && t[i + 1] == '\n') i++; endRow() }
                '\n' -> endRow()
                else -> f.append(c)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    /**
     * Logins from Firefox's "Export logins" CSV (url, username, password, ...) or a Chrome style one (name, url, username, password), found by their
     * header names. Rows with no password or no web address are skipped. Returns null when the file has no recognisable header.
     */
    fun logins(text: String): List<Login>? {
        val rows = csv(text)
        if (rows.isEmpty()) return null
        val head = rows[0].map { it.trim().lowercase() }
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> head.indexOf(n).takeIf { it >= 0 } }
        val iUrl = col("url", "login_uri", "origin", "website") ?: return null
        val iUser = col("username", "login_username", "user") ?: return null
        val iPass = col("password", "login_password") ?: return null
        val iName = col("name", "title")
        val out = ArrayList<Login>()
        for (r in rows.drop(1)) {
            val url = r.getOrNull(iUrl)?.trim().orEmpty()
            val pass = r.getOrNull(iPass).orEmpty()
            if (pass.isEmpty() || !webUrl(url)) continue
            out.add(Login(url, r.getOrNull(iName ?: -1)?.trim().orEmpty(), r.getOrNull(iUser).orEmpty(), pass))
        }
        return out
    }
}
