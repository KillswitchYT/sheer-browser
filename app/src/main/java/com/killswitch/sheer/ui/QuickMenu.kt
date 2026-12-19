package com.killswitch.sheer.ui

import com.killswitch.sheer.UrlInput
import com.killswitch.sheer.HomeShortcut
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.Browser
import com.killswitch.sheer.Extensions
import com.killswitch.sheer.GoogleTranslate
import com.killswitch.sheer.Media
import com.killswitch.sheer.Privacy
import com.killswitch.sheer.Translate
import com.killswitch.sheer.glass.LiquidPanel
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/**
 * The quick menu: hold the address bar and it rises from the bottom, in glass, with a little bounce. The same things as Firefox's menu:
 * back, forward, share, refresh; bookmark, find, computer version of the site; the extensions (each one opens its own panel); then
 * history and bookmarks, page translation, and the media row that lists the videos and streams the page loaded, to save them. Downloads and Settings are in the
 * bottom bar already.
 */
@Composable
fun QuickMenu(browser: Browser, backdrop: Backdrop) {
    val enter = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    var extOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var translateOpen by remember { mutableStateOf(false) }
    var mediaOpen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = .78f, stiffness = Spring.StiffnessMediumLow)) }

    /** Slides the menu away, then does [after]. Doing it in this order keeps [after] from being cut off when the menu leaves the screen. */
    fun close(after: () -> Unit = {}) {
        if (closing) return
        closing = true
        scope.launch {
            enter.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
            after()
            UiPrefs.quickMenu = false
        }
    }
    BackHandler { close() }

    val ctx = LocalContext.current
    val tab = browser.current
    val session = tab?.session
    var marked by remember { mutableStateOf(false) }
    LaunchedEffect(tab?.url) { tab?.url?.takeIf { it.isNotEmpty() }?.let { u -> browser.isBookmarked(u) { m -> marked = m } } }
    val loading = tab?.loading == true
    val hasPage = tab != null && session != null && tab.url.isNotEmpty()

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = enter.value.coerceIn(0f, 1f) }.background(Color.Black.copy(alpha = .45f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { close() },
        )
        LiquidPanel(
            backdrop,
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 10.dp).navigationBarsPadding().padding(bottom = 10.dp)
                .graphicsLayer {
                    translationY = (1f - enter.value) * 560.dp.toPx()
                    alpha = enter.value.coerceIn(0f, 1f)
                }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
            corner = 34.dp,
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp),
        ) {
            // Pull down on the handle to put it away.
            Box(
                Modifier.fillMaxWidth().pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy > 12f) close() } }.padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(width = 44.dp, height = 5.dp).background(Aura.overlay(.35f), RoundedCornerShape(50))) }

            Column(Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth()) {
                    ActionCell(Ic.Back, "Back", tab?.canBack == true) { close { browser.back() } }
                    ActionCell(Ic.Chevron, "Forward", tab?.canForward == true) { close { browser.forward() } }
                    ActionCell(Ic.Share, "Share", hasPage) { close { tab?.url?.let { browser.share(it) } } }
                    ActionCell(if (loading) Ic.Close else Ic.Reload, if (loading) "Stop" else "Refresh", session != null) {
                        close { if (loading) browser.stop() else browser.reload() }
                    }
                }
                Spacer(Modifier.size(8.dp))
                MenuRow(Ic.Star, if (marked) "Remove bookmark" else "Bookmark page", hasPage) {
                    close { tab?.let { browser.toggleBookmark(it.url, it.title.ifEmpty { it.url }, marked) } }
                }
                MenuRow(Ic.Search, "Find in page", hasPage) { close { UiPrefs.findRequest++ } }
                MenuRow(Ic.Desktop, "Desktop site", hasPage, trailing = { Pill(if (tab?.desktop == true) "On" else "Off") }) { close { browser.toggleDesktop() } }

                // Extensions: the list opens in place, like Firefox's.
                val enabled = Extensions.list.filter { Extensions.isOn(it) }
                val arrow by animateFloatAsState(if (extOpen) 180f else 0f, tween(220), label = "extArrow")
                MenuRow(
                    Ic.Puzzle, "Extensions", true,
                    sub = if (enabled.isEmpty()) "None yet" else enabled.joinToString(", ") { Extensions.nameOf(it) },
                    trailing = {
                        if (enabled.isNotEmpty()) Pill(enabled.size.toString())
                        Spacer(Modifier.size(8.dp))
                        Icon(Ic.Chevron, Aura.Text, Modifier.size(20.dp).graphicsLayer { rotationZ = 90f + arrow })
                    },
                ) { extOpen = !extOpen }
                AnimatedVisibility(extOpen, enter = expandVertically(tween(240)) + fadeIn(tween(240)), exit = shrinkVertically(tween(200)) + fadeOut(tween(160))) {
                    Column {
                        enabled.forEach { ext ->
                            ExtensionRow(
                                ext, session,
                                onOpen = { close { Extensions.press(ext.id, session) } },
                                onGear = { close { Extensions.optionsOf(ext)?.let { browser.newTab(it, false) } } },
                            )
                        }
                        MenuRow(Ic.Puzzle, "Manage extensions", true, plain = true) { close { UiPrefs.library = 2 } }
                    }
                }

                val moreArrow by animateFloatAsState(if (moreOpen) 180f else 0f, tween(220), label = "moreArrow")
                MenuRow(
                    Ic.More, "More", true,
                    trailing = { Icon(Ic.Chevron, Aura.Text, Modifier.size(20.dp).graphicsLayer { rotationZ = 90f + moreArrow }) },
                ) { moreOpen = !moreOpen }
                AnimatedVisibility(moreOpen, enter = expandVertically(tween(240)) + fadeIn(tween(240)), exit = shrinkVertically(tween(200)) + fadeOut(tween(160))) {
                    Column {
                        if (browser.hasHome()) MenuRow(Ic.World, "Homepage", tab != null, plain = true) { close { browser.goHome() } }
                        MenuRow(Ic.File, "Reader view", hasPage && tab?.incognito != true, plain = true) { close { browser.readerView() } }
                        MenuRow(Ic.Star, "Save to reading list", hasPage && tab?.incognito != true, plain = true) { close { browser.readerView(save = true) } }
                        MenuRow(Ic.Clock, "Reading list", true, plain = true) { close { browser.openToolPage("readinglist.html") } }
                        MenuRow(Ic.Clock, "Reopen closed tab", browser.closedCount > 0, plain = true) { close { browser.reopenClosed() } }
                        MenuRow(Ic.Search, "Scan a QR code", true, plain = true) { close { browser.openToolPage("scan.html") } }
                        MenuRow(Ic.File, "Print or save as PDF", hasPage, plain = true) { close { browser.printPage() } }
                        MenuRow(Ic.Share, "Copy link", hasPage, plain = true) { close { tab?.url?.let { browser.copy(it, "Link") } } }
                        MenuRow(Ic.World, "Add to Home screen", hasPage && tab?.incognito != true && HomeShortcut.supported(ctx), plain = true) {
                            close {
                                tab?.let {
                                    if (!HomeShortcut.add(ctx, it.url, it.title)) android.widget.Toast.makeText(ctx, "This launcher cannot add it from here.", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        MenuRow(Ic.Setup, "Custom CSS for this site", hasPage && tab != null && UrlInput.isWeb(tab.url), plain = true) {
                            close { tab?.let { browser.openToolPage("styles.html?site=" + UrlInput.host(it.url)) } }
                        }
                    }
                }

                Spacer(Modifier.size(10.dp))
                val translation = tab?.translation
                val wrapped = tab != null && GoogleTranslate.isWrapped(tab.url)
                val offered = translation != null && translation.from != null && (Privacy.onlineTranslate || translation.supported) &&
                    translation.from != translation.to && !translation.requested && !wrapped
                val translated = translation?.visible == true || (Privacy.onlineTranslate && wrapped)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tile(Ic.Clock, "History") { close { UiPrefs.library = 0 } }
                    Tile(Ic.Star, "Bookmarks") { close { UiPrefs.library = 1 } }
                    Tile(Ic.Translate, if (translated) "Translated" else "Translate", enabled = hasPage, hint = offered, lit = translated) {
                        translateOpen = !translateOpen
                        if (translateOpen && !Privacy.onlineTranslate) Translate.checkEngine()
                    }
                }
                AnimatedVisibility(translateOpen, enter = expandVertically(tween(240)) + fadeIn(tween(240)), exit = shrinkVertically(tween(200)) + fadeOut(tween(160))) {
                    TranslatePanel(browser, tab) { after -> close(after) }
                }
                Spacer(Modifier.size(6.dp))
                val found = tab?.media?.count { Media.ready(it) } ?: 0
                val mediaArrow by animateFloatAsState(if (mediaOpen) 180f else 0f, tween(220), label = "mediaArrow")
                MenuRow(
                    Ic.Download, "Download media", hasPage,
                    sub = when (found) {
                        0 -> "Play a video and it shows up here"
                        1 -> "1 video or stream found"
                        else -> "$found videos and streams found"
                    },
                    trailing = {
                        AnimatedVisibility(found > 0, enter = scaleIn(spring(dampingRatio = .5f, stiffness = Spring.StiffnessMedium), initialScale = .5f) + fadeIn(tween(120))) {
                            Pill(found.toString())
                        }
                        Spacer(Modifier.size(8.dp))
                        Icon(Ic.Chevron, Aura.Text, Modifier.size(20.dp).graphicsLayer { rotationZ = 90f + mediaArrow })
                    },
                ) { mediaOpen = !mediaOpen }
                AnimatedVisibility(mediaOpen, enter = expandVertically(tween(240)) + fadeIn(tween(240)), exit = shrinkVertically(tween(200)) + fadeOut(tween(160))) {
                    MediaPanel(browser, tab) { after -> close(after) }
                }
            }
        }
    }
}

