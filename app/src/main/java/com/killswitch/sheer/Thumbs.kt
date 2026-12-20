package com.killswitch.sheer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.mozilla.geckoview.GeckoResult
import java.io.File
import java.util.concurrent.Executors

/**
 * Small pictures of pages for the tab list. A picture is taken a moment after a page finishes loading, only while that tab is still the one on
 * screen, and is thrown away if the person switched tabs at any point while it was being taken, so one page's picture can never end up on
 * another tab. Never for a private tab, and never in Tor mode. The files sit in the app cache folder and go when the tab is closed, when
 * history is cleared, and at the next start. They show the top of a page, so they hold whatever that page showed.
 */
object Thumbs {
    private const val TAG = "SheerThumbs"
    private const val WIDTH = 240

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "thumbs-io").also { it.isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var dir: File? = null
    @Volatile private var epoch = 0

    /** Goes up when a picture changed, so the tab list redraws. */
    var version by mutableIntStateOf(0)
        private set

    /** Pictures only live for one run of the app: whatever an earlier run left behind is removed. */
    fun init(c: Context) {
        val d = File(c.cacheDir, "thumbs").also { it.mkdirs() }
        dir = d
        io.execute { try { d.listFiles()?.forEach { it.delete() } } catch (e: Throwable) { Log.w(TAG, "could not clean up old pictures", e) } }
    }

    /** Any picture being taken right now is no longer trusted: the screen changed. Call whenever another tab comes to the front. */
    fun invalidate() { epoch++ }

    /** Waits a moment (the page paints a little after it says it is done), then takes the picture. */
    fun later(browser: Browser, t: BTab) {
        if (t.incognito || Tor.active) return
        main.postDelayed({ snap(browser, t) }, 900)
    }

    private fun snap(browser: Browser, t: BTab) {
        try {
            if (t.incognito || Tor.active || browser.selectedId != t.id || !UrlInput.isWeb(t.url)) return
            val v = browser.view ?: return
            val s = t.session ?: return
            if (v.session !== s) return
            val mine = epoch
            v.capturePixels().accept(
                GeckoResult.Consumer<Bitmap> { bmp ->
                    // Still the same tab, on the same page view, and nothing switched since the request: only then is the picture this tab's.
                    if (bmp != null && mine == epoch && !t.incognito && !Tor.active && browser.selectedId == t.id && browser.view?.session === s) store(t.key, bmp)
                },
                GeckoResult.Consumer<Throwable> { e -> Log.w(TAG, "could not take a picture", e) },
            )
        } catch (e: Throwable) {
            Log.w(TAG, "could not take a picture", e)
        }
    }

    private fun store(key: String, bmp: Bitmap) {
        val d = dir ?: return
        io.execute {
            try {
                val h = (WIDTH.toLong() * bmp.height / bmp.width.coerceAtLeast(1)).toInt().coerceIn(1, WIDTH * 3)
                val small = Bitmap.createScaledBitmap(bmp, WIDTH, h, true)
                val tmp = File(d, "$key.tmp")
                tmp.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }
                val f = File(d, "$key.jpg")
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                main.post { version++ }
            } catch (e: Throwable) {
                Log.w(TAG, "could not keep a picture", e)
            }
        }
    }

    /** The picture for a tab, or null. Call off the main thread. */
    fun load(key: String): ImageBitmap? {
        val d = dir ?: return null
        return try { BitmapFactory.decodeFile(File(d, "$key.jpg").path)?.asImageBitmap() } catch (e: Throwable) { null }
    }

    fun delete(key: String) {
        val d = dir ?: return
        io.execute { try { File(d, "$key.jpg").delete() } catch (e: Throwable) { Log.w(TAG, "could not delete a picture", e) } }
    }

    /** Every picture, for "Clear history". */
    fun clearAll() {
        val d = dir ?: return
        io.execute { try { d.listFiles()?.forEach { it.delete() } } catch (e: Throwable) { Log.w(TAG, "could not clear the pictures", e) }; main.post { version++ } }
    }
}
