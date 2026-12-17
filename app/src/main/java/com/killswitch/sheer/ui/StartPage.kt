package com.killswitch.sheer.ui

import android.net.Uri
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
            .entries.sortedByDescending { e -> e.value.sumOf { it.count } }.take(8)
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
        Spacer(Modifier.height(topInset + 24.dp))
        Row(Modifier.staggerIn(0), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Shield, Aura.AccentText, Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
            BasicText("Sheer", style = ts(30f, weight = FontWeight.ExtraBold))
        }
        Spacer(Modifier.height(24.dp))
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
                    BasicText("Jump back in", style = ts(12f, Aura.AccentText, FontWeight.ExtraBold))
                    BasicText(jumpTitle.orEmpty().ifEmpty { host }, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(host, style = ts(13f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(28.dp))
        }
        sites.chunked(4).forEachIndexed { r, row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 18.dp).staggerIn(2 + r)) {
                row.forEach { s ->
                    Column(Modifier.weight(1f).pressable { browser.go(s.root) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Monogram(s.name, 60.dp)
                        Spacer(Modifier.height(8.dp))
                        BasicText(s.name, Modifier.padding(horizontal = 4.dp), style = ts(12f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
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
