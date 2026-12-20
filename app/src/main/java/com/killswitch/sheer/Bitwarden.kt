package com.killswitch.sheer

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.security.NetworkSecurityPolicy
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.BitwardenAsks
import com.killswitch.sheer.ui.PageAsks
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.Autocomplete
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * The person's Bitwarden vault inside Sheer. The protocol and crypto are in BwApi.kt, BwCrypto.kt and BwVault.kt (no Android types, tested on a JVM);
 * this file holds what needs Android: the Keystore, files, threads and the engine's login hooks.
 *
 * What is kept where: the master password is never stored. The user key lives in memory only and is wiped when the vault locks. On disk, wrapped by an
 * Android Keystore key, are the refresh token, the account's encrypted key and the vault cache (which is itself still Bitwarden-encrypted).
 * Every piece of state is changed on one background thread ([io]); the screen reads it through [version].
 */
object Bitwarden {
    private const val TAG = "SheerBw"
    private const val ALIAS = "sheer_bw_v1"

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "bw-io").also { it.isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    private class Account(val server: BwServer, val email: String, val salt: String, val kdf: BwKdf, val device: String, var refresh: String?, val key: String)

    @Volatile private var app: Context? = null
    @Volatile private var acct: Account? = null
    @Volatile private var user: BwKeys? = null
    @Volatile private var idx: BwIndex? = null
    @Volatile private var sync: JSONObject? = null
    @Volatile private var access: String? = null
    @Volatile private var accessUntil = 0L
    @Volatile private var noAskUntil = 0L
    @Volatile private var leftAt = 0L
    @Volatile var syncedAt = 0L
        private set

    /** Goes up whenever something a screen shows has changed. */
    var version by mutableIntStateOf(0)
        private set

    /** What the background work is doing right now ("Syncing..."), or null. */
    var status by mutableStateOf<String?>(null)
        private set

    // ---- small helpers ----

    private fun post(r: () -> Unit) { main.post { try { r() } catch (t: Throwable) { Log.w(TAG, "callback failed", t) } } }
    private fun bump() = post { version++ }
    private fun showStatus(s: String?) = post { status = s }

    /** Runs [block] on the background thread. Whatever goes wrong, including running out of memory in the key stretching, ends here and never reaches the app. */
    private fun bg(label: String, onFail: (String) -> Unit = {}, block: () -> Unit) {
        io.execute {
            try { block() }
            catch (e: BwError) { Log.w(TAG, "$label: ${e.message}"); post { onFail(e.message ?: "Something went wrong") } }
            catch (t: Throwable) { Log.w(TAG, "$label failed", t); post { onFail(if (t is OutOfMemoryError) "Not enough memory for this account's key settings" else "Unexpected problem: ${t.javaClass.simpleName}") } }
        }
    }

    fun notice(title: String, message: String) { post { PageAsks.show(Ask(title, message) { _, _, _ -> }) } }

    // ---- Keystore and files ----

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
        )
        return g.generateKey()
    }

    private fun wrap(b: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey())
        val iv = c.iv
        return byteArrayOf(iv.size.toByte()) + iv + c.doFinal(b)
    }

    private fun unwrap(b: ByteArray): ByteArray {
        val n = b[0].toInt()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, b, 1, n))
        return c.doFinal(b, 1 + n, b.size - 1 - n)
    }

    private fun dir(c: Context) = File(c.filesDir, "bw").also { it.mkdirs() }
    private fun write(f: File, bytes: ByteArray) {
        val t = File(f.path + ".tmp")
        t.writeBytes(bytes)
        if (!t.renameTo(f)) { f.delete(); t.renameTo(f) }
    }

    private fun saveAccount(c: Context) {
        val a = acct ?: return
        val j = JSONObject().put("server", a.server.pack()).put("email", a.email).put("salt", a.salt)
            .put("kdf", JSONArray().put(a.kdf.type).put(a.kdf.iterations).put(a.kdf.memoryMib).put(a.kdf.parallelism))
            .put("dev", a.device).put("refresh", a.refresh ?: JSONObject.NULL).put("key", a.key)
        write(File(dir(c), "account.bin"), wrap(j.toString().toByteArray()))
    }

    private fun loadAccount(c: Context) {
        val f = File(dir(c), "account.bin")
        if (!f.exists()) return
        try {
            val j = JSONObject(String(unwrap(f.readBytes())))
            val k = j.getJSONArray("kdf")
            acct = Account(BwServer.parse(j.getString("server")), j.getString("email"), j.optString("salt").ifEmpty { j.getString("email") }, BwKdf(k.getInt(0), k.getInt(1), k.getInt(2), k.getInt(3)), j.getString("dev"), j.optString("refresh").takeIf { it.isNotEmpty() && it != "null" }, j.getString("key"))
            syncedAt = File(dir(c), "vault.bin").lastModified()
        } catch (t: Throwable) {
            // The Keystore key is gone or the file is damaged (a restored backup, say). Nothing can be opened, so start clean.
            Log.w(TAG, "saved account unreadable, removing it", t)
            f.delete(); File(dir(c), "vault.bin").delete()
        }
    }

    private fun client(a: Account) = BwClient(a.server, a.device)

    private fun deviceId(c: Context): String {
        val have = Settings.str(c, "bwdev")
        if (have.isNotEmpty()) return have
        val id = UUID.randomUUID().toString()
        Settings.setStr(c, "bwdev", id)
        return id
    }

    // ---- what the screens ask ----

    /** Call once at start. Reads the saved account in the background. */
    fun init(c: Context) {
        val a = c.applicationContext
        app = a
        bg("load") { loadAccount(a); bump() }
    }

    fun hasAccount() = acct != null
    fun unlocked() = user != null
    fun email() = acct?.email ?: ""
    fun serverLabel() = acct?.server?.label ?: ""
    fun count() = idx?.logins?.size ?: 0
    fun skippedNote(): String {
        val i = idx ?: return ""
        val parts = ArrayList<String>()
        if (i.shared > 0) parts.add("${i.shared} shared with an organization")
        if (i.unreadable > 0) parts.add("${i.unreadable} unreadable")
        return if (parts.isEmpty()) "" else parts.joinToString(", ") + " not shown"
    }

    fun lockMinutes(c: Context) = Settings.int(c, "bwlock", 15)
    fun setLockMinutes(c: Context, m: Int) { Settings.setInt(c, "bwlock", m); bump() }
    /** Off by default: a changed password is saved at once (the old one stays in the item's history). On: ask first. */
    fun askUpdate(c: Context) = Settings.int(c, "bwaskupd", 0) == 1
    fun genLength(c: Context) = Settings.int(c, "bwgenlen", 20)
    fun setGenLength(c: Context, n: Int) { Settings.setInt(c, "bwgenlen", n); bump() }
    fun fillOn(c: Context) = Settings.int(c, "bwfill", 1) == 1
    fun saveOn(c: Context) = Settings.int(c, "bwsave", 1) == 1

    /** True when a "save this password?" question makes sense at all. */
    fun canSave(c: Context) = saveOn(c) && (!Privacy.bitwarden || acct != null)

    // ---- locking ----

    private val lockRun = Runnable { lock() }

    fun lock() {
        val u = user; val i = idx
        user = null; idx = null; sync = null; access = null
        forms.clear(); pending.clear()
        main.removeCallbacks(lockRun)
        io.execute { u?.wipe(); i?.logins?.forEach { if (it.keys !== u) it.keys.wipe() } }
        bump()
    }

    /** The app went to the background: lock now, or when the chosen time has passed. */
    fun appLeft(c: Context) {
        if (user == null) return
        val m = lockMinutes(c)
        leftAt = SystemClock.elapsedRealtime()
        when {
            m == 0 -> lock()
            m > 0 -> main.postDelayed(lockRun, m * 60_000L)
        }
    }

    /** Handler timers stop while the phone sleeps, so check the clock that does not. */
    fun appBack(c: Context) {
        main.removeCallbacks(lockRun)
        val m = lockMinutes(c)
        if (user != null && m > 0 && leftAt != 0L && SystemClock.elapsedRealtime() - leftAt >= m * 60_000L) lock()
        leftAt = 0L
    }

    // ---- unlock ----

    fun unlock(c: Context, password: String, cb: (String?) -> Unit) {
        val ctx = c.applicationContext
        val a = acct ?: return cb("There is no Bitwarden account yet")
        status = "Unlocking, a few seconds..."
        bg("unlock", onFail = { status = null; cb(it) }) {
            val mk = BwCrypto.masterKey(password, a.salt, a.kdf)
            val keys = try { BwCrypto.openUserKey(a.key, mk) } finally { mk.fill(0) }
            user = keys
            var stale = true
            val f = File(dir(ctx), "vault.bin")
            if (f.exists()) {
                try {
                    val j = JSONObject(String(unwrap(f.readBytes())))
                    sync = j; idx = BwVault.index(j, keys); syncedAt = f.lastModified()
                    stale = System.currentTimeMillis() - syncedAt > 30 * 60_000L
                } catch (t: Throwable) { Log.w(TAG, "vault cache unreadable", t); f.delete() }
            }
            post { status = null; version++; cb(null) }
            if (stale) try { doSync(ctx) } catch (e: BwError) { Log.w(TAG, "background sync: ${e.message}"); showStatus(null) }
        }
    }

    /** Asks for the master password in a glass question; [done] says whether the vault is open afterwards. Several callers share one question. */
    private val waiters = ArrayList<(Boolean) -> Unit>()

    fun ensureUnlocked(why: String, done: (Boolean) -> Unit) {
        val a = app
        if (user != null) return done(true)
        if (a == null || acct == null) return done(false)
        val first = waiters.isEmpty()
        waiters.add(done)
        if (!first) return
        BitwardenAsks.unlock(a, why) { ok ->
            val w = ArrayList(waiters)
            waiters.clear()
            if (!ok) noAskUntil = SystemClock.elapsedRealtime() + 5 * 60_000L
            w.forEach { it(ok) }
        }
    }

    // ---- sync ----

    fun syncNow(c: Context, cb: (String?) -> Unit) {
        val ctx = c.applicationContext
        if (user == null) return cb("Unlock the vault first")
        status = "Syncing..."
        bg("sync", onFail = { status = null; cb(it) }) {
            doSync(ctx)
            post { cb(null) }
        }
    }

    private fun refreshToken(c: Context, a: Account): String {
        val r = a.refresh ?: throw BwError("The saved login is gone. Remove the account and add it again.", BwError.Kind.WrongPassword)
        val t = client(a).refresh(r)
        access = t.access
        accessUntil = SystemClock.elapsedRealtime() + (t.expiresInSec - 60).coerceAtLeast(30) * 1000
        if (t.refresh != null && t.refresh != a.refresh) { a.refresh = t.refresh; saveAccount(c) }
        return t.access
    }

    private fun <T> withToken(c: Context, call: (String) -> T): T {
        val a = acct ?: throw BwError("There is no Bitwarden account")
        var tok = access
        if (tok == null || SystemClock.elapsedRealtime() >= accessUntil) tok = refreshToken(c, a)
        try { return call(tok) } catch (e: BwError) {
            if (e.kind != BwError.Kind.Locked) throw e
            return call(refreshToken(c, a))
        }
    }

    /** Fetches the vault and keeps an encrypted copy. Runs on [io]. */
    private fun doSync(c: Context) {
        val a = acct ?: return
        val keys = user ?: return
        showStatus("Syncing...")
        val text = withToken(c) { client(a).sync(it) }
        val j = JSONObject(text)
        val i = BwVault.index(j, keys)
        write(File(dir(c), "vault.bin"), wrap(text.toByteArray()))
        sync = j; idx = i
        syncedAt = System.currentTimeMillis()
        post { status = null; version++ }
    }

    private fun toast(msg: String) { post { app?.let { android.widget.Toast.makeText(it, msg, android.widget.Toast.LENGTH_SHORT).show() } } }

    // ---- what the page's form says (from the extension's forms.js) ----

    private class FormInfo(val user: String, val hasUser: Boolean, val at: Long)
    private class Pending(val id: String, val at: Long)

    /** Per site, main thread only, memory only, wiped on lock. */
    private val forms = LinkedHashMap<String, FormInfo>()
    private val pending = LinkedHashMap<String, Pending>()

    /** Listens for the user name the person typed next to a password field. The extension never sends a password. */
    fun listenForms(ext: WebExtension) {
        ext.setMessageDelegate(
            object : WebExtension.MessageDelegate {
                override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                    try {
                        val m = message as? JSONObject
                        if (m != null && !m.optBoolean("incognito")) noteForm(m.optString("origin"), m.optString("user"), m.optBoolean("hasUser"))
                    } catch (t: Throwable) { Log.w(TAG, "bad form message", t) }
                    return null
                }
            },
            "sheerForms",
        )
    }

    fun noteForm(origin: String, typed: String, hasUser: Boolean) {
        val o = BwVault.originOf(origin) ?: return
        val u = typed.trim().take(200)
        val now = SystemClock.elapsedRealtime()
        val old = forms[o]
        val keep = if (u.isEmpty() && old != null && old.user.isNotEmpty() && now - old.at < 120_000L) old.user else u
        forms.remove(o)
        forms[o] = FormInfo(keep, hasUser, now)
        while (forms.size > 40) forms.remove(forms.keys.first())
        if (keep.isNotEmpty()) fillPendingName(o, keep)
    }

    /** A strong password was saved before the user name was known. When the name shows up, it is added to that login, without asking. */
    private fun fillPendingName(o: String, name: String) {
        val p = pending.remove(o) ?: return
        if (SystemClock.elapsedRealtime() - p.at > 30 * 60_000L) return
        val ctx = app ?: return
        if (user == null) return
        bg("add username") {
            val keys = user ?: return@bg
            val a = acct ?: return@bg
            val e = idx?.logins?.firstOrNull { it.id == p.id } ?: return@bg
            if (e.username.isNotEmpty()) return@bg
            val reply = withToken(ctx) { client(a).updateCipher(it, e.id, BwVault.buildUpdate(e, null, name)) }
            store(ctx, reply, keys)
            toast("Username added to the new login")
        }
    }

    // ---- filling and saving ----

    /** Logins for a page, as the engine wants them. [domain] is the engine's base domain for the page. */
    fun fillFor(domain: String): Array<Autocomplete.LoginEntry> {
        val i = idx ?: return emptyArray()
        val out = ArrayList<Autocomplete.LoginEntry>()
        for ((e, uri) in BwVault.forDomain(i.logins, domain)) {
            if (e.reprompt) continue // an item that asks for the master password again is never filled behind the person's back
            val origin = BwVault.originOf(uri) ?: continue
            val pw = BwVault.password(e) ?: continue
            out.add(Autocomplete.LoginEntry.Builder().guid(e.id).origin(origin).formActionOrigin("").username(e.username).password(pw).build())
        }
        return out.toTypedArray()
    }

    fun fillWhenReady(domain: String, cb: (Array<Autocomplete.LoginEntry>) -> Unit) {
        val a = app
        if (!Privacy.bitwarden) return cb(if (a != null && fillOn(a)) LocalLogins.fillFor(domain) else emptyArray()) // convenient: logins kept on this phone
        if (a == null || acct == null || !fillOn(a)) return cb(emptyArray())
        val t0 = SystemClock.elapsedRealtime()
        fun answer(list: Array<Autocomplete.LoginEntry>) { Log.i(TAG, "fill for $domain: ${list.size} login(s) after ${SystemClock.elapsedRealtime() - t0} ms"); cb(list) }
        if (user != null) return answer(fillFor(domain))
        if (SystemClock.elapsedRealtime() < noAskUntil) return answer(emptyArray())
        ensureUnlocked("Unlock Bitwarden to fill this page") { ok -> answer(if (ok) fillFor(domain) else emptyArray()) }
    }

    /** An item for the same site: by the engine's id, then by user name, then a nameless one with the same password (a strong password saved before the form was sent). */
    private fun findExisting(guid: String?, origin: String, username: String, password: String): BwEntry? {
        val i = idx ?: return null
        if (guid != null) i.logins.firstOrNull { it.id == guid }?.let { return it }
        val host = BwVault.hostOf(origin) ?: return null
        val same = i.logins.filter { it.uris.any { u -> BwVault.hostOf(u) == host } }
        return same.firstOrNull { it.username == username } ?: same.firstOrNull { it.username.isEmpty() && BwVault.password(it) == password }
    }

    /** True when saving this would replace a different password (so the question says "Update"). */
    fun wouldUpdate(e: Autocomplete.LoginEntry): Boolean {
        if (!Privacy.bitwarden) return LocalLogins.wouldUpdate(e)
        val m = findExisting(e.guid, e.origin, e.username, e.password) ?: return false
        return BwVault.password(m) != e.password
    }

    private var lastSaved = ""
    private var lastSavedAt = 0L

    /** Writes a cipher the server just sent back into the cached vault, on [io]. */
    private fun store(ctx: Context, reply: JSONObject, keys: BwKeys) {
        val s = sync ?: JSONObject().put("ciphers", JSONArray())
        BwVault.merge(s, reply)
        sync = s
        idx = BwVault.index(s, keys)
        write(File(dir(ctx), "vault.bin"), wrap(s.toString().toByteArray()))
        syncedAt = System.currentTimeMillis()
        bump()
    }

    /** The engine says a login was saved (the person said yes). Creates the item, or changes the password, or adds the user name to a nameless item. */
    fun saveLogin(e: Autocomplete.LoginEntry) {
        val ctx = app ?: return
        if (!Privacy.bitwarden) { LocalLogins.save(e); return }
        if (e.password.isNullOrEmpty() || e.origin.isNullOrEmpty() || acct == null) return // a strong password arrives here with no site: saveGenerated has it already
        val key = e.origin + "\u0000" + e.username + "\u0000" + e.password
        val now = SystemClock.elapsedRealtime()
        if (key == lastSaved && now - lastSavedAt < 10_000) return
        lastSaved = key; lastSavedAt = now
        val origin = e.origin; val username = e.username ?: ""; val password = e.password; val guid = e.guid
        bg("save", onFail = { notice("The password was not saved", it) }) {
            val keys = user ?: throw BwError("Bitwarden is locked, so the password was not saved. Unlock it and try again.")
            val a = acct ?: return@bg
            val mine = findExisting(guid, origin, username, password)
            val message: String
            val reply: JSONObject = if (mine != null) {
                val samePassword = BwVault.password(mine) == password
                val fillName = mine.username.isEmpty() && username.isNotEmpty()
                if (samePassword && !fillName) return@bg
                message = if (samePassword) "Username added to the saved login" else "Password updated in Bitwarden"
                val body = BwVault.buildUpdate(mine, if (samePassword) null else password, if (fillName) username else null)
                withToken(ctx) { client(a).updateCipher(it, mine.id, body) }
            } else {
                message = "Saved to Bitwarden"
                val body = BwVault.buildCreate(origin, username, password, keys)
                withToken(ctx) { client(a).createCipher(it, body) }
            }
            store(ctx, reply, keys)
            toast(message)
        }
    }

    /** The saved logins for exactly this site (same host), as (id, user name) pairs, so a new password can go to the right one. */
    fun loginsOnSite(origin: String): List<Pair<String, String>> {
        val host = BwVault.hostOf(origin) ?: return emptyList()
        return idx?.logins?.filter { it.uris.any { u -> BwVault.hostOf(u) == host } }?.map { it.id to it.username } ?: emptyList()
    }

    /**
     * Keeps a strong password BEFORE it is put into a form, so it can never be lost, and without asking anything. The user name comes from what the
     * person typed on the form (forms.js). On a page with no user name field (a password reset) the site's only saved login gets the new password.
     * Otherwise a login for this site and user name is updated, or a new one is made, and if the name is not known yet it is added when it appears.
     * [cb] gets null when it is saved, else the reason. Main thread.
     */
    fun saveGenerated(origin: String, password: String, cb: (String?) -> Unit) {
        val ctx = app ?: return cb("Sheer is not ready")
        if (acct == null) return cb("There is no Bitwarden account")
        val o = BwVault.originOf(origin) ?: return cb("This page has no usable address")
        val info = forms[o]?.takeIf { SystemClock.elapsedRealtime() - it.at < 30 * 60_000L }
        val typed = info?.user.orEmpty()
        val sites = loginsOnSite(o)
        val guid = if (typed.isEmpty() && info?.hasUser == false && sites.size == 1) sites[0].first else null
        bg("save generated", onFail = { cb(it) }) {
            val keys = user ?: throw BwError("Bitwarden is locked")
            val a = acct ?: return@bg
            val mine = findExisting(guid, o, typed, password)
            val reply: JSONObject = if (mine != null) {
                val fillName = mine.username.isEmpty() && typed.isNotEmpty()
                withToken(ctx) { client(a).updateCipher(it, mine.id, BwVault.buildUpdate(mine, password, if (fillName) typed else null)) }
            } else {
                withToken(ctx) { client(a).createCipher(it, BwVault.buildCreate(o, typed, password, keys)) }
            }
            store(ctx, reply, keys)
            val nameless = typed.isEmpty() && (mine == null || mine.username.isEmpty())
            val id = reply.str("id")
            toast(if (mine != null) "New password saved to the existing login" else "New login saved to Bitwarden")
            post {
                if (nameless && id != null) pending[o] = Pending(id, SystemClock.elapsedRealtime())
                cb(null)
            }
        }
    }

    // ---- import (Firefox logins) ----

    /**
     * Adds logins from a Firefox CSV one by one (the same call the app uses for a saved password). Logins already in the vault with the same
     * address, name and password are skipped, so running it again after an interruption only adds what is missing.
     */
    fun importLogins(c: Context, list: List<FirefoxImport.Login>, done: (added: Int, skipped: Int, failed: Int, problem: String?) -> Unit) {
        val ctx = c.applicationContext
        bg("import", onFail = { status = null; done(0, 0, 0, it) }) {
            val keys = user ?: throw BwError("Unlock the vault first")
            val a = acct ?: throw BwError("There is no Bitwarden account")
            val have = HashSet<String>()
            idx?.logins?.forEach { e -> val pw = BwVault.password(e); e.uris.forEach { u -> BwVault.hostOf(u)?.let { h -> have.add(h + "\u0000" + e.username + "\u0000" + pw) } } }
            var added = 0; var skipped = 0; var failed = 0
            var problem: String? = null
            val s = sync ?: JSONObject().put("ciphers", JSONArray())
            for ((n, l) in list.withIndex()) {
                if (n % 5 == 0) showStatus("Importing ${n + 1} of ${list.size}...")
                val host = BwVault.hostOf(l.url)
                if (host == null) { failed++; continue }
                if (!have.add(host + "\u0000" + l.username + "\u0000" + l.password)) { skipped++; continue }
                try {
                    val body = BwVault.buildCreate(l.url, l.username, l.password, keys)
                    val reply = withToken(ctx) { client(a).createCipher(it, body) }
                    BwVault.merge(s, reply)
                    added++
                } catch (e: BwError) {
                    if (e.kind == BwError.Kind.Network || e.kind == BwError.Kind.Blocked) { problem = e.message; break }
                    failed++
                }
            }
            sync = s
            idx = BwVault.index(s, keys)
            write(File(dir(ctx), "vault.bin"), wrap(s.toString().toByteArray()))
            syncedAt = System.currentTimeMillis()
            post { status = null; version++; done(added, skipped, failed, problem) }
        }
    }

    // ---- security check ----

    /**
     * Checks that can be made on this phone, as lines that start with OK, NOTE or PROBLEM. Nothing here changes anything.
     * (It cannot prove the app is secure: it looks for the mistakes that are easy to make and easy to see.)
     */
    @Suppress("DEPRECATION")
    fun securityCheck(c: Context, cb: (List<String>) -> Unit) {
        val ctx = c.applicationContext
        bg("security check", onFail = { cb(listOf("PROBLEM The check itself failed: $it")) }) {
            val out = ArrayList<String>()
            fun ok(t: String) { out.add("OK: $t") }
            fun note(t: String) { out.add("NOTE: $t") }
            fun bad(t: String) { out.add("PROBLEM: $t") }
            val flags = ctx.applicationInfo.flags
            if ((flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) ok("this build is not debuggable") else bad("this build is debuggable, other apps with access could read its memory")
            if ((flags and ApplicationInfo.FLAG_ALLOW_BACKUP) == 0) ok("Android backups are off, so no copy of the vault leaves the phone that way") else bad("Android backups are on")
            if (!NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted) ok("plain http is blocked for the whole app") else bad("plain http is allowed")
            val a = acct
            if (a == null) {
                note("no Bitwarden account is saved, so there is no stored vault data to check")
            } else {
                if (a.server.identity.startsWith("https://")) ok("the server address uses https (${a.server.label})") else bad("the server address is not https")
                val k = a.kdf
                if (k.type == 1) ok("key settings: Argon2id, ${k.iterations} rounds, ${k.memoryMib} MiB, ${k.parallelism} lanes")
                else if (k.iterations >= 600_000) ok("key settings: PBKDF2, ${k.iterations} rounds") else note("your key setting is PBKDF2 with only ${k.iterations} rounds. Bitwarden now recommends 600000 or Argon2id: raise it in the web vault under Account settings, Security, Keys")
                user?.let { if (it.isV2) ok("this account uses Bitwarden's newer (version 2) encryption") else note("this account uses the older (version 1) encryption") }
                for (name in listOf("account.bin", "vault.bin")) {
                    val f = File(dir(ctx), name)
                    if (!f.exists()) { note("$name does not exist yet"); continue }
                    val b = f.readBytes()
                    val text = String(b, Charsets.ISO_8859_1)
                    val plain = text.contains("ciphers") || text.contains("access_token") || text.contains("refresh") || text.contains(a.email) || b[0].toInt() != 12
                    if (plain) bad("$name looks readable or is not wrapped by the Keystore") else ok("$name is encrypted on disk (${b.size} bytes, no readable email or tokens)")
                }
            }
            try {
                val k = wrapKey()
                val info = SecretKeyFactory.getInstance(k.algorithm, "AndroidKeyStore").getKeySpec(k, KeyInfo::class.java) as KeyInfo
                if (k.encoded == null) ok("the Keystore key cannot be read out of the phone") else bad("the Keystore key can be exported")
                if (info.isInsideSecureHardware) ok("the Keystore key is inside secure hardware") else note("the Keystore key is software-backed on this phone (normal on some devices)")
            } catch (t: Throwable) { bad("could not examine the Keystore key: ${t.javaClass.simpleName}") }
            val t = BwKeys(ByteArray(32) { 1 }, ByteArray(32) { 2 }); t.wipe()
            if (t.enc.all { it == 0.toByte() } && t.mac.all { it == 0.toByte() }) ok("wiping a key really zeroes it in memory") else bad("wiping a key does not zero it")
            if (user == null) ok("the vault is locked: no key is in memory right now") else note("the vault is unlocked right now. Lock it, wait, and run this again to see the locked state")
            try {
                val p = ProcessBuilder("logcat", "-d", "-t", "6000").redirectErrorStream(true).start()
                val log = p.inputStream.bufferedReader().readText()
                p.destroy()
                val needles = ArrayList<String>().apply { addAll(listOf("Bearer ", "access_token", "refresh_token", "masterPasswordHash", "MasterPasswordHash")); a?.email?.let { add(it) } }
                val found = needles.filter { log.contains(it) }
                if (found.isEmpty()) ok("the app's recent log has no email, token or password hash (${log.length / 1000} thousand characters read)") else bad("the log contains: ${found.joinToString { if (it.contains('@')) "your email" else it }}")
            } catch (e: Throwable) { note("could not read the app's own log: ${e.javaClass.simpleName}") }
            note("Android security patch on this phone: ${Build.VERSION.SECURITY_PATCH}")
            post { cb(out) }
        }
    }

    // ---- remove ----

    fun removeAccount(c: Context) {
        val ctx = c.applicationContext
        lock()
        acct = null
        io.execute {
            File(dir(ctx), "account.bin").delete(); File(dir(ctx), "vault.bin").delete()
            syncedAt = 0L
            bump()
        }
    }

    // ---- logging in ----

    /**
     * One login attempt for the "Add account" flow. It holds the derived keys (never the password) only until it finishes or is cancelled,
     * and tells the screen what is needed next through [Listener], always on the main thread.
     */
    class Session(c: Context, val server: BwServer, val email: String, password: String, private val ui: Listener) {
        interface Listener {
            fun twoFactor(providers: List<Int>, hints: Map<Int, String>, problem: String?)
            fun newDevice(problem: String?)
            fun failed(message: String)
            fun done(count: Int)
        }

        private val ctx = c.applicationContext
        private var pw: String? = password
        private var mk: ByteArray? = null
        private var hash: String? = null
        private var kdf: BwKdf? = null
        private var salt: String = email
        private val dev = Bitwarden.deviceId(ctx)
        private val client = BwClient(server, dev)
        private var step: BwSecondStep? = null
        private var otp: String? = null
        private var providers: List<Int> = emptyList()
        private var hints: Map<Int, String> = emptyMap()

        fun start() {
            Bitwarden.showStatus("Contacting ${server.label}...")
            Bitwarden.bg("login", onFail = { fail(it) }) {
                val p = pw ?: return@bg
                val pre = client.prelogin(email)
                val k = pre.kdf
                kdf = k
                salt = pre.salt?.takeIf { it.isNotBlank() } ?: email
                Bitwarden.showStatus("Working out your key, a few seconds...")
                val m = BwCrypto.masterKey(p, salt, k)
                mk = m
                hash = BwCrypto.loginHash(m, p)
                pw = null
                attempt()
            }
        }

        fun submitStep(s: BwSecondStep) { step = s; Bitwarden.bg("login", onFail = { fail(it) }) { attempt() } }
        fun submitDeviceCode(code: String) { otp = code.trim(); Bitwarden.bg("login", onFail = { fail(it) }) { attempt() } }

        /** Asks the server to email a two-step code. Errors are ignored: the server may already have sent one. */
        fun requestEmailCode() {
            val h = hash ?: return
            Bitwarden.bg("email code") { try { client.sendEmailCode(email, h) } catch (e: BwError) { Log.w(TAG, "email code request: ${e.message}") } }
        }

        fun cancel() { wipe(); Bitwarden.showStatus(null) }

        private fun wipe() { mk?.fill(0); mk = null; hash = null; pw = null }

        private fun fail(msg: String) { wipe(); Bitwarden.post { Bitwarden.status = null; ui.failed(msg) } }

        private fun attempt() {
            val h = hash ?: return
            Bitwarden.showStatus("Logging in...")
            when (val r = client.login(email, h, step, otp)) {
                is BwLoginResult.Ok -> finish(r)
                is BwLoginResult.TwoFactor -> { providers = r.providers; hints = r.hints; Bitwarden.post { Bitwarden.status = null; ui.twoFactor(r.providers, r.hints, null) } }
                is BwLoginResult.NewDevice -> Bitwarden.post { Bitwarden.status = null; ui.newDevice(null) }
                is BwLoginResult.Wrong -> when {
                    step != null -> Bitwarden.post { Bitwarden.status = null; ui.twoFactor(providers, hints, r.message) }
                    otp != null -> Bitwarden.post { Bitwarden.status = null; ui.newDevice(r.message) }
                    else -> fail(r.message)
                }
            }
        }

        private fun finish(r: BwLoginResult.Ok) {
            val m = mk ?: return
            val keys = BwCrypto.openUserKey(r.key, m)
            val a = Account(server, email.trim().lowercase(), salt, kdf ?: return, dev, r.tokens.refresh, r.key)
            wipe()
            Bitwarden.acct = a
            Bitwarden.user = keys
            Bitwarden.access = r.tokens.access
            Bitwarden.accessUntil = SystemClock.elapsedRealtime() + (r.tokens.expiresInSec - 60).coerceAtLeast(30) * 1000
            Bitwarden.saveAccount(ctx)
            Bitwarden.sync = null
            Bitwarden.idx = BwIndex(emptyList(), 0, 0, 0)
            Bitwarden.showStatus("Reading your vault...")
            try { Bitwarden.doSync(ctx) } catch (e: BwError) {
                if (e.kind == BwError.Kind.Unsupported) {
                    // An account Sheer cannot read is not kept: no half-working state.
                    Bitwarden.lock(); Bitwarden.acct = null
                    File(Bitwarden.dir(ctx), "account.bin").delete(); File(Bitwarden.dir(ctx), "vault.bin").delete()
                    throw e
                }
                throw BwError("You are logged in, but the vault could not be read yet: ${e.message}. Use Sync now in Settings.", e.kind)
            }
            Bitwarden.post { Bitwarden.status = null; Bitwarden.version++; ui.done(Bitwarden.count()) }
        }
    }
}

