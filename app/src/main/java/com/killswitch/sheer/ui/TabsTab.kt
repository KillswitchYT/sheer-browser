package com.killswitch.sheer.ui

import androidx.compose.foundation.Image
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.killswitch.sheer.Thumbs
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.BTab
import com.killswitch.sheer.PrivateLock
import com.killswitch.sheer.Browser
import com.killswitch.sheer.TabGroup
import com.killswitch.sheer.TabOrg
import com.killswitch.sheer.UrlInput

/** A group's colour, by its number. */
@Composable
private fun groupColor(id: Int): Color = when ((id - 1).mod(6)) {
    0 -> Aura.Accent
    1 -> Aura.Mint
    2 -> Aura.Rose
    3 -> Color(0xFF7AA2F7)
    4 -> Color(0xFFE0AF68)
    else -> Color(0xFFBB9AF7)
}

/**
 * Every open page: grouped tabs under their group, the rest below, and tabs nobody opened for two weeks folded away under "Inactive tabs".
 * Typing in the search box lists the matching tabs from all of these. Press and hold a tab for its menu. There is always at least one
 * tab (closing the last one leaves a fresh start page), so the list is never empty.
 */
@Composable
fun TabsTab(browser: Browser, pad: PaddingValues, seen: MutableSet<Any>, onOpen: () -> Unit) {
    val tabs = browser.tabs
    var query by remember { mutableStateOf("") }
    var idleOpen by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val q = query.trim()
    val hits = if (q.isEmpty()) emptyList() else tabs.filter { !(it.incognito && PrivateLock.locked) && TabOrg.matches(it.title, it.url, q) }
    val idle = if (q.isEmpty()) tabs.filter { browser.isInactive(it, now) } else emptyList()
    val idleIds = idle.map { it.id }.toSet()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pad, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        item(key = "head") {
            Column(Modifier.fillMaxWidth().staggerIn(0, seen.add("tabs-head")), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PageTitle("Tabs", if (tabs.size == 1) "1 page open" else "${tabs.size} pages open")
                Box(Modifier.padding(start = 4.dp)) { AccentPill("New tab", { browser.newTab(); onOpen() }) }
                Row(Modifier.pressable { browser.newTab(incognito = true); onOpen() }.padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.Private, Aura.AccentText, Modifier.size(20.dp))
                    Spacer(Modifier.size(10.dp))
                    BasicText("New private tab", style = ts(15f, Aura.AccentText, FontWeight.Bold))
                }
                if (tabs.any { it.incognito }) {
                    Row(Modifier.pressable { browser.closePrivate() }.padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Ic.Close, Aura.Muted, Modifier.size(20.dp))
                        Spacer(Modifier.size(10.dp))
                        BasicText("Close all private tabs", style = ts(15f, Aura.Muted, FontWeight.Bold))
                    }
                }
                if (tabs.size > 1) SearchBox(query) { query = it }
                Spacer(Modifier.height(6.dp))
            }
        }
        if (q.isNotEmpty()) {
            if (hits.isEmpty()) {
                item(key = "none") {
                    BasicText("No open tab matches.", Modifier.padding(horizontal = 4.dp, vertical = 16.dp), style = ts(15f, Aura.Muted))
                }
            }
            items(hits, key = { it.id }) { t -> TabRow(browser, t, false, seen, now, false, onOpen) }
        } else {
            for (g in browser.groups) {
                val members = tabs.filter { it.group == g.id && it.id !in idleIds }
                if (members.isEmpty()) continue
                item(key = "group-${g.id}") { GroupHeader(browser, g, members.size, seen) }
                if (!g.collapsed) items(members, key = { it.id }) { t -> TabRow(browser, t, true, seen, now, false, onOpen) }
            }
            val loose = tabs.filter { t -> browser.groups.none { it.id == t.group } && t.id !in idleIds }
            items(loose, key = { it.id }) { t -> TabRow(browser, t, false, seen, now, false, onOpen) }
            if (idle.isNotEmpty()) {
                item(key = "idle-head") { IdleHeader(browser, idle.size, idleOpen, seen) { idleOpen = !idleOpen } }
                if (idleOpen) items(idle, key = { it.id }) { t -> TabRow(browser, t, false, seen, now, true, onOpen) }
            }
        }
    }
}

