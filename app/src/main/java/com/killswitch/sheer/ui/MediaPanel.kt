package com.killswitch.sheer.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.BTab
import com.killswitch.sheer.Browser
import com.killswitch.sheer.Hls
import com.killswitch.sheer.Media
import com.killswitch.sheer.MediaDownload
import com.killswitch.sheer.MediaItem

/** The part of the quick menu that opens under "Download media": every video, audio file and stream the page has loaded, with a Download button. */
@Composable
fun MediaPanel(browser: Browser, tab: BTab?, close: (() -> Unit) -> Unit) {
    val items = tab?.media?.filter { !it.hidden }.orEmpty()
    Column(
        Modifier.padding(top = 6.dp).fillMaxWidth().animateContentSize(tween(200))
            .background(Aura.overlay(.05f), RoundedCornerShape(22.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        if (tab == null || items.isEmpty()) {
            MediaNote("Nothing yet. Play the video for a few seconds and it shows up here.")
        } else {
            items.forEachIndexed { index, item ->
                if (index > 0) Box(Modifier.padding(vertical = 8.dp).fillMaxWidth().height(1.dp).background(Aura.overlay(.1f)))
                MediaEntry(browser, tab, item, close)
            }
        }
    }
}

@Composable
private fun MediaEntry(browser: Browser, tab: BTab, item: MediaItem, close: (() -> Unit) -> Unit) {
    val app = LocalContext.current.applicationContext
    when (item.kind) {
        Media.FILE -> {
            val ext = MediaDownload.extensionOf(item.url, item.mime)
            val audio = MediaDownload.mimeOf(ext).startsWith("audio/")
            val name = item.url.substringBefore('#').substringBefore('?').substringAfterLast('/')
            MediaRow(
                ext.uppercase() + if (audio) " audio" else " video",
                listOfNotNull(if (item.size > 0) sizeLabel(item.size) else null, name.takeIf { it.isNotEmpty() }).joinToString("  \u2022  "),
                "Download",
            ) { close { MediaDownload.file(browser, app, tab.title, tab.url, item, tab.incognito) } }
        }
        Media.HLS -> {
            val problem = item.problem
            val variants = item.variants
            when {
                problem != null -> MediaRow("Stream", problem, null) {}
                variants != null -> {
                    BasicText("Stream", style = tsg(13f, Aura.Text.copy(alpha = .85f), FontWeight.Bold))
                    variants.take(8).forEach { v ->
                        val detail = listOfNotNull(
                            if (v.width > 0 && v.height > 0) "${v.width}\u00d7${v.height}" else null,
                            if (v.bandwidth > 0) "${(v.bandwidth / 100_000L) / 10.0} Mbps" else null,
                        ).joinToString("  \u2022  ")
                        MediaRow(Hls.label(v), detail, "Download") { close { MediaDownload.stream(browser, app, tab.title, tab.url, item, v, tab.incognito) } }
                    }
                }
                item.single -> MediaRow("Stream", length(item.seconds), "Download") { close { MediaDownload.stream(browser, app, tab.title, tab.url, item, null, tab.incognito) } }
                else -> {
                    MediaRow("Stream", "Reading it", null) {}
                    Box(Modifier.padding(top = 4.dp)) { ProgressLine(-1f) }
                }
            }
        }
        else -> MediaRow("Stream (DASH)", "This kind of stream can't be saved yet.", null) {}
    }
}

private fun length(seconds: Double): String {
    val s = seconds.toLong()
    return when {
        s <= 0 -> ""
        s >= 3600 -> "${s / 3600} h ${(s % 3600) / 60} min"
        s >= 60 -> "${s / 60} min ${s % 60} s"
        else -> "$s s"
    }
}

@Composable
private fun MediaNote(text: String) {
    BasicText(text, style = tsg(15f, Aura.Text, FontWeight.Bold))
}

@Composable
private fun MediaRow(title: String, sub: String?, button: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BasicText(title, style = tsg(16f, Aura.Text, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrEmpty()) {
                BasicText(sub, style = tsg(13f, Aura.Text.copy(alpha = .85f), FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (button != null) {
            Box(Modifier.padding(start = 12.dp).background(Aura.Accent, RoundedCornerShape(50)).pressable(onClick).padding(horizontal = 18.dp, vertical = 10.dp)) {
                BasicText(button, style = ts(14f, Aura.OnAccent, FontWeight.ExtraBold), maxLines = 1)
            }
        }
    }
}
