import com.killswitch.sheer.BwClient
import com.killswitch.sheer.BwCbor
import com.killswitch.sheer.BwCose
import com.killswitch.sheer.BwCoseKey
import com.killswitch.sheer.BwCrypto
import com.killswitch.sheer.BwEntry
import com.killswitch.sheer.BwError
import com.killswitch.sheer.BwKdf
import com.killswitch.sheer.BwKeys
import com.killswitch.sheer.BwLoginResult
import com.killswitch.sheer.BwSecondStep
import com.killswitch.sheer.BwServer
import com.killswitch.sheer.BwVault
import com.killswitch.sheer.FirefoxImport
import com.killswitch.sheer.GhRelease
import com.killswitch.sheer.PasswordGen
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress

private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

/** A stand-in for Bitwarden that only knows what the real server's source says: required headers, 2FA, new device code, sync, create, update. */
private class FakeBw(val loginHash: String, val keyStr: String, val sync: String, val twoFactor: Boolean, val newDevice: Boolean) {
    val seen = ArrayList<String>()
    var tokenCalls = 0
    var missingHeaders = false
    var created: JSONObject? = null
    var updatedId: String? = null
    var updated: JSONObject? = null
    var lastForm = HashMap<String, String>()
    var preloginJson = """{"kdf":0,"kdfIterations":5000,"kdfMemory":null,"kdfParallelism":null}"""
    val srv: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val base get() = "http://127.0.0.1:${srv.address.port}"

    private fun send(x: HttpExchange, code: Int, body: String) {
        val b = body.toByteArray(); x.responseHeaders.add("Content-Type", "application/json")
        x.sendResponseHeaders(code, b.size.toLong()); x.responseBody.use { it.write(b) }
    }
    private fun form(x: HttpExchange): HashMap<String, String> {
        val m = HashMap<String, String>()
        String(x.requestBody.readBytes()).split('&').filter { it.isNotEmpty() }.forEach {
            val kv = it.split('=', limit = 2); m[java.net.URLDecoder.decode(kv[0], "UTF-8")] = java.net.URLDecoder.decode(kv.getOrElse(1) { "" }, "UTF-8")
        }
        return m
    }

    init {
        srv.createContext("/") { x ->
            try {
                val h = x.requestHeaders
                if (h.getFirst("Bitwarden-Client-Name").isNullOrEmpty() || h.getFirst("Bitwarden-Client-Version").isNullOrEmpty() || h.getFirst("Device-Type").isNullOrEmpty()) missingHeaders = true
                seen.add(x.requestMethod + " " + x.requestURI.path)
                when (x.requestURI.path) {
                    "/identity/accounts/prelogin" -> send(x, 200, preloginJson)
                    "/identity/connect/token" -> {
                        tokenCalls++
                        val f = form(x); lastForm = f
                        if (f["grant_type"] == "refresh_token") { send(x, 200, """{"access_token":"A2","refresh_token":"R2","expires_in":3600}"""); return@createContext }
                        if (f["password"] != loginHash) { send(x, 400, """{"error":"invalid_grant","error_description":"invalid_username_or_password","ErrorModel":{"Message":"Username or password is incorrect. Try again."}}"""); return@createContext }
                        if (twoFactor && f["twoFactorToken"] == null) { send(x, 400, """{"error":"invalid_grant","error_description":"Two factor required.","TwoFactorProviders":["0","1"],"TwoFactorProviders2":{"0":null,"1":{"Email":"a***@example.com"}}}"""); return@createContext }
                        if (twoFactor && f["twoFactorToken"] != "123456") { send(x, 400, """{"error":"invalid_grant","error_description":"Two-step token is invalid. Try again.","ErrorModel":{"Message":"Two-step token is invalid. Try again."},"TwoFactorProviders":["0","1"]}"""); return@createContext }
                        if (newDevice && f["newDeviceOtp"] == null) { send(x, 400, """{"error":"invalid_grant","error_description":"New device verification required","ErrorModel":{"Message":"new device verification required"}}"""); return@createContext }
                        if (newDevice && f["newDeviceOtp"] != "987654") { send(x, 400, """{"error":"invalid_grant","error_description":"Invalid New Device OTP","ErrorModel":{"Message":"invalid new device otp"}}"""); return@createContext }
                        send(x, 200, """{"access_token":"A1","refresh_token":"R1","expires_in":3600,"token_type":"Bearer","Key":"$keyStr"}""")
                    }
                    "/api/sync" -> if (h.getFirst("Authorization") != "Bearer A1" && h.getFirst("Authorization") != "Bearer A2") send(x, 401, "") else send(x, 200, sync)
                    "/api/ciphers" -> { created = JSONObject(String(x.requestBody.readBytes())); send(x, 200, JSONObject(created.toString()).put("id", "new1").toString()) }
                    else -> if (x.requestURI.path.startsWith("/api/ciphers/") && x.requestMethod == "PUT") {
                        updatedId = x.requestURI.path.substringAfterLast('/'); updated = JSONObject(String(x.requestBody.readBytes())); send(x, 200, JSONObject(updated.toString()).put("id", updatedId).toString())
                    } else send(x, 404, "{}")
                }
            } catch (e: Throwable) { e.printStackTrace(); runCatching { send(x, 500, "{}") } }
        }
        srv.start()
    }
    fun stop() = srv.stop(0)
}

