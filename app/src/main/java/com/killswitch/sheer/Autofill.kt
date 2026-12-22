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
import org.mozilla.geckoview.Autocomplete
import java.io.File
import java.security.KeyStore
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Saved payment cards and addresses, kept on this phone only.
 *
 * Two switches in Settings, both off until the person turns them on, and both forced off while Tor mode is on. The data sits in files wrapped
 * with an Android Keystore key of its own, so it cannot be read off the phone or restored on another one. The engine never hands over a card's
 * security code, so none is kept. A card is only given to a page after the person picks it AND confirms with fingerprint, face or screen
 * lock (see PagePrompts); a phone with no screen lock gets no card filling at all. Nothing is saved or filled in a private tab.
 */
object Autofill {
    private const val TAG = "SheerAutofill"
    private const val ALIAS = "sheer_autofill_v1"

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "autofill-io").also { it.isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val cards = ArrayList<AutofillCodec.Card>()
    private val addrs = ArrayList<AutofillCodec.Addr>()
    @Volatile private var dir: File? = null
    @Volatile private var app: Context? = null

    /** Goes up whenever a list changed, so a screen showing it redraws. */
    var version by mutableIntStateOf(0)
        private set

    fun cardsOn(c: Context) = Settings.int(c, "afcards", 0) == 1 && !Tor.on(c)
    fun addressesOn(c: Context) = Settings.int(c, "afaddr", 0) == 1 && !Tor.on(c)

    /** Cards can only be filled on a phone that can check the person (see [PrivateLock.available]). */
    fun cardsUsable(c: Context) = cardsOn(c) && PrivateLock.available(c)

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

    /** Reads the saved data in the background. Call once at start. */
    fun init(c: Context) {
        app = c.applicationContext
        val d = File(c.filesDir, "autofill").also { it.mkdirs() }
        dir = d
        io.execute {
            try {
                val cf = File(d, "cards.bin")
                if (cf.exists()) synchronized(lock) { cards.clear(); cards.addAll(AutofillCodec.decodeCards(String(unwrap(cf.readBytes())))) }
            } catch (t: Throwable) {
                // The Keystore key is gone or the file is damaged: start clean rather than crash.
                Log.w(TAG, "saved cards unreadable, starting empty", t)
                File(d, "cards.bin").delete()
            }
            try {
                val af = File(d, "addresses.bin")
                if (af.exists()) synchronized(lock) { addrs.clear(); addrs.addAll(AutofillCodec.decodeAddrs(String(unwrap(af.readBytes())))) }
            } catch (t: Throwable) {
                Log.w(TAG, "saved addresses unreadable, starting empty", t)
                File(d, "addresses.bin").delete()
            }
            main.post { version++ }
        }
    }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        io.execute {
            try {
                val f = File(d, name)
                val t = File(d, "$name.tmp")
                t.writeBytes(wrap(text.toByteArray()))
                if (!t.renameTo(f)) { f.delete(); t.renameTo(f) }
            } catch (t: Throwable) {
                Log.w(TAG, "could not write $name", t)
            }
        }
        main.post { version++ }
    }

    private fun persistCards() { val s = synchronized(lock) { AutofillCodec.encodeCards(cards) }; write("cards.bin", s) }
    private fun persistAddrs() { val s = synchronized(lock) { AutofillCodec.encodeAddrs(addrs) }; write("addresses.bin", s) }

    fun cardCount(): Int = synchronized(lock) { cards.size }
    fun addressCount(): Int = synchronized(lock) { addrs.size }

    /** A copy of every card, newest used first. */
    fun allCards(): List<AutofillCodec.Card> = synchronized(lock) { cards.sortedByDescending { it.used }.map { copy(it) } }

    /** A copy of every address, newest used first. */
    fun allAddresses(): List<AutofillCodec.Addr> = synchronized(lock) { addrs.sortedByDescending { it.used }.map { copy(it) } }

    private fun copy(c: AutofillCodec.Card) = AutofillCodec.Card(c.id, c.name, c.number, c.month, c.year, c.created, c.used)
    private fun copy(a: AutofillCodec.Addr) = AutofillCodec.Addr(
        a.id, a.name, a.given, a.additional, a.family, a.org, a.street, a.level1, a.level2, a.level3, a.postal, a.country, a.tel, a.email, a.created, a.used,
    )

    /** A saved card as the engine's own type, with the real number. Only call this after the person confirmed. */
    fun engineCard(c: AutofillCodec.Card): Autocomplete.CreditCard =
        Autocomplete.CreditCard.Builder().guid(c.id).name(c.name).number(c.number).expirationMonth(c.month).expirationYear(c.year).build()

    fun engineAddress(a: AutofillCodec.Addr): Autocomplete.Address =
        Autocomplete.Address.Builder().guid(a.id).name(a.name).givenName(a.given).additionalName(a.additional).familyName(a.family).organization(a.org)
            .streetAddress(a.street).addressLevel1(a.level1).addressLevel2(a.level2).addressLevel3(a.level3).postalCode(a.postal).country(a.country)
            .tel(a.tel).email(a.email).build()

    fun card(id: String?): AutofillCodec.Card? = synchronized(lock) { cards.firstOrNull { it.id == id }?.let { copy(it) } }
    fun address(id: String?): AutofillCodec.Addr? = synchronized(lock) { addrs.firstOrNull { it.id == id }?.let { copy(it) } }

    /** The engine says a card was saved. Returns what to tell the person, or null when nothing changed. */
    fun saveCard(e: Autocomplete.CreditCard): String? {
        val now = System.currentTimeMillis()
        val fresh = AutofillCodec.cleanCard(UUID.randomUUID().toString(), e.name, e.number, e.expirationMonth, e.expirationYear, now) ?: return null
        val msg = synchronized(lock) {
            val have = cards.firstOrNull { it.number == fresh.number }
            if (have != null) {
                have.used = now
                if (fresh.month.isNotEmpty()) { have.month = fresh.month; have.year = fresh.year }
                if (fresh.name.isNotEmpty()) have.name = fresh.name
                "Card updated"
            } else if (cards.size >= AutofillCodec.MAX_CARDS) {
                null
            } else {
                cards.add(fresh)
                "Card saved on this phone"
            }
        }
        if (msg != null) { persistCards(); toast(msg) }
        return msg
    }

    fun saveAddress(e: Autocomplete.Address): String? {
        val now = System.currentTimeMillis()
        val fresh = AutofillCodec.Addr(
            UUID.randomUUID().toString(), e.name.orEmpty(), e.givenName.orEmpty(), e.additionalName.orEmpty(), e.familyName.orEmpty(), e.organization.orEmpty(),
            e.streetAddress.orEmpty(), e.addressLevel1.orEmpty(), e.addressLevel2.orEmpty(), e.addressLevel3.orEmpty(), e.postalCode.orEmpty(), e.country.orEmpty(),
            e.tel.orEmpty(), e.email.orEmpty(), now, now,
        )
        if (fresh.isEmpty()) return null
        val msg = synchronized(lock) {
            val have = addrs.firstOrNull { it.sameAs(fresh) }
            if (have != null) {
                addrs[addrs.indexOf(have)] = AutofillCodec.Addr(
                    have.id, fresh.name, fresh.given, fresh.additional, fresh.family, fresh.org, fresh.street, fresh.level1, fresh.level2, fresh.level3,
                    fresh.postal, fresh.country, fresh.tel.ifEmpty { have.tel }, fresh.email.ifEmpty { have.email }, have.created, now,
                )
                "Address updated"
            } else if (addrs.size >= AutofillCodec.MAX_ADDRESSES) {
                null
            } else {
                addrs.add(fresh)
                "Address saved on this phone"
            }
        }
        if (msg != null) { persistAddrs(); toast(msg) }
        return msg
    }

    /** Adds addresses from an import. One for the same person and street is left alone. Returns how many were added. */
    fun importAddresses(list: List<AutofillCodec.Addr>): Int {
        var n = 0
        synchronized(lock) {
            for (a in list) {
                if (addrs.size >= AutofillCodec.MAX_ADDRESSES) break
                if (addrs.any { it.sameAs(a) }) continue
                addrs.add(a)
                n++
            }
        }
        if (n > 0) persistAddrs()
        return n
    }

    fun deleteCard(id: String) { synchronized(lock) { cards.removeAll { it.id == id } }; persistCards() }
    fun deleteAddress(id: String) { synchronized(lock) { addrs.removeAll { it.id == id } }; persistAddrs() }
    fun clearCards() { synchronized(lock) { cards.clear() }; persistCards() }
    fun clearAddresses() { synchronized(lock) { addrs.clear() }; persistAddrs() }

    /** Marks a card or address as just used. */
    fun used(id: String) {
        val now = System.currentTimeMillis()
        synchronized(lock) { cards.firstOrNull { it.id == id }?.used = now; addrs.firstOrNull { it.id == id }?.used = now }
    }

    fun expired(c: AutofillCodec.Card): Boolean {
        val cal = Calendar.getInstance()
        return AutofillCodec.expired(c.month, c.year, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    private fun toast(msg: String) {
        main.post { app?.let { android.widget.Toast.makeText(it, msg, android.widget.Toast.LENGTH_SHORT).show() } }
    }

    /** Tells the engine which kinds of form to offer. Called at start and whenever a switch (or Tor mode) changes. */
    fun applyPrefs(c: Context) {
        val cards = cardsUsable(c)
        val addr = addressesOn(c)
        EnginePrefs.set("extensions.formautofill.available", if (cards || addr) "on" else "off")
        EnginePrefs.set("extensions.formautofill.creditCards.supported", if (cards) "on" else "off")
        EnginePrefs.set("extensions.formautofill.creditCards.enabled", cards)
        EnginePrefs.set("extensions.formautofill.addresses.supported", if (addr) "on" else "off")
        EnginePrefs.set("extensions.formautofill.addresses.enabled", addr)
        EnginePrefs.set("extensions.formautofill.addresses.capture.enabled", addr)
    }

    /** What the engine's fetch gets: nothing unless the switch is on (and, for cards, the phone can check the person). */
    fun fetchCards(): Array<Autocomplete.CreditCard> {
        val c = app ?: return emptyArray()
        return if (cardsUsable(c)) allCards().map { engineCard(it) }.toTypedArray() else emptyArray()
    }

    fun fetchAddresses(): Array<Autocomplete.Address> {
        val c = app ?: return emptyArray()
        return if (addressesOn(c)) allAddresses().map { engineAddress(it) }.toTypedArray() else emptyArray()
    }
}
