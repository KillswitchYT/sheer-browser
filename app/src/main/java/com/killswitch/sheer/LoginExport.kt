package com.killswitch.sheer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.MediaStore
import android.widget.Toast

/** Writing the saved logins to a file, and copying a password so that Android hides it and it is cleared again. */
object LoginExport {
    private val main = Handler(Looper.getMainLooper())

    private fun toast(c: Context, text: String) { main.post { Toast.makeText(c, text, Toast.LENGTH_LONG).show() } }

    /** Writes every saved login to a CSV file in Downloads. The file is NOT encrypted. Needs Android 10 or newer (the Downloads folder API). */
    fun exportToDownloads(c: Context) {
        val app = c.applicationContext
        if (Build.VERSION.SDK_INT < 29) {
            toast(app, "Exporting needs Android 10 or newer")
            return
        }
        val entries = LocalLogins.all().map { LoginCsv.Entry(it.origin, it.username, it.password, it.id, it.created, it.used) }
        if (entries.isEmpty()) {
            toast(app, "Nothing to export")
            return
        }
        Thread {
            try {
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                val name = "Sheer logins $stamp.csv"
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val res = app.contentResolver
                val uri = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri == null) {
                    toast(app, "Could not create the file")
                } else {
                    res.openOutputStream(uri)?.use { it.write(LoginCsv.build(entries).toByteArray(Charsets.UTF_8)) }
                    res.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    toast(app, "${entries.size} logins saved to Downloads as \"$name\". It is not encrypted: delete it after you import it.")
                }
            } catch (e: Throwable) {
                toast(app, "Could not write the file")
            }
        }.start()
    }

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