@Composable
private fun RowScope.ActionCell(icon: Ic, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).graphicsLayer { alpha = if (enabled) 1f else .35f }.then(if (enabled) Modifier.pressable(onClick) else Modifier).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, Aura.Text, Modifier.size(24.dp))
        Spacer(Modifier.size(6.dp))
        BasicText(label, style = ts(13f, Aura.Text, FontWeight.Bold), maxLines = 1)
    }
}

/** One row of the menu. [plain] drops the tinted background (used for rows inside an open group). */
@Composable
private fun MenuRow(
    icon: Ic, text: String, enabled: Boolean, sub: String? = null, plain: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {}, onClick: () -> Unit,
) {
    Row(
        Modifier.padding(top = 6.dp).fillMaxWidth()
            .background(if (plain) Aura.overlay(.05f) else Aura.overlay(.08f), RoundedCornerShape(22.dp))
            .graphicsLayer { alpha = if (enabled) 1f else .4f }
            .then(if (enabled) Modifier.pressable(onClick) else Modifier)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, Aura.Text, Modifier.size(24.dp))
        Spacer(Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
            BasicText(text, style = ts(17f, Aura.Text, FontWeight.Bold), maxLines = 1)
            if (sub != null) BasicText(sub, style = tsg(14f, Aura.Text.copy(alpha = .85f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
private fun Pill(text: String) {
    Box(Modifier.background(Aura.overlay(.14f), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp)) {
        BasicText(text, style = ts(14f, Aura.Text, FontWeight.ExtraBold), maxLines = 1)
    }
}

/** [hint] makes a small dot beat on the icon (there is something to do here), [lit] paints the tile in the accent colour (it is on). */
@Composable
private fun RowScope.Tile(icon: Ic, label: String, enabled: Boolean = true, hint: Boolean = false, lit: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).graphicsLayer { alpha = if (enabled) 1f else .4f }.background(Aura.overlay(.08f), RoundedCornerShape(22.dp))
            .then(if (enabled) Modifier.pressable(onClick) else Modifier).padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Icon(icon, if (lit) Aura.AccentText else Aura.Text, Modifier.size(24.dp))
            if (hint) {
                val beat by rememberInfiniteTransition(label = "tileHint").animateFloat(
                    .2f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "tileHintAlpha",
                )
                Box(Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-3).dp).size(9.dp).graphicsLayer { alpha = beat }.background(Aura.Accent, CircleShape))
            }
        }
        Spacer(Modifier.size(8.dp))
        BasicText(label, style = ts(13f, if (lit) Aura.AccentText else Aura.Text, FontWeight.Bold), maxLines = 1)
    }
}

