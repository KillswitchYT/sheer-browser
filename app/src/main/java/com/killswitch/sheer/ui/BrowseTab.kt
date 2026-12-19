package com.killswitch.sheer.ui

import androidx.compose.animation.core.spring
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.killswitch.sheer.dropPerFrameSurfaceReport
import com.killswitch.sheer.BTab
import com.killswitch.sheer.PrivateLock
import com.killswitch.sheer.Browser
import com.killswitch.sheer.UrlInput
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.foundation.shape.CircleShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.killswitch.sheer.Settings
import com.killswitch.sheer.Suggest
import com.killswitch.sheer.Pull
import com.killswitch.sheer.SheerGeckoView
import com.killswitch.sheer.glass.LiquidPanel
import com.killswitch.sheer.glass.LiquidButton
import com.killswitch.sheer.glass.LiquidField
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * The page, and over it one glass address bar with back, forward and reload. The page is drawn through a TextureView (not the faster
 * SurfaceView) so that it lives inside the same layers as everything else and the glass can see it. Whether the glass really blurs the
 * live page is the first thing to check on the phone, see TESTING.md.
 */
@Composable
fun BrowseTab(browser: Browser, active: Boolean) {
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    val tab = browser.current
    // A page nobody can see stops drawing and stops waking the screen. The Auto test showed the hidden page costing frames in Settings.
    LaunchedEffect(active, tab?.session) { tab?.session?.setActive(active) }
    // The page scroll test from Settings. Keyed on the request count, which only Settings changes, so nothing in the run restarts it.
    LaunchedEffect(active, AutoTest.pageRequest, tab?.session) {
        val s = tab?.session
        if (active && s != null && AutoTest.pageRequest != AutoTest.pageHandled) {
            AutoTest.pageHandled = AutoTest.pageRequest
            browser.toast("Page scroll test running. Do not touch the screen.")
            AutoTest.pageResult = try {
                AutoTest.runPage(s)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                "The test stopped: ${e.message}"
            }
        }
    }
    var editing by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue("")) }
    // What the address bar offers while typing. Nothing is offered for the address the bar started with.
    val appCtx = LocalContext.current.applicationContext
    var startUrl by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<Suggest.Row>>(emptyList()) }
    // Find in page: the bar takes the place of the address bar while it is open.
    var finding by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<GeckoSession.FinderResult?>(null) }
    val findFocus = remember { FocusRequester() }
    // What the glass bars refract: the scene and the page together. The bars are drawn OUTSIDE this layer, never inside it.
    val live = rememberLayerBackdrop()
    // The bars refract this one. While the page scrolls and Calm glass is on, it draws nothing, so the bars do not replay the page every frame.
    val backdrop = rememberBackdrop(live) { drawBackdrop -> if (!(UiPrefs.calmGlass && UiPrefs.scrolling)) drawBackdrop() }

    // The tab bar is always at the bottom (88 dp with its padding); the address row (48 dp plus a gap each side) is at the bottom or the
    // top, as chosen in Settings. The page never starts under the top bars. At the bottom it either runs under the glass (the default look,
    // the glass blurs the page, the end of a page can hide behind the bars) or stops above the bars (Settings, "Page scrolls under the bars").
    val top = UiPrefs.addressTop
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusTop = topSafe.asPaddingValues().calculateTopPadding()
    // Bars at the top: the tab bar sits under the status bar (8 dp gap, 64 dp tall), the address row under it (8 dp gap, 48 dp tall).
    val under = UiPrefs.pageUnder || UiPrefs.fullscreen || UiPrefs.barsHidden
    val haptic = LocalHapticFeedback.current
    val hide = animateFloatAsState(if (UiPrefs.barsHidden || UiPrefs.fullscreen) 1f else 0f, tween(300, easing = FastOutSlowInEasing), label = "hideBars")
    // Page under the bars: the page fills the whole screen and the bars float over it, so no strip of background shows above or below it.
    // Off: the page stops where the bars end, and the bars sit on the dark scene.
    val pageTop = if (under) 0.dp else if (top) statusTop + 136.dp else statusTop
    // Where text screens (start page, crash page) may sit so the bars never cover them.
    val contentTop = if (top) statusTop + 136.dp else statusTop
    val contentBottom = if (top) navBottom + 24.dp else 120.dp
    val pageBottom = if (under) 0.dp else if (top) navBottom else navBottom + 152.dp

    fun leaveEdit() { editing = false; focusManager.clearFocus() }
    fun startEdit() {
        val u = tab?.url.orEmpty()
        field = TextFieldValue(u, TextRange(0, u.length))
        startUrl = u
        editing = true
    }
    fun submit() { browser.go(field.text); leaveEdit() }
    fun closeFind() { finding = false; focusManager.clearFocus() }
    /** Text null means "the same words again": that is how next and previous work. */
    fun doFind(text: String?, flags: Int) {
        val s = tab?.session ?: return
        s.finder.find(text, flags).then(
            object : GeckoResult.OnValueListener<GeckoSession.FinderResult, Void> {
                override fun onValue(value: GeckoSession.FinderResult?): GeckoResult<Void>? {
                    found = value
                    return null
                }
            },
        )
    }

    val activity = LocalContext.current as? Activity
    val secure = active && tab?.incognito == true
    DisposableEffect(secure) {
        if (secure) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (secure) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    LaunchedEffect(browser.selectedId) { editing = false; finding = false }
    // The Home screen widget asks for the address bar to be ready to type in; it is taken here so it fires once.
    LaunchedEffect(UiPrefs.editRequest, browser.selectedId) {
        if (UiPrefs.editRequest > 0) {
            UiPrefs.editRequest = 0
            startEdit()
        }
    }
    LaunchedEffect(tab?.id, tab?.session, tab?.crashed) {
        if (tab != null && tab.session == null && tab.url.isNotEmpty() && !tab.crashed) browser.ensure(tab)
    }
    LaunchedEffect(editing) { if (editing) focus.requestFocus() }
    LaunchedEffect(editing, field.text) {
        val q = field.text.trim()
        if (!editing || q.isEmpty() || q == startUrl) {
            rows = emptyList()
            return@LaunchedEffect
        }
        delay(90)
        val local = withContext(Dispatchers.IO) { Suggest.local(appCtx, q) }
        rows = local
        if (Settings.onlineSuggest(appCtx)) {
            delay(110)
            val net = withContext(Dispatchers.IO) { Suggest.online(appCtx, UrlInput.ENGINES[Settings.engine(appCtx)], q) }
            rows = local + net
        }
    }
    // A pull-down on a page: SheerGeckoView sets Pull.refreshing when the pull was long enough. Reload, then wait for the page to finish.
    LaunchedEffect(Pull.refreshing) {
        if (Pull.refreshing) {
            browser.reload()
            delay(700)
            var waited = 0
            while (browser.current?.loading == true && waited < 80) {
                delay(250)
                waited++
            }
            Pull.refreshing = false
        }
    }
    LaunchedEffect(active) { if (!active) { leaveEdit(); finding = false } }
    LaunchedEffect(finding) {
        if (finding) {
            delay(80)
            findFocus.requestFocus()
        } else {
            query = ""
            found = null
            tab?.session?.finder?.clear()
        }
    }
    LaunchedEffect(query, finding) {
        if (finding) {
            if (query.isEmpty()) {
                found = null
                tab?.session?.finder?.clear()
            } else {
                delay(200)
                doFind(query, GeckoSession.FINDER_FIND_FORWARD)
            }
        }
    }
    // Registered first, so it only answers when no other back handler wants the gesture: a tab opened from a link goes away
    // and the page it came from is shown again.
    BackHandler(enabled = active && tab?.canBack != true && browser.hasOpener(tab)) { tab?.let { browser.close(it.id) } }
    BackHandler(enabled = active && editing) { leaveEdit() }
    BackHandler(enabled = active && finding) { closeFind() }
    LaunchedEffect(UiPrefs.findRequest) { if (UiPrefs.findRequest > 0 && active && tab?.session != null) finding = true }
    BackHandler(enabled = active && UiPrefs.barsHidden && !UiPrefs.fullscreen) { UiPrefs.barsHidden = false }
    BackHandler(enabled = active && UiPrefs.fullscreen) { tab?.session?.exitFullScreen() }
    BackHandler(enabled = active && !editing && tab?.canBack == true) { browser.back() }

    val loading = tab?.loading == true
    val covers = UiPrefs.skipHidden && under && tab != null && !tab.crashed && tab.session != null
    SideEffect { UiPrefs.browseCovers = covers }
    // Kept as a State and only read while drawing: reading it here would recompose the whole screen on every frame of a page load.
    val progress = animateFloatAsState(
        if (loading) (tab?.progress ?: 0) / 100f else 0f, tween(180), label = "progress",
    )

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(live)) {
            // A page that fills the screen hides the background completely, so painting it again for every page frame is wasted work.
            Canvas(Modifier.fillMaxSize()) { if (!covers) drawAuraScene() }
            if (tab != null) {
                when {
                    tab.crashed -> Box(Modifier.fillMaxSize().padding(top = contentTop).padding(horizontal = 16.dp)) {
                        EmptyState(Ic.Alert, "This page crashed", "The engine stopped on this tab. Your other tabs are fine.", "Reload") { browser.recover(tab) }
                    }
                    tab.incognito && PrivateLock.locked -> PrivateCover(Modifier.fillMaxSize().padding(top = contentTop).padding(horizontal = 16.dp))
                    tab.session == null -> if (tab.url.isEmpty()) StartPage(browser, tab, contentTop, contentBottom) // a restored tab is about to load
                    else -> GeckoPage(browser, tab, Modifier.fillMaxSize().padding(top = pageTop, bottom = pageBottom))
                }
            }
        }

        Box(
            Modifier.align(Alignment.TopStart).topSafePadding().fillMaxWidth().height(2.dp).drawBehind {
                val p = progress.value
                if (p > .001f) drawRect(Aura.Accent, size = Size(size.width * p, size.height))
            },
        )

        PullIndicator(Modifier.align(Alignment.TopCenter), contentTop + 8.dp)

        if (!UiPrefs.fullscreen) Row(
            (if (top) Modifier.align(Alignment.TopCenter).fillMaxWidth().topSafePadding().padding(start = 16.dp, end = 16.dp, top = 80.dp)
            else Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().imePadding()
                .padding(start = 16.dp, end = 16.dp, bottom = if (editing || finding) 8.dp else 96.dp))
                .graphicsLayer {
                    // Test switch: the bars vanish while the page scrolls, to see whether the glass costs anything.
                    val h = hide.value
                    alpha = (if (UiPrefs.testHide && UiPrefs.scrolling) 0f else 1f) * (1f - h)
                    translationY = (if (top) -1f else 1f) * h * 140.dp.toPx()
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!editing && !finding) NavButton(Ic.Back, backdrop, enabled = tab?.canBack == true) { browser.back() }

            LiquidField(backdrop, Modifier.weight(1f).height(48.dp)) {
                if (finding) {
                    Icon(Ic.Search, Aura.Muted, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    BasicTextField(
                        query, { query = it }, Modifier.weight(1f).focusRequester(findFocus), singleLine = true, textStyle = tsg(15f),
                        cursorBrush = SolidColor(Aura.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { doFind(null, GeckoSession.FINDER_FIND_FORWARD) }),
                        decorationBox = { inner ->
                            if (query.isEmpty()) BasicText("Find in page", style = tsg(15f, Aura.Muted))
                            inner()
                        },
                    )
                    val f = found
                    if (query.isNotEmpty() && f != null) {
                        BasicText(
                            if (f.total > 0) "${f.current}/${f.total}" else "None",
                            modifier = Modifier.padding(start = 8.dp), style = tsg(13f, Aura.Muted, FontWeight.Bold),
                        )
                    }
                    Box(Modifier.semantics { contentDescription = "Previous match" }.pressable { doFind(null, GeckoSession.FINDER_FIND_BACKWARDS) }.padding(start = 10.dp, top = 8.dp, bottom = 8.dp)) {
                        Icon(Ic.Chevron, Aura.Text, Modifier.size(20.dp).graphicsLayer { rotationZ = -90f })
                    }
                    Box(Modifier.semantics { contentDescription = "Next match" }.pressable { doFind(null, GeckoSession.FINDER_FIND_FORWARD) }.padding(start = 6.dp, top = 8.dp, bottom = 8.dp)) {
                        Icon(Ic.Chevron, Aura.Text, Modifier.size(20.dp).graphicsLayer { rotationZ = 90f })
                    }
                    Box(Modifier.pressable { closeFind() }.padding(start = 10.dp, top = 8.dp, bottom = 8.dp)) {
                        BasicText("Done", style = tsg(14f, Aura.AccentText, FontWeight.Bold))
                    }
                } else if (editing) {
                    Icon(Ic.Search, Aura.Muted, Modifier.size(18.dp))
                    Spacer(Modifier.size(10.dp))
                    BasicTextField(
                        field, { field = it }, Modifier.weight(1f).focusRequester(focus), singleLine = true, textStyle = tsg(15f),
                        cursorBrush = SolidColor(Aura.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri),
                        keyboardActions = KeyboardActions(onGo = { submit() }),
                        decorationBox = { inner ->
                            if (field.text.isEmpty()) BasicText("Search or type an address", style = tsg(15f, Aura.Muted))
                            inner()
                        },
                    )
                    Box(Modifier.pressable { leaveEdit() }.padding(start = 10.dp, top = 8.dp, bottom = 8.dp)) {
                        BasicText("Cancel", style = tsg(14f, Aura.AccentText, FontWeight.Bold))
                    }
                } else {
                    val host = UrlInput.host(tab?.url.orEmpty())
                    // A swipe sideways on the pill moves to the next or the previous tab; the pill follows the finger and springs back.
                    var sideDrag by remember { mutableFloatStateOf(0f) }
                    var sideActive by remember { mutableStateOf(false) }
                    val sideShown by animateFloatAsState(
                        if (sideActive) sideDrag else 0f,
                        if (sideActive) snap<Float>() else spring<Float>(dampingRatio = 0.6f, stiffness = 400f),
                        label = "pillSide",
                    )
                    Row(
                        Modifier.weight(1f).fillMaxSize().pillGestures(
                            onTap = { startEdit() },
                            onHold = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); UiPrefs.quickMenu = true },
                            onSwipeDown = { UiPrefs.barsHidden = true },
                            onSide = { total -> sideActive = true; sideDrag = total },
                            onSideEnd = { total, passed ->
                                sideActive = false
                                // Read the tab now, not from when this lambda was made: the gesture keeps the first one.
                                val cur = browser.current
                                if (passed && cur != null) {
                                    val same = browser.tabs.filter { it.incognito == cur.incognito }
                                    val at = same.indexOfFirst { it.id == cur.id }
                                    val to = if (at >= 0) same.getOrNull(at + if (total < 0f) 1 else -1) else null
                                    if (to != null) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        browser.select(to.id)
                                    }
                                }
                            },
                        ).graphicsLayer { translationX = sideShown.coerceIn(-300f, 300f) * 0.4f },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (tab?.incognito == true) {
                            Icon(Ic.Private, Aura.AccentText, Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                        }
                        if (host.isNotEmpty()) {
                            // The lock opens the site panel (tracking protection and permissions for this site). Its own tap target, so the pill's tap does not edit.
                            Box(Modifier.pressable { UiPrefs.sitePanel = true }.padding(end = 8.dp, top = 10.dp, bottom = 10.dp)) {
                                Icon(
                                    if (tab?.secure == true) Ic.Lock else Ic.Alert,
                                    if (tab?.secure == true) Aura.Muted else Aura.Rose, Modifier.size(16.dp),
                                )
                            }
                        } else {
                            Icon(Ic.Search, Aura.Muted, Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                        }
                        BasicText(
                            host.ifEmpty { "Search or type an address" },
                            style = tsg(15f, if (host.isEmpty()) Aura.Muted else Aura.Text, FontWeight.Bold),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (tab?.session != null) {
                        Box(Modifier.pressable { if (loading) browser.stop() else browser.reload() }.padding(start = 10.dp)) {
                            Icon(if (loading) Ic.Close else Ic.Reload, Aura.Text, Modifier.size(20.dp))
                        }
                    }
                }
            }

            if (!editing && !finding) NavButton(Ic.Chevron, backdrop, enabled = tab?.canForward == true) { browser.forward() }
        }

        if (editing && !UiPrefs.fullscreen && rows.isNotEmpty()) {
            // Next to the address row, on the page side of it: above the row at the bottom, below it at the top. 136 dp = 80 + 48 + 8.
            LiquidPanel(
                backdrop,
                if (top) Modifier.align(Alignment.TopCenter).fillMaxWidth().topSafePadding().padding(start = 16.dp, end = 16.dp, top = 136.dp)
                else Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().imePadding().padding(start = 16.dp, end = 16.dp, bottom = 64.dp),
                corner = 24.dp,
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                rows.take(6).forEach { r -> SuggestRow(r) { browser.go(r.go); leaveEdit() } }
            }
        }
    }
}

