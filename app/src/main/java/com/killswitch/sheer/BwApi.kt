package com.killswitch.sheer

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Base64

/** Case-insensitive JSON reading: Bitwarden answers camelCase, Vaultwarden and old servers PascalCase. */
/** The key names. `names()` rather than `keys()`: the plain JVM org.json has a raw Iterator there, Android's a typed one. */
internal fun JSONObject.names2(): List<String> { val n = names() ?: return emptyList(); return (0 until n.length()).map { n.getString(it) } }
internal fun JSONObject.key(name: String): String? {
    if (has(name)) return name
    return names2().firstOrNull { it.equals(name, ignoreCase = true) }
}
internal fun JSONObject.str(name: String): String? { val k = key(name) ?: return null; return if (isNull(k)) null else optString(k, "").takeIf { it.isNotEmpty() } }
internal fun JSONObject.obj(name: String): JSONObject? { val k = key(name) ?: return null; return optJSONObject(k) }
internal fun JSONObject.arr(name: String): JSONArray? { val k = key(name) ?: return null; return optJSONArray(k) }
internal fun JSONObject.int(name: String): Int? { val k = key(name) ?: return null; return if (isNull(k)) null else optInt(k) }

/** Where an account lives: the identity server (login) and the API server (vault). */
class BwServer(val label: String, val identity: String, val api: String) {
    companion object {
        val COM = BwServer("bitwarden.com", "https://identity.bitwarden.com", "https://api.bitwarden.com")
        val EU = BwServer("bitwarden.eu", "https://identity.bitwarden.eu", "https://api.bitwarden.eu")

        /** A self-hosted address (Bitwarden or Vaultwarden). https only, except for a server on the same machine or network. */
        fun custom(typed: String): BwServer {
            var u = typed.trim().trimEnd('/')
            if (u.isEmpty()) throw BwError("Type the address of your server")
            if (!u.contains("://")) u = "https://$u"
            val uri = try { URI(u) } catch (e: Exception) { throw BwError("That is not a web address") }
            val host = uri.host ?: throw BwError("That is not a web address")
            val scheme = uri.scheme?.lowercase()
            if (scheme != "https" && !(scheme == "http" && isLocal(host))) throw BwError("Use an https address. Plain http is only allowed for a server on your own network.")
            return BwServer(host, "$u/identity", "$u/api")
        }

        private fun isLocal(h: String): Boolean {
            if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan")) return true
            val p = h.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size != 4) return false
            return p[0] == 127 || p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
        }

        fun parse(s: String): BwServer { val p = s.split('|'); return BwServer(p[0], p[1], p[2]) }
    }
    fun pack() = "$label|$identity|$api"
    val official get() = this === COM || this === EU || identity == COM.identity || identity == EU.identity
}

class BwTokens(val access: String, val refresh: String?, val expiresInSec: Long)

sealed class BwLoginResult {
    /** [key] is the encrypted user key the server stores for the account. */
    class Ok(val tokens: BwTokens, val key: String) : BwLoginResult()
    class TwoFactor(val providers: List<Int>, val hints: Map<Int, String>) : BwLoginResult()
    object NewDevice : BwLoginResult()
    class Wrong(val message: String) : BwLoginResult()
}

/** The second-step answer typed by the person. provider: 0 authenticator, 1 email code, 3 YubiKey. */
class BwSecondStep(val provider: Int, val token: String, val remember: Boolean = false)

/**
 * The documented Bitwarden client protocol over plain HttpURLConnection. No Android types, so a local test server can stand in for Bitwarden.
 * Bitwarden's servers want three headers on every request (Bitwarden-Client-Name, Bitwarden-Client-Version, Device-Type); missing = 400,
 * unsupported = 403. Self-hosted servers do not check them. [CLIENT_VERSION] must be at least 2026.10.1: accounts on Bitwarden's version 2
 * encryption (every new account) are refused for older clients, and Sheer reads and writes version 2 since the COSE support was added.
 */
class BwClient(val server: BwServer, val deviceId: String, private val deviceName: String = "Sheer browser", private val agent: String = "Sheer") {
    companion object {
        const val CLIENT_NAME = "cli"
        const val CLIENT_VERSION = "2026.11.0"
        const val DEVICE_TYPE = 8
        const val MAX_REPLY = 100 * 1024 * 1024
    }

    class Reply(val status: Int, val body: String) {
        val json: JSONObject? get() = try { JSONObject(body) } catch (e: Exception) { null }
    }