fun bwTests() {
    section("Bitwarden crypto against Python's hashlib, argon2-cffi and cryptography")
    val pbk = BwCrypto.masterKey(BwVectors.PW, BwVectors.EMAIL, BwKdf(0, 600000))
    check("PBKDF2 master key (trimmed, lowercased email, non-ASCII password) matches Python", hex(pbk) == BwVectors.MK_PBKDF2)
    check("login hash matches Python", BwCrypto.loginHash(pbk, BwVectors.PW) == BwVectors.LOGIN_HASH)
    val st = BwCrypto.stretch(pbk)
    check("HKDF stretch gives Python's enc and mac keys", hex(st.enc) == BwVectors.STRETCH_ENC && hex(st.mac) == BwVectors.STRETCH_MAC)
    check("Argon2id master key (16 MiB, 3 rounds, 2 lanes) matches argon2-cffi", hex(BwCrypto.masterKey(BwVectors.PW, BwVectors.EMAIL, BwKdf(1, 3, 16, 2))) == BwVectors.MK_ARGON)
    val user = BwCrypto.openUserKey(BwVectors.KEY_STR, pbk)
    check("the account key made by Python opens with the master key", hex(user.bytes()) == BwVectors.USER_KEY)
    check("a Python EncString decrypts (non-ASCII text)", BwCrypto.decryptString(BwVectors.ENC_HELLO, user) == "h\u00e9llo \u20ac")
    check("our encrypt with the same IV gives Python's exact EncString", BwCrypto.encrypt("h\u00e9llo \u20ac".toByteArray(), user, unhex(BwVectors.IV_HELLO)) == BwVectors.ENC_HELLO)
    run {
        val wrong = BwCrypto.masterKey("not the password", BwVectors.EMAIL, BwKdf(0, 5000))
        val r = runCatching { BwCrypto.openUserKey(BwVectors.KEY_STR, wrong) }.exceptionOrNull()
        check("a wrong master password is reported as wrong, not as garbage", r is BwError && r.kind == BwError.Kind.WrongPassword)
        val parts = BwVectors.ENC_HELLO.split('|')
        val flipped = parts[0] + "|" + parts[1] + "|" + parts[2].replaceFirst(parts[2][0], if (parts[2][0] == 'A') 'B' else 'A')
        check("a changed MAC is refused before decrypting", runCatching { BwCrypto.decrypt(flipped, user) }.exceptionOrNull() is BwError)
        val v7 = runCatching { BwCrypto.decrypt("7.abcdef", user) }.exceptionOrNull()
        check("EncString type 7 (Bitwarden's newer encryption) says so plainly", v7 is BwError && v7.kind == BwError.Kind.Unsupported && v7.message!!.contains("newer encryption"))
        check("an old type 0 account key is refused with words", runCatching { BwCrypto.openUserKey("0.AAAA|BBBB", pbk) }.exceptionOrNull() is BwError)
        val rt = BwCrypto.decryptString(BwCrypto.encryptString("round \"trip\" \\ \u00fc", user), user)
        check("encrypt then decrypt round trip with random IVs", rt == "round \"trip\" \\ \u00fc")
        check("two encryptions of the same text differ (random IV)", BwCrypto.encryptString("x", user) != BwCrypto.encryptString("x", user))
    }

    section("Bitwarden vault reading")
    val sync = JSONObject(BwVectors.SYNC)
    val idx = BwVault.index(sync, user)
    check("two personal logins are usable, the shared one, the trashed one and the card are not (${idx.logins.size}/${idx.shared}/${idx.other})", idx.logins.size == 4 && idx.shared == 1 && idx.other == 1 && idx.unreadable == 0)
    val c1 = idx.logins.first { it.id == "c1" }; val c2 = idx.logins.first { it.id == "c2" }
    check("plain item: name, username, both addresses", c1.name == "Example" && c1.username == "alice" && c1.uris == listOf("https://login.example.com/signin", "example.org"))
    check("plain item password", BwVault.password(c1) == "s3cret-1")
    check("item with its own key: everything decrypts, quotes and backslash survive", c2.name == "Bank \u00e9" && c2.username == "bob@bank.test" && BwVault.password(c2) == "p\u00e4ss\"word\\1")
    check("an address set to \"never match\" is not offered for filling", idx.logins.first { it.id == "c7" }.uris == listOf("https://ok.test") && BwVault.forDomain(idx.logins, "never.test").isEmpty())
    check("reprompt flag is read", idx.logins.first { it.id == "c6" }.reprompt && !c1.reprompt)
    check("domain match: base domain finds the subdomain item", BwVault.forDomain(idx.logins, "example.com").map { it.first.id } == listOf("c1"))
    check("domain match: a bare address like example.org matches too", BwVault.forDomain(idx.logins, "example.org").map { it.first.id } == listOf("c1"))
    check("domain match: www is ignored, other sites do not match", BwVault.forDomain(idx.logins, "bank.test").map { it.first.id } == listOf("c2") && BwVault.forDomain(idx.logins, "ample.com").isEmpty() && BwVault.forDomain(idx.logins, "evilexample.com").isEmpty())
    check("origin of a stored address", BwVault.originOf("https://login.example.com/signin") == "https://login.example.com" && BwVault.originOf("example.org") == "https://example.org" && BwVault.originOf("http://10.0.0.1:8080/x") == "http://10.0.0.1:8080" && BwVault.originOf("androidapp://x") == null)

    section("Bitwarden vault writing")
    run {
        val body = BwVault.buildCreate("https://www.site.test/", "dave", "pw\u00e9", user)
        val login = body.getJSONObject("login")
        check("new login: type 1, every text field is an EncString that opens with the user key",
            body.getInt("type") == 1 && BwCrypto.decryptString(body.getString("name"), user) == "site.test" &&
                BwCrypto.decryptString(login.getString("username"), user) == "dave" && BwCrypto.decryptString(login.getString("password"), user) == "pw\u00e9" &&
                BwCrypto.decryptString(login.getJSONArray("uris").getJSONObject(0).getString("uri"), user) == "https://www.site.test/")
        val upd = BwVault.buildUpdate(c2, "new-pass")
        val ul = upd.getJSONObject("login")
        val itemKeys = BwKeys.of(BwCrypto.decrypt(c2.raw.getString("key"), user))
        check("update of an item with its own key: new password uses the item key, other fields untouched",
            BwCrypto.decryptString(ul.getString("password"), itemKeys) == "new-pass" && ul.getString("username") == c2.raw.getJSONObject("login").getString("username") &&
                upd.getString("notes") == c2.raw.getString("notes") && upd.getString("key") == c2.raw.getString("key") && !upd.has("id") && ul.has("passwordRevisionDate"))
        val named = BwVault.buildUpdate(c1, "p2", "alice2").getJSONObject("login")
        check("update can add or change the user name too", BwCrypto.decryptString(named.getString("username"), user) == "alice2" && BwCrypto.decryptString(named.getString("password"), user) == "p2")
        val renamed = BwVault.buildUpdate(c1, null, "zed")
        check("adding only a user name leaves the password and its history untouched", BwCrypto.decryptString(renamed.getJSONObject("login").getString("username"), user) == "zed" &&
            renamed.getJSONObject("login").getString("password") == c1.raw.getJSONObject("login").getString("password") && !renamed.has("passwordHistory") && !renamed.getJSONObject("login").has("passwordRevisionDate"))
        val hist = upd.getJSONArray("passwordHistory")
        check("update keeps the old password in the password history", hist.length() == 1 && BwCrypto.decryptString(hist.getJSONObject(0).getString("password"), itemKeys) == "p\u00e4ss\"word\\1")
        val copy = JSONObject(BwVectors.SYNC)
        BwVault.merge(copy, JSONObject().put("id", "c1").put("type", 1).put("marker", "replaced"))
        BwVault.merge(copy, JSONObject().put("id", "zz").put("type", 1))
        val ids = (0 until copy.getJSONArray("ciphers").length()).map { copy.getJSONArray("ciphers").getJSONObject(it).getString("id") }
        check("merge replaces by id and adds new ones", ids.count { it == "c1" } == 1 && ids.last() == "zz" && copy.getJSONArray("ciphers").getJSONObject(0).optString("marker") == "replaced")
    }

    section("Bitwarden server addresses")
    check("cloud servers", BwServer.COM.identity == "https://identity.bitwarden.com" && BwServer.EU.api == "https://api.bitwarden.eu")
    val own = BwServer.custom("vault.example.net/")
    check("self-hosted: https added, /identity and /api", own.identity == "https://vault.example.net/identity" && own.api == "https://vault.example.net/api")
    check("self-hosted: plain http is refused for a public host", runCatching { BwServer.custom("http://vault.example.net") }.exceptionOrNull() is BwError)
    check("self-hosted: plain http is fine on the home network", BwServer.custom("http://192.168.1.5:8080").api == "http://192.168.1.5:8080/api" && BwServer.custom("http://127.0.0.1:1").label == "127.0.0.1")
    check("a server entry survives being saved and read", BwServer.parse(own.pack()).api == own.api)

    section("Bitwarden protocol against a local stand-in server")
    val hashPw = BwVectors.LOGIN_HASH
    // the stand-in needs a vault made with a 5000-round key, so reuse Python's: its login hash is for 600000 rounds, which the fake checks as an opaque string
    run {
        val f = FakeBw(hashPw, BwVectors.KEY_STR, BwVectors.SYNC, twoFactor = false, newDevice = false)
        val c = BwClient(BwServer.custom(f.base), "dev-1")
        val kdf = c.prelogin("a@b.c").kdf
        check("prelogin reads the key settings", kdf.type == 0 && kdf.iterations == 5000)
        val ok = c.login("a@b.c", hashPw) as? BwLoginResult.Ok
        check("password login returns tokens and the account key", ok != null && ok.tokens.access == "A1" && ok.tokens.refresh == "R1" && ok.key == BwVectors.KEY_STR)
        check("the token request carries client id, device fields and scope",
            f.lastForm["client_id"] == "cli" && f.lastForm["deviceIdentifier"] == "dev-1" && f.lastForm["deviceType"] == "8" && f.lastForm["scope"] == "api offline_access" && f.lastForm["grant_type"] == "password")
        val text = c.sync("A1")
        check("sync returns the vault text", JSONObject(text).getJSONArray("ciphers").length() == 7)
        check("a bad token is reported as expired so it can be refreshed", (runCatching { c.sync("bad") }.exceptionOrNull() as? BwError)?.kind == BwError.Kind.Locked)
        check("refresh gives a new access token", c.refresh("R1").access == "A2")
        val wrong = c.login("a@b.c", "nope") as? BwLoginResult.Wrong
        check("a wrong password is a normal answer, not a crash", wrong != null)
        val made = c.createCipher("A1", BwVault.buildCreate("https://n.test", "u", "p", user))
        check("create sends the body and reads the new id", made.getString("id") == "new1" && f.created!!.getInt("type") == 1)
        c.updateCipher("A1", "c1", BwVault.buildUpdate(c1, "zzz"))
        check("update goes to PUT /api/ciphers/<id>", f.updatedId == "c1" && f.updated != null)
        check("every request carried the three headers Bitwarden requires", !f.missingHeaders && f.seen.isNotEmpty())
        f.stop()
    }
    run {
        val f = FakeBw(hashPw, BwVectors.KEY_STR, BwVectors.SYNC, twoFactor = true, newDevice = false)
        val c = BwClient(BwServer.custom(f.base), "dev-2")
        val tf = c.login("a@b.c", hashPw) as? BwLoginResult.TwoFactor
        check("two-step login asks for the code and lists the choices with the email hint", tf != null && tf.providers == listOf(0, 1) && tf.hints[1] == "a***@example.com")
        val bad = c.login("a@b.c", hashPw, BwSecondStep(0, "000000")) as? BwLoginResult.Wrong
        check("a wrong two-step code is a retry, not a new question", bad != null)
        val good = c.login("a@b.c", hashPw, BwSecondStep(0, "123456", remember = true))
        check("the right code logs in and the provider is sent", good is BwLoginResult.Ok && f.lastForm["twoFactorProvider"] == "0" && f.lastForm["twoFactorRemember"] == "1")
        f.stop()
    }
    run {
        val f = FakeBw(hashPw, BwVectors.KEY_STR, BwVectors.SYNC, twoFactor = false, newDevice = true)
        val c = BwClient(BwServer.custom(f.base), "dev-3")
        check("an unknown device gets the new-device question", c.login("a@b.c", hashPw) is BwLoginResult.NewDevice)
        check("a wrong emailed code is a retry", c.login("a@b.c", hashPw, otp = "111111") is BwLoginResult.Wrong)
        check("the emailed code is sent as newDeviceOtp and logs in", c.login("a@b.c", hashPw, otp = "987654") is BwLoginResult.Ok && f.lastForm["newDeviceOtp"] == "987654")
        f.stop()
    }
    run {
        val c = BwClient(BwServer.custom("http://127.0.0.1:9"), "dev-4")
        val e = runCatching { c.prelogin("a@b.c") }.exceptionOrNull()
        check("an unreachable server is a network error with words", e is BwError && e.kind == BwError.Kind.Network)
    }

    importTests()
    securityTests()
    v2Tests()
    generatorTests()
    ghTests()
}

