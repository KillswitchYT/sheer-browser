package com.killswitch.sheer

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads the files of one GitHub release from a PRIVATE repository, with a token. No Android types, so a local test server can stand in for GitHub.
 *
 * A private repo's plain download links answer 404, so the files are found through the API: the release lists its files with ids, and each file is
 * asked for as `application/octet-stream`, which GitHub answers with a redirect to a short-lived signed address on another host. The token goes ONLY to
 * the API host. The signed address already carries its permission, and the token is never sent to it.
 * The token is only ever sent over https (or to this machine, for tests), and never appears in an error message.
 */
class GhRelease(private val apiBase: String, private val owner: String, private val repo: String, private val tag: String, private val token: String) {
    class Asset(val name: String, val id: Long, val size: Long)

    init {
        val local = apiBase.startsWith("http://127.0.0.1") || apiBase.startsWith("http://localhost")
        require(apiBase.startsWith("https://") || local) { "the token is only sent over https" }
        require(token.isNotBlank() && token.none { it.isWhitespace() }) { "that does not look like a token" }
    }

    private fun api(path: String, accept: String): HttpURLConnection {
        OwnNet.guard()
        val c = URL(apiBase + path).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Sheer-updater")
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun refused(code: Int): IOException = IOException(
        when (code) {
            401 -> "GitHub does not accept this token. It may have expired: make a new one and add it again"
            403 -> "GitHub refused (the token may lack permission, or the rate limit is used up)"
            404 -> "GitHub cannot find the release. Check the token can read this repository (Contents: read)"
            else -> "GitHub answered $code"
        },
    )

    /** The files of the release, by name. A few hundred bytes of JSON. */
    fun assets(): Map<String, Asset> {
        val c = api("/repos/$owner/$repo/releases/tags/$tag", "application/vnd.github+json")
        try {
            if (c.responseCode != 200) throw refused(c.responseCode)
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val a = j.optJSONArray("assets") ?: return emptyMap()
            val out = LinkedHashMap<String, Asset>()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out[o.getString("name")] = Asset(o.getString("name"), o.getLong("id"), o.optLong("size"))
            }
            return out
        } finally { c.disconnect() }
    }

    /** Opens the file from byte [from] (a resumed download). Returns the connection that carries the data; read its responseCode (200 or 206). */
    fun open(a: Asset, from: Long = 0): HttpURLConnection {
        val first = api("/repos/$owner/$repo/releases/assets/${a.id}", "application/octet-stream")
        val code = first.responseCode
        if (code in 300..399) {
            val loc = first.getHeaderField("Location") ?: throw IOException("GitHub sent no address for the file")
            first.disconnect()
            if (!loc.startsWith("https://") && !loc.startsWith("http://127.0.0.1") && !loc.startsWith("http://localhost")) throw IOException("GitHub sent an address that is not https")
            OwnNet.guard()
            val c = URL(loc).openConnection() as HttpURLConnection // a new request: no token on it
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Sheer-updater")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            return c
        }
        if (code == 200 && from == 0L) return first
        if (code == 200) { // the API answered with the data itself: ask again for the part that is missing
            first.disconnect()
            val again = api("/repos/$owner/$repo/releases/assets/${a.id}", "application/octet-stream")
            again.setRequestProperty("Range", "bytes=$from-")
            return again
        }
        first.disconnect()
        throw refused(code)
    }
}