@Composable
private fun SearchBox(query: String, onChange: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Aura.overlay(.10f), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Ic.Search, Aura.Muted, Modifier.size(18.dp))
        Spacer(Modifier.size(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) BasicText("Search open tabs", style = ts(16f, Aura.Muted))
            BasicTextField(query, onChange, Modifier.fillMaxWidth(), singleLine = true, textStyle = ts(16f), cursorBrush = SolidColor(Aura.Accent))
        }
        if (query.isNotEmpty()) {
            Box(Modifier.pressable { onChange("") }.padding(4.dp)) { Icon(Ic.Close, Aura.Muted, Modifier.size(16.dp)) }
        }
    }
}

/** One tab. Tap opens it, press and hold opens its menu, the cross closes it. A grouped tab sits a little to the right. */
/** The picture of a normal tab's page, if there is one yet. A private tab never gets one (see Thumbs). */
@Composable
private fun ThumbBox(t: BTab) {
    val v = Thumbs.version
    val img by produceState<ImageBitmap?>(null, t.key, v) { value = withContext(Dispatchers.IO) { Thumbs.load(t.key) } }
    Box(Modifier.padding(vertical = 8.dp).padding(end = 10.dp).size(width = 44.dp, height = 60.dp).clip(RoundedCornerShape(10.dp)).background(Aura.overlay(.08f))) {
        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) }
    }
}