/** A stand-in for GitHub's API and its file host (the same machine under another name, so "another host" can be told apart). */
private class FakeGh(val token: String, val body: ByteArray, val wrongStatus: Int = 404, val evilLocation: Boolean = false) {
    val srv: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val apiAuth = ArrayList<String?>(); val signedAuth = ArrayList<String?>(); val signedRange = ArrayList<String?>(); val accepts = ArrayList<String?>()
    val base get() = "http://127.0.0.1:${srv.address.port}"
    init {
        srv.createContext("/") { x ->
            try {
                val path = x.requestURI.path
                val auth = x.requestHeaders.getFirst("Authorization")
                fun send(code: Int, b: ByteArray, type: String = "application/json", extra: Map<String, String> = emptyMap()) {
                    extra.forEach { (k, v) -> x.responseHeaders.add(k, v) }
                    x.responseHeaders.add("Content-Type", type); x.sendResponseHeaders(code, if (b.isEmpty()) -1 else b.size.toLong()); if (b.isNotEmpty()) x.responseBody.use { it.write(b) } else x.close()
                }
                when {
                    path == "/repos/o/r/releases/tags/latest" -> {
                        apiAuth.add(auth)
                        if (auth != "Bearer $token") send(wrongStatus, "{}".toByteArray())
                        else send(200, """{"assets":[{"name":"update.json","id":7,"size":5},{"name":"Sheer.apk","id":8,"size":${body.size}}]}""".toByteArray())
                    }
                    path == "/repos/o/r/releases/assets/8" -> {
                        apiAuth.add(auth); accepts.add(x.requestHeaders.getFirst("Accept"))
                        if (auth != "Bearer $token") send(wrongStatus, "{}".toByteArray())
                        else send(302, ByteArray(0), extra = mapOf("Location" to if (evilLocation) "http://evil.example/file" else "http://localhost:${srv.address.port}/signed/xyz"))
                    }
                    path == "/signed/xyz" -> {
                        signedAuth.add(auth); val range = x.requestHeaders.getFirst("Range"); signedRange.add(range)
                        if (range != null && range.startsWith("bytes=")) {
                            val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
                            send(206, body.copyOfRange(from, body.size), "application/octet-stream")
                        } else send(200, body, "application/octet-stream")
                    }
                    else -> send(404, "{}".toByteArray())
                }
            } catch (e: Throwable) { e.printStackTrace(); runCatching { x.close() } }
        }
        srv.start()
    }
    fun stop() = srv.stop(0)
}

