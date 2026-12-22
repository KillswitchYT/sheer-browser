package com.killswitch.sheer

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.Uri

/** "Add to Home screen": an icon that opens one address in Sheer. Android asks the owner to confirm it. No permission is needed. */
object HomeShortcut {
    fun supported(c: Context): Boolean = try {
        c.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true
    } catch (e: Throwable) {
        false
    }

    fun add(c: Context, url: String, title: String): Boolean = try {
        val sm = c.getSystemService(ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported || !UrlInput.isWeb(url)) {
            false
        } else {
            val name = title.trim().ifEmpty { UrlInput.host(url) }
            val open = Intent(c, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(url))
            val info = ShortcutInfo.Builder(c, "site-" + Integer.toHexString(url.hashCode()))
                .setShortLabel(name.take(24))
                .setLongLabel(name.take(60))
                .setIcon(Icon.createWithAdaptiveBitmap(icon(UrlInput.siteName(UrlInput.host(url)))))
                .setIntent(open)
                .build()
            sm.requestPinShortcut(info, null)
        }
    } catch (e: Throwable) {
        false
    }

    /** The first letter of the site on the accent colour, drawn here so nothing is fetched. The launcher cuts it to its own shape. */
    private fun icon(name: String): Bitmap {
        val side = 432
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(0xFFFFB07A.toInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFF1C1208.toInt()
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = 190f
        p.textAlign = Paint.Align.CENTER
        cv.drawText(name.take(1).uppercase().ifEmpty { "S" }, side / 2f, side / 2f - (p.ascent() + p.descent()) / 2f, p)
        return bmp
    }
}
