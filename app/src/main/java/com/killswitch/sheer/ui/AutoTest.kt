package com.killswitch.sheer.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.killswitch.sheer.FrameMeter
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Scrolls the Settings list by itself, down and back, with the big glass blocks built a few ways, and says how many frames per second
 * the screen got in each. The first and third line are the same build, so the gap between them is how much the numbers wobble.
 */
object AutoTest {
    private class Setup(val name: String, val mode: Int)

    suspend fun run(list: LazyListState): String {
        val keepFlat = UiPrefs.flatPanels
        val setups = listOf(
            Setup("Flat plus thin edge (as shipped)", 8),
            Setup("Old painted, with the inner band", 7),
            Setup("Real lens and colour boost", 6),
            Setup("Flat", 1),
            Setup("Flat plus thin edge again", 8),
        )
        val out = StringBuilder()
        try {
            UiPrefs.flatPanels = false
            for (s in setups) {
                UiPrefs.panelMode = if (s.mode == 1) -1 else s.mode
                UiPrefs.flatPanels = s.mode == 1
                list.scrollToItem(0)
                delay(700)
                FrameMeter.reset()
                val t0 = System.nanoTime()
                list.animateScrollBy(2400f, tween(1500, easing = LinearEasing))
                list.animateScrollBy(-2400f, tween(1500, easing = LinearEasing))
                val secs = (System.nanoTime() - t0) / 1e9
                val m = FrameMeter.sample()
                out.append(String.format(Locale.US, "%s: %.0f fps, GPU %.1f ms, UI %.1f ms\n", s.name, m.frames / secs, m.gpuMs, m.uiMs))
            }
        } finally {
            UiPrefs.panelMode = -1
            UiPrefs.flatPanels = keepFlat
        }
        return out.toString()
    }

    /** Settings asks for the page scroll test by bumping this; the Browse tab runs it once it is on screen and hands the text back. */
    var pageRequest by mutableIntStateOf(0)
    var pageHandled = 0
    var pageResult by mutableStateOf<String?>(null)

    /**
     * Scrolls the open page by itself (about 1000 px a second for 3 seconds) with the bars as they are, hidden, and with calm glass, and
     * says how many frames per second the screen got. Needs a long page, or the scroll stops at the bottom and the numbers mean nothing.
     */
    suspend fun runPage(session: GeckoSession): String {
        val keepHidden = UiPrefs.barsHidden
        val keepCalm = UiPrefs.calmGlass
        val setups = listOf(
            PageSetup("Bars as they are", false, false),
            PageSetup("Bars hidden", true, false),
            PageSetup("Bars as they are again", false, false),
            PageSetup("Calm glass", false, true),
        )
        val pc = session.panZoomController
        val out = StringBuilder()
        try {
            delay(900)
            for (s in setups) {
                UiPrefs.barsHidden = s.hidden
                UiPrefs.calmGlass = s.calm
                pc.scrollTo(ScreenLength.zero(), ScreenLength.zero(), PanZoomController.SCROLL_BEHAVIOR_AUTO)
                delay(900)
                FrameMeter.reset()
                UiSampler.start()
                val t0 = System.nanoTime()
                repeat(150) {
                    pc.scrollBy(ScreenLength.zero(), ScreenLength.fromPixels(20.0), PanZoomController.SCROLL_BEHAVIOR_AUTO)
                    delay(16)
                }
                val secs = (System.nanoTime() - t0) / 1e9
                val u = UiSampler.stop()
                val m = FrameMeter.sample()
                out.append(String.format(Locale.US, "%s: %.0f fps, GPU %.1f ms, UI %.1f ms\n", s.name, m.frames / secs, m.gpuMs, m.uiMs))
                out.append("UI thread: ").append(u.line()).append('\n')
                // The method list only for the first setup: it is the one that is as shipped.
                if (s === setups.first()) out.append("Busiest methods:\n").append(u.top(8)).append('\n')
                out.append('\n')
            }
        } finally {
            UiPrefs.barsHidden = keepHidden
            UiPrefs.calmGlass = keepCalm
            pc.scrollTo(ScreenLength.zero(), ScreenLength.zero(), PanZoomController.SCROLL_BEHAVIOR_AUTO)
        }
        return out.toString() + "\nfps is how many frames per second the screen got while the page scrolled. 60 is smooth. The first and third line are the same setup: the gap between them is how much the numbers wobble. A short page makes the numbers meaningless."
    }

    private class PageSetup(val name: String, val hidden: Boolean, val calm: Boolean)
}