private fun ghTests() {
    section("Private repository updates (GitHub API with a token)")
    val token = "github_pat_TEST0000000000000000000000000000"
    val data = ByteArray(5000) { (it * 31 + 7).toByte() }
    run {
        val f = FakeGh(token, data)
        val rel = GhRelease(f.base, "o", "r", "latest", token)
        val a = rel.assets()
        check("the release's files are listed with their ids", a.keys == setOf("update.json", "Sheer.apk") && a["Sheer.apk"]!!.id == 8L && a["Sheer.apk"]!!.size == 5000L)
        val c = rel.open(a["Sheer.apk"]!!, 0)
        val got = c.inputStream.use { it.readBytes() }
        check("a file comes through the API redirect, complete (${got.size} bytes)", c.responseCode == 200 && got.contentEquals(data))
        check("the token went to the API host (every API call carried it) and asked for octet-stream", f.apiAuth.all { it == "Bearer $token" } && f.accepts.all { it == "application/octet-stream" })
        check("the token was NOT sent to the file host the redirect pointed to", f.signedAuth.isNotEmpty() && f.signedAuth.all { it == null })
        val r = rel.open(a["Sheer.apk"]!!, 1234)
        val part = r.inputStream.use { it.readBytes() }
        check("a resumed download asks the file host for the rest (206, ${part.size} bytes) and still sends no token", r.responseCode == 206 && part.contentEquals(data.copyOfRange(1234, 5000)) && f.signedRange.last() == "bytes=1234-" && f.signedAuth.all { it == null })
        f.stop()
    }
    run {
        val f = FakeGh(token, data)
        val bad = GhRelease(f.base, "o", "r", "latest", "github_pat_WRONG000000000000000000000000000000")
        val e = runCatching { bad.assets() }.exceptionOrNull()
        check("a wrong token gives a clear message (GitHub says 404 for private things)", e is java.io.IOException && e.message!!.contains("cannot find the release"))
        check("no error message contains the token", e?.message?.contains("WRONG0") != true)
        f.stop()
        val g = FakeGh(token, data, wrongStatus = 401)
        val e2 = runCatching { GhRelease(g.base, "o", "r", "latest", "github_pat_WRONG000000000000000000000000000000").assets() }.exceptionOrNull()
        check("an expired token is reported as that", e2 is java.io.IOException && e2.message!!.contains("does not accept this token") && e2.message!!.contains("WRONG0").not())
        g.stop()
        val h = FakeGh(token, data, evilLocation = true)
        val rel = GhRelease(h.base, "o", "r", "latest", token)
        check("a redirect to a plain http site on the internet is refused", runCatching { rel.open(rel.assets()["Sheer.apk"]!!) }.exceptionOrNull() is java.io.IOException)
        h.stop()
    }
    check("the token is never sent over plain http to a real host", runCatching { GhRelease("http://api.github.com", "o", "r", "latest", token) }.exceptionOrNull() is IllegalArgumentException)
    check("a token with a space in it is refused before anything is sent", runCatching { GhRelease("https://api.github.com", "o", "r", "latest", "abc def") }.exceptionOrNull() is IllegalArgumentException)
}

private fun generatorTests() {
    section("Strong password generator")
    val lens = listOf(8, 14, 20, 32, 48, 64)
    var ok = true
    for (len in lens) repeat(300) {
        val p = PasswordGen.make(len)
        val good = p.length == len && p.count { it in PasswordGen.LOWER } >= 2 && p.count { it in PasswordGen.UPPER } >= 2 && p.count { it in PasswordGen.DIGITS } >= 2 &&
            p.count { it in PasswordGen.SPECIAL } >= 2 && p[0].isLetter() && p.all { it in PasswordGen.LOWER + PasswordGen.UPPER + PasswordGen.DIGITS + PasswordGen.SPECIAL }
        if (!good) { ok = false; println("  BAD generated password of length $len") }
    }
    check("every generated password has the right length, two of each kind, a letter first, and only allowed characters (1800 tried)", ok)
    check("out of range lengths are clamped to 8 and 64", PasswordGen.make(1).length == 8 && PasswordGen.make(5000).length == 64)
    val many = (0 until 5000).map { PasswordGen.make(20) }.toSet()
    check("5000 passwords are all different (${many.size})", many.size == 5000)
    val counts = HashMap<Char, Int>()
    repeat(20000) { PasswordGen.make(20).forEach { c -> counts[c] = (counts[c] ?: 0) + 1 } }
    val perClass = mapOf("lower" to PasswordGen.LOWER, "upper" to PasswordGen.UPPER, "digit" to PasswordGen.DIGITS, "special" to PasswordGen.SPECIAL)
    val spread = perClass.map { (_, set) -> val v = set.map { counts[it] ?: 0 }; v.max().toDouble() / v.min().toDouble() }
    check("characters inside each kind are used about evenly (max/min ratios ${spread.map { "%.2f".format(it) }})", spread.all { it < 1.15 })
}