/** An extension in the menu: its icon and name, the little number it shows for this page (uBlock Origin: what it blocked), and its settings. */
@Composable
private fun ExtensionRow(ext: WebExtension, session: GeckoSession?, onOpen: () -> Unit, onGear: () -> Unit) {
    val badge = Extensions.badgeOf(ext.id, session)
    val icon = Extensions.icons[ext.id]
    val hasButton = Extensions.hasButton(ext.id)
    val options = Extensions.optionsOf(ext)
    Row(
        Modifier.padding(top = 6.dp).fillMaxWidth().background(Aura.overlay(.05f), RoundedCornerShape(22.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).then(if (hasButton) Modifier.pressable(onOpen) else Modifier).padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Image(icon, null, Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))) else Icon(Ic.Puzzle, Aura.Text, Modifier.size(26.dp))
            Spacer(Modifier.size(16.dp))
            BasicText(Extensions.nameOf(ext), modifier = Modifier.weight(1f), style = ts(16f, Aura.Text, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (badge.isNotEmpty()) Pill(badge)
        }
        if (options != null) {
            Box(Modifier.width(1.dp).size(width = 1.dp, height = 30.dp).background(Aura.overlay(.14f)))
            Box(Modifier.pressable(onGear).padding(horizontal = 18.dp, vertical = 14.dp)) { Icon(Ic.Setup, Aura.Muted, Modifier.size(22.dp)) }
        }
    }
}
