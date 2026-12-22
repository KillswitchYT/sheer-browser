package com.killswitch.sheer

import android.content.Context
import android.os.Build

/**
 * Passkeys. GeckoView 160 asks Android's own Credential Manager (Android 14 and newer) to make and use them, so Sheer adds no library and
 * no Google service: the keys live with whichever password manager the phone is set to use (Samsung, Google, the Bitwarden app, ...).
 * The one thing Sheer controls is the engine's switch for discoverable keys, which passkeys need. Forced off while Tor mode is on.
 */
object Passkeys {
    /** The system part exists from Android 14 (API 34). */
    fun supported(): Boolean = Build.VERSION.SDK_INT >= 34

    fun on(c: Context): Boolean = supported() && Settings.int(c, "passkeys", 1) == 1 && !Tor.on(c)

    fun apply(c: Context) {
        EnginePrefs.set("security.webauthn.webauthn_enable_android_fido2.residentkey", on(c))
    }
}
