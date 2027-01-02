package com.killswitch.sheer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast

/** What happens to a file once it is saved: sorting, moving and the notice. Called from the download log's own thread. */
object Finished {
    /** The file's address afterwards (moving changes it). Failing to sort or move leaves the file where it was. */
    fun tidy(c: Context, name: String, mime: String, uri: String): String {
        var at = uri
        try {
            if (Build.VERSION.SDK_INT >= 29 && at.startsWith("content://media/")) {
                val tree = DownloadPrefs.moveTo(c)
                if (tree.isNotEmpty() && inDownloads(c, Uri.parse(at))) {
                    at = move(c, Uri.parse(at), Uri.parse(tree), name, mime) ?: at
                } else if (DownloadPrefs.sort(c) && inDownloads(c, Uri.parse(at))) {
                    val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + sortFolder(mime, name)) }
                    c.contentResolver.update(Uri.parse(at), values, null, null)
                }
            }
        } catch (e: Exception) {
            Log.w("SheerDownload", "could not tidy: ${e.javaClass.simpleName}")
        }
        return at
    }

    /** Only files lying straight in Download are touched: a set of split parts stays together. */
    private fun inDownloads(c: Context, uri: Uri): Boolean =
        c.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use {
            it.moveToFirst() && it.getString(0).orEmpty().trimEnd('/') == Environment.DIRECTORY_DOWNLOADS
        } ?: false

    private fun move(c: Context, from: Uri, tree: Uri, name: String, mime: String): String? {
        val res = c.contentResolver
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val to = DocumentsContract.createDocument(res, folder, mime, name) ?: return null
        try {
            res.openInputStream(from)!!.use { input -> res.openOutputStream(to)!!.use { input.copyTo(it, 256 * 1024) } }
        } catch (e: Exception) {
            DocumentsContract.deleteDocument(res, to)
            throw e
        }
        res.delete(from, null, null)
        return to.toString()
    }

    /** A sound, a buzz and a short message, as the settings say. [ok] false for a failed download. */
    fun tell(c: Context, name: String, ok: Boolean) {
        val text = (if (ok) "Downloaded " else "Download failed: ") + name
        if (DownloadPrefs.message(c)) Handler(Looper.getMainLooper()).post { Toast.makeText(c, text, Toast.LENGTH_SHORT).show() }
        val sound = DownloadPrefs.sound(c)
        val vibrate = DownloadPrefs.vibrate(c)
        if (!sound && !vibrate) return
        try {
            val manager = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // Android fixes a channel's sound and buzz when it is made, so each mix has a channel of its own.
            val id = "done" + (if (sound) "s" else "") + (if (vibrate) "v" else "")
            val channel = NotificationChannel(id, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT)
            if (!sound) channel.setSound(null, null)
            channel.enableVibration(vibrate)
            if (vibrate) channel.vibrationPattern = longArrayOf(0, 200)
            manager.createNotificationChannel(channel)
            val n = Notification.Builder(c, id).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(text).setAutoCancel(true)
            if (DownloadPrefs.hideOnLock(c)) n.setVisibility(Notification.VISIBILITY_SECRET)
            manager.notify(name.hashCode(), n.build())
        } catch (e: Exception) {
            Log.w("SheerDownload", "no notice: ${e.javaClass.simpleName}")
        }
    }
}
