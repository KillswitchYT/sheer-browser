package com.killswitch.sheer.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.Bookmarks
import com.killswitch.sheer.Browser
import com.killswitch.sheer.History
import com.killswitch.sheer.TabOrg
import com.killswitch.sheer.UrlInput
import com.killswitch.sheer.glass.LiquidField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** "Today", "Yesterday", or the date, for the heading above a day's pages. */
private fun dayLabel(t: Long): String {
    fun midnight(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    val days = (midnight(System.currentTimeMillis()) - midnight(t)) / 86_400_000L
    return when (days) {
        0L -> "Today"
        1L -> "Yesterday"
        else -> SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(Date(t))
    }
}

private fun timeLabel(t: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))

/**
 * Every page visited in normal tabs, newest first, kept on the phone. Private tabs never appear here. Tap a row to open it in the
 * current tab, the cross removes one, and "Clear history" asks twice.
 */
@Composable
fun HistoryTab(browser: Browser, pad: PaddingValues, seen: MutableSet<Any>, onOpen: () -> Unit, startOnMarks: Boolean = false) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<History.Visit>?>(null) } // null while the first read is running
    var confirm by remember { mutableStateOf(false) }
    val version = History.version
    // The same screen also holds the pages the person bookmarked.
    var showMarks by remember { mutableStateOf(startOnMarks) }
    var marks by remember { mutableStateOf<List<Bookmarks.Mark>?>(null) }
    val marksVersion = Bookmarks.version
    var folder by remember { mutableIntStateOf(0) } // 0 is the top level, else the folder being looked into
    var folders by remember { mutableStateOf<List<Bookmarks.Folder>>(emptyList()) }
    LaunchedEffect(query, marksVersion, showMarks, folder) {
        if (showMarks) {
            val q = query.trim()
            // A search looks through every folder; with nothing typed the list shows one folder at a time.
            val got = withContext(Dispatchers.IO) { Pair(Bookmarks.query(ctx, q, 400, if (q.isEmpty()) folder else -1), Bookmarks.folders(ctx)) }
            marks = got.first
            folders = got.second
            if (folder != 0 && folders.none { it.id == folder }) folder = 0 // the folder was deleted
        }
    }

    LaunchedEffect(query, version) { rows = withContext(Dispatchers.IO) { History.query(ctx, query.trim(), 400) } }
    LaunchedEffect(confirm) { if (confirm) { delay(4000); confirm = false } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = pad, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        item {
            Column(Modifier.fillMaxWidth().staggerIn(0, seen.add("hist-head")), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PageTitle(if (showMarks) "Bookmarks" else "History", if (showMarks) "Pages you kept, on this phone only" else "Pages from normal tabs, kept on this phone only")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, marksTab) in listOf("History" to false, "Bookmarks" to true)) {
                        val on = showMarks == marksTab
                        Box(
                            Modifier.background(if (on) Aura.overlay(.16f) else Color.Transparent, RoundedCornerShape(50)).pressable { showMarks = marksTab }
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        ) { BasicText(label, style = ts(14f, if (on) Aura.Text else Aura.Muted, FontWeight.Bold)) }
                    }
                }
                LiquidField(glassBackdrop(), Modifier.fillMaxWidth().height(48.dp)) {
                    Icon(Ic.Search, Aura.Muted, Modifier.size(18.dp))
                    Spacer(Modifier.size(10.dp))
                    BasicTextField(
                        query, { query = it }, Modifier.weight(1f), singleLine = true, textStyle = ts(15f),
                        cursorBrush = SolidColor(Aura.Accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        decorationBox = { inner ->
                            if (query.isEmpty()) BasicText(if (showMarks) "Search your bookmarks" else "Search your history", style = ts(15f, Aura.Muted))
                            inner()
                        },
                    )
                    if (query.isNotEmpty()) {
                        Box(Modifier.pressable { query = "" }.padding(start = 10.dp, top = 8.dp, bottom = 8.dp)) { Icon(Ic.Close, Aura.Muted, Modifier.size(18.dp)) }
                    }
                }
                if (showMarks && query.isBlank()) {
                    if (folder == 0) {
                        Row(Modifier.pressable { askFolder(ctx, null) }.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Ic.Plus, Aura.AccentText, Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            BasicText("New folder", style = ts(15f, Aura.AccentText, FontWeight.Bold))
                        }
                    } else {
                        Row(Modifier.pressable { folder = 0 }.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Ic.Back, Aura.AccentText, Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            BasicText("All bookmarks", style = ts(15f, Aura.AccentText, FontWeight.Bold), maxLines = 1)
                            Spacer(Modifier.size(8.dp))
                            BasicText(folders.firstOrNull { it.id == folder }?.name.orEmpty(), style = ts(15f, Aura.Muted, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }

        if (showMarks) {
            val m = marks
            if (query.isBlank() && folder == 0) {
                items(folders, key = { "folder-${it.id}" }) { f ->
                    Row(Modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).pressable { folder = f.id }.padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Ic.File, Aura.AccentText, Modifier.size(20.dp))
                            Spacer(Modifier.size(12.dp))
                            Column(Modifier.weight(1f)) {
                                BasicText(f.name, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                BasicText(if (f.count == 1) "1 bookmark" else "${f.count} bookmarks", style = ts(13f, Aura.Muted))
                            }
                        }
                        Box(Modifier.pressable { folderMenu(ctx, f) }.padding(14.dp)) { Icon(Ic.More, Aura.Muted, Modifier.size(18.dp)) }
                    }
                }
            }
            when {
                m == null -> item { Spacer(Modifier.height(40.dp)) }
                m.isEmpty() && query.isBlank() && folder != 0 -> item {
                    BasicText("This folder is empty. Press the ... on a bookmark to move it here.", Modifier.padding(horizontal = 4.dp, vertical = 16.dp), style = ts(15f, Aura.Muted))
                }
                m.isEmpty() && query.isBlank() && folders.isNotEmpty() -> {}
                m.isEmpty() && query.isBlank() -> item {
                    EmptyState(Ic.Star, "No bookmarks yet", "Hold the address bar on a page and choose Bookmark page.", "Open a page", onOpen)
                }
                m.isEmpty() -> item { NoResults("Nothing in your bookmarks matches \"${query.trim()}\".") }
                else -> itemsIndexed(m, key = { _, b -> b.url }) { _, b ->
                    Row(Modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).pressable { browser.go(b.url); onOpen() }.padding(vertical = 14.dp, horizontal = 4.dp)) {
                            BasicText(
                                b.title.ifEmpty { UrlInput.host(b.url) },
                                style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            BasicText(UrlInput.host(b.url), style = ts(13f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.pressable { markMenu(ctx, b, folders) }.padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 4.dp)) { Icon(Ic.More, Aura.Muted, Modifier.size(18.dp)) }
                        Box(Modifier.pressable { Bookmarks.remove(ctx, b.url) }.padding(14.dp)) { Icon(Ic.Close, Aura.Muted, Modifier.size(18.dp)) }
                    }
                }
            }
        } else {
        val list = rows
        when {
            // Loading: quiet placeholder rows in the shape of the real ones.
            list == null -> items(3) {
                Column(Modifier.fillMaxWidth().topHairline().padding(vertical = 16.dp, horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(.6f).height(16.dp).background(Aura.overlay(.10f), RoundedCornerShape(6.dp)))
                    Box(Modifier.fillMaxWidth(.35f).height(12.dp).background(Aura.overlay(.07f), RoundedCornerShape(6.dp)))
                }
            }
            list.isEmpty() && query.isBlank() -> item {
                EmptyState(Ic.Clock, "No history yet", "Pages you visit in normal tabs show up here. Private tabs never do.", "Open a page", onOpen)
            }
            list.isEmpty() -> item { NoResults("Nothing in your history matches \"${query.trim()}\".") }
            else -> {
                itemsIndexed(list, key = { _, v -> v.url }) { index, v ->
                    val newDay = index == 0 || dayLabel(list[index - 1].last) != dayLabel(v.last)
                    Column(Modifier.fillMaxWidth()) {
                        if (newDay) BasicText(dayLabel(v.last), Modifier.padding(start = 4.dp, top = 18.dp, bottom = 6.dp), style = ts(13f, Aura.Muted, FontWeight.ExtraBold))
                        Row(Modifier.fillMaxWidth().topHairline(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).pressable { browser.go(v.url); onOpen() }.padding(vertical = 14.dp, horizontal = 4.dp)) {
                                BasicText(
                                    v.title.ifEmpty { UrlInput.host(v.url) },
                                    style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                BasicText(
                                    "${UrlInput.host(v.url)}  ·  ${timeLabel(v.last)}",
                                    style = ts(13f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(Modifier.pressable { History.delete(ctx, v.url) }.padding(14.dp)) { Icon(Ic.Close, Aura.Muted, Modifier.size(18.dp)) }
                        }
                    }
                }
                item {
                    Box(Modifier.fillMaxWidth().topHairline().pressable { if (confirm) { History.clear(ctx); confirm = false } else confirm = true }.padding(vertical = 18.dp, horizontal = 4.dp)) {
                        BasicText(
                            if (confirm) "Tap again to delete all history" else "Clear history",
                            style = ts(15f, if (confirm) Aura.Rose else Aura.Muted, FontWeight.Bold),
                        )
                    }
                }
            }
        }
        }
    }
}

/** The ... on a bookmark: move it into a folder or back to the top level, or remove it. */
private fun markMenu(ctx: android.content.Context, b: Bookmarks.Mark, folders: List<Bookmarks.Folder>) {
    val rows = ArrayList<Choice>()
    folders.filter { it.id != b.folder }.forEach { rows.add(Choice("to:${it.id}", "Move to ${it.name}")) }
    if (b.folder != 0) rows.add(Choice("top", "Move out of its folder"))
    rows.add(Choice("remove", "Remove bookmark"))
    PageAsks.show(
        Ask(b.title.ifEmpty { UrlInput.host(b.url) }, if (folders.isEmpty()) "Make a folder with New folder to sort bookmarks." else "", "OK", "Cancel", choices = rows) { yes, _, picked ->
            val id = if (yes && picked.isNotEmpty()) picked[0] else ""
            when {
                id.startsWith("to:") -> Bookmarks.move(ctx, b.url, id.substring(3).toIntOrNull() ?: 0)
                id == "top" -> Bookmarks.move(ctx, b.url, 0)
                id == "remove" -> Bookmarks.remove(ctx, b.url)
                else -> {}
            }
        },
    )
}

private fun folderMenu(ctx: android.content.Context, f: Bookmarks.Folder) {
    PageAsks.show(
        Ask(f.name, "", "OK", "Cancel", choices = listOf(Choice("rename", "Rename"), Choice("delete", "Delete folder, keep its bookmarks"))) { yes, _, picked ->
            val id = if (yes && picked.isNotEmpty()) picked[0] else ""
            when (id) {
                "rename" -> askFolder(ctx, f)
                "delete" -> Bookmarks.removeFolder(ctx, f.id)
                else -> {}
            }
        },
    )
}

/** Asks for a folder name: a new folder when [f] is null, else a rename. */
private fun askFolder(ctx: android.content.Context, f: Bookmarks.Folder?) {
    PageAsks.show(
        Ask(if (f == null) "New folder" else "Rename folder", "Name this folder.", "Save", "Cancel", input = f?.name.orEmpty()) { yes, text, _ ->
            val name = TabOrg.cleanName(text)
            if (yes && name != null) {
                if (f == null) Bookmarks.addFolder(ctx, name) else Bookmarks.renameFolder(ctx, f.id, name)
            }
        },
    )
}
