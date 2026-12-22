package com.killswitch.sheer

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The private-or-convenient choices, in one place. Private keeps everything on the phone or blocked; convenient lets other companies help
 * (fewer broken sites, instant translation) at the price of telling them something. [mode] picks all features at once, or "advanced",
 * where each one is picked by hand. The values live in the same settings keys the rest of the app already reads.
 */
object Privacy {
    const val PRIVATE = 0
    const val CONVENIENT = 1
    const val ADVANCED = 2

    var mode by mutableIntStateOf(PRIVATE)
        private set

    /** Strict tracking protection (private) against the standard level (convenient: fewer sites break). */
    var strictTracking by mutableStateOf(true)
        private set

    /** Pages that cannot be loaded securely are refused (private) or loaded anyway (convenient). */
    var httpsOnly by mutableStateOf(true)
        private set

    /** Translation by Google Translate (convenient, instant, Google sees the page) against the engine's own translator on the phone (private). */
    var onlineTranslate by mutableStateOf(false)
        private set

    /** Bitwarden (private: your own vault, a master password) against logins kept on this phone like Firefox does (convenient). */
    var bitwarden by mutableStateOf(true)
        private set

    /** Reads the saved choices. Someone who set things by hand before this existed lands on advanced, so nothing changes under them. */
    fun load(c: Context) {
        strictTracking = Settings.strictTracking(c)
        httpsOnly = Settings.httpsOnly(c)
        onlineTranslate = Settings.int(c, "tr_online", 0) == 1
        val saved = Settings.int(c, "pmode", -1)
        mode = if (saved in PRIVATE..ADVANCED) saved else when {
            strictTracking && httpsOnly && !onlineTranslate -> PRIVATE
            !strictTracking && !httpsOnly && onlineTranslate -> CONVENIENT
            else -> ADVANCED
        }
        bitwarden = Settings.int(c, "pw_bw", if (mode == CONVENIENT) 0 else 1) == 1
    }

    fun choose(c: Context, m: Int) {
        mode = m
        Settings.setInt(c, "pmode", m)
        when (m) {
            PRIVATE -> { set(c, strict = true, https = true, online = false); setPasswords(c, true) }
            CONVENIENT -> { set(c, strict = false, https = false, online = true); setPasswords(c, false) }
        }
    }

    /** The password manager, by hand. Picking it away from the master choice makes the master choice "advanced". */
    fun pickPasswords(c: Context, private: Boolean) {
        if (mode != ADVANCED) { mode = ADVANCED; Settings.setInt(c, "pmode", ADVANCED) }
        setPasswords(c, private)
    }

    private fun setPasswords(c: Context, private: Boolean) {
        if (bitwarden == private) return
        bitwarden = private
        Settings.flag(c, "pw_bw", private)
        if (!private) Bitwarden.lock() // leaving Bitwarden wipes its key from memory
    }

    /** One feature by hand (advanced mode). */
    fun pickTracking(c: Context, private: Boolean) = set(c, strict = private, https = httpsOnly, online = onlineTranslate)

    fun pickHttps(c: Context, private: Boolean) = set(c, strict = strictTracking, https = private, online = onlineTranslate)

    fun pickTranslate(c: Context, private: Boolean) = set(c, strict = strictTracking, https = httpsOnly, online = !private)

    private fun set(c: Context, strict: Boolean, https: Boolean, online: Boolean) {
        val trackingChanged = strict != strictTracking
        val httpsChanged = https != httpsOnly
        strictTracking = strict
        httpsOnly = https
        onlineTranslate = online
        Settings.flag(c, "etp", strict)
        Settings.flag(c, "https", https)
        Settings.flag(c, "tr_online", online)
        if (trackingChanged) Gecko.applyTracking(c)
        if (httpsChanged) Gecko.applyHttps(c)
    }
}
