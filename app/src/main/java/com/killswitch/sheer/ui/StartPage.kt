package com.killswitch.sheer.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.killswitch.sheer.BTab
import com.killswitch.sheer.Browser
import com.killswitch.sheer.DefaultBrowser
import com.killswitch.sheer.History
import com.killswitch.sheer.Settings
import com.killswitch.sheer.UrlInput
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class Site(val name: String, val host: String, val root: String)
private class Mark(val size: Float, val baselinePx: Float)

private const val ROWS_SHOWN = 6

private fun wordmark(size: Float): TextStyle = ts(size, Aura.Accent).copy(letterSpacing = (-0.03).em)

/**
 * What a tab with no page shows. One thing carries the colour: the name, set as wide as the screen, on a flat ground. Everything else
 * is quiet text on two panes of clear glass that sit over it, so the edge of a pane bends the letters behind it. The name stays put and
 * the panes scroll over it. A private tab shows nothing from history.
 */
@Composable
fun StartPage(browser: Browser, tab: BTab, topInset: Dp, bottomInset: Dp) {
    if (tab.incognito) {
        Column(Modifier.fillMaxSize().padding(top = topInset, bottom = bottomInset).padding(horizontal = 24.dp).staggerIn(0), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            Icon(Ic.Private, Aura.Muted, Modifier.size(32.dp))
            Spacer(Modifier.height(12.dp))
            BasicText("Private tab", style = ts(32f))
            Spacer(Modifier.height(8.dp))
            BasicText("No history, no cookies and no saved tabs from this tab. Close all private tabs in Tabs to wipe it.", style = ts(15f, Aura.Muted))
        }
        return
    }
    val ctx = LocalContext.current.applicationContext
    val data by produceState(emptyList<History.Visit>() to emptyList<History.Visit>(), History.version) {
        value = withContext(Dispatchers.IO) { History.top(ctx) to History.query(ctx, "", 1) }
    }
    val sites = remember(data) {
        val top = data.first.filter { UrlInput.isWeb(it.url) }.groupBy { UrlInput.host(it.url) }
            .entries.sortedByDescending { e -> e.value.sumOf { it.count } }.take(16)
        val names = top.map { UrlInput.siteName(it.key) }
        top.mapIndexed { i, e ->
            val u = Uri.parse(e.value.first().url)
            // Two sites with the same short name (google.com and mail.google.com) show the whole host instead.
            Site(if (names.count { it == names[i] } > 1) e.key else names[i], e.key, "${u.scheme}://${u.encodedAuthority}/")
        }
    }
    // The last other tab, or else the last page visited.
    val other = browser.tabs.filter { !it.incognito && it.id != tab.id && UrlInput.isWeb(it.url) }.maxByOrNull { it.lastUsed }
    val recent = data.second.firstOrNull()
    val jumpUrl = other?.url ?: recent?.url
    val jumpTitle = other?.title ?: recent?.title

    var expanded by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(DefaultBrowser.held(ctx)) }
    var asked by remember { mutableStateOf(Settings.defaultAsked(ctx)) }
    val askDefault = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { held = DefaultBrowser.held(ctx) }
    val showPrompt = !held && !asked

    val art = rememberLayerBackdrop()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The name is sized so it spans the page between the 24 dp margins, then the first pane is placed from its baseline.
        val mark = remember(maxWidth, density.density) {
            val target = with(density) { (maxWidth - 48.dp).toPx() }
            val probe = measurer.measure("Sheer", wordmark(100f)).size.width
            val size = 100f * target / probe
            Mark(size, measurer.measure("Sheer", wordmark(size)).firstBaseline)
        }
        val top = topInset + 16.dp
        val baseline = with(density) { mark.baselinePx.toDp() }
        Box(Modifier.fillMaxSize().layerBackdrop(art).background(Aura.Ink)) {
            BasicText("Sheer", Modifier.padding(start = 24.dp, top = top).staggerIn(0), style = wordmark(mark.size))
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            // The first pane starts 24 dp above the baseline, so the feet of the letters sit under its edge.
            Spacer(Modifier.height(top + baseline - 24.dp))
            if (jumpUrl != null || showPrompt) {
                Column(Modifier.fillMaxWidth().staggerIn(1).pane(art)) {
                    if (jumpUrl != null) {
                        val host = UrlInput.host(jumpUrl)
                        Column(
                            Modifier.fillMaxWidth().pressable { if (other != null) browser.select(other.id) else browser.go(jumpUrl) }
                                .padding(horizontal = 24.dp, vertical = 20.dp),
                        ) {
                            BasicText("Continue", style = ts(14f, Aura.Muted))
                            Spacer(Modifier.height(4.dp))
                            BasicText(jumpTitle.orEmpty().ifEmpty { host }, style = ts(20f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            BasicText(host, style = ts(14f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (jumpUrl != null && showPrompt) Hairline()
                    if (showPrompt) {
                        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            BasicText("Open links from other apps in Sheer", Modifier.weight(1f), style = ts(14f, Aura.Muted), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Box(
                                Modifier.height(56.dp).pressable { Settings.flag(ctx, "defask", true); asked = true; DefaultBrowser.request(ctx)?.let { askDefault.launch(it) } }.padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) { BasicText("Set", style = ts(14f)) }
                            Box(
                                Modifier.height(56.dp).pressable { Settings.flag(ctx, "defask", true); asked = true }.padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) { BasicText("Not now", style = ts(14f, Aura.Muted)) }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            Column(Modifier.fillMaxWidth().animateContentSize().staggerIn(2).pane(art)) {
                (if (expanded) sites else sites.take(ROWS_SHOWN)).forEachIndexed { i, s ->
                    if (i > 0) Hairline()
                    Row(
                        Modifier.fillMaxWidth().height(56.dp).pressable { browser.go(s.root) }.padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(s.name, Modifier.weight(1f, fill = false), style = ts(17f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(16.dp))
                        BasicText(s.host, Modifier.weight(1f), style = ts(14f, Aura.Muted).copy(textAlign = TextAlign.End), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (sites.isEmpty()) BasicText("Sites you visit often show up here", Modifier.padding(24.dp), style = ts(15f, Aura.Muted))
                if (sites.size > ROWS_SHOWN) {
                    Hairline()
                    Box(Modifier.fillMaxWidth().height(56.dp).pressable { expanded = !expanded }.padding(horizontal = 24.dp), contentAlignment = Alignment.CenterStart) {
                        BasicText(if (expanded) "Show fewer" else "Show ${sites.size - ROWS_SHOWN} more", style = ts(14f, Aura.Muted))
                    }
                }
                Hairline()
                Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 24.dp), contentAlignment = Alignment.CenterStart) {
                    val n = browser.blocked
                    BasicText(
                        buildAnnotatedString {
                            append("Blocked ")
                            withStyle(SpanStyle(color = Aura.AccentText)) { append("%,d".format(n)) }
                            append(if (n == 1) " tracker so far" else " trackers so far")
                        },
                        style = ts(14f, Aura.Muted),
                    )
                }
            }
            Spacer(Modifier.height(bottomInset + 96.dp)) // lets the last row scroll clear of both bars
        }
    }
}

/** A pane of clear glass: no blur, a thin tint so small words stay readable on the letters, and an edge that bends what lies behind. */
private fun Modifier.pane(backdrop: Backdrop): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { RoundedRectangle(28.dp) },
    effects = {
        vibrancy()
        lens(24f.dp.toPx(), 40f.dp.toPx(), depthEffect = true)
    },
    onDrawSurface = { drawRect(if (Aura.isDark) Color.Black.copy(0.30f) else Color.White.copy(0.40f)) },
)

@Composable
private fun Hairline() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(1.dp).background(Aura.overlay(.10f)))
}