    private fun call(method: String, url: String, form: Map<String, String>? = null, json: JSONObject? = null, token: String? = null, extra: Map<String, String> = emptyMap()): Reply {
        try {
            OwnNet.guard()
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = method
            c.connectTimeout = 20000
            c.readTimeout = 30000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", agent)
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Bitwarden-Client-Name", CLIENT_NAME)
            c.setRequestProperty("Bitwarden-Client-Version", CLIENT_VERSION)
            c.setRequestProperty("Device-Type", DEVICE_TYPE.toString())
            if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
            extra.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val body: ByteArray? = when {
                form != null -> form.entries.joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }.toByteArray()
                json != null -> json.toString().toByteArray(Charsets.UTF_8)
                else -> null
            }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", if (form != null) "application/x-www-form-urlencoded; charset=utf-8" else "application/json; charset=utf-8")
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            // A reply is never bigger than a big vault; an endless one from a hostile server must not fill the phone's memory.
            val text = stream?.use { st ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    val n = st.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_REPLY) throw BwError("${server.label} sent a reply that is far too big, so Sheer stopped", BwError.Kind.Blocked)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            } ?: ""
            c.disconnect()
            return Reply(code, text)
        } catch (e: IOException) {
            throw BwError("Could not reach ${server.label}: ${e.message ?: e.javaClass.simpleName}", BwError.Kind.Network)
        }
    }

    /** An answer that is not Bitwarden's JSON at all (a bot-protection page, a proxy error) is told apart from a normal "no". */
    private fun refused(r: Reply): BwError {
        val j = r.json
        val msg = j?.str("error_description") ?: j?.obj("ErrorModel")?.str("Message") ?: j?.str("message") ?: j?.str("error")
        return if (j == null) BwError("${server.label} answered HTTP ${r.status} with a web page instead of Bitwarden's reply. It may be blocking this app as automated traffic.", BwError.Kind.Blocked)
        else BwError((msg ?: "The server said no") + " (HTTP ${r.status})", if (r.status == 403 || r.status == 429) BwError.Kind.Blocked else BwError.Kind.Other)
    }

    /** [salt] is what Bitwarden mixes into the master key. For most accounts it is the email, but the server may say otherwise. */
    class Prelogin(val kdf: BwKdf, val salt: String?)

    fun prelogin(email: String): Prelogin {
        val reply = call("POST", server.identity + "/accounts/prelogin", json = JSONObject().put("email", email.trim())) // the older path, kept by Bitwarden and understood by Vaultwarden
        if (reply.status != 200) throw refused(reply)
        val j = reply.json ?: throw refused(reply)
        val ks = j.obj("kdfSettings")
        val type = j.int("kdf") ?: ks?.int("kdfType") ?: ks?.int("kdf") ?: 0
        val iter = j.int("kdfIterations") ?: ks?.int("iterations") ?: ks?.int("kdfIterations") ?: if (type == 0) 600000 else 3
        val mem = j.int("kdfMemory") ?: ks?.int("memory") ?: ks?.int("kdfMemory") ?: 0
        val par = j.int("kdfParallelism") ?: ks?.int("parallelism") ?: ks?.int("kdfParallelism") ?: 0
        return Prelogin(BwKdf(type, iter, mem, par), j.str("salt"))
    }

    private fun tokens(j: JSONObject): BwTokens {
        val access = j.str("access_token") ?: throw BwError("The server's login answer had no access token")
        return BwTokens(access, j.str("refresh_token"), j.optLong("expires_in", 3600))
    }

    /** Password login. [otp] is the code Bitwarden emailed for a new device. */
    fun login(email: String, passwordHash: String, step: BwSecondStep? = null, otp: String? = null): BwLoginResult {
        val f = linkedMapOf(
            "grant_type" to "password", "username" to email.trim(), "password" to passwordHash,
            "scope" to "api offline_access", "client_id" to CLIENT_NAME,
            "deviceType" to DEVICE_TYPE.toString(), "deviceIdentifier" to deviceId, "deviceName" to deviceName, "devicePushToken" to "",
        )
        if (step != null) { f["twoFactorToken"] = step.token; f["twoFactorProvider"] = step.provider.toString(); f["twoFactorRemember"] = if (step.remember) "1" else "0" }
        if (otp != null) f["newDeviceOtp"] = otp
        val mail = Base64.getUrlEncoder().withoutPadding().encodeToString(email.trim().toByteArray())
        val r = call("POST", server.identity + "/connect/token", form = f, extra = mapOf("Auth-Email" to mail))
        val j = r.json
        if (r.status == 200) {
            j ?: throw refused(r)
            val key = j.str("Key") ?: j.obj("UserDecryptionOptions")?.obj("MasterPasswordUnlock")?.str("MasterKeyEncryptedUserKey") ?: throw BwError("The server's login answer had no key. Is this account's key setup supported?", BwError.Kind.Unsupported)
            return BwLoginResult.Ok(tokens(j), key)
        }
        if (j == null) throw refused(r)
        val desc = (j.str("error_description") ?: "")
        val model = j.obj("ErrorModel")?.str("Message") ?: j.str("message") ?: ""
        val all = "$desc $model".lowercase()
        if (all.contains("new device verification required")) return BwLoginResult.NewDevice
        if (all.contains("invalid new device otp")) return BwLoginResult.Wrong("That code is wrong or expired")
        val provs = twoFactorProviders(j)
        if (provs != null && (all.contains("two factor required") || (provs.isNotEmpty() && step == null))) {
            val hints = HashMap<Int, String>()
            j.obj("TwoFactorProviders2")?.let { p2 ->
                p2.names2().forEach { k ->
                    val h = p2.optJSONObject(k)?.let { o -> o.str("Email") }
                    val id = k.toIntOrNull()
                    if (h != null && id != null) hints[id] = h
                }
            }
            return BwLoginResult.TwoFactor(provs, hints)
        }
        if (provs != null && step != null) return BwLoginResult.Wrong(model.ifEmpty { "That code was not accepted" })
        if (desc == "invalid_username_or_password" || all.contains("username or password is incorrect")) return BwLoginResult.Wrong(model.ifEmpty { "Email or master password is wrong" })
        if (all.contains("invalid_client_version") || all.contains("please update your app")) {
            throw BwError("Bitwarden says Sheer is too old for this account (${CLIENT_VERSION}). Sheer needs an update, or Bitwarden changed its minimum version again.", BwError.Kind.Unsupported)
        }
        if (all.contains("captcha")) throw BwError("Bitwarden wants a captcha for this login, which Sheer cannot show. Try again later or log in once with another app on this phone first.", BwError.Kind.Blocked)
        throw refused(r)
    }

    private fun twoFactorProviders(j: JSONObject): List<Int>? {
        val a = j.arr("TwoFactorProviders")
        if (a != null) return (0 until a.length()).mapNotNull { a.opt(it)?.toString()?.toIntOrNull() }
        val o = j.obj("TwoFactorProviders2") ?: return null
        val ids = ArrayList<Int>()
        o.names2().forEach { k -> k.toIntOrNull()?.let { ids.add(it) } }
        return ids
    }

    /** Asks the server to email a two-step code (needed when email is not the account's first choice; harmless otherwise). */
    fun sendEmailCode(email: String, passwordHash: String) {
        call("POST", server.api + "/two-factor/send-email-login", json = JSONObject().put("email", email.trim()).put("masterPasswordHash", passwordHash).put("deviceIdentifier", deviceId))
    }

    fun refresh(refreshToken: String): BwTokens {
        val r = call("POST", server.identity + "/connect/token", form = mapOf("grant_type" to "refresh_token", "client_id" to CLIENT_NAME, "refresh_token" to refreshToken))
        if (r.status != 200) throw if (r.status == 400 || r.status == 401) BwError("The saved login expired. Add the account again.", BwError.Kind.WrongPassword) else refused(r)
        return tokens(r.json ?: throw refused(r))
    }

    /** The whole vault, still encrypted (JSON text). A 401 is reported as [BwError.Kind.Locked] so the caller can refresh the token once. */
    fun sync(access: String): String {
        val r = call("GET", server.api + "/sync?excludeDomains=true", token = access)
        if (r.status == 401) throw BwError("token expired", BwError.Kind.Locked)
        if (r.status != 200) throw refused(r)
        return r.body
    }

    fun createCipher(access: String, body: JSONObject): JSONObject {
        val r = call("POST", server.api + "/ciphers", json = body, token = access)
        if (r.status == 401) throw BwError("token expired", BwError.Kind.Locked)
        if (r.status != 200) throw refused(r)
        return r.json ?: throw refused(r)
    }

    fun updateCipher(access: String, id: String, body: JSONObject): JSONObject {
        val r = call("PUT", server.api + "/ciphers/$id", json = body, token = access)
        if (r.status == 401) throw BwError("token expired", BwError.Kind.Locked)
        if (r.status != 200) throw refused(r)
        return r.json ?: throw refused(r)
    }
}