/** The engine's hook for saved logins: it asks for the logins that fit a page, and tells us when one was saved. Everything lives in the Bitwarden vault. */
object BwStorage : Autocomplete.StorageDelegate {
    override fun onLoginFetch(domain: String): GeckoResult<Array<Autocomplete.LoginEntry>>? {
        val r = GeckoResult<Array<Autocomplete.LoginEntry>>()
        try {
            Bitwarden.fillWhenReady(domain) { list -> try { r.complete(list) } catch (t: Throwable) { Log.w("SheerBw", "fetch answer failed", t) } }
        } catch (t: Throwable) {
            Log.w("SheerBw", "fetch failed", t)
            r.complete(emptyArray())
        }
        return r
    }

    override fun onLoginSave(login: Autocomplete.LoginEntry) {
        try { Bitwarden.saveLogin(login) } catch (t: Throwable) { Log.w("SheerBw", "save failed", t) }
    }

    // Cards and addresses live in Autofill (the phone's own encrypted store), never in Bitwarden. Each call is wrapped: the engine must never crash the app.
    override fun onCreditCardFetch(): GeckoResult<Array<Autocomplete.CreditCard>>? =
        try { GeckoResult.fromValue(Autofill.fetchCards()) } catch (t: Throwable) { Log.w("SheerAutofill", "card fetch failed", t); GeckoResult.fromValue(emptyArray()) }

    override fun onCreditCardSave(card: Autocomplete.CreditCard) {
        try { Autofill.saveCard(card) } catch (t: Throwable) { Log.w("SheerAutofill", "card save failed", t) }
    }

    override fun onAddressFetch(): GeckoResult<Array<Autocomplete.Address>>? =
        try { GeckoResult.fromValue(Autofill.fetchAddresses()) } catch (t: Throwable) { Log.w("SheerAutofill", "address fetch failed", t); GeckoResult.fromValue(emptyArray()) }

    override fun onAddressSave(address: Autocomplete.Address) {
        try { Autofill.saveAddress(address) } catch (t: Throwable) { Log.w("SheerAutofill", "address save failed", t) }
    }
}
