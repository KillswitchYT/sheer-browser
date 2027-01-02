package com.killswitch.sheer.ui

import com.killswitch.sheer.speedLabel
import com.killswitch.sheer.Torrents
import com.killswitch.sheer.TorrentRow
import com.killswitch.sheer.DownloadPrefs
import android.app.DownloadManager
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
import com.killswitch.sheer.PartRun
import com.killswitch.sheer.PartsJob
import com.killswitch.sheer.PartsJobs
import com.killswitch.sheer.PartsMerge
import com.killswitch.sheer.PartsRunner
import com.killswitch.sheer.Transfers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

internal fun sizeLabel(b: Long): String = when {
    b < 1000L -> "$b B"
    b < 1_000_000L -> String.format(Locale.US, "%.0f kB", b / 1000.0)
    b < 1_000_000_000L -> String.format(Locale.US, "%.2f MB", b / 1e6)
    else -> String.format(Locale.US, "%.2f GB", b / 1e9)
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
/** The top of a download in parts: the whole file's progress, and the buttons for all of its parts at once. */
@Composable
private fun PartsHeader(job: PartsJob, browser: Browser, ctx: Context, modifier: Modifier) {
    val doneN = job.parts.count { it.done }
    val have = job.parts.sumOf { if (it.done) it.length else it.bytes }
    val speed = job.parts.sumOf { it.speed }
    val going = job.parts.any { !it.done && !it.paused && it.phase != PartRun.FAILED }
    val status = buildString {
        append("$doneN of ${job.count} parts done  \u2022  ${sizeLabel(have)} of ${sizeLabel(job.total)}")
        if (speed > 0) append("  \u2022  ${speedLabel(speed, DownloadPrefs.bits(ctx))}")
    }
    val all = if (going) "Pause all" else "Resume all"
    Row(modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Download, Aura.AccentText, Modifier.size(26.dp))
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                BasicText(job.name, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                ProgressLine(have.toFloat() / job.total)
                Spacer(Modifier.height(6.dp))
                BasicText(status, style = ts(13f, Aura.Muted), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(
            Modifier.semantics { contentDescription = all }
                .pressable { if (going) PartsRunner.pauseAll(ctx, job) else PartsRunner.resumeAll(browser, ctx, job) }
                .padding(horizontal = 12.dp, vertical = 14.dp),
        ) { BasicText(all, style = ts(14f, Aura.AccentText, FontWeight.Bold)) }
        Box(
            Modifier.semantics { contentDescription = "Remove this download" }.pressable {
                PageAsks.show(
                    Ask("Remove this download?", "Parts that are finished stay in your Downloads folder. The ones still downloading are deleted.", "Remove", "Cancel") { yes, _, _ ->
                        if (yes) PartsRunner.remove(ctx, job)
                    },
                )
            }.padding(14.dp),
        ) { Icon(Ic.Close, Aura.Muted, Modifier.size(20.dp)) }
    }
}

/** The link expired: open the page the download came from, so a tap on its download button gives a fresh link. Sheer then offers to continue. */
private fun refreshLink(browser: Browser, job: PartsJob, onOpen: () -> Unit) {
    val page = job.referer?.takeIf { it.startsWith("http") } ?: Uri.parse(job.url).let { "${it.scheme}://${it.host}/" }
    browser.newTab(page)
    onOpen()
    browser.toast("Tap the download again, then choose Refresh download link")
}

/** A whole file saved in chunks: one row with its progress, Pause / Resume / Retry, Refresh link and a cross. */
@Composable
private fun WholeRow(job: PartsJob, browser: Browser, ctx: Context, onOpen: () -> Unit, modifier: Modifier) {
    val p = job.parts[0]
    val failed = p.phase == PartRun.FAILED
    val have = p.bytes
    val status = when {
        failed -> "Failed: ${p.note}"
        p.phase == PartRun.PAUSING -> "Pausing"
        p.phase == PartRun.WAITING -> "Waiting for free space on the phone"
        p.phase == PartRun.CHECKING -> "Finishing"
        p.phase == PartRun.RUNNING -> buildString {
            append("${sizeLabel(have)} of ${sizeLabel(p.length)}")
            if (p.speed > 0) append("  \u2022  ${speedLabel(p.speed, DownloadPrefs.bits(ctx))}  \u2022  ${etaLabel((p.length - have) / p.speed)}")
        }
        p.paused -> "Paused  \u2022  ${sizeLabel(have)} of ${sizeLabel(p.length)}"
        else -> "Starting"
    }
    val action = when {
        failed -> "Retry"
        p.phase == PartRun.PAUSING || p.phase == PartRun.CHECKING -> ""
        p.paused -> "Resume"
        else -> "Pause"
    }
    Row(modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (failed) Ic.Alert else Ic.Download, if (failed) Aura.Rose else Aura.AccentText, Modifier.size(26.dp))
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                BasicText(job.name, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                ProgressLine(have.toFloat() / p.length)
                Spacer(Modifier.height(6.dp))
                BasicText(status, style = ts(13f, if (failed) Aura.Rose else Aura.Muted), maxLines = if (failed) 4 else 2, overflow = TextOverflow.Ellipsis)
                if (failed || p.paused) TextAction("Refresh link", { refreshLink(browser, job, onOpen) }, Aura.AccentText)
            }
        }
        if (action.isNotEmpty()) {
            Box(
                Modifier.semantics { contentDescription = action }
                    .pressable { if (action == "Pause") PartsRunner.pause(ctx, p) else PartsRunner.resume(browser, ctx, p) }
                    .padding(horizontal = 12.dp, vertical = 14.dp),
            ) { BasicText(action, style = ts(14f, Aura.AccentText, FontWeight.Bold)) }
        }
        Box(
            Modifier.semantics { contentDescription = "Remove this download" }.pressable {
                PageAsks.show(
                    Ask("Remove this download?", "The part that is already downloaded is deleted.", "Remove", "Cancel") { yes, _, _ ->
                        if (yes) PartsRunner.remove(ctx, job)
                    },
                )
            }.padding(14.dp),
        ) { Icon(Ic.Close, Aura.Muted, Modifier.size(20.dp)) }
    }
}

