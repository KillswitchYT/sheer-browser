package com.killswitch.sheer

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.time.Instant

/** One login from the vault. The password stays encrypted until [BwVault.password] is called. */
class BwEntry(
    val id: String,
    val name: String,
    val username: String,
    val uris: List<String>,
    val raw: JSONObject,
    val keys: BwKeys,
    val reprompt: Boolean,
)

/** What the vault holds after reading it: personal logins we can use, and counts of what we skipped (shown to the person). */
class BwIndex(val logins: List<BwEntry>, val shared: Int, val unreadable: Int, val other: Int)

/**
 * Reading and writing Bitwarden login items. Pure JVM. Each item may carry its own key ("key", an EncString under the user key); then every
 * field of that item is encrypted with it instead of the user key. Items owned by an organization need the organization's key and are skipped.
 */
object BwVault {
    fun ciphers(sync: JSONObject): JSONArray = sync.arr("ciphers") ?: JSONArray()

    fun index(sync: JSONObject, user: BwKeys): BwIndex {
        val list = ArrayList<BwEntry>()
        var shared = 0; var bad = 0; var other = 0
        val all = ciphers(sync)
        for (i in 0 until all.length()) {
            val c = all.optJSONObject(i) ?: continue
            if (c.int("type") != 1) { other++; continue }
            if (c.str("deleteDate") != null) continue
            if (c.str("organizationId") != null) { shared++; continue }
            val id = c.str("id") ?: continue
            try {
                val itemKeys = c.str("key")?.let { BwKeys.of(BwCrypto.decrypt(it, user)) } ?: user
                val login = c.obj("login")
                val name = BwCrypto.tryDecryptString(c.str("name"), itemKeys) ?: ""
                val username = BwCrypto.tryDecryptString(login?.str("username"), itemKeys) ?: ""
                val uris = ArrayList<String>()
                val ua = login?.arr("uris")
                if (ua != null) for (k in 0 until ua.length()) {
                    val u = ua.optJSONObject(k)
                    if (u?.int("match") == 5) continue // match detection "never": the person said not to fill this address
                    BwCrypto.tryDecryptString(u?.str("uri"), itemKeys)?.let { if (it.isNotBlank()) uris.add(it.trim()) }
                }
                list.add(BwEntry(id, name, username, uris, c, itemKeys, (c.int("reprompt") ?: 0) != 0))
            } catch (e: BwError) { bad++ } catch (e: java.security.GeneralSecurityException) { bad++ }
        }
        return BwIndex(list, shared, bad, other)
    }

    fun password(e: BwEntry): String? = BwCrypto.tryDecryptString(e.raw.obj("login")?.str("password"), e.keys)

    /** The host of a stored address ("example.com", "https://a.example.com/x"), lowercase, without www; null for app links and junk. */
    fun hostOf(uri: String): String? {
        val s = uri.trim()
        if (s.isEmpty()) return null
        val full = if (s.contains("://")) s else "https://$s"
        if (!full.startsWith("http://", true) && !full.startsWith("https://", true)) return null
        return try { URI(full).host?.lowercase()?.removePrefix("www.") } catch (e: Exception) { null }
    }

    /** scheme://host[:port] of a stored address, https when it has no scheme. */
    fun originOf(uri: String): String? {
        val s = uri.trim()
        val full = if (s.contains("://")) s else "https://$s"
        return try {
            val u = URI(full)
            val h = u.host ?: return null
            val sc = u.scheme?.lowercase() ?: return null
            if (sc != "http" && sc != "https") return null
            sc + "://" + h.lowercase() + (if (u.port > 0) ":${u.port}" else "")
        } catch (e: Exception) { null }
    }

    /**
     * Logins for a page. [domain] is the engine's base domain for the page (example.com, bbc.co.uk): an item matches when one of its
     * addresses is that domain or a subdomain of it. Returns each entry with the stored address that matched.
     */
    fun forDomain(entries: List<BwEntry>, domain: String): List<Pair<BwEntry, String>> {
        val d = domain.trim().lowercase().removePrefix("www.")
        if (d.isEmpty()) return emptyList()
        val out = ArrayList<Pair<BwEntry, String>>()
        for (e in entries) {
            val hit = e.uris.firstOrNull { u -> hostOf(u)?.let { h -> h == d || h.endsWith(".$d") } == true } ?: continue
            out.add(e to hit)
        }
        return out
    }

    private fun now() = Instant.now().toString()

    /** Request body for a new login, named after the site. [uri] is stored as given. */
    fun buildCreate(uri: String, username: String, password: String, user: BwKeys): JSONObject {
        val host = hostOf(uri) ?: uri
        val login = JSONObject()
            .put("username", if (username.isEmpty()) JSONObject.NULL else BwCrypto.encryptString(username, user))
            .put("password", BwCrypto.encryptString(password, user))
            .put("uris", JSONArray().put(JSONObject().put("uri", BwCrypto.encryptString(uri, user)).put("match", JSONObject.NULL)))
            .put("totp", JSONObject.NULL)
        return JSONObject()
            .put("type", 1).put("name", BwCrypto.encryptString(host, user)).put("notes", JSONObject.NULL)
            .put("favorite", false).put("folderId", JSONObject.NULL).put("organizationId", JSONObject.NULL).put("reprompt", 0)
            .put("login", login).put("fields", JSONObject.NULL)
    }

    private val UPDATE_KEYS = listOf("type", "folderId", "name", "notes", "favorite", "fields", "login", "secureNote", "card", "identity", "sshKey", "reprompt", "key")

    /**
     * Request body to change one password and/or the user name (null = leave as it is). Starts from the item the server sent (so notes, custom fields,
     * extra addresses and passkeys stay as they are) and, when the password changes, records the old one in the item's password history.
     */
    fun buildUpdate(e: BwEntry, newPassword: String?, newUsername: String? = null): JSONObject {
        val src = e.raw
        val body = JSONObject()
        for (k in UPDATE_KEYS) { val real = src.key(k) ?: continue; body.put(k, src.get(real)) }
        val loginKey = body.key("login") ?: throw BwError("This item has no login part")
        val login = JSONObject((body.optJSONObject(loginKey) ?: throw BwError("This item has no login part")).toString())
        val oldEnc = login.str("password")
        if (newPassword != null) {
            login.put("password", BwCrypto.encryptString(newPassword, e.keys))
            login.put("passwordRevisionDate", now())
        }
        if (newUsername != null) login.put("username", BwCrypto.encryptString(newUsername, e.keys))
        body.put(loginKey, login)
        if (newPassword != null && oldEnc != null) {
            val hist = JSONArray()
            hist.put(JSONObject().put("password", oldEnc).put("lastUsedDate", now()))
            src.arr("passwordHistory")?.let { for (i in 0 until it.length()) hist.put(it.get(i)) }
            body.put("passwordHistory", hist)
        }
        return body
    }

    /** Puts a cipher the server just sent back into the cached sync data (replace by id, or add). */
    fun merge(sync: JSONObject, cipher: JSONObject) {
        val k = sync.key("ciphers") ?: "ciphers"
        val old = sync.optJSONArray(k) ?: JSONArray()
        val id = cipher.str("id")
        val out = JSONArray()
        var done = false
        for (i in 0 until old.length()) {
            val c = old.optJSONObject(i)
            if (c != null && id != null && c.str("id") == id) { out.put(cipher); done = true } else out.put(old.get(i))
        }
        if (!done) out.put(cipher)
        sync.put(k, out)
    }
}
