package com.killswitch.sheer

import android.graphics.SurfaceTexture
import android.view.TextureView
import org.mozilla.geckoview.GeckoView

/**
 * GeckoView's TextureView mode answers every frame the page paints (onSurfaceTextureUpdated) by telling the engine "the surface changed"
 * again, with a new Surface and the same size. Each of those goes through GeckoSession.syncResumeResizeCompositor, which makes the UI
 * thread wait for the compositor. The page scroll test's sampler found the UI thread spending 36% of its time in that call, in a bare
 * engine window as well, which is why a page feels heavy with the glass left out of it.
 *
 * This puts a thin listener in front of the engine's own one that passes everything on except that per-frame callback. The surface is
 * still announced when it appears, changes size or goes away, which is when the engine needs to know. Call it right after
 * setViewBackend(BACKEND_TEXTURE_VIEW). [force] skips the Settings switch (for the plain page test).
 */
fun GeckoView.dropPerFrameSurfaceReport(force: Boolean = false) {
    if (!force && !Settings.fastPage(context)) return
    for (i in 0 until childCount) {
        val tv = getChildAt(i) as? TextureView ?: continue
        val engine = tv.surfaceTextureListener ?: return
        tv.surfaceTextureListener = QuietTextureListener(engine)
        return
    }
}

/** The listener that sits in front of the engine's own one and drops only the per-frame update. [engine] is kept so a repaint can still be asked for by hand. */
private class QuietTextureListener(val engine: TextureView.SurfaceTextureListener) : TextureView.SurfaceTextureListener {
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = engine.onSurfaceTextureAvailable(surface, width, height)
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = engine.onSurfaceTextureSizeChanged(surface, width, height)
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = engine.onSurfaceTextureDestroyed(surface)
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
}

/**
 * Tells the engine once, by hand, what it used to be told after every frame: "here is the surface". The engine then makes the page
 * draw a new frame into it. A page that is not changing makes no frames by itself, so when the app comes back after a while and
 * Android has emptied the TextureView meanwhile, nothing would ever refill it and the page shows black until a reload. Returns
 * whether there was a surface to announce. Never throws.
 */
fun GeckoView.repaintSurface(): Boolean {
    try {
        for (i in 0 until childCount) {
            val tv = getChildAt(i) as? TextureView ?: continue
            val st = tv.surfaceTexture ?: return false
            if (tv.width <= 0 || tv.height <= 0) return false
            val l = tv.surfaceTextureListener ?: return false
            val engine = (l as? QuietTextureListener)?.engine ?: l
            engine.onSurfaceTextureUpdated(st)
            return true
        }
    } catch (e: Throwable) {
        return false
    }
    return false
}