/** One line of the suggestions under the address bar: an icon for what it is, the text, and the site under it. */
@Composable
private fun SuggestRow(r: Suggest.Row, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().pressable(onPick).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (r.kind == 2) Ic.Star else if (r.kind == 1) Ic.Clock else Ic.Search, Aura.Muted, Modifier.size(18.dp))
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            BasicText(r.text, style = tsg(15f, Aura.Text, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.sub.isNotEmpty()) BasicText(r.sub, style = tsg(12f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The round button that follows the finger while a page is pulled down, then spins until the page has loaded. */
@Composable
private fun PullIndicator(modifier: Modifier, top: Dp) {
    val target = if (Pull.refreshing) .85f else Pull.dist.floatValue
    val spec: AnimationSpec<Float> = if (Pull.touching) snap() else tween(220)
    val shown by animateFloatAsState(target, spec, label = "pull")
    // Turns only while refreshing: an endless animation would keep the screen redrawing all the time.
    val spin = remember { Animatable(0f) }
    LaunchedEffect(Pull.refreshing) {
        if (Pull.refreshing) {
            while (true) spin.animateTo(spin.value + 360f, tween(900, easing = LinearEasing))
        } else {
            spin.snapTo(0f)
        }
    }
    Box(
        modifier.padding(top = top).size(40.dp)
            .graphicsLayer {
                alpha = (shown * 2f).coerceIn(0f, 1f)
                translationY = shown.coerceAtMost(1f) * 64.dp.toPx() - 32.dp.toPx()
            }
            .background(Aura.Ink.copy(alpha = .92f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Ic.Reload, Aura.AccentText, Modifier.size(20.dp).graphicsLayer { rotationZ = if (Pull.refreshing) spin.value else shown * 270f })
    }
}

/** A round glass button, dimmed and dead when there is nowhere to go. */
@Composable
private fun NavButton(icon: Ic, backdrop: Backdrop, enabled: Boolean, onClick: () -> Unit) {
    LiquidButton(
        if (enabled) onClick else ({}), backdrop,
        Modifier.size(44.dp).graphicsLayer { alpha = if (enabled) 1f else .4f },
        isInteractive = enabled, height = 44.dp, horizontalPadding = 0.dp,
    ) { Icon(icon, Aura.Text, Modifier.size(20.dp)) }
}

/** The real page. Gecko draws into a view that Compose hosts; a new session is handed to it once the engine has opened it. */
@Composable
private fun GeckoPage(browser: Browser, tab: BTab, modifier: Modifier) {
    val session = tab.session ?: return
    val tick = tab.url.length + tab.progress // read here so this runs again after a freshly opened session becomes ready
    val ink = Aura.Ink.toArgb()
    AndroidView(
        factory = { c ->
            SheerGeckoView(c).also {
                it.setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)
                it.dropPerFrameSurfaceReport()
                it.coverUntilFirstPaint(ink)
                browser.view = it
            }
        },
        modifier = modifier,
        update = { v ->
            v.tag = tick
            if (session.isOpen && v.session !== session) {
                if (v.session != null) v.releaseSession() // let go of the old page first, as the engine asks
                v.setSession(session)
            }
        },
        onRelease = { v ->
            if (browser.view === v) browser.view = null
            v.releaseSession()
        },
    )
}

/** The address pill: a tap edits the address, a hold opens the quick menu, a pull down puts the bars away, a swipe sideways changes tab. */
private fun Modifier.pillGestures(
    onTap: () -> Unit,
    onHold: () -> Unit,
    onSwipeDown: () -> Unit,
    onSide: (Float) -> Unit,
    onSideEnd: (Float, Boolean) -> Unit,
): Modifier = this
    .pointerInput(Unit) {
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { onSideEnd(total, kotlin.math.abs(total) > 56.dp.toPx()); total = 0f },
            onDragCancel = { onSideEnd(0f, false); total = 0f },
        ) { _, dx ->
            total += dx
            onSide(total)
        }
    }
    .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }, onLongPress = { onHold() }) }
    .pointerInput(Unit) {
        var total = 0f
        detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = { total = 0f }, onDragCancel = { total = 0f }) { _, dy ->
            total += dy
            if (total > 28.dp.toPx()) {
                total = Float.NEGATIVE_INFINITY // once per pull
                onSwipeDown()
            }
        }
    }