/** One part of a download in parts. It is its own download: pause, resume or retry it whenever you like. */
@Composable
private fun PartRow(p: PartRun, browser: Browser, ctx: Context, onOpen: () -> Unit, modifier: Modifier) {
    val failed = p.phase == PartRun.FAILED
    val have = p.bytes
    val status = when {
        failed -> "Failed: ${p.note}"
        p.phase == PartRun.PAUSING -> "Pausing"
        p.phase == PartRun.WAITING -> "Waiting for space. Move finished parts to your USB drive"
        p.phase == PartRun.CHECKING -> "Checking the part"
        p.phase == PartRun.RUNNING -> buildString {
            append("${sizeLabel(have)} of ${sizeLabel(p.length)}")
            if (p.speed > 0) append("  \u2022  ${speedLabel(p.speed, DownloadPrefs.bits(ctx))}  \u2022  ${etaLabel((p.length - have) / p.speed)}")
        }
        p.paused -> "Paused  \u2022  ${sizeLabel(have)} of ${sizeLabel(p.length)}"
        else -> "Waiting for its turn"
    }
    val action = when {
        failed -> "Retry"
        p.phase == PartRun.PAUSING || p.phase == PartRun.CHECKING -> ""
        p.paused -> "Resume"
        else -> "Pause"
    }
    Row(modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).padding(start = 22.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (failed) Ic.Alert else Ic.Download, if (failed) Aura.Rose else Aura.Muted, Modifier.size(22.dp))
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                BasicText(p.name, style = ts(15f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(7.dp))
                ProgressLine(have.toFloat() / p.length)
                Spacer(Modifier.height(5.dp))
                BasicText(status, style = ts(13f, if (failed) Aura.Rose else Aura.Muted), maxLines = if (failed) 4 else 2, overflow = TextOverflow.Ellipsis)
                if (failed) TextAction("Refresh link", { refreshLink(browser, p.job, onOpen) }, Aura.AccentText)
            }
        }
        if (action.isNotEmpty()) {
            Box(
                Modifier.semantics { contentDescription = action }
                    .pressable { if (action == "Pause") PartsRunner.pause(ctx, p) else PartsRunner.resume(browser, ctx, p) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) { BasicText(action, style = ts(14f, Aura.AccentText, FontWeight.Bold)) }
        }
    }
}