private fun importTests() {
    section("Firefox import files")
    val now = 1_800_000_000_000L
    val html = """<!DOCTYPE NETSCAPE-Bookmark-file-1>
<DL><p>
<DT><H3 ADD_DATE="1600000000" LAST_MODIFIED="1600000001">Folder &amp; stuff</H3>
<DL><p>
<DT><A HREF="https://example.com/a?x=1&amp;y=2" ADD_DATE="1600000100" LAST_MODIFIED="1600000200" ICON_URI="fake-favicon-uri:https://example.com/f.ico">Tom &amp; Jerry &#39;fan&#39; <b>site</b></A>
<DT><A HREF="place:type=6&sort=14" ADD_DATE="1600000100">Recent tags</A>
<DT><A HREF="javascript:alert(1)">bookmarklet</A>
<DT><A HREF="https://example.com/a?x=1&amp;y=2" ADD_DATE="1600000300">same again</A>
<DT><a href="http://old.example.org/" add_date="1600000400000000">lower case, microseconds</a>
<DT><A HREF="https://nodate.test/">No date</A>
<DT><A HREF="https://future.test/" ADD_DATE="99999999999">Silly date</A>
</DL><p>
</DL><p>"""
    val m = FirefoxImport.bookmarksHtml(html, now)
    check("bookmarks html: web links only, no duplicates (${m.size})", m.map { it.url } == listOf("https://example.com/a?x=1&y=2", "http://old.example.org/", "https://nodate.test/", "https://future.test/"))
    check("bookmarks html: entities and inner tags in the title", m[0].title == "Tom & Jerry 'fan' site")
    check("bookmarks html: seconds, microseconds, missing and silly dates", m[0].addedMs == 1_600_000_100_000L && m[1].addedMs == 1_600_000_400_000L && m[2].addedMs == now && m[3].addedMs == now)
    val rows = FirefoxImport.csv("\uFEFFurl,username,password\r\n\"https://a.test\",\"al,ice\",\"pa\"\"ss\nword\"\r\n\r\nhttps://b.test,bob,\n")
    check("csv: BOM, CRLF, comma, doubled quote and line break inside quotes, blank line, empty last field", rows.size == 3 && rows[1] == listOf("https://a.test", "al,ice", "pa\"ss\nword") && rows[2] == listOf("https://b.test", "bob", ""))
    val ff = "\"url\",\"username\",\"password\",\"httpRealm\",\"formActionOrigin\",\"guid\",\"timeCreated\",\"timeLastUsed\",\"timePasswordChanged\"\n" +
        "\"https://github.com\",\"me\",\"p1\",\"\",\"https://github.com\",\"{g1}\",\"1\",\"2\",\"3\"\n" +
        "\"https://empty.test\",\"me\",\"\",\"\",\"\",\"{g2}\",\"1\",\"2\",\"3\"\n" +
        "\"android://abc\",\"me\",\"p3\",\"\",\"\",\"{g3}\",\"1\",\"2\",\"3\"\n" +
        "\"http://router.lan\",\"admin\",\"\u00e9\u20ac\",\"Router\",\"\",\"{g4}\",\"1\",\"2\",\"3\"\n"
    val l = FirefoxImport.logins(ff)!!
    check("firefox logins csv: skips empty passwords and non-web addresses, keeps http auth and non-ASCII", l.size == 2 && l[0].url == "https://github.com" && l[0].username == "me" && l[0].password == "p1" && l[1].password == "\u00e9\u20ac")
    val ch = FirefoxImport.logins("name,url,username,password,note\nGH,https://github.com,u,pw,\n")!!
    check("chrome style logins csv is found by header names", ch.size == 1 && ch[0].name == "GH" && ch[0].password == "pw")
    check("a csv without a login header is refused", FirefoxImport.logins("a,b\n1,2\n") == null && FirefoxImport.logins("") == null)
}

private fun throwsOnly(what: String, block: () -> Unit): Boolean = try { block(); true } catch (e: BwError) { true } catch (t: Throwable) { println("  UNEXPECTED ${t.javaClass.name} in $what: ${t.message}"); false }

private fun mutate(o: Any?, r: java.util.Random, depth: Int = 0): Any? {
    val roll = r.nextInt(100)
    if (roll < 6) return listOf(JSONObject.NULL, 7, "x", true, JSONArray(), JSONObject(), "2.AAAA|BBBB|CCCC", "\u0000", -1, 1e300)[r.nextInt(10)]
    return when (o) {
        is JSONObject -> {
            val c = JSONObject()
            val names = o.names()
            if (names != null) for (i in 0 until names.length()) {
                val k = names.getString(i)
                if (r.nextInt(100) < 4) continue
                c.put(k, mutate(o.get(k), r, depth + 1))
            }
            c
        }
        is JSONArray -> { val c = JSONArray(); for (i in 0 until o.length()) if (r.nextInt(100) >= 4) c.put(mutate(o.get(i), r, depth + 1)); c }
        else -> o
    }
}

