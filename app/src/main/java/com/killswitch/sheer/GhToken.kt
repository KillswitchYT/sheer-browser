package com.killswitch.sheer

import android.content.Context
import android.util.Log
import java.io.File

/**
 * The GitHub token the updater uses when the repository is private. Saved on this phone only, locked with the Keystore, and handed to nobody but
 * api.github.com (see [GhRelease]). It must be a read-only token for this one repository: it is only ever used to download.
 */
object GhToken {
    private const val ALIAS = "sheer_gh_v1"
    private fun file(c: Context) = File(File(c.filesDir, "gh").also { it.mkdirs() }, "token.bin")

    fun has(c: Context): Boolean = file(c).exists()

    fun get(c: Context): String? {
        val f = file(c)
        if (!f.exists()) return null
        return try { String(KeystoreBox.unwrap(ALIAS, f.readBytes())) } catch (t: Throwable) {
            Log.w("SheerGh", "saved token unreadable, removing it") // never log the token itself
            f.delete(); null
        }
    }

    /** Returns null when saved, else why not. */
    fun set(c: Context, token: String): String? {
        val t = token.trim()
        if (t.length < 20 || t.any { it.isWhitespace() }) return "That does not look like a GitHub token."
        return try {
            val f = file(c)
            val tmp = File(f.path + ".tmp")
            tmp.writeBytes(KeystoreBox.wrap(ALIAS, t.toByteArray()))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            null
        } catch (e: Throwable) { "Could not save the token: ${e.javaClass.simpleName}" }
    }

    fun clear(c: Context) { file(c).delete() }
}
