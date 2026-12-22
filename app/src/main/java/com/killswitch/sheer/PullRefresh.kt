package com.killswitch.sheer

import android.content.Context
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import kotlin.math.abs

/** Pull-down state for the indicator. Only the indicator reads it, so a pull never redraws the rest of the screen. */
object Pull {
    /** 0 to 1.4: how far the pull has gone. 1 or more means letting go reloads the page. */
    val dist = mutableFloatStateOf(0f)
    var touching by mutableStateOf(false)

    /** The page is reloading because of a pull. BrowseTab does the reload and clears this when the page has loaded. */
    var refreshing by mutableStateOf(false)
}

/**
 * The page view with pull to refresh. Touches go to the engine exactly as before, except that the first one of a gesture is sent
 * through the engine's "detail" call, which says whether the page can still scroll up and whether the page itself wants the
 * gesture (a map, a game). Only when the page is at its top and wants no help does a downward drag turn into a pull: the engine
 * is told the gesture is over and the drag moves the indicator instead. Anything unclear (no answer, finger went up first, a second
 * finger) means no pull, so a page is never stolen from.
 */
class SheerGeckoView(c: Context) : GeckoView(c) {
    private val slop = 10f * resources.displayMetrics.density
    private val reach = 80f * resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var armed = false
    private var pulling = false
    private var blocked = false
    private var touchId = 0

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pulling = false
                armed = false
                blocked = false
                downX = ev.x
                downY = ev.y
                if (Pull.refreshing || !Settings.pullRefresh(context)) return super.onTouchEvent(ev)
                val s = session ?: return false
                requestFocus()
                val id = ++touchId
                // Both callbacks given: an error in the engine's answer must end here and never reach an uncaught handler.
                s.panZoomController.onTouchEventForDetailResult(ev).accept(
                    GeckoResult.Consumer<PanZoomController.InputResultDetail> { d ->
                        if (id == touchId && d != null) {
                            val result = d.handledResult()
                            armed = (d.scrollableDirections() and PanZoomController.SCROLLABLE_FLAG_TOP) == 0 &&
                                (result == PanZoomController.INPUT_RESULT_UNHANDLED || result == PanZoomController.INPUT_RESULT_HANDLED)
                        }
                    },
                    GeckoResult.Consumer<Throwable> { armed = false },
                )
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (blocked) return true
                if (pulling) {
                    Pull.dist.floatValue = ((ev.y - downY - slop) / reach).coerceIn(0f, 1.4f)
                    return true
                }
                if (armed && ev.pointerCount == 1) {
                    val dy = ev.y - downY
                    if (dy < -slop) {
                        armed = false // the finger went up first: the page scrolled, so it is no longer at its top
                    } else if (dy > slop && dy > abs(ev.x - downX) * 1.5f) {
                        pulling = true
                        Pull.touching = true
                        val cancel = MotionEvent.obtain(ev)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.onTouchEvent(cancel)
                        cancel.recycle()
                        return true
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (blocked) return true
                if (pulling) {
                    endPull(false)
                    blocked = true
                    return true
                }
                armed = false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                armed = false
                val was = pulling || blocked
                if (pulling) endPull(ev.actionMasked == MotionEvent.ACTION_UP)
                blocked = false
                if (was) return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun endPull(allowRefresh: Boolean) {
        val full = Pull.dist.floatValue >= 1f
        pulling = false
        Pull.touching = false
        Pull.dist.floatValue = 0f
        if (full && allowRefresh) Pull.refreshing = true
    }
}
