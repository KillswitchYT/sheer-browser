package com.killswitch.sheer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.Autocomplete
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The "convenient" password manager: logins kept on this phone the way Firefox keeps them. No master password, no sync, no account. The file is
 * wrapped with an Android Keystore key (its own, not Bitwarden's), so it cannot be read off the phone or restored on another one. Anyone who can
 * open Sheer on an unlocked phone can still have these filled into a page: that is the price of convenient, and the reason private mode exists.
 */
object LocalLogins {
    private const val TAG = "SheerLocal"
    private const val ALIAS = "sheer_local_v1"

    class Item(val id: String, var origin: String, var username: String, var password: String, val created: Long, var used: Long)
    class Row(val id: String, val host: String, val username: String)

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "local-logins-io").also { it.isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val items = ArrayList<Item>()
    @Volatile private var file: File? = null
    @Volatile private var app: Context? = null

    /** Goes up whenever the list changed, so a screen showing it redraws. */
    var version by mutableIntStateOf(0)
        private set

    private fun key(): SecretKey {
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
        c.init(Cipher.ENCRYPT_MODE, key())
        return byteArrayOf(c.iv.size.toByte()) + c.iv + c.doFinal(b)
    }

    private fun unwrap(b: ByteArray): ByteArray {
        val n = b[0].toInt()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 1, n))
        return c.doFinal(b, 1 + n, b.size - 1 - n)
    }

    /** Reads the saved logins in the background. Call once at start. */
    fun init(c: Context) {
        app = c.applicationContext
        val f = File(c.filesDir, "logins").also { it.mkdirs() }.let { File(it, "local.bin") }
        file = f
        io.execute {
            try {
                if (f.exists()) {
                    val a = JSONArray(String(unwrap(f.readBytes())))
                    synchronized(lock) {
                        items.clear()
                        for (i in 0 until a.length()) {
                            val o = a.getJSONObject(i)
                            items.add(Item(o.getString("id"), o.getString("o"), o.optString("u"), o.getString("p"), o.optLong("c"), o.optLong("t")))
                        }
                    }
                }
            } catch (t: Throwable) {
                // The Keystore key is gone or the file is damaged: nothing can be read, start clean rather than crash.
                Log.w(TAG, "saved logins unreadable, starting empty", t)
                f.delete()
            }
            main.post { version++ }
        }
    }

    private fun persist() {
        val f = file ?: return
        val snapshot = synchronized(lock) {
            JSONArray().also { a -> items.forEach { a.put(JSONObject().put("id", it.id).put("o", it.origin).put("u", it.username).put("p", it.password).put("c", it.created).put("t", it.used)) } }.toString()
        }
        io.execute {
            try {
                val t = File(f.path + ".tmp")
                t.writeBytes(wrap(snapshot.toByteArray()))
                if (!t.renameTo(f)) { f.delete(); t.renameTo(f) }
            } catch (t: Throwable) { Log.w(TAG, "could not write the logins", t) }
        }
        main.post { version++ }
    }

    fun count(): Int = synchronized(lock) { items.size }

    fun rows(): List<Row> = synchronized(lock) { items.sortedBy { BwVault.hostOf(it.origin) ?: it.origin }.map { Row(it.id, BwVault.hostOf(it.origin) ?: it.origin, it.username) } }

    /** Logins for a page, as the engine wants them. [domain] is the engine's base domain: a login matches when its address is that domain or a subdomain of it. */
    fun fillFor(domain: String): Array<Autocomplete.LoginEntry> {
        val d = domain.trim().lowercase().removePrefix("www.")
        if (d.isEmpty()) return emptyArray()
        val out = ArrayList<Autocomplete.LoginEntry>()
        synchronized(lock) {
            for (it in items) {
                val h = BwVault.hostOf(it.origin) ?: continue
                if (h != d && !h.endsWith(".$d")) continue
                out.add(Autocomplete.LoginEntry.Builder().guid(it.id).origin(it.origin).formActionOrigin("").username(it.username).password(it.password).build())
            }
        }
        return out.toTypedArray()
    }

    private fun find(guid: String?, origin: String, username: String, password: String): Item? {
        if (guid != null) items.firstOrNull { it.id == guid }?.let { return it }
        val host = BwVault.hostOf(origin) ?: return null
        val same = items.filter { BwVault.hostOf(it.origin) == host }
        return same.firstOrNull { it.username == username } ?: same.firstOrNull { it.username.isEmpty() && it.password == password }
    }

    /** True when saving this would replace a different password. */
    fun wouldUpdate(e: Autocomplete.LoginEntry): Boolean = synchronized(lock) { find(e.guid, e.origin ?: "", e.username ?: "", e.password ?: "")?.let { it.password != e.password } ?: false }

    /** The engine says a login was saved. Returns what to tell the person, or null when nothing changed. A strong password arrives here without a site: ignored. */
    fun save(e: Autocomplete.LoginEntry): String? {
        val origin = e.origin ?: return null
        val password = e.password ?: return null
        val username = e.username ?: ""
        if (origin.isEmpty() || password.isEmpty() || BwVault.hostOf(origin) == null) return null
        val now = System.currentTimeMillis()
        val msg = synchronized(lock) {
            val have = find(e.guid, origin, username, password)
            if (have == null) {
                items.add(Item(UUID.randomUUID().toString(), origin, username, password, now, now))
                "Login saved on this phone"
            } else if (have.password == password && (username.isEmpty() || have.username == username)) {
                have.used = now
                null
            } else {
                val samePassword = have.password == password
                have.password = password
                if (have.username.isEmpty() && username.isNotEmpty()) have.username = username
                have.used = now
                if (samePassword) "Username added to the saved login" else "Password updated"
            }
        }
        if (msg != null) { persist(); main.post { app?.let { android.widget.Toast.makeText(it, msg, android.widget.Toast.LENGTH_SHORT).show() } } }
        return msg
    }

    /** Adds logins from an import. One with the same site and user name is left alone (its password is not replaced). Returns how many were added. */
    fun importAll(list: List<FirefoxImport.Login>): Int {
        val now = System.currentTimeMillis()
        var n = 0
        synchronized(lock) {
            for (l in list) {
                if (items.size >= 5000) break
                if (items.any { it.origin.equals(l.url, ignoreCase = true) && it.username == l.username }) continue
                items.add(Item(java.util.UUID.randomUUID().toString(), l.url, l.username, l.password, now, now))
                n++
            }
        }
        if (n > 0) persist()
        return n
    }

    /** A copy of every login, for the screen and for export. */
    fun all(): List<Item> = synchronized(lock) { items.map { Item(it.id, it.origin, it.username, it.password, it.created, it.used) } }

    /** A copy of one login, or null when it is gone. */
    fun get(id: String): Item? = synchronized(lock) { items.firstOrNull { it.id == id }?.let { Item(it.id, it.origin, it.username, it.password, it.created, it.used) } }

    /** Changes one login. A field left null stays as it is. The address must be a web address. False when nothing was changed. */
    fun update(id: String, origin: String? = null, username: String? = null, password: String? = null): Boolean {
        val changed = synchronized(lock) {
            val have = items.firstOrNull { it.id == id } ?: return false
            if (origin != null) {
                if (BwVault.hostOf(origin) == null) return false
                have.origin = origin
            }
            if (username != null) have.username = username
            if (password != null) {
                if (password.isEmpty()) return false
                have.password = password
            }
            true
        }
        if (changed) persist()
        return changed
    }

    fun delete(id: String) { synchronized(lock) { items.removeAll { it.id == id } }; persist() }

    fun clear() { synchronized(lock) { items.clear() }; persist() }
}
