package com.killswitch.sheer.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** Choices that change how the screen is laid out, held as Compose state so a change in Settings shows at once. */
object UiPrefs {
    /** The address bar sits at the top instead of the bottom. */
    var addressTop by mutableStateOf(false)

    /** The page runs under the bottom glass bars, so the bars blur it. Off keeps the page clear of them. */
    var pageUnder by mutableStateOf(true)

    /** Frosted glass: the bars blur what is behind them and sit on a stronger tint, so their text and icons stay readable over any page.
     *  Off is the clear glass: no blur, almost no tint, the page bends at the rim. */
    var frosted by mutableStateOf(false)

    /** The quiet design: one graphite ramp, flat ground, one type weight, the accent only for the main action and the selection. */
    var unslop by mutableStateOf(true)

    /** Calm glass: while a page is moving under the bars, the glass skips bending it and brings the bend back when the page rests. */
    var calmGlass by mutableStateOf(false)

    /** Skip painting the glass background where the page covers the whole screen. */
    var skipHidden by mutableStateOf(true)

    /** Set by the Browse tab: a real page is filling the screen, so the background behind it cannot be seen. */
    var browseCovers by mutableStateOf(false)

    /** Test: hide the bars while a page scrolls. */
    var testHide by mutableStateOf(false)

    /** Test: the big glass panels (Settings blocks, dialogs) are drawn as plain tinted shapes, to see what their glass costs the GPU. */
    var flatPanels by mutableStateOf(false)

    /** Only the Auto test sets this, for a few seconds: which way LiquidPanel builds its glass (see there). -1 is as shipped. */
    var panelMode by mutableStateOf(-1)

    /** The big Settings blocks use the real lens instead of the painted look. Off by default: the real lens costs frames. */
    var realBlockGlass by mutableStateOf(false)

    /** Test: the page on a SurfaceView, which the engine draws to faster but the glass cannot see. */

    /** Test: ask Android to run Sheer at 60 Hz. */
    var cap60 by mutableStateOf(false)

    /** A page (usually a video) is showing fullscreen: the bars and the system bars go away until it ends. */
    var fullscreen by mutableStateOf(false)

    /** The quick menu (hold the address bar) is open. */
    var quickMenu by mutableStateOf(false)

    /** Set above 0 from outside the Browse tab (the Home screen widget) to start typing in the address bar. The Browse tab takes it and sets it back to 0. */
    var editRequest by mutableIntStateOf(0)

    /** The site panel (tap the lock icon in the address bar) is open. */
    var sitePanel by mutableStateOf(false)

    /** A full-screen page over the app: 0 History, 1 Bookmarks, 2 Extensions, or null for none. */
    var library by mutableStateOf<Int?>(null)

    /** The address bar and the tab bar have been swiped out of the way. */
    var barsHidden by mutableStateOf(false)

    /** Goes up when the quick menu asks for "Find in page"; the Browse screen opens its find bar. */
    var findRequest by mutableIntStateOf(0)

    /** True while the page is being scrolled and for a moment after. Only ever read while drawing, so it recomposes nothing. */
    var scrolling by mutableStateOf(false)
}

/** Turns the engine's scroll reports into [UiPrefs.scrolling]: on at the first report, off a quarter second after the last one. */
object ScrollWatch {
    private val main = Handler(Looper.getMainLooper())
    private val rest = Runnable { UiPrefs.scrolling = false }

    fun moved() {
        if (!UiPrefs.scrolling) UiPrefs.scrolling = true
        main.removeCallbacks(rest)
        main.postDelayed(rest, 250)
    }
}

/** Asks Android to run this window at 60 Hz (or lets it choose again). Some phones ignore the request, the Smoothness report shows what ran. */
fun applyRefreshCap(a: android.app.Activity, on: Boolean) {
    val lp = a.window.attributes
    lp.preferredRefreshRate = if (on) 60f else 0f
    a.window.attributes = lp
}

/** The system bars are hidden (a swipe from an edge shows them for a moment), so at the top only the camera hole is left to keep clear of. */
val topSafe: WindowInsets
    @Composable get() = WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top)

@Composable
fun Modifier.topSafePadding(): Modifier = windowInsetsPadding(topSafe)
