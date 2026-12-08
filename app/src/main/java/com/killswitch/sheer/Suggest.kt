package com.killswitch.sheer

import android.content.Context
import org.json.JSONArray
import java.net.URLEncoder

/** What the address bar offers while typing: your bookmarks and history (never leaves the phone), and optionally the search engine's own suggestions. */
object Suggest {
    /** [kind]: 0 a search, 1 a visited page, 2 a bookmark. [go] is what opens when it is picked. */
    class Row(val text: String, val sub: String, val go: String, val kind: Int)

    /** Blocking (reads the databases): call it off the main thread. */
    fun local(app: Context, q: String): List<Row> {
        val out = ArrayList<Row>()
        val seen = HashSet<String>()
        for (m in Bookmarks.query(app, q, 3)) {
            if (seen.add(m.url)) out.add(Row(m.title.ifBlank { UrlInput.host(m.url) }, UrlInput.host(m.url), m.url, 2))
        }
        val visits = History.query(app, q, 12).sortedByDescending { UrlInput.host(it.url).startsWith(q, ignoreCase = true) }
        for (v in visits) {
            if (out.size >= 5) break
            if (seen.add(v.url)) out.add(Row(v.title.ifBlank { UrlInput.host(v.url) }, UrlInput.host(v.url), v.url, 1))
        }
        return out
    }

    /** Blocking (one request to the search engine): call it off the main thread. Empty when the engine has no suggestions or the request fails. */
    fun online(app: Context, engine: UrlInput.Engine, q: String): List<Row> {
        val template = engine.suggest ?: return emptyList()
        return try {
            val body = Net.text(app, template.replace("%s", URLEncoder.encode(q, "UTF-8")), null, false)
            val list = JSONArray(body).optJSONArray(1) ?: return emptyList()
            val out = ArrayList<Row>()
            for (i in 0 until minOf(list.length(), 6)) {
                val s = list.optString(i)
                if (s.isNotBlank() && !s.equals(q, ignoreCase = true)) out.add(Row(s, "", s, 0))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }
}
