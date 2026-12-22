package com.killswitch.sheer

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The lock on private tabs. When it is on, private tabs are hidden every time Sheer leaves the screen, until the person confirms with a
 * fingerprint, face, or the phone's PIN, pattern or password (Android's own prompt; Sheer never sees or keeps any of it). It needs Android 11
 * or newer, because the prompt that accepts both biometrics and the screen lock together only exists from there.
 */
object PrivateLock {
    /** True while private tabs are hidden behind the lock. */
    var locked by mutableStateOf(false)
        private set

    private var prompting = false

    /** The activity on screen, so a prompt can be raised from code that has no screen of its own (the engine's questions). */
    @Volatile var front: Activity? = null

    /** Asks the person to confirm with the phone's lock, on the screen that is showing. [done] gets true only when they were confirmed. */
    fun confirmFront(title: String, done: (Boolean) -> Unit) {
        val a = front
        if (a == null) done(false) else confirm(a, title, done)
    }

    /** Whether this phone can check the person: Android 11 or newer, with a screen lock or a biometric set up. */
    fun available(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return try { canCheck(c) } catch (e: Throwable) { false }
    }

    @RequiresApi(30)
    private fun canCheck(c: Context): Boolean {
        val m = c.getSystemService(BiometricManager::class.java) ?: return false
        return m.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
    }

    /** Called when Sheer leaves the screen. Does nothing unless the lock is on and this phone can check the person. */
    fun lockNow(c: Context) {
        if (Settings.privateLock(c) && available(c)) locked = true
    }

    /** Asks the person to confirm; the private tabs show again when they do. */
    fun unlock(a: Activity) {
        confirm(a, "Unlock private tabs") { ok -> if (ok) locked = false }
    }

    /** Android's confirm prompt (fingerprint, face, or screen lock). [done] gets true only when the person was confirmed. */
    fun confirm(a: Activity, title: String, done: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) {
            done(false)
            return
        }
        if (prompting) return
        prompting = true
        try {
            prompt(a, title, done)
        } catch (e: Throwable) {
            prompting = false
            done(false)
        }
    }

    @RequiresApi(30)
    private fun prompt(a: Activity, title: String, done: (Boolean) -> Unit) {
        val auth = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val p = BiometricPrompt.Builder(a).setTitle(title).setAllowedAuthenticators(auth).build()
        p.authenticate(
            CancellationSignal(), a.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    prompting = false
                    done(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    prompting = false
                    done(false)
                }
            },
        )
    }
}
