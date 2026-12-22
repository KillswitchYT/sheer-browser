package com.killswitch.sheer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

/** Copying a password so that Android hides it and it is cleared again. Writing the logins to a file is DataExport. */
object LoginExport {
    private val main = Handler(Looper.getMainLooper())

    /** Copies a secret. Android 13 and newer hide it in the clipboard preview; it is cleared after a minute when it is still there. */
    fun copySecret(c: Context, label: String, text: String) {
        try {
            val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(label, text)
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            cm.setPrimaryClip(clip)
            main.postDelayed({
                try {
                    val now = cm.primaryClip?.getItemAt(0)?.text?.toString()
                    if (now == text) {
                        if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
                    }
                } catch (e: Throwable) { }
            }, 60_000L)
        } catch (e: Throwable) { }
    }
}
