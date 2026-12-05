package com.killswitch.sheer

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.util.Locale

/**
 * A bare engine view in a window of its own: no Compose, no glass, nothing of Sheer's layers. It loads the page that is open in Sheer
 * and lets you scroll it with your finger, once on a SurfaceView (what Firefox uses) and once on a TextureView (what Sheer uses, so the
 * glass bars can bend the page). Only for finding out which of the two is the cost. Not part of the browser you use.
 */
class PlainTestActivity : Activity() {
    private lateinit var holder: FrameLayout
    private lateinit var status: TextView
    private lateinit var switchButton: Button
    private var view: GeckoView? = null
    private var session: GeckoSession? = null
    private var surface = true
    private var note = "starting"
    private val handler = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            val s = FrameMeter.sample()
            FrameMeter.reset()
            val mode = if (surface) {
                "SurfaceView, like Firefox. The window gets no frames from it, so there is no number: judge by feel."
            } else {
                String.format(Locale.US, "TextureView, like Sheer: %d frames a second, GPU %.1f ms", s.frames, s.gpuMs)
            }
            status.text = "$mode\nPage: $note"
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val dp = resources.displayMetrics.density
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        holder = FrameLayout(this)
        root.addView(holder, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setBackgroundColor(0xB0000000.toInt())
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
        }
        root.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        switchButton = Button(this).apply { setOnClickListener { show(!surface) } }
        val close = Button(this).apply {
            text = "Close"
            setOnClickListener { finish() }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xB0000000.toInt())
            addView(switchButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(close, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        val s = GeckoSession()
        // What the page is doing, shown in the top line, so a black screen can be told apart from a page that never loaded.
        s.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) { note = "loading" }
            override fun onProgressChange(session: GeckoSession, progress: Int) { note = "loading $progress%" }
            override fun onPageStop(session: GeckoSession, success: Boolean) { note = if (success) "loaded" else "failed to load" }
        }
        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) { note = "the page process crashed" }
            override fun onKill(session: GeckoSession) { note = "the page process was killed" }
        }
        s.open(Gecko.runtime(this))
        s.loadUri(intent.getStringExtra("url") ?: "about:blank")
        session = s
        show(true)
    }

    private fun show(useSurface: Boolean) {
        surface = useSurface
        view?.let {
            it.releaseSession()
            holder.removeView(it)
        }
        val v = GeckoView(this)
        v.setViewBackend(if (useSurface) GeckoView.BACKEND_SURFACE_VIEW else GeckoView.BACKEND_TEXTURE_VIEW)
        holder.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        session?.let {
            v.setSession(it)
            it.setActive(true)
            it.setFocused(true)
        }
        view = v
        switchButton.text = if (useSurface) "Switch to TextureView (like Sheer)" else "Switch to SurfaceView (like Firefox)"
    }

    override fun onStart() {
        super.onStart()
        FrameMeter.attach(this)
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        super.onStop()
    }

    override fun onDestroy() {
        view?.releaseSession()
        session?.close()
        super.onDestroy()
    }
}