@Composable
private fun TransferRow(t: Transfer, modifier: Modifier) {
    val bits = DownloadPrefs.bits(LocalContext.current)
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
            if (t.speed > 0) parts.add(speedLabel(t.speed, bits))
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
private fun TorrentLine(r: TorrentRow, ctx: Context, modifier: Modifier) {
    val bits = DownloadPrefs.bits(ctx)
    val status = buildString {
        append(r.state)
        if (r.wanted > 0) append("  \u2022  ${sizeLabel(r.done)} of ${sizeLabel(r.wanted)}")
        if (r.downRate > 0 && !r.finished) append("  \u2022  ${speedLabel(r.downRate, bits)}")
        if (r.upRate > 0) append("  \u2022  up ${speedLabel(r.upRate, bits)}")
        if (Torrents.busy(r)) append("  \u2022  ${r.peers} peers")
        r.error?.let { append("  \u2022  $it") }
    }
    val toggle = if (r.paused) "Resume" else "Pause"
    Row(modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f)
                .pressable {
                    if (r.finished) runCatching { ctx.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                .padding(vertical = 14.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (r.finished) Ic.Check else Ic.Download, Aura.AccentText, Modifier.size(26.dp))
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                BasicText(r.name, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                ProgressLine(if (r.wanted > 0) r.done.toFloat() / r.wanted else -1f)
                Spacer(Modifier.height(6.dp))
                BasicText(status, style = ts(13f, Aura.Muted), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!r.finished) {
            Box(
                Modifier.semantics { contentDescription = toggle }
                    .pressable { if (r.paused) Torrents.resume(r.id) else Torrents.pause(r.id) }
                    .padding(horizontal = 12.dp, vertical = 14.dp),
            ) { BasicText(toggle, style = ts(14f, Aura.AccentText, FontWeight.Bold)) }
        }
        Box(
            Modifier.semantics { contentDescription = "Remove this torrent" }.pressable {
                val choices = listOf(Choice("keep", "Remove, keep the files"), Choice("delete", "Remove and delete the files"))
                PageAsks.show(
                    Ask("Remove this torrent?", r.name, no = "Cancel", choices = choices) { yes, _, picked ->
                        if (yes) Torrents.remove(r.id, picked.firstOrNull() == "delete")
                    },
                )
            }.padding(14.dp),
        ) { Icon(Ic.Close, Aura.Muted, Modifier.size(20.dp)) }
    }
}

@Composable
fun DownloadsTab(browser: Browser, pad: PaddingValues, seen: MutableSet<Any>, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<DownloadLog.Item>?>(null) }
    val version = DownloadLog.version
    LaunchedEffect(query, kind, version) { rows = withContext(Dispatchers.IO) { DownloadLog.query(ctx, query.trim(), kind, 400) } }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { PartsJobs.ensureLoaded(ctx) } }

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
                // Not at the end of the swiping filter row, where it was never seen.
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Box(
                        Modifier.background(Aura.overlay(.08f), RoundedCornerShape(50)).pressable { PartsMerge.begin(browser, ctx) }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) { BasicText("Join parts", style = ts(14f, Aura.Text, FontWeight.Bold)) }
                }
            }
        }
        val list = rows
        val live = Transfers.list
        if (query.isBlank() && kind == 0) {
            items(live, key = { "live-${it.id}" }) { t -> TransferRow(t, Modifier.animateItem()) }
            items(Torrents.rows, key = { "torrent-${it.id}" }) { r -> TorrentLine(r, ctx, Modifier.animateItem()) }
            for (job in PartsJobs.jobs) {
                if (job.whole) {
                    if (!job.finished) item(key = "pj-${job.id}") { WholeRow(job, browser, ctx, onOpen, Modifier.animateItem()) }
                    continue
                }
                item(key = "pj-${job.id}") { PartsHeader(job, browser, ctx, Modifier.animateItem()) }
                items(job.parts.filter { !it.done }, key = { "pp-${job.id}-${it.index}" }) { p -> PartRow(p, browser, ctx, onOpen, Modifier.animateItem()) }
            }
        }
        when {
            list == null -> item { Spacer(Modifier.height(40.dp)) }
            list.isEmpty() && query.isBlank() && kind == 0 && (live.isNotEmpty() || PartsJobs.jobs.isNotEmpty() || Torrents.rows.isNotEmpty()) -> {}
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