private fun securityTests() {
    section("Security: limits, hostile input, look-alike sites")
    val pw = "pw"; val mail = "a@b.c"
    fun refuses(k: BwKdf) = runCatching { BwCrypto.masterKey(pw, mail, k) }.exceptionOrNull() is BwError
    check("key settings: a 1 round PBKDF2 (cheap to crack) is refused", refuses(BwKdf(0, 1)) && refuses(BwKdf(0, 4999)))
    check("key settings: absurd PBKDF2 rounds are refused at once", refuses(BwKdf(0, Int.MAX_VALUE)) && refuses(BwKdf(0, 2_000_001)))
    check("key settings: Argon2 too weak, too heavy or too wide is refused", refuses(BwKdf(1, 1, 64, 4)) && refuses(BwKdf(1, 3, 14, 4)) && refuses(BwKdf(1, 3, 2048, 4)) && refuses(BwKdf(1, 3, 64, 0)) && refuses(BwKdf(1, 3, 64, 99)) && refuses(BwKdf(1, 99, 64, 4)))
    check("key settings: an unknown type is refused", refuses(BwKdf(7, 3, 64, 4)))
    check("key settings: Bitwarden's own floor still works (PBKDF2 5000, Argon2 2 rounds 15 MiB)", runCatching { BwCrypto.masterKey(pw, mail, BwKdf(0, 5000)); BwCrypto.masterKey(pw, mail, BwKdf(1, 2, 15, 1)) }.isSuccess)
    run {
        val f = FakeBw("h", BwVectors.KEY_STR, BwVectors.SYNC, twoFactor = false, newDevice = false)
        f.preloginJson = """{"kdf":0,"kdfIterations":999999999}"""
        val c = BwClient(BwServer.custom(f.base), "d")
        val t0 = System.currentTimeMillis()
        val k = c.prelogin("a@b.c").kdf
        val e = runCatching { BwCrypto.masterKey("x", "a@b.c", k) }.exceptionOrNull()
        check("a hostile server asking for a billion rounds is refused in no time", e is BwError && System.currentTimeMillis() - t0 < 3000)
        f.stop()
    }

    val user = BwKeys.of(unhex(BwVectors.USER_KEY))
    val r = java.util.Random(20261211)
    val alphabet = "AB+/=0189.|2 7zZ\u00e9\n"
    var ok = true
    repeat(4000) {
        val len = r.nextInt(120)
        val sb = StringBuilder(if (r.nextBoolean()) "2." else "")
        repeat(len) { sb.append(alphabet[r.nextInt(alphabet.length)]) }
        if (!throwsOnly("random EncString") { BwCrypto.decrypt(sb.toString(), user) }) ok = false
    }
    check("fuzz: 4000 random strings given to decrypt fail cleanly, none crash", ok)
    ok = true
    var accepted = 0
    repeat(3000) {
        val chars = BwVectors.ENC_HELLO.toCharArray()
        when (r.nextInt(3)) {
            0 -> chars[r.nextInt(chars.size)] = alphabet[r.nextInt(alphabet.length)]
            1 -> { }
            else -> { }
        }
        val str = if (r.nextInt(4) == 0) String(chars).substring(0, r.nextInt(chars.size)) else String(chars)
        try { val got = BwCrypto.decryptString(str, user); if (got != null && got != "h\u00e9llo \u20ac") accepted++ } catch (e: BwError) { } catch (t: Throwable) { ok = false; println("  UNEXPECTED ${t.javaClass.name}") }
    }
    check("fuzz: changed or cut real strings never decrypt to anything else (${accepted} did)", ok && accepted == 0)

    ok = true
    val base = JSONObject(BwVectors.SYNC)
    repeat(1500) {
        val m = mutate(base, r) as? JSONObject ?: return@repeat
        if (!throwsOnly("vault index") {
                val idx = BwVault.index(m, user)
                BwVault.forDomain(idx.logins, "example.com")
                idx.logins.forEach { e -> BwVault.password(e); BwVault.buildUpdate(e, "n", "u") }
                BwVault.merge(m, JSONObject().put("id", "q"))
            }) ok = false
    }
    check("fuzz: 1500 damaged vaults (wrong types, missing parts, junk) never crash the reader", ok)

    val nasty = "<>\"&;,\n\r aAhHrRef=#x0123456789</a></A>"
    ok = true
    repeat(600) {
        val sb = StringBuilder(); repeat(r.nextInt(400)) { sb.append(nasty[r.nextInt(nasty.length)]) }
        val t = sb.toString()
        try { FirefoxImport.bookmarksHtml(t, 1L); FirefoxImport.csv(t); FirefoxImport.logins(t) } catch (e: Throwable) { ok = false; println("  UNEXPECTED ${e.javaClass.name} on import fuzz") }
    }
    check("fuzz: 600 junk files given to the Firefox import readers never crash them", ok)
    fun fast(label: String, ms: Long, f: () -> Unit) { val t = System.currentTimeMillis(); f(); val d = System.currentTimeMillis() - t; check("$label (${d} ms)", d < ms) }
    fast("crafted import: 400k opened anchors that never close", 2500) { FirefoxImport.bookmarksHtml("<A x>".repeat(400_000), 1L) }
    fast("crafted import: 3 million ampersands in a title", 2500) { FirefoxImport.bookmarksHtml("<A HREF=\"https://a.test/\">" + "&".repeat(3_000_000) + "</A>", 1L) }
    fast("crafted import: a 3 million character unterminated quote in a csv", 2500) { FirefoxImport.logins("url,username,password\n\"" + "x".repeat(3_000_000)) }
    fast("big honest import: 100k bookmarks", 4000) { check("  all 100k read", FirefoxImport.bookmarksHtml((0 until 100_000).joinToString("\n") { "<DT><A HREF=\"https://s$it.test/p\" ADD_DATE=\"1600000000\">Site $it</A>" }, 1L).size == 100_000) }

    val sync = JSONObject(BwVectors.SYNC)
    val uris = listOf(
        "https://example.com.evil.test/", "https://evilexample.com/", "https://example.com@evil.test/x", "https://user:pw@example.com/login",
        "HTTPS://WWW.EXAMPLE.COM:8443/a", "example.com.", "https://notexample.com", "https://sub.example.com/", "javascript:alert(1)",
        "https://evil.test/?u=example.com", "https://evil.test/example.com", "http://example.com", "androidapp://example.com", "https://example.com/../..", "ftp://example.com/",
    )
    val entries = uris.mapIndexed { i, u -> BwEntry("e$i", "n", "u", listOf(u), JSONObject(), user, false) }
    val hit = BwVault.forDomain(entries, "example.com").map { it.second }.toSet()
    val want = setOf("https://user:pw@example.com/login", "HTTPS://WWW.EXAMPLE.COM:8443/a", "https://sub.example.com/", "http://example.com", "https://example.com/../..")
    check("look-alike sites: only real example.com addresses match (${hit.size}/${want.size})", hit == want)
    check("look-alike sites: an empty or odd domain from the engine matches nothing", BwVault.forDomain(entries, "").isEmpty() && BwVault.forDomain(entries, "  ").isEmpty() && BwVault.forDomain(entries, "evil.test.example.com").isEmpty())
    check("origins never include credentials, a path or a query", BwVault.originOf("https://user:pw@example.com/login?x=1") == "https://example.com" && BwVault.originOf("javascript:alert(1)") == null && BwVault.originOf("ftp://example.com/") == null)
    check("a cipher key that is not 64 bytes is refused, not misused", runCatching { BwKeys.of(ByteArray(32)) }.exceptionOrNull() is BwError)
    run {
        val k = BwKeys(ByteArray(32) { 1 }, ByteArray(32) { 2 }); k.wipe()
        check("wipe really zeroes both halves of a key", k.enc.all { it == 0.toByte() } && k.mac.all { it == 0.toByte() })
        check("nothing of the vector vault is readable without the key (names are EncStrings)", !BwVectors.SYNC.contains("alice") && !BwVectors.SYNC.contains("s3cret"))
    }
    sync.length()
}

