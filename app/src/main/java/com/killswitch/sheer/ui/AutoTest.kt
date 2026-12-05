package com.killswitch.sheer.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import com.killswitch.sheer.FrameMeter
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
            Setup("Lens only (as shipped)", 4),
            Setup("Lens and colour boost", 6),
            Setup("Lens only again", 4),
            Setup("Whole glass chain", 0),
            Setup("Flat", 1),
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
}
