package com.killswitch.sheer.ui

import com.killswitch.sheer.Settings
import com.killswitch.sheer.DefaultBrowser
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.BTab
import com.killswitch.sheer.Browser
import com.killswitch.sheer.History
import com.killswitch.sheer.UrlInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class Site(val name: String, val host: String, val root: String)

/** What a tab with no page shows: where you left off, then your sites. A private tab shows nothing from history. */
@Composable
fun StartPage(browser: Browser, tab: BTab, topInset: Dp, bottomInset: Dp) {
    if (tab.incognito) {
        Column(Modifier.fillMaxSize().padding(top = topInset, bottom = bottomInset).padding(horizontal = 20.dp).staggerIn(0), verticalArrangement = Arrangement.Center) {
            Icon(Ic.Private, Aura.Muted, Modifier.size(36.dp))
            Spacer(Modifier.height(12.dp))
            BasicText("Private tab", style = ts(34f, weight = FontWeight.ExtraBold))
            Spacer(Modifier.height(6.dp))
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
            // Two tiles with the same short name (google.com and mail.google.com) show the whole host instead.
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
    Column(
        Modifier.fillMaxSize()
            // Two soft terracotta lights, so the glass bars have something to bend.
            .drawBehind {
                drawRect(Brush.radialGradient(listOf(Aura.Accent.copy(.20f), Color.Transparent), Offset(size.width * .9f, size.height * .1f), size.width * .9f))
                drawRect(Brush.radialGradient(listOf(Aura.Accent.copy(.28f), Color.Transparent), Offset(size.width * .15f, size.height * .9f), size.width))
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(topInset + 28.dp))
        Column(Modifier.staggerIn(0)) {
            BasicText("Sheer", style = ts(15f, Aura.AccentText, FontWeight.ExtraBold))
            Row(verticalAlignment = Alignment.Bottom) {
                BasicText("%,d".format(browser.blocked), style = ts(48f, weight = FontWeight.ExtraBold))
                Spacer(Modifier.width(10.dp))
                BasicText("trackers blocked", Modifier.padding(bottom = 10.dp), style = ts(15f, Aura.Muted))
            }
        }
        Spacer(Modifier.height(22.dp))
        if (!held && !asked) {
            Row(
                Modifier.fillMaxWidth().staggerIn(1).background(Aura.overlay(.07f), RoundedCornerShape(24.dp)).padding(start = 18.dp, top = 4.dp, bottom = 4.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText("Open links from other apps in Sheer", Modifier.weight(1f), style = ts(14f, weight = FontWeight.Bold))
                Box(Modifier.pressable { Settings.flag(ctx, "defask", true); asked = true; DefaultBrowser.request(ctx)?.let { askDefault.launch(it) } }.padding(12.dp)) {
                    BasicText("Set", style = ts(14f, Aura.AccentText, FontWeight.ExtraBold))
                }
                Box(Modifier.pressable { Settings.flag(ctx, "defask", true); asked = true }.padding(12.dp)) {
                    BasicText("Not now", style = ts(14f, Aura.Muted, FontWeight.Bold))
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        if (jumpUrl != null) {
            val host = UrlInput.host(jumpUrl)
            Row(
                Modifier.fillMaxWidth().staggerIn(1)
                    .pressable { if (other != null) browser.select(other.id) else browser.go(jumpUrl) }
                    .background(Aura.overlay(.07f), RoundedCornerShape(24.dp)).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Monogram(UrlInput.siteName(host), 48.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    BasicText("Continue", style = ts(12f, Aura.AccentText, FontWeight.ExtraBold))
                    BasicText(jumpTitle.orEmpty().ifEmpty { host }, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(host, style = ts(13f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(22.dp))
        }
        Column(Modifier.animateContentSize().staggerIn(2), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            (if (expanded) sites else sites.take(8)).chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { s ->
                        Row(
                            Modifier.weight(1f).pressable { browser.go(s.root) }
                                .background(Aura.overlay(.07f), RoundedCornerShape(50)).padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Monogram(s.name, 36.dp)
                            Spacer(Modifier.width(10.dp))
                            BasicText(s.name, style = ts(13f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        if (sites.size > 8) {
            BasicText(if (expanded) "Show less" else "Show all", Modifier.pressable { expanded = !expanded }.padding(vertical = 14.dp, horizontal = 8.dp), style = ts(14f, Aura.AccentText, FontWeight.ExtraBold))
        }
        if (sites.isEmpty() && jumpUrl == null) BasicText("Sites you visit often will show up here.", style = ts(15f, Aura.Muted))
        Spacer(Modifier.height(bottomInset + 72.dp)) // lets the last row scroll clear of both bars
    }
}

/** A site's first letter on a rounded square. Drawn here, so no icon is fetched from anywhere. */
@Composable
private fun Monogram(name: String, side: Dp) {
    Box(Modifier.size(side).background(Aura.overlay(.09f), RoundedCornerShape(side / 3)), contentAlignment = Alignment.Center) {
        BasicText(name.take(1).uppercase(), style = ts(side.value * .4f, Aura.AccentText, FontWeight.ExtraBold))
    }
}
