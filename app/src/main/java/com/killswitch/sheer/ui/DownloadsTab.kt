package com.killswitch.sheer.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.Browser
import com.killswitch.sheer.DownloadLog
import com.killswitch.sheer.Transfer
import com.killswitch.sheer.PartPlan
import com.killswitch.sheer.PartsDownload
import com.killswitch.sheer.PartsJob
import com.killswitch.sheer.PartsJobs
import com.killswitch.sheer.PartsMerge
import com.killswitch.sheer.Transfers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

internal fun sizeLabel(b: Long): String = when {
    b < 1024L -> "$b B"
    b < 1024L * 1024 -> String.format(Locale.US, "%.0f kB", b / 1024.0)
    b < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.2f MB", b / 1048576.0)
    else -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
}

private fun dayHead(time: Long): String {
    fun midnight(t: Long): Long = Calendar.getInstance().apply { timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    val days = (midnight(System.currentTimeMillis()) - midnight(time)) / 86_400_000L
    return when {
        days <= 0 -> "Today"
        days == 1L -> "Yesterday"
        days < 8 -> "Last 7 days"
        else -> "Older"
    }
}

private fun openFile(ctx: Context, d: DownloadLog.Item, browser: Browser) {
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(d.uri), d.mime.ifEmpty { "*/*" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try { ctx.startActivity(i) } catch (e: ActivityNotFoundException) { browser.toast("No app here can open this") } catch (e: Exception) { browser.toast("Could not open it") }
}

private fun share(ctx: Context, d: DownloadLog.Item, browser: Browser) {
    val send = Intent(Intent.ACTION_SEND).setType(d.mime.ifEmpty { "*/*" }).putExtra(Intent.EXTRA_STREAM, Uri.parse(d.uri))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { ctx.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { browser.toast("Could not share it") }
}

private fun options(ctx: Context, d: DownloadLog.Item, browser: Browser) {
    val rows = listOf(Choice("open", "Open"), Choice("share", "Share"), Choice("remove", "Remove from the list"), Choice("delete", "Delete the file"))
    PageAsks.show(
        Ask(d.name.take(80), sizeLabel(d.size), no = "Close", choices = rows) { yes, _, picked ->
            if (yes) {
                when (picked.firstOrNull()) {
                    "open" -> openFile(ctx, d, browser)
                    "share" -> share(ctx, d, browser)
                    "remove" -> DownloadLog.remove(ctx, d.id)
                    "delete" -> Thread {
                        runCatching { ctx.contentResolver.delete(Uri.parse(d.uri), null, null) }
                        DownloadLog.remove(ctx, d.id)
                    }.start()
                    else -> {}
                }
            }
        },
    )
}

private fun etaLabel(secs: Long): String = when {
    secs < 60 -> "$secs s left"
    secs < 3600 -> "${secs / 60} min left"
    else -> "${secs / 3600} h left"
}

/** A download in progress: name, a bar that fills as bytes arrive, how much and how fast, and a cross to stop it. */
/** A download in parts that stopped (cancelled, link expired, app closed). Resume carries on from the part it was on. */
@Composable
private fun PartsRow(j: PartsJob, modifier: Modifier, onResume: () -> Unit, onRemove: () -> Unit) {
    val done = j.hashes.size
    var saved = 0L
    for (i in 0 until done) saved += PartPlan.length(i, j.total, j.partSize)
    Row(modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Download, Aura.AccentText, Modifier.size(26.dp))
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                BasicText(j.name, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                ProgressLine(saved.toFloat() / j.total)
                Spacer(Modifier.height(6.dp))
                BasicText(
                    "Paused at part ${done + 1} of ${j.count}  \u2022  ${sizeLabel(saved)} of ${sizeLabel(j.total)}",
                    style = ts(13f, Aura.Muted), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(Modifier.semantics { contentDescription = "Resume" }.pressable { onResume() }.padding(horizontal = 12.dp, vertical = 14.dp)) {
            BasicText("Resume", style = ts(14f, Aura.AccentText, FontWeight.Bold))
        }
        Box(Modifier.semantics { contentDescription = "Forget this download" }.pressable { onRemove() }.padding(14.dp)) {
            Icon(Ic.Close, Aura.Muted, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun TransferRow(t: Transfer, modifier: Modifier) {
    val failed = t.state == 1
    val finished = t.state == 2
    val fraction = when {
        finished -> 1f
        t.fraction >= 0f -> t.fraction
        t.total > 0 && t.done <= t.total -> t.done.toFloat() / t.total
        else -> -1f
    }
    val status = when {
        failed -> if (t.label.isNotEmpty()) "Failed: ${t.label}. Tap the cross to remove it." else "Failed. Tap the cross to remove it."
        finished -> "Done"
        else -> {
            val parts = ArrayList<String>()
            if (t.label.isNotEmpty()) parts.add(t.label)
            if (t.total > 0) parts.add("${sizeLabel(t.done)} of ${sizeLabel(t.total)}") else if (t.done > 0) parts.add(sizeLabel(t.done))
            if (t.speed > 0) parts.add(sizeLabel(t.speed) + "/s")
            if (t.total > 0 && t.speed > 0 && t.done <= t.total && t.fraction < 0f) {
                parts.add(etaLabel((t.total - t.done) / t.speed))
            } else if (t.fraction > 0.03f && t.fraction < 1f) {
                val spent = SystemClock.elapsedRealtime() - t.startedAt
                parts.add(etaLabel((spent * (1f - t.fraction) / t.fraction / 1000).toLong()))
            }
            parts.joinToString("  \u2022  ")
        }
    }
    Row(modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (failed) Ic.Alert else if (finished) Ic.Check else Ic.Download, if (failed) Aura.Rose else Aura.AccentText, Modifier.size(26.dp))
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                BasicText(t.name, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!failed) {
                    Spacer(Modifier.height(8.dp))
                    ProgressLine(fraction)
                    Spacer(Modifier.height(6.dp))
                }
                BasicText(status, style = ts(13f, if (failed) Aura.Rose else Aura.Muted), maxLines = if (failed) 4 else 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!finished) {
            Box(
                Modifier.semantics { contentDescription = if (failed) "Remove" else "Cancel download" }
                    .pressable { if (failed) Transfers.dismiss(t) else Transfers.cancel(t) }.padding(14.dp),
            ) { Icon(Ic.Close, Aura.Muted, Modifier.size(20.dp)) }
        }
    }
}

/** What was downloaded, newest first, by day. The files are in the phone's Downloads folder; running ones sit on top with a progress bar. */
@Composable
fun DownloadsTab(browser: Browser, pad: PaddingValues, seen: MutableSet<Any>, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<DownloadLog.Item>?>(null) }
    val version = DownloadLog.version
    LaunchedEffect(query, kind, version) { rows = withContext(Dispatchers.IO) { DownloadLog.query(ctx, query.trim(), kind, 400) } }
    var unfinished by remember { mutableStateOf<List<PartsJob>>(emptyList()) }
    val jobVersion = PartsJobs.version
    LaunchedEffect(jobVersion) { unfinished = withContext(Dispatchers.IO) { PartsJobs.stopped(ctx) } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = pad) {
        item(key = "head") {
            Column {
                PageTitle("Downloads", "Saved in your phone's Downloads folder")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((k, label) in listOf(0 to "All", 1 to "Images", 2 to "Videos", 3 to "Documents", 4 to "Other")) {
                        val on = kind == k
                        Box(
                            Modifier.background(if (on) Aura.overlay(.16f) else Color.Transparent, RoundedCornerShape(50)).pressable { kind = k }
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        ) { BasicText(label, style = ts(14f, if (on) Aura.Text else Aura.Muted, FontWeight.Bold)) }
                    }
                    Box(
                        Modifier.background(Aura.overlay(.08f), RoundedCornerShape(50)).pressable { PartsMerge.begin(browser, ctx) }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) { BasicText("Join parts", style = ts(14f, Aura.Text, FontWeight.Bold)) }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().background(Aura.overlay(.08f), RoundedCornerShape(24.dp)).padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ic.Search, Aura.Muted, Modifier.size(18.dp))
                    Spacer(Modifier.size(10.dp))
                    BasicTextField(
                        query, { query = it }, Modifier.weight(1f), singleLine = true, textStyle = ts(15f),
                        cursorBrush = SolidColor(Aura.Accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        decorationBox = { inner ->
                            if (query.isEmpty()) BasicText("Search your downloads", style = ts(15f, Aura.Muted))
                            inner()
                        },
                    )
                }
            }
        }
        val list = rows
        val live = Transfers.list
        if (query.isBlank() && kind == 0) {
            items(live, key = { "live-${it.id}" }) { t -> TransferRow(t, Modifier.animateItem()) }
            items(unfinished, key = { "job-${it.id}" }) { j ->
                PartsRow(j, Modifier.animateItem(), { PartsDownload.start(browser, ctx, j) }, { PartsJobs.remove(ctx, j.id) })
            }
        }
        when {
            list == null -> item { Spacer(Modifier.height(40.dp)) }
            list.isEmpty() && query.isBlank() && kind == 0 && live.isNotEmpty() -> {}
            list.isEmpty() && query.isBlank() && kind == 0 -> item {
                EmptyState(Ic.Download, "Nothing downloaded yet", "Files you download are saved in your phone's Downloads folder and listed here.", "Open a page", onOpen)
            }
            list.isEmpty() -> item { NoResults("Nothing here matches.") }
            else -> {
                var last = ""
                list.forEach { d ->
                    val head = dayHead(d.time)
                    if (head != last) {
                        last = head
                        item(key = "day-$head") { BasicText(head, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp), style = ts(15f, Aura.Muted, FontWeight.ExtraBold)) }
                    }
                    item(key = d.id) {
                        Row(Modifier.animateItem().fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                Modifier.weight(1f).pressable { openFile(ctx, d, browser) }.padding(vertical = 14.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Ic.File, Aura.Muted, Modifier.size(26.dp))
                                Spacer(Modifier.size(14.dp))
                                Column(Modifier.weight(1f)) {
                                    BasicText(d.name, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    BasicText(
                                        sizeLabel(d.size) + if (d.source.isNotEmpty()) "  \u2022  ${d.source}" else "",
                                        style = ts(13f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Box(Modifier.semantics { contentDescription = "Download options" }.pressable { options(ctx, d, browser) }.padding(14.dp)) {
                                Icon(Ic.More, Aura.Muted, Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