@Composable
private fun TabRow(browser: Browser, t: BTab, indent: Boolean, seen: MutableSet<Any>, now: Long, idleNote: Boolean, onOpen: () -> Unit) {
    val selected = t.id == browser.selectedId
    val hidden = t.incognito && PrivateLock.locked // a locked private tab shows neither its title nor its address
    val host = if (hidden) "" else UrlInput.host(t.url)
    val group = browser.groups.firstOrNull { it.id == t.group }
    Row(
        Modifier.fillMaxWidth().staggerIn((browser.tabs.indexOf(t) + 1).coerceAtMost(14), seen.add("tab-${t.id}")).topHairline()
            .padding(start = if (indent) 18.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!t.incognito) ThumbBox(t)
        Column(
            Modifier.weight(1f)
                .pointerInput(t.id) { detectTapGestures(onTap = { browser.select(t.id); onOpen() }, onLongPress = { tabMenu(browser, t) }) }
                .padding(vertical = 16.dp, horizontal = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.incognito) {
                    Icon(Ic.Private, Aura.Muted, Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                } else if (group != null && !indent) {
                    Box(Modifier.size(9.dp).background(groupColor(group.id), CircleShape))
                    Spacer(Modifier.size(8.dp))
                }
                BasicText(
                    if (hidden) "Private tab" else t.title.ifEmpty { host.ifEmpty { if (t.incognito) "New private tab" else "New tab" } },
                    style = ts(16f, if (selected) Aura.AccentText else Aura.Text, FontWeight.Bold),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            BasicText(
                if (hidden) "Locked" else host.ifEmpty { "Start page" } + if (idleNote) ", not opened for ${TabOrg.idleText(t.lastUsed, now)}" else "",
                style = ts(13f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.pressable { browser.close(t.id, offerUndo = true) }.padding(14.dp)) {
            Icon(Ic.Close, Aura.Muted, Modifier.size(18.dp))
        }
    }
}

@Composable
private fun GroupHeader(browser: Browser, g: TabGroup, count: Int, seen: MutableSet<Any>) {
    val turn by animateFloatAsState(if (g.collapsed) 0f else 90f, tween(200), label = "groupChevron")
    Row(Modifier.fillMaxWidth().staggerIn(1, seen.add("group-${g.id}")).topHairline(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).pressable { g.collapsed = !g.collapsed }.padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(11.dp).background(groupColor(g.id), CircleShape))
            Spacer(Modifier.size(10.dp))
            BasicText(g.name, style = ts(16f, Aura.Text, FontWeight.ExtraBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.size(8.dp))
            BasicText(count.toString(), style = ts(13f, Aura.Muted))
            Spacer(Modifier.size(8.dp))
            Icon(Ic.Chevron, Aura.Muted, Modifier.size(14.dp).rotate(turn))
        }
        Box(Modifier.pressable { groupMenu(browser, g) }.padding(14.dp)) { Icon(Ic.More, Aura.Muted, Modifier.size(18.dp)) }
    }
}

@Composable
private fun IdleHeader(browser: Browser, count: Int, open: Boolean, seen: MutableSet<Any>, toggle: () -> Unit) {
    val turn by animateFloatAsState(if (open) 90f else 0f, tween(200), label = "idleChevron")
    Row(Modifier.fillMaxWidth().staggerIn(1, seen.add("idle-head")).topHairline(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).pressable { toggle() }.padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                BasicText("Inactive tabs", style = ts(16f, Aura.Muted, FontWeight.ExtraBold))
                BasicText("$count not opened for ${TabOrg.INACTIVE_DAYS} days", style = ts(13f, Aura.Muted))
            }
            Icon(Ic.Chevron, Aura.Muted, Modifier.size(14.dp).rotate(turn))
        }
        Box(Modifier.pressable { browser.closeInactive() }.padding(14.dp)) { BasicText("Close all", style = ts(14f, Aura.AccentText, FontWeight.Bold)) }
    }
}

/** Press and hold on a tab: move it between groups, start a group with it, take it out, or close it. */
private fun tabMenu(browser: Browser, t: BTab) {
    val rows = ArrayList<Choice>()
    if (!t.incognito) {
        browser.groups.filter { it.id != t.group }.forEach { rows.add(Choice("to:${it.id}", "Move to ${it.name}")) }
        rows.add(Choice("new", "Put in a new group"))
        if (t.group != 0) rows.add(Choice("out", "Take out of its group"))
    }
    rows.add(Choice("dup", "Duplicate tab"))
    if (browser.tabs.count { it.incognito == t.incognito } > 1) rows.add(Choice("others", "Close other tabs"))
    rows.add(Choice("close", "Close this tab"))
    val name = t.title.ifEmpty { UrlInput.host(t.url).ifEmpty { "Tab" } }
    PageAsks.show(
        Ask(name, "", "OK", "Cancel", choices = rows) { yes, _, picked ->
            val id = if (yes && picked.isNotEmpty()) picked[0] else ""
            when {
                id.startsWith("to:") -> browser.setGroup(t.id, id.substring(3).toIntOrNull() ?: 0)
                id == "new" -> askGroupName(browser, null) { g -> browser.setGroup(t.id, g.id) }
                id == "out" -> browser.setGroup(t.id, 0)
                id == "dup" -> browser.duplicate(t.id)
                id == "others" -> browser.closeOthers(t.id)
                id == "close" -> browser.close(t.id, offerUndo = true)
                else -> {}
            }
        },
    )
}

private fun groupMenu(browser: Browser, g: TabGroup) {
    val rows = listOf(Choice("rename", "Rename"), Choice("ungroup", "Ungroup, keep the tabs"), Choice("close", "Close all its tabs"))
    PageAsks.show(
        Ask(g.name, "", "OK", "Cancel", choices = rows) { yes, _, picked ->
            val id = if (yes && picked.isNotEmpty()) picked[0] else ""
            when (id) {
                "rename" -> askGroupName(browser, g) { }
                "ungroup" -> browser.ungroup(g.id)
                "close" -> browser.closeGroup(g.id)
                else -> {}
            }
        },
    )
}

/** Asks for a group's name: a new group when [group] is null, else a rename. */
private fun askGroupName(browser: Browser, group: TabGroup?, done: (TabGroup) -> Unit) {
    PageAsks.show(
        Ask(
            if (group == null) "New group" else "Rename group", "Name this group.", "Save", "Cancel",
            input = group?.name ?: TabOrg.defaultName(browser.groups.map { it.name }),
        ) { yes, text, _ ->
            if (yes) {
                if (group == null) {
                    done(browser.newGroup(TabOrg.cleanName(text)))
                } else {
                    browser.renameGroup(group.id, text)
                    done(group)
                }
            }
        },
    )
}
