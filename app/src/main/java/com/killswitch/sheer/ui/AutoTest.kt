package com.killswitch.sheer.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import com.killswitch.sheer.FrameMeter
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Scrolls the Settings list by itself, down and back, with the big glass blocks built several ways, and says how many frames per second
 * the screen got in each. The first and last line are the same build, so the gap between them is how much the numbers wobble.
 */
object AutoTest {
    private class Setup(val name: String, val mode: Int)

    suspend fun run(list: LazyListState): String {
        val keepFlat = UiPrefs.flatPanels
        val setups = listOf(
            Setup("Real glass", 0),
            Setup("Same glass beside rows", 2),
            Setup("Rim only", 3),
            Setup("Lens only", 4),
            Setup("Lens only beside rows", 5),
            Setup("Flat", 1),
            Setup("Real glass again", 0),
        )
        val out = StringBuilder()
        try {
            UiPrefs.flatPanels = false
            for (s in setups) {
                UiPrefs.panelMode = if (s.mode == 1) 0 else s.mode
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
            UiPrefs.panelMode = 0
            UiPrefs.flatPanels = keepFlat
        }
        return out.toString()
    }
}
