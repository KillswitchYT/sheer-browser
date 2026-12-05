package com.killswitch.sheer.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import com.killswitch.sheer.Browser
import com.killswitch.sheer.FrameMeter
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Scrolls the Settings list by itself, down and back, under six setups, and says how many frames per second the screen got in each.
 * The setups switch off one kind of glass at a time, so the difference to "Normal" is what that glass costs. Everything is put back after.
 */
object AutoTest {
    private class Setup(val name: String, val panels: Boolean, val controls: Boolean, val bar: Boolean, val page: Boolean)

    suspend fun run(browser: Browser, list: LazyListState): String {
        val keepPanels = UiPrefs.flatPanels
        val hasPage = browser.current?.session != null
        val setups = listOf(
            Setup("Normal", false, false, false, false),
            Setup("Flat blocks", true, false, false, false),
            Setup("Flat switches", false, true, false, false),
            Setup("No bottom bar", false, false, true, false),
            Setup("Page paused", false, false, false, true),
            Setup("All of those", true, true, true, true),
        )
        val out = StringBuilder()
        try {
            for (s in setups) {
                if (s.page && !hasPage) {
                    out.append(s.name).append(": needs an open page\n")
                    continue
                }
                UiPrefs.flatPanels = s.panels
                UiPrefs.flatControls = s.controls
                UiPrefs.noBottomBar = s.bar
                browser.current?.session?.setActive(!s.page)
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
            UiPrefs.flatPanels = keepPanels
            UiPrefs.flatControls = false
            UiPrefs.noBottomBar = false
            browser.current?.session?.setActive(true)
        }
        return out.toString()
    }
}