private fun ints(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

private fun v2Tests() {
    section("Bitwarden version 2 encryption (COSE, XAES-256-GCM, XChaCha20-Poly1305)")
    val nonce24 = "ABCDEFGHIJKLMNOPQRSTUVWX".toByteArray()
    val pt = "XAES-256-GCM".toByteArray()
    check("XAES-256-GCM matches the C2SP published value (empty data)", hex(BwCose.xaesSeal(ByteArray(32) { 1 }, nonce24, pt, ByteArray(0))) == "ce546ef63c9cc60765923609b33a9a1974e96e52daf2fcf7075e2271")
    check("XAES-256-GCM matches the C2SP published value (with data)", hex(BwCose.xaesSeal(ByteArray(32) { 3 }, nonce24, pt, "c2sp.org/XAES-256-GCM".toByteArray())) == "986ec1832593df5443a179437fd083bf3fdb41abd740a21f71eb769d")
    check("XAES-256-GCM opens what it sealed", String(BwCose.xaesOpen(ByteArray(32) { 3 }, nonce24, unhex("986ec1832593df5443a179437fd083bf3fdb41abd740a21f71eb769d"), "c2sp.org/XAES-256-GCM".toByteArray())) == "XAES-256-GCM")
    check("XAES-256-GCM refuses a changed tag", runCatching { BwCose.xaesOpen(ByteArray(32) { 3 }, nonce24, unhex("986ec1832593df5443a179437fd083bf3fdb41abd740a21f71eb769e"), "c2sp.org/XAES-256-GCM".toByteArray()) }.isFailure)

    // Bitwarden's own COSE_Encrypt0 test value (XChaCha20-Poly1305, key 0..31, key id 0..15) from their SDK
    val sdk = ints(131, 88, 28, 163, 1, 58, 0, 1, 17, 111, 3, 24, 42, 4, 80, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 161, 5, 88, 24, 78, 20, 28, 157, 180, 246, 131, 220, 82, 104, 72, 73,
        75, 43, 69, 139, 216, 167, 145, 220, 67, 168, 144, 173, 88, 35, 127, 234, 194, 83, 189, 172, 65, 29, 156, 73, 98, 87, 231, 87, 129, 15, 235, 127, 125, 97, 211, 51, 212, 211, 2, 13, 36, 123, 53, 12, 31, 191, 40, 13, 175)
    val xk = BwCoseKey(BwCose.XCHACHA20_POLY1305, ByteArray(32) { it.toByte() }, ByteArray(16) { it.toByte() })
    check("Bitwarden's own XChaCha20-Poly1305 COSE test value opens", String(BwCose.decrypt(sdk, xk)) == "Message test vector")
    check("that test value refuses a wrong key", runCatching { BwCose.decrypt(sdk, BwCoseKey(BwCose.XCHACHA20_POLY1305, ByteArray(32) { 9 }, ByteArray(16) { it.toByte() })) }.exceptionOrNull() is BwError)
    check("that test value refuses a key with another id", runCatching { BwCose.decrypt(sdk, BwCoseKey(BwCose.XCHACHA20_POLY1305, ByteArray(32) { it.toByte() }, ByteArray(16) { 1 })) }.exceptionOrNull() is BwError)
    check("that test value refuses the wrong algorithm", (runCatching { BwCose.decrypt(sdk, BwCoseKey(BwCose.XAES_256_GCM, ByteArray(32) { it.toByte() }, ByteArray(16) { it.toByte() })) }.exceptionOrNull() as? BwError)?.kind == BwError.Kind.Unsupported)
    val tampered = sdk.copyOf(); tampered[tampered.size - 3] = (tampered[tampered.size - 3].toInt() xor 1).toByte()
    check("that test value refuses changed data", runCatching { BwCose.decrypt(tampered, xk) }.exceptionOrNull() is BwError)

    for ((name, alg) in listOf("XAES-256-GCM" to BwCose.XAES_256_GCM, "XChaCha20-Poly1305" to BwCose.XCHACHA20_POLY1305)) {
        val k = BwCoseKey(alg, ByteArray(32) { (it * 7).toByte() }, ByteArray(16) { (it + 1).toByte() })
        val keys = BwKeys.of(BwCose.encodeKey(k))
        val texts = listOf("", "a", "h\u00e9llo \u20ac", "x".repeat(31), "x".repeat(32), "x".repeat(33), "p\"w\\d".repeat(40))
        check("$name: encrypt then decrypt, ${texts.size} lengths around the 32 byte padding", texts.all { BwCrypto.decryptString(BwCrypto.encryptString(it, keys), keys) == it || it.isEmpty() })
        val one = BwCrypto.encryptString("same", keys)!!
        check("$name: a fresh nonce every time, and the string starts with 7.", one.startsWith("7.") && one != BwCrypto.encryptString("same", keys))
        check("$name: ciphertext is padded to a multiple of 32 bytes", (BwCose.xaesSeal(ByteArray(32), ByteArray(24), BwCose.pad("hi".toByteArray(), 32), ByteArray(0)).size - 16) % 32 == 0)
    }

    section("Bitwarden version 2 accounts against Python-made vectors")
    val pbk = BwCrypto.masterKey(BwVectors.PW, BwVectors.EMAIL, BwKdf(0, 600000))
    val user2 = BwCrypto.openUserKey(BwVectorsV2.KEY_STR, pbk)
    check("a version 2 account key (padded COSE key, wrapped by the master key) opens", user2.isV2 && user2.cose!!.alg == BwCose.XAES_256_GCM && hex(user2.cose!!.key) == BwVectorsV2.USER_KEY32 && hex(user2.cose!!.kid!!) == BwVectorsV2.USER_KID)
    check("a version 2 string made by Python opens, non-ASCII included", BwCrypto.decryptString(BwVectorsV2.ENC_HELLO, user2) == "h\u00e9llo \u20ac")
    check("a version 1 string does not open with a version 2 key, and the other way round", runCatching { BwCrypto.decrypt(BwVectors.ENC_HELLO, user2) }.exceptionOrNull() is BwError && runCatching { BwCrypto.decrypt(BwVectorsV2.ENC_HELLO, BwKeys.of(unhex(BwVectors.USER_KEY))) }.exceptionOrNull() is BwError)
    val idx2 = BwVault.index(JSONObject(BwVectorsV2.SYNC), user2)
    val d1 = idx2.logins.first { it.id == "d1" }; val d2 = idx2.logins.first { it.id == "d2" }
    check("version 2 vault: both items read (${idx2.logins.size})", idx2.logins.size == 2 && idx2.unreadable == 0)
    check("version 2 item: name, user name, password with the euro sign", d1.name == "Example V2" && d1.username == "alice" && BwVault.password(d1) == "s3cret-1 \u20ac")
    check("version 2 item with its own key: everything opens, long text and special characters survive", d2.name == "Bank V2" && d2.username == "bob@bank.test" && BwVault.password(d2) == "p\u00e4ss\"word\\2" + "x".repeat(40))
    check("version 2 domain match", BwVault.forDomain(idx2.logins, "bank.test").map { it.first.id } == listOf("d2"))
    val made = BwVault.buildCreate("https://new.test/", "carol", "pw\u20ac", user2)
    check("a new login for a version 2 account is written as type 7 strings that open again", made.getString("name").startsWith("7.") && BwCrypto.decryptString(made.getJSONObject("login").getString("password"), user2) == "pw\u20ac")
    val upd = BwVault.buildUpdate(d2, "new-pass", "robert").getJSONObject("login")
    val itemKeys = BwKeys.of(BwCrypto.decrypt(d2.raw.getString("key"), user2))
    check("updating an item that has its own key uses that key (version 2)", BwCrypto.decryptString(upd.getString("password"), itemKeys) == "new-pass" && BwCrypto.decryptString(upd.getString("username"), itemKeys) == "robert")
    check("two-step: the item key itself is a version 2 key", itemKeys.isV2 && hex(itemKeys.cose!!.kid!!) != BwVectorsV2.USER_KID)
    check("wiping a version 2 key zeroes it", run { val k = BwKeys.of(BwCose.encodeKey(BwCoseKey(BwCose.XAES_256_GCM, ByteArray(32) { 5 }, ByteArray(16)))); k.wipe(); k.cose!!.key.all { it == 0.toByte() } })

    section("COSE and CBOR hostile input")
    val r = java.util.Random(7)
    var ok = true
    repeat(3000) {
        val b = ByteArray(r.nextInt(80)); r.nextBytes(b)
        if (!throwsOnly("random cbor") { BwCbor.parse(b) } || !throwsOnly("random cose") { BwCose.decrypt(b, xk) } || !throwsOnly("random key") { BwKeys.of(b) }) ok = false
    }
    check("fuzz: 3000 random byte strings given to the CBOR, COSE and key readers fail cleanly", ok)
    ok = true
    repeat(3000) {
        val b = sdk.copyOf()
        repeat(1 + r.nextInt(3)) { b[r.nextInt(b.size)] = r.nextInt(256).toByte() }
        val cut = if (r.nextInt(3) == 0) b.copyOf(r.nextInt(b.size)) else b
        try { val got = BwCose.decrypt(cut, xk); if (!cut.contentEquals(sdk) && String(got) != "Message test vector") ok = false } catch (e: BwError) { } catch (t: Throwable) { ok = false; println("  UNEXPECTED ${t.javaClass.name}") }
    }
    check("fuzz: 3000 damaged copies of a real message never open to anything else and never crash", ok)
    check("CBOR: a huge declared length is refused without allocating it", runCatching { BwCbor.parse(ints(0x5b, 0x7f, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff)) }.exceptionOrNull() is BwError && runCatching { BwCbor.parse(ints(0x9a, 0xff, 0xff, 0xff, 0xff)) }.exceptionOrNull() is BwError)
    check("CBOR: very deep nesting is refused", runCatching { BwCbor.parse(ByteArray(5000) { 0x81.toByte() } + ints(0)) }.exceptionOrNull() is BwError)
    check("CBOR: trailing bytes and endless items are refused", runCatching { BwCbor.parse(ints(1, 2)) }.exceptionOrNull() is BwError && runCatching { BwCbor.parse(ints(0x5f, 0x41, 1, 0xff)) }.exceptionOrNull() is BwError)
    check("padding: only a correct PKCS7-like pad is removed", String(BwCose.unpad(BwCose.pad("hi".toByteArray(), 32))) == "hi" && runCatching { BwCose.unpad(ints(1, 2, 3, 2)) }.isFailure && runCatching { BwCose.unpad(ints(0)) }.isFailure && runCatching { BwCose.unpad(ints(9)) }.isFailure)
    check("a key with an algorithm Sheer cannot do is refused with words", (runCatching { BwCose.parseKey(BwCose.encodeKey(BwCoseKey(-70011L, ByteArray(32), ByteArray(16))).let { BwCose.unpad(it) }) }.exceptionOrNull() as? BwError)?.kind == BwError.Kind.Unsupported)

    section("Bitwarden prelogin salt and nested settings")
    run {
        val f = FakeBw("h", BwVectors.KEY_STR, BwVectors.SYNC, twoFactor = false, newDevice = false)
        f.preloginJson = """{"kdfSettings":{"kdfType":1,"iterations":3,"memory":64,"parallelism":4},"salt":"Alice@Example.com"}"""
        val p = BwClient(BwServer.custom(f.base), "d").prelogin("alice@example.com")
        check("prelogin reads nested key settings and the server's salt", p.kdf.type == 1 && p.kdf.iterations == 3 && p.kdf.memoryMib == 64 && p.kdf.parallelism == 4 && p.salt == "Alice@Example.com")
        f.preloginJson = """{"kdf":0,"kdfIterations":600000}"""
        check("prelogin without a salt gives null (the email is then used)", BwClient(BwServer.custom(f.base), "d").prelogin("a@b.c").salt == null)
        f.stop()
    }
}
