package com.killswitch.sheer

import java.io.IOException

/**
 * Sheer's own network calls (updates, GitHub, Bitwarden) use Android's HTTP client, not the engine, so Tor mode's proxy does not cover them and they
 * would show the real address. While Tor mode is on they refuse to run. Plain Kotlin so the code that calls it can be tested on a normal JVM.
 */
object OwnNet {
    @Volatile var blocked = false

    @Throws(IOException::class)
    fun guard() {
        if (blocked) throw IOException("Turned off while Tor mode is on")
    }
}
