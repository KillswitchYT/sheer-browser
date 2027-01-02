package com.killswitch.sheer.ui

import com.killswitch.sheer.Torrents
import com.killswitch.sheer.DownloadPrefs
import androidx.compose.foundation.layout.widthIn
import com.killswitch.sheer.Langs
import com.killswitch.sheer.Dns
import com.killswitch.sheer.Autofill
import com.killswitch.sheer.DataExport
import com.killswitch.sheer.DataImport
import com.killswitch.sheer.CustomEngines
import com.killswitch.sheer.Passkeys
import com.killswitch.sheer.Tor
import com.killswitch.sheer.Thumbs
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.text.BasicTextField
import com.killswitch.sheer.DefaultBrowser
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.saveable.rememberSaveable
import com.killswitch.sheer.GhToken
import com.killswitch.sheer.LocalLogins
import com.killswitch.sheer.Privacy
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.Browser
import com.killswitch.sheer.CrashLog
import com.killswitch.sheer.FrameMeter
import com.killswitch.sheer.PlainTestActivity
import com.killswitch.sheer.History
import org.mozilla.geckoview.StorageController
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import com.killswitch.sheer.Gecko
import com.killswitch.sheer.Bitwarden
import com.killswitch.sheer.Importer
import com.killswitch.sheer.Settings
import com.killswitch.sheer.BwVault
import com.killswitch.sheer.LoginExport
import com.killswitch.sheer.PrivateLock
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import com.killswitch.sheer.SiteRules
import com.killswitch.sheer.SitePerms
import com.killswitch.sheer.SiteControl
import com.killswitch.sheer.UrlInput
import com.killswitch.sheer.Updater
import com.killswitch.sheer.glass.LiquidPanel
import com.killswitch.sheer.glass.LiquidToggle

private val THEMES = listOf("Match phone", "Dark", "Light")

/** One grouped block: a panel of library glass behind the rows of one topic, rows split by hairlines. */
@Composable
private fun Block(content: @Composable ColumnScope.() -> Unit) {
    LiquidPanel(glassBackdrop(), Modifier.fillMaxWidth(), overScene = true, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp), content = content)
}

/** A heading, then the block of that section. */
@Composable
internal fun Section(index: Int, seen: MutableSet<Any>, title: String, sub: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().staggerIn(index, seen.add("set-sec-$index")), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.padding(start = 4.dp, top = 6.dp)) {
            BasicText(title, style = ts(19f, weight = FontWeight.ExtraBold))
        }
        Block(content)
    }
}

/** One feature with two sides, private or convenient. The line under the title spells out what the chosen side does. */
@Composable
private fun PrivacyPick(title: String, privateText: String, convenientText: String, isPrivate: Boolean, first: Boolean = false, onPick: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(title, modifier = Modifier.weight(1f), style = ts(16f, weight = FontWeight.Bold))
            Side("Private", isPrivate) { onPick(true) }
            Spacer(Modifier.size(6.dp))
            Side("Convenient", !isPrivate) { onPick(false) }
        }
    }
}

@Composable
private fun Side(label: String, selected: Boolean, onClick: () -> Unit) {
    val fill by animateColorAsState(if (selected) Aura.Accent else Aura.overlay(.12f), tween(180), label = "sideFill")
    Box(Modifier.background(fill, RoundedCornerShape(50)).pressable(onClick).padding(horizontal = 14.dp, vertical = 8.dp)) {
        BasicText(label, style = ts(13f, if (selected) Aura.OnAccent else Aura.Text, FontWeight.ExtraBold), maxLines = 1)
    }
}

/** One choice out of a few. The chosen one shows a check. */
@Composable
private fun Choice(title: String, sub: String?, selected: Boolean, first: Boolean, onClick: () -> Unit) {
    val sel by selectAnim(selected)
    Row(
        Modifier.fillMaxWidth().pressable(onClick).then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(title, style = ts(16f, weight = FontWeight.Bold))
        }
        Icon(Ic.Check, Aura.AccentText, Modifier.size(22.dp).graphicsLayer { alpha = sel; scaleX = .6f + .4f * sel; scaleY = .6f + .4f * sel })
    }
}

/** A name, one quiet line, and a library toggle. */
@Composable
internal fun ToggleRow(title: String, sub: String, on: Boolean, first: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(title, style = ts(16f, weight = FontWeight.Bold))
        }
        Spacer(Modifier.size(14.dp))
        LiquidToggle(selected = { on }, onSelect = onChange, backdrop = glassBackdrop())
    }
}

@Composable
private fun ValueRow(label: String, value: String, first: Boolean) {
    Row(
        Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(label, Modifier.weight(1f), style = ts(16f, weight = FontWeight.Bold))
        BasicText(value, style = ts(15f, Aura.Muted))
    }
}

@Composable
internal fun LinkRow(icon: Ic, title: String, first: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().pressable(onClick).then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, Aura.Muted, Modifier.size(22.dp))
        Spacer(Modifier.size(12.dp))
        BasicText(title, Modifier.weight(1f), style = ts(16f, weight = FontWeight.Bold))
        Icon(Ic.Chevron, Aura.Muted, Modifier.size(18.dp))
    }
}

/** A row that does something you cannot undo: the first tap asks, the second does it. It forgets the question after four seconds. */
@Composable
private fun ClearRow(title: String, sub: String, first: Boolean, action: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { delay(4000); confirm = false } }
    LaunchedEffect(done) { if (done) { delay(2500); done = false } }
    Column(
        Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.topHairline())
            .pressable { if (confirm) { action(); confirm = false; done = true } else confirm = true }.padding(vertical = 14.dp),
    ) {
        BasicText(
            if (done) "Cleared" else if (confirm) "Tap again to confirm" else title,
            style = ts(16f, if (confirm) Aura.Rose else if (done) Aura.Mint else Aura.Text, FontWeight.Bold),
        )
    }
}

/** A line that says what is happening now (a state, a count). Notes and warnings are not drawn: pass live = true for a state. */
@Composable
private fun StatusRow(text: String, first: Boolean, live: Boolean = false) {
    if (!live) return // explanatory notes are not shown; only a line that reports what is happening now
    Column(Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp)) {
        BasicText(text, style = ts(15f, Aura.Muted))
    }
}

/** What an update is doing right now, with a thin bar. */
@Composable
private fun ProgressRow(label: String, progress: Float, first: Boolean) {
    Column(
        Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText(label, style = ts(15f, weight = FontWeight.Bold))
        Box(Modifier.fillMaxWidth().height(4.dp).background(Aura.overlay(.14f), RoundedCornerShape(2.dp))) {
            Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(4.dp).background(Aura.Accent, RoundedCornerShape(2.dp)))
        }
    }
}

/** The rows of the Updates block, one set for each thing the updater can be doing. */
@Composable
private fun UpdateRows() {
    val ctx = LocalContext.current
    when (val s = Updater.state) {
        is Updater.State.Idle -> LinkRow(Ic.Reload, "Check for updates", true) { Updater.check(ctx) }
        is Updater.State.Checking -> StatusRow("Checking GitHub...", true, live = true)
        is Updater.State.UpToDate -> {
            StatusRow("You have the newest version (${s.version}).", true, live = true)
            LinkRow(Ic.Reload, "Check again", false) { Updater.check(ctx) }
        }
        is Updater.State.Available -> {
            ValueRow("Newest build", s.manifest.name, true)
            if (s.patch != null) {
                LinkRow(Ic.Check, "Update now, only ${Updater.mb(s.patch.size)}", false) { Updater.update(ctx, s, false) }
            } else {
                StatusRow("There is no small update for your version.", false, live = true)
                LinkRow(Ic.Alert, "Download the whole app, ${Updater.mb(s.manifest.apkSize)}", false) { Updater.update(ctx, s, true) }
            }
        }
        is Updater.State.Working -> ProgressRow(s.label, s.progress, true)
        is Updater.State.NeedPermission -> {
            StatusRow("Allow Sheer to install updates in the screen that opened, come back, then check again.", true, live = true)
            LinkRow(Ic.Reload, "Check for updates", false) { Updater.check(ctx) }
        }
        is Updater.State.Confirming -> StatusRow("Confirm the update in Android's own prompt.", true, live = true)
        is Updater.State.Failed -> {
            StatusRow(s.message, true, live = true)
            LinkRow(Ic.Reload, "Try again", false) { Updater.check(ctx) }
        }
    }
}

private fun ago(t: Long): String {
    if (t <= 0) return "not synced yet"
    val m = (System.currentTimeMillis() - t) / 60000
    return when { m < 1 -> "synced just now"; m < 60 -> "synced $m min ago"; m < 1440 -> "synced ${m / 60} h ago"; else -> "synced ${m / 1440} days ago" }
}

/** The settings pages. The hub lists them, a page shows one topic. */
private enum class SetPage(val title: String, val icon: Ic, val sub: String) {
    APPEARANCE("Appearance", Ic.Sun, "Theme, and where the bars sit."),
    PASSWORDS("Passwords", Ic.Lock, "Where your logins are kept, and how they are filled."),
    PRIVACY("Browsing preferences", Ic.Shield, "How private or how convenient browsing is. Applied to every page, right away."),
    TOR("Tor mode", Ic.Shield, "Sends every page through Tor and locks the privacy switches on."),
    EXPORT("Export your data", Ic.Download, "Save history, bookmarks and logins as files. Needs your fingerprint or screen lock."),
    SEARCH("Search", Ic.Search, "What the address bar uses for anything that is not a web address."),
    BROWSING("Pages and links", Ic.World, "Page gestures, video, and links that belong to other apps."),
    SITES("Site permissions", Ic.Check, "What sites may use, the answers Sheer saved for them, and tracking exceptions. Each can be undone."),
    DOWNLOADS("Downloads", Ic.Download, "Files a page sends you land in the Downloads folder."),
    IMPORT("Import", Ic.File, "Bring in history, bookmarks, logins, addresses and settings from a file. You choose what."),
    CLEAR("Clear browsing data", Ic.Trash, "History is in the History tab. Cookies can be removed here but not listed."),
    PERFORMANCE("Performance and tests", Ic.Setup, "Switches for finding what makes scrolling heavy, and the tools to measure it."),
    UPDATES("Updates", Ic.Reload, "Only when you tap. GitHub can see your IP address while it checks."),
    ABOUT("About", Ic.Info, "Sheer is the Firefox engine in a new coat."),
}

/** A small bold label over one block of rows, like the labels over the fields in a form. */
@Composable
private fun Group(index: Int, seen: MutableSet<Any>, key: String, label: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().staggerIn(index, seen.add("set-$key-$index")), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (label != null) BasicText(label, Modifier.padding(start = 4.dp), style = ts(16f, weight = FontWeight.ExtraBold))
        Block(content)
    }
}

/** One row of the hub: an accent tile with the icon, the name, one live line about its state, and a chevron. */
@Composable
private fun SettingsSearchBox(query: String, onChange: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Aura.overlay(.10f), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Ic.Search, Aura.Muted, Modifier.size(18.dp))
        Spacer(Modifier.size(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) BasicText("Search settings", style = ts(16f, Aura.Muted))
            BasicTextField(query, onChange, Modifier.fillMaxWidth(), singleLine = true, textStyle = ts(16f), cursorBrush = SolidColor(Aura.Accent))
        }
        if (query.isNotEmpty()) {
            Box(Modifier.pressable { onChange("") }.padding(4.dp)) { Icon(Ic.Close, Aura.Muted, Modifier.size(16.dp)) }
        }
    }
}

/** One match: what the setting is called, and which page it is on. A tap opens that page. */
@Composable
private fun SearchHitRow(h: SettingsHit, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().pressable(onClick).background(Aura.overlay(.06f), RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
        BasicText(h.title, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (h.title != h.pageTitle) BasicText(h.pageTitle, style = ts(13f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HubRow(page: SetPage, summary: String, index: Int, seen: MutableSet<Any>, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().staggerIn(index, seen.add("hub-${page.name}"))) {
        LiquidPanel(
            glassBackdrop(), Modifier.fillMaxWidth().pressable(onClick), overScene = true,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).background(Aura.Accent.copy(alpha = .16f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                    Icon(page.icon, Aura.AccentText, Modifier.size(22.dp))
                }
                Spacer(Modifier.size(14.dp))
                Column(Modifier.weight(1f)) {
                    BasicText(page.title, style = ts(17f, weight = FontWeight.Bold), maxLines = 1)
                    BasicText(summary, style = ts(13f, Aura.Muted), maxLines = 1)
                }
                Icon(Ic.Chevron, Aura.Muted, Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun PageHead(page: SetPage, onBack: () -> Unit) {
    Row(Modifier.padding(start = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(44.dp).background(Aura.overlay(.12f), CircleShape).pressable(onBack), contentAlignment = Alignment.Center) {
            Icon(Ic.Back, Aura.Text, Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(page.title, style = ts(26f, weight = FontWeight.ExtraBold))
        }
    }
}

// ---------------------------------------------------------------- pages

@Composable
private fun AppearancePage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    val sysDark = isSystemInDarkTheme()
    var theme by remember { mutableIntStateOf(Settings.theme(ctx)) }
    var top by remember { mutableStateOf(UiPrefs.addressTop) }
    var under by remember { mutableStateOf(UiPrefs.pageUnder) }
    var frosted by remember { mutableStateOf(UiPrefs.frosted) }
    var autoText by remember { mutableStateOf(Settings.autoText(ctx)) }
    var pct by remember { mutableIntStateOf(Settings.textPercent(ctx)) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "look", "Theme") {
            THEMES.forEachIndexed { i, name ->
                Choice(name, null, theme == i, i == 0) {
                    theme = i
                    Settings.setInt(ctx, "th", i)
                    Aura.apply(i, sysDark)
                    Gecko.applyColorScheme(ctx)
                }
            }
        }
        Group(1, seen, "look", "Bars and glass") {
            ToggleRow("Bars at the top", "The tab bar goes to the very top and the address bar sits under it.", top, true) {
                top = it; Settings.flag(ctx, "top", it); UiPrefs.addressTop = it
            }
            ToggleRow("Frosted glass", "Blurs and tints the bars so their text stays readable on any page. Off is clear glass.", frosted, false) {
                frosted = it; Settings.flag(ctx, "frost2", it); UiPrefs.frosted = it
            }
            ToggleRow("Page scrolls under the bars", "The glass blurs the page. The end of a page can hide behind the bars.", under, false) {
                under = it; Settings.flag(ctx, "under", it); UiPrefs.pageUnder = it
            }
        }
        Group(2, seen, "look", "Page text size") {
            ToggleRow("Match Android's font size", "Pages follow the font size in Android's display settings. Turn off to choose your own.", autoText, true) {
                autoText = it; Settings.flag(ctx, "autotext", it); Gecko.applyTextSize(ctx)
            }
            AnimatedVisibility(
                !autoText,
                enter = expandVertically(tween(240)) + fadeIn(tween(240)),
                exit = shrinkVertically(tween(200)) + fadeOut(tween(160)),
            ) {
                TextSizeRow(pct) { pct = it; Settings.setInt(ctx, "textpct", it); Gecko.applyTextSize(ctx) }
            }
        }
    }
}

/** The page text size when it does not follow Android: minus and plus in steps of 10 percent, and a sample line that grows with it. */
@Composable
private fun TextSizeRow(pct: Int, onChange: (Int) -> Unit) {
    val sample by animateFloatAsState(16f * pct / 100f, tween(180), label = "textSample")
    Column(Modifier.fillMaxWidth().topHairline().padding(vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                BasicText("Text size", style = ts(16f, weight = FontWeight.Bold))
                BasicText(if (pct == 100) "100%, the normal size" else "$pct%", style = ts(13f, Aura.Muted))
            }
            StepButton("-", pct > 50) { onChange((pct - 10).coerceAtLeast(50)) }
            Spacer(Modifier.size(8.dp))
            StepButton("+", pct < 200) { onChange((pct + 10).coerceAtMost(200)) }
        }
        Spacer(Modifier.size(10.dp))
        Box(Modifier.fillMaxWidth().animateContentSize(tween(180)).background(Aura.overlay(.08f), RoundedCornerShape(14.dp)).padding(14.dp)) {
            BasicText("The quick brown fox jumps over the lazy dog.", style = ts(sample.coerceIn(8f, 40f)))
        }
        if (pct != 100) {
            BasicText("Back to 100%", Modifier.padding(top = 6.dp).pressable { onChange(100) }.padding(vertical = 6.dp), style = ts(14f, Aura.AccentText, FontWeight.Bold))
        }
    }
}

@Composable
private fun StepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val a by animateFloatAsState(if (enabled) 1f else .35f, tween(160), label = "stepButton")
    Box(
        Modifier.size(44.dp).graphicsLayer { alpha = a }.background(Aura.overlay(.12f), CircleShape).then(if (enabled) Modifier.pressable(onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) { BasicText(label, style = ts(22f, weight = FontWeight.ExtraBold)) }
}

/** The Bitwarden rows: the account, the vault, and what the vault does. Only drawn when the password manager is private. */
@Composable
private fun BitwardenGroups(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val seenChange = Bitwarden.version // reading it makes this block redraw when the vault changes
    val busy = Bitwarden.status
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(1, seen, "bw", "Bitwarden") {
            if (busy != null) StatusRow(busy, true, live = true)
            if (!Bitwarden.hasAccount()) {
                LinkRow(Ic.Lock, "Add a Bitwarden account", busy == null) { BitwardenAsks.addAccount(ctx) }
            } else {
                ValueRow("Account", Bitwarden.email() + " on " + Bitwarden.serverLabel(), busy == null)
                if (Bitwarden.unlocked()) {
                    val note = Bitwarden.skippedNote()
                    ValueRow("Vault", "${Bitwarden.count()} logins, ${ago(Bitwarden.syncedAt)}" + (if (note.isNotEmpty()) " ($note)" else ""), false)
                    LinkRow(Ic.Reload, "Sync now", false) { Bitwarden.syncNow(ctx) { err -> if (err != null) Bitwarden.notice("Could not sync", err) } }
                    LinkRow(Ic.Lock, "Lock now", false) { Bitwarden.lock() }
                } else {
                    LinkRow(Ic.Lock, "Unlock", false) { BitwardenAsks.unlock(ctx) }
                }
            }
        }
        if (Bitwarden.hasAccount()) {
            Group(2, seen, "bw", "Vault options") {
                LinkRow(Ic.Clock, "Lock: " + BitwardenAsks.lockLabel(Bitwarden.lockMinutes(ctx)), true) { BitwardenAsks.lockAfter(ctx) }
                LinkRow(Ic.Lock, "Strong passwords: " + Bitwarden.genLength(ctx) + " characters", false) { BitwardenAsks.genLength(ctx) }
                LinkRow(Ic.Trash, "Remove the account from this phone", false) { BitwardenAsks.remove(ctx) }
            }
        }
        Group(3, seen, "bw", "Check") {
            LinkRow(Ic.Shield, "Run a security check", true) { Bitwarden.securityCheck(ctx) { lines -> Bitwarden.notice("Security check", lines.joinToString("\n\n")) } }
        }
    }
}

/** One saved login on this phone. The first tap asks, the second deletes. */
@Composable
private fun LoginRow(host: String, username: String, first: Boolean, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { delay(4000); confirm = false } }
    Row(
        Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.topHairline()).pressable { if (confirm) onDelete() else confirm = true }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(host, style = ts(16f, weight = FontWeight.Bold), maxLines = 1)
            BasicText(if (confirm) "Tap again to delete" else username.ifEmpty { "(no username)" }, style = ts(13f, if (confirm) Aura.Rose else Aura.Muted), maxLines = 1)
        }
        Icon(Ic.Trash, if (confirm) Aura.Rose else Aura.Muted, Modifier.size(20.dp))
    }
}

/** The convenient side: logins kept on this phone. */
@Composable
private fun LocalGroups(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val seenChange = LocalLogins.version
    val rows = LocalLogins.rows()
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(1, seen, "local", "Saved on this phone") {
            rows.take(300).forEachIndexed { i, r -> LocalLoginRow(r.host, r.username, i == 0) { loginMenu(ctx, r.id) } }
            if (rows.size > 300) StatusRow("${rows.size - 300} more are saved but not listed here.", false, live = true)
            if (rows.isNotEmpty()) PlainAction("Export saved logins", "Saves a CSV file in Downloads that other password managers can import. It is not encrypted.") { exportAsk(ctx, DataExport.Kind.LOGINS) }
            if (rows.isNotEmpty()) ClearRow("Remove all saved logins", "Cannot be undone.", false) { LocalLogins.clear() }
        }
    }
}

@Composable
private fun PasswordsPage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    var fill by remember { mutableStateOf(Bitwarden.fillOn(ctx)) }
    var save by remember { mutableStateOf(Bitwarden.saveOn(ctx)) }
    var askUpd by remember { mutableStateOf(Bitwarden.askUpdate(ctx)) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        AnimatedVisibility(Privacy.bitwarden, enter = expandVertically(tween(260)) + fadeIn(tween(260)), exit = shrinkVertically(tween(200)) + fadeOut(tween(160))) { BitwardenGroups(seen) }
        AnimatedVisibility(!Privacy.bitwarden, enter = expandVertically(tween(260)) + fadeIn(tween(260)), exit = shrinkVertically(tween(200)) + fadeOut(tween(160))) { LocalGroups(seen) }
        Group(4, seen, "pw", "Filling and saving") {
            ToggleRow("Fill passwords on pages", "Saved logins are put into login forms. With Bitwarden the vault must be unlocked: Sheer asks when a page has a login form.", fill, true) {
                fill = it; Settings.flag(ctx, "bwfill", it); Gecko.applyLoginFill(ctx)
            }
            ToggleRow("Offer to save passwords", "After you sign in to a site, a new login is saved at once. Never in private tabs.", save, false) {
                save = it; Settings.flag(ctx, "bwsave", it)
            }
            ToggleRow("Ask before replacing a saved password", "Off: a changed password is saved at once (Bitwarden keeps the old one in the item's history). On: Sheer asks first, so a mistyped password cannot replace a good one.", askUpd, false) {
                askUpd = it; Settings.flag(ctx, "bwaskupd", it)
            }
        }
        AutofillGroups(seen)
    }
}

/** Saving your data as files: every export asks for the screen lock first (see DataExport). */
@Composable
private fun ExportPage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "export", "Save as files") {
            PlainAction("Export history", "A CSV file with every page, its title, the last visit and the number of visits.") { exportAsk(ctx, DataExport.Kind.HISTORY) }
            PlainAction("Export bookmarks", "An HTML file with your folders that Firefox, Chrome and Edge can import.") { exportAsk(ctx, DataExport.Kind.BOOKMARKS) }
            PlainAction("Export saved logins", "A CSV file that Firefox, Bitwarden and most password managers can import.") { exportAsk(ctx, DataExport.Kind.LOGINS) }
            PlainAction("Export saved addresses", "A CSV file with every address Sheer saved.") { exportAsk(ctx, DataExport.Kind.ADDRESSES) }
            PlainAction("Export settings", "A JSON file with every Sheer setting, so you can bring them back with Import.") { exportAsk(ctx, DataExport.Kind.SETTINGS) }
            PlainAction("Export everything", "One ZIP file with all of the above, settings included.") { exportAsk(ctx, DataExport.Kind.EVERYTHING) }
        }
    }
}

/** Cards, addresses and passkeys. The switches are off or on right away; cards also need a phone that can check the person. */
@Composable
private fun AutofillGroups(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val v = Autofill.version
    var cards by remember { mutableStateOf(Settings.int(ctx, "afcards", 0) == 1) }
    var addr by remember { mutableStateOf(Settings.int(ctx, "afaddr", 0) == 1) }
    var keys by remember { mutableStateOf(Settings.int(ctx, "passkeys", 1) == 1) }
    val torOn = Tor.on(ctx)
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(5, seen, "pw", "Cards and addresses") {
            ToggleRow("Save and fill payment cards", "Sheer asks before saving a card, and asks for your fingerprint or screen lock every time before it fills one. The security code is never saved. Never in private tabs.", cards, true) { want ->
                if (want && torOn) PageAsks.show(Ask("Not while Tor mode is on", "Turn Tor mode off first.") { _, _, _ -> })
                else if (want && !PrivateLock.available(ctx)) PageAsks.show(Ask("Cannot turn it on", "Cards need a PIN, pattern or fingerprint on this phone (Android 11 or newer).") { _, _, _ -> })
                else { cards = want; Settings.flag(ctx, "afcards", want); Autofill.applyPrefs(ctx) }
            }
            ToggleRow("Save and fill addresses", "Sheer asks before saving an address and asks which one to fill. Kept on this phone only. Never in private tabs.", addr, false) { want ->
                if (want && torOn) PageAsks.show(Ask("Not while Tor mode is on", "Turn Tor mode off first.") { _, _, _ -> })
                else { addr = want; Settings.flag(ctx, "afaddr", want); Autofill.applyPrefs(ctx) }
            }
            if (Autofill.cardCount() > 0) {
                StatusRow(Autofill.cardCount().toString() + " saved card" + (if (Autofill.cardCount() == 1) "" else "s") + " on this phone.", false, live = true)
                PlainAction("Delete saved cards", "Removes every saved card from this phone.") {
                    PageAsks.show(Ask("Delete saved cards?", "Every saved card is removed from this phone. This cannot be undone.", "Delete", "Cancel") { yes, _, _ -> if (yes) Autofill.clearCards() })
                }
            }
            if (Autofill.addressCount() > 0) {
                StatusRow(Autofill.addressCount().toString() + " saved address" + (if (Autofill.addressCount() == 1) "" else "es") + " on this phone.", false, live = true)
                PlainAction("Delete saved addresses", "Removes every saved address from this phone.") {
                    PageAsks.show(Ask("Delete saved addresses?", "Every saved address is removed from this phone. This cannot be undone.", "Delete", "Cancel") { yes, _, _ -> if (yes) Autofill.clearAddresses() })
                }
            }
        }
        Group(6, seen, "pw", "Signing in without a password") {
            ToggleRow("Passkeys", "Sign in to sites with a key kept by Android's own password manager instead of a password. Which manager holds your keys is chosen in Android settings.", keys, true) { want ->
                if (want && !Passkeys.supported()) PageAsks.show(Ask("Cannot turn it on", "Passkeys need Android 14 or newer.") { _, _, _ -> })
                else if (want && torOn) PageAsks.show(Ask("Not while Tor mode is on", "Turn Tor mode off first.") { _, _, _ -> })
                else { keys = want; Settings.flag(ctx, "passkeys", want); Passkeys.apply(ctx) }
            }
        }
    }
}

/** The Tor mode page: the switch and the state of Tor. What it does and does not do is in HANDOFF section 37. */
@Composable
private fun TorPage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(Tor.enabled(ctx)) }
    val state = Tor.state
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "tor", "Switch") {
            ToggleRow("Send everything through Tor", "Pages, name lookups, downloads and suggestions go through the Tor network, and the privacy switches below are forced on.", on, true) { want ->
                if (want) {
                    PageAsks.show(
                        Ask(
                            "Turn on Tor mode?",
                            "Every page goes through Tor, which is slow and uses more data. New tabs are private, history is not kept, and nothing loads until Tor has connected. Updates and Bitwarden are paused while it is on.",
                            "Turn on", "Cancel",
                        ) { yes, _, _ -> if (yes) { on = true; Tor.set(ctx, true) } },
                    )
                } else {
                    on = false
                    Tor.set(ctx, false)
                }
            }
            if (on) {
                StatusRow(
                    when (state) {
                        Tor.State.OFF -> "Starting."
                        Tor.State.CONNECTING -> Tor.detail.ifEmpty { "Connecting to Tor." } + " Pages stay blocked until it is done."
                        Tor.State.ON -> "Connected. Pages go through Tor."
                        Tor.State.FAILED -> "Failed: " + Tor.detail + " Pages stay blocked."
                    },
                    false,
                    live = true,
                )
                if (state == Tor.State.FAILED) PlainAction("Try again", "Stops Tor and starts it again.") { Tor.set(ctx, false); Tor.set(ctx, true) }
            }
        }
    }
}

private fun askEngine(ctx: android.content.Context, current: List<UrlInput.Engine>, done: (List<UrlInput.Engine>) -> Unit) {
    PageAsks.show(
        Ask(
            "Add a search engine",
            "Search for something on the site, copy the address of the results page, and put %s where your words were. Example: https://example.com/search?q=%s",
            "Add", "Cancel", input = "https://",
        ) { yes, text, _ ->
            if (yes) {
                val e = CustomEngines.fromTyped(text)
                val list = if (e == null) null else CustomEngines.added(current, e)
                if (list == null) {
                    PageAsks.show(Ask("Not added", "It must start with https://, contain %s, and not be in the list already.") { _, _, _ -> })
                } else {
                    Settings.setCustomEngines(ctx, list)
                    done(list)
                }
            }
        },
    )
}

@Composable
private fun PrivacyPage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    var safe by remember { mutableStateOf(Settings.safeBrowsing(ctx)) }
    var privLock by remember { mutableStateOf(Settings.privateLock(ctx)) }
    var dns by remember { mutableStateOf(Settings.dns(ctx)) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "priv", "Mode") {
            Choice("Private", "Trackers blocked, secure pages only, translation on this phone, passwords in Bitwarden.", Privacy.mode == Privacy.PRIVATE, true) { Privacy.choose(ctx, Privacy.PRIVATE) }
            Choice("Convenient", "Fewer broken sites, instant translation through Google, passwords kept on this phone like Firefox.", Privacy.mode == Privacy.CONVENIENT, false) { Privacy.choose(ctx, Privacy.CONVENIENT) }
            Choice("Advanced", "Pick private or convenient for each feature yourself.", Privacy.mode == Privacy.ADVANCED, false) { Privacy.choose(ctx, Privacy.ADVANCED) }
        }
        Group(1, seen, "priv", "Private tabs") {
            ToggleRow(
                "Lock private tabs",
                "Private tabs are hidden each time you leave Sheer, until you confirm with your fingerprint, face or screen lock. Needs Android 11 or newer and a screen lock.",
                privLock, true,
            ) { on ->
                val act = ctx as? android.app.Activity
                if (on) {
                    if (PrivateLock.available(ctx)) {
                        privLock = true
                        Settings.setInt(ctx, "privlock", 1)
                    } else {
                        PageAsks.show(Ask("Cannot turn it on", "This needs Android 11 or newer and a PIN, pattern, password or fingerprint set up in Android's settings.") { _, _, _ -> })
                    }
                } else if (act != null) {
                    // Turning a lock off asks for the lock first.
                    PrivateLock.confirm(act, "Turn off the private tab lock") { ok ->
                        if (ok) {
                            privLock = false
                            Settings.setInt(ctx, "privlock", 0)
                        }
                    }
                }
            }
        }
        AnimatedVisibility(
            Privacy.mode == Privacy.ADVANCED,
            enter = expandVertically(tween(260)) + fadeIn(tween(260)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(160)),
        ) {
            Group(1, seen, "priv", "Each feature") {
                PrivacyPick(
                    "Translate", "Runs on this phone. The first time for a language it downloads a model from Mozilla.",
                    "Google Translate: instant, but Google sees the address and text of the page.",
                    Privacy.onlineTranslate.not(), first = true,
                ) { Privacy.pickTranslate(ctx, it) }
                PrivacyPick(
                    "Tracking protection", "Strict: blocks trackers, fingerprinting and crypto miners. Some sites break.",
                    "Standard: blocks the well known trackers and breaks fewer sites.",
                    Privacy.strictTracking,
                ) { Privacy.pickTracking(ctx, it) }
                PrivacyPick(
                    "Secure pages", "HTTPS only: pages that cannot be loaded securely are refused.",
                    "Old plain http pages load too.",
                    Privacy.httpsOnly,
                ) { Privacy.pickHttps(ctx, it) }
                PrivacyPick(
                    "Passwords", "Bitwarden: your own vault, locked with your master password.",
                    "Kept on this phone like Firefox does: no master password, nothing to unlock.",
                    Privacy.bitwarden,
                ) { Privacy.pickPasswords(ctx, it) }
            }
        }
        Group(2, seen, "priv", "Safety") {
            ToggleRow("Dangerous site warnings", "A list of bad sites, checked on the phone.", safe, true) {
                safe = it; Settings.flag(ctx, "sb", it); Gecko.applySafeBrowsing(ctx)
            }
        }
        Group(3, seen, "priv", "DNS provider") {
            Dns.ALL.forEachIndexed { i, d ->
                Choice(d.name, d.sub, dns == d.key, i == 0) { dns = d.key; Settings.setStr(ctx, "dns", d.key); Gecko.applyDns(ctx) }
            }
        }
    }
}

@Composable
private fun SearchPage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    var engine by remember { mutableIntStateOf(Settings.engine(ctx)) }
    var custom by remember { mutableStateOf(Settings.customEngines(ctx)) }
    var sugOnline by remember { mutableStateOf(Settings.onlineSuggest(ctx)) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "search", "Search engine") {
            UrlInput.ENGINES.forEachIndexed { i, e ->
                Choice(e.name, if (e.name == "Google") "Google can log what you search." else null, engine == i, i == 0) { engine = i; Settings.setEngine(ctx, i) }
            }
            custom.forEachIndexed { j, e ->
                val i = UrlInput.ENGINES.size + j
                Choice(e.name, "Added by you. " + (CustomEngines.hostOf(e.template) ?: ""), engine == i, false) { engine = i; Settings.setEngine(ctx, i) }
            }
        }
        Group(2, seen, "search", "Your own engines") {
            PlainAction("Add a search engine", "Type its search address with %s where your words go. Only https addresses.") {
                askEngine(ctx, custom) { list -> custom = list }
            }
            custom.forEachIndexed { j, e ->
                PlainAction("Remove " + e.name, "Stops offering it in the address bar.") {
                    val list = custom.filterIndexed { k, _ -> k != j }
                    val removed = UrlInput.ENGINES.size + j
                    // Keep pointing at the same engine: one that sat after the removed one moves up by one, and the removed one itself falls back to the first.
                    val next = if (engine == removed) 0 else if (engine > removed) engine - 1 else engine
                    Settings.setCustomEngines(ctx, list)
                    Settings.setEngine(ctx, next)
                    custom = list
                    engine = next
                }
            }
        }
        Group(1, seen, "search", "Suggestions") {
            ToggleRow(
                "Search suggestions",
                "Shows what the search engine suggests while you type, so it sees every letter even if you never press go. Not available for Startpage. Your history and bookmarks are always suggested, on this phone only.",
                sugOnline, true,
            ) { sugOnline = it; Settings.flag(ctx, "sugonline", it) }
        }
    }
}

@Composable
private fun BrowsingPage(browser: Browser, seen: MutableSet<Any>, onOpenBrowse: () -> Unit) {
    val ctx = LocalContext.current
    var zoomOn by remember { mutableStateOf(Settings.forceZoom(ctx)) }
    var lang by remember { mutableStateOf(Settings.siteLanguage(ctx)) }
    var pullOn by remember { mutableStateOf(Settings.pullRefresh(ctx)) }
    var pipOn by remember { mutableStateOf(Settings.pip(ctx)) }
    var linkApps by remember { mutableIntStateOf(Settings.linkApps(ctx)) }
    var home by remember { mutableStateOf(Settings.homepage(ctx)) }
    var banners by remember { mutableStateOf(Settings.cookieBanners(ctx)) }
    var held by remember { mutableStateOf(DefaultBrowser.held(ctx)) }
    val askDefault = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { held = DefaultBrowser.held(ctx) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "browse", "Default browser") {
            LinkRow(Ic.World, if (held) "Sheer is your default browser" else "Make Sheer your default browser", true) {
                if (!held) DefaultBrowser.request(ctx)?.let { askDefault.launch(it) }
            }
        }
        Group(0, seen, "browse", "Pages and video") {
            ToggleRow("Pull down to refresh", "Drag a page down from its top to reload it.", pullOn, true) { pullOn = it; Settings.flag(ctx, "pullr", it) }
            ToggleRow("Picture in picture", "A fullscreen video keeps playing in a small window when you leave Sheer.", pipOn, false) { pipOn = it; Settings.flag(ctx, "pip", it) }
            ToggleRow("Allow zoom on every page", "Pinch to zoom even where a page tries to block it. Reload a page to see the change.", zoomOn, false) {
                zoomOn = it; Settings.flag(ctx, "fzoom", it); Gecko.applyForceZoom(ctx)
            }
        }
        Group(1, seen, "browse", "Links to other apps") {
            Choice("Ask before opening other apps", "Mail, phone, maps and app links ask first. Recommended.", linkApps == 0, true) { linkApps = 0; Settings.setInt(ctx, "linkapps", 0) }
            Choice("Open other apps without asking", "A link you tap goes straight to the app.", linkApps == 1, false) { linkApps = 1; Settings.setInt(ctx, "linkapps", 1) }
            Choice("Never open other apps", "Mail, phone and app links do nothing. Web links always load here.", linkApps == 2, false) { linkApps = 2; Settings.setInt(ctx, "linkapps", 2) }
        }
        Group(2, seen, "browse", "Cookie banners") {
            ToggleRow(
                "Reduce cookie banners",
                "Presses Reject or Necessary only on common consent banners, and hides banners that only offer Accept. Works on the next page you open. It reads English buttons and does not catch every site.",
                banners, true,
            ) { banners = it; Settings.flag(ctx, "cbanner", it) }
        }
        Group(2, seen, "browse", "Homepage") {
            Choice("Sheer start page", "New tabs open Sheer's own start page. Private tabs always do.", home.isEmpty(), true) { home = ""; Settings.setStr(ctx, "home", "") }
            Choice("A page I choose", if (home.isEmpty()) "New tabs open the address you type." else "$home. Tap to change it.", home.isNotEmpty(), false) {
                askHome(home) { home = it; Settings.setStr(ctx, "home", it) }
            }
        }
        Group(3, seen, "browse", "Website language") {
            PlainAction("Preferred language", "${Langs.nameOf(lang)}. Sent to every site as the language you want its pages in. Pages you open next use it.") {
                PageAsks.show(
                    Ask("Website language", "", "OK", "Cancel", choices = Langs.ALL.map { Choice(it.tag.ifEmpty { "-" }, it.name) }) { yes, _, picked ->
                        val id = if (yes && picked.isNotEmpty()) picked[0] else ""
                        if (id.isNotEmpty()) {
                            lang = if (id == "-") "" else id
                            Settings.setStr(ctx, "lang", lang)
                            Gecko.applyLanguage(ctx)
                        }
                    },
                )
            }
        }
        Group(3, seen, "browse", "Custom CSS") {
            PlainAction("Custom CSS", "Style any site with your own CSS. A rule applies as the page loads, and right away on pages that are already open.") {
                browser.openToolPage("styles.html")
                onOpenBrowse()
            }
        }
        Group(3, seen, "browse", "Home screen") {
            PlainAction("Add the search widget", "A search bar for your Home screen. Tap it and Sheer opens ready to type; the plus opens a private tab.") {
                if (!com.killswitch.sheer.SearchWidget.requestPin(ctx)) {
                    android.widget.Toast.makeText(ctx, "This launcher cannot add it from here. Press and hold the Home screen, choose Widgets, then Sheer.", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

@Composable
private fun DownloadsPage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    var askDl by remember { mutableStateOf(Settings.askDownload(ctx)) }
    var fastDl by remember { mutableStateOf(Settings.fastDownloads(ctx)) }
    var version by remember { mutableStateOf(0) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            Settings.setStr(ctx, "dlmove", uri.toString())
            version++
        }
    }
    fun int(key: String, def: Int): Int {
        version
        return Settings.int(ctx, key, def)
    }
    fun str(key: String): String {
        version
        return Settings.str(ctx, key)
    }
    fun save(key: String, value: Int) {
        Settings.setInt(ctx, key, value)
        DownloadPrefs.apply(ctx)
        if (key.startsWith("t")) Torrents.applySettings(ctx)
        version++
    }
    fun write(key: String, value: String) {
        Settings.setStr(ctx, key, value.trim())
        if (key.startsWith("t")) Torrents.applySettings(ctx)
        version++
    }
    val numbers = { list: List<Int> -> list.map { it to it.toString() } }
    val speeds = listOf(0 to "No limit", 256 to "256 KB/s", 512 to "512 KB/s", 1024 to "1 MB/s", 2048 to "2 MB/s", 5120 to "5 MB/s", 10240 to "10 MB/s")
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "dl", null) {
            ToggleRow("Ask before downloading", "Shows the file name, size and site first.", askDl, true) { askDl = it; Settings.flag(ctx, "askdl", it) }
            ToggleRow("Fast downloads", "Several connections at once, and pause or continue later.", fastDl, false) { fastDl = it; Settings.flag(ctx, "fastdl", it) }
            PickRow("Parts per file", "Connections used for one file.", int("dlparts", 32), numbers(listOf(1, 2, 4, 7, 16, 32)), false) { save("dlparts", it) }
            PickRow("Downloads at once", "The rest wait their turn.", int("dlmax", 2), listOf(1 to "1", 2 to "2", 3 to "3", 5 to "5", 0 to "No limit"), false) { save("dlmax", it) }
            PickRow("Speed limit", "For all downloads together.", int("dlspeed", 0), speeds, false) { save("dlspeed", it) }
            ToggleRow("Wi-Fi only", "Wait while on mobile data.", int("dlwifi", 0) == 1, false) { save("dlwifi", if (it) 1 else 0) }
            PickRow("Stop when battery is low", "Unless the phone is charging.", int("dlbatt", 0), listOf(0 to "Off", 10 to "At 10%", 15 to "At 15%", 20 to "At 20%", 30 to "At 30%"), false) { save("dlbatt", it) }
        }
        Group(1, seen, "dlfail", "When something fails") {
            ToggleRow("Retry failed downloads", "Try again by itself.", int("dlretry", 1) == 1, true) { save("dlretry", if (it) 1 else 0) }
            PickRow("Retries", "How many times.", int("dlretries", 0), listOf(3 to "3", 10 to "10", 100 to "100", 0 to "No limit"), false) { save("dlretries", it) }
            PickRow("Wait between retries", "Seconds between two tries.", int("dlwait", 5), listOf(2 to "2 s", 5 to "5 s", 15 to "15 s", 60 to "1 min"), false) { save("dlwait", it) }
            PickRow("Connection timeout", "How long to wait for a site.", int("dltimeout", 60), listOf(15 to "15 s", 30 to "30 s", 60 to "60 s", 120 to "2 min"), false) { save("dltimeout", it) }
            ToggleRow("Restart links that can't resume", "Start the file over after a failure.", int("dlrestart", 0) == 1, false) { save("dlrestart", if (it) 1 else 0) }
        }
        Group(2, seen, "dlfile", "Files") {
            ToggleRow("Sort into folders by type", "Video, audio, documents and so on inside Download.", int("dlsort", 0) == 1, true) { save("dlsort", if (it) 1 else 0) }
            PickRow(
                "Move finished files", "To a folder you choose.", if (str("dlmove").isEmpty()) 0 else 1,
                listOf(0 to "Off", 1 to "Choose a folder"), false,
            ) { if (it == 1) folder.launch(null) else write("dlmove", "") }
            ToggleRow("Convert .ts to .mp4", "After saving a stream.", int("dlts", 1) == 1, false) { save("dlts", if (it) 1 else 0) }
            ToggleRow("Join streams with missing pieces", "Leaves a short gap instead of failing.", int("dljoin", 0) == 1, false) { save("dljoin", if (it) 1 else 0) }
            EditRow("Download user agent", "How downloads name the browser to sites.", str("dlua"), "Default", false) { write("dlua", it) }
        }
        Group(3, seen, "dldone", "Finished and alerts") {
            PickRow("Clear finished from list", "The files stay.", int("dlclear", 0), listOf(0 to "Never", -1 to "At once", 1 to "After a day", 7 to "After a week", 30 to "After a month"), true) { save("dlclear", it) }
            ToggleRow("Speed in bits", "Mbit/s instead of MB/s.", int("dlbits", 0) == 1, false) { save("dlbits", if (it) 1 else 0) }
            ToggleRow("Progress bar in notification", "A bar under the text.", int("dlbar", 1) == 1, false) { save("dlbar", if (it) 1 else 0) }
            ToggleRow("Hide notification on lock screen", "Names stay private.", int("dlhide", 0) == 1, false) { save("dlhide", if (it) 1 else 0) }
            ToggleRow("Sound when done", "On finish or failure.", int("dlsound", 0) == 1, false) { save("dlsound", if (it) 1 else 0) }
            ToggleRow("Vibrate when done", "On finish or failure.", int("dlvib", 0) == 1, false) { save("dlvib", if (it) 1 else 0) }
            ToggleRow("Message when done", "A short message on finish or failure.", int("dlmsg", 1) == 1, false) { save("dlmsg", if (it) 1 else 0) }
        }
        Group(4, seen, "torrent", "Torrents") {
            ToggleRow("Torrents", "Open magnet links and .torrent files.", int("ton", 1) == 1, true) { save("ton", if (it) 1 else 0) }
            PickRow("Torrents at once", "The rest wait their turn.", int("tmax", 2), listOf(1 to "1", 2 to "2", 3 to "3", 5 to "5", 0 to "No limit"), false) { save("tmax", it) }
            PickRow("Torrent download limit", "Speed limit for torrents.", int("tdown", 0), speeds, false) { save("tdown", it) }
            PickRow("Torrent upload limit", "What you send to others.", int("tup", 0), listOf(0 to "No limit", 32 to "32 KB/s", 128 to "128 KB/s", 512 to "512 KB/s", 1024 to "1 MB/s"), false) { save("tup", it) }
            ToggleRow("Keep seeding when done", "Go on sharing a finished torrent.", int("tseed", 0) == 1, false) { save("tseed", if (it) 1 else 0) }
            ToggleRow("Download in order", "For new torrents, from the first piece to the last.", int("tseq", 0) == 1, false) { save("tseq", if (it) 1 else 0) }
            PickRow("Max connections", "Peers connected at once.", int("tconn", 500), numbers(listOf(50, 100, 200, 500)), false) { save("tconn", it) }
            PickRow("Encryption", "Hiding torrent traffic from the network.", int("tenc", 0), listOf(0 to "Allow", 1 to "Require", 2 to "Off"), false) { save("tenc", it) }
        }
        Group(5, seen, "torrentnet", "Torrent network") {
            ToggleRow("DHT", "Find peers without a tracker.", int("tdht", 1) == 1, true) { save("tdht", if (it) 1 else 0) }
            ToggleRow("Peer exchange", "Peers tell each other about peers.", int("tpex", 1) == 1, false) { save("tpex", if (it) 1 else 0) }
            ToggleRow("Local peer discovery", "Find peers on your own network.", int("tlsd", 1) == 1, false) { save("tlsd", if (it) 1 else 0) }
            ToggleRow("\u00b5TP", "A transport that gives way to other traffic.", int("tutp", 0) == 1, false) { save("tutp", if (it) 1 else 0) }
            ToggleRow("UPnP", "Ask the router to let peers in.", int("tupnp", 1) == 1, false) { save("tupnp", if (it) 1 else 0) }
            ToggleRow("NAT-PMP", "Another way to ask the router.", int("tnatpmp", 1) == 1, false) { save("tnatpmp", if (it) 1 else 0) }
            ToggleRow("Random port", "A new port each start.", int("trandom", 1) == 1, false) { save("trandom", if (it) 1 else 0) }
            EditRow("Port", "Used when random port is off.", int("tport", 6881).toString(), "6881", false) { v -> v.trim().toIntOrNull()?.takeIf { it in 1024..65535 }?.let { save("tport", it) } }
            ToggleRow("Announce to all trackers", "Ask every tracker, not one at a time.", int("talltr", 1) == 1, false) { save("talltr", if (it) 1 else 0) }
            ToggleRow("Check tracker certificates", "Refuse trackers that fail the HTTPS check.", int("tcert", 1) == 1, false) { save("tcert", if (it) 1 else 0) }
            EditRow("Extra trackers", "Added to every new torrent, separated by spaces.", str("ttrackers"), "None", false) { write("ttrackers", it) }
            EditRow("Client name", "What peers are told you run.", str("tname"), "Default", false) { write("tname", it) }
        }
    }
}

/** A setting with a few named values: tap to choose. */
@Composable
private fun PickRow(title: String, sub: String, value: Int, options: List<Pair<Int, String>>, first: Boolean, onPick: (Int) -> Unit) {
    val shown = options.firstOrNull { it.first == value }?.second ?: value.toString()
    Row(
        Modifier.fillMaxWidth().pressable {
            val choices = options.map { Choice(it.first.toString(), it.second, selected = it.first == value) }
            PageAsks.show(
                Ask(title, "", no = "Cancel", choices = choices) { yes, _, picked ->
                    val n = picked.firstOrNull()?.toIntOrNull()
                    if (yes && n != null) onPick(n)
                },
            )
        }.then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(title, Modifier.weight(1f), style = ts(16f, weight = FontWeight.Bold))
        Spacer(Modifier.size(14.dp))
        BasicText(shown, style = ts(15f, Aura.Muted))
    }
}

/** A setting that is typed in. [empty] is shown while there is nothing. */
@Composable
private fun EditRow(title: String, sub: String, value: String, empty: String, first: Boolean, onSave: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().pressable {
            PageAsks.show(
                Ask(title, "", "Save", "Cancel", input = value) { yes, text, _ -> if (yes) onSave(text) },
            )
        }.then(if (first) Modifier else Modifier.topHairline()).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(title, Modifier.weight(1f), style = ts(16f, weight = FontWeight.Bold))
        Spacer(Modifier.size(14.dp))
        BasicText(value.ifEmpty { empty }, Modifier.widthIn(max = 150.dp), style = ts(15f, Aura.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ClearPage(browser: Browser, seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "clear", null) {
            val gc = { Gecko.runtime(ctx).storageController }
            ClearRow("Clear history", "Every page in the History tab, and the list of closed tabs.", true) { History.clear(ctx); browser.forgetClosed(); Thumbs.clearAll() }
            ClearRow("Clear cookies and site data", "Logs you out of sites and removes what they stored.", false) {
                gc().clearData(StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES or StorageController.ClearFlags.AUTH_SESSIONS)
            }
            ClearRow("Clear the cache", "Saved copies of pages and images. Pages load slower once.", false) {
                gc().clearData(StorageController.ClearFlags.ALL_CACHES)
            }
            val host = UrlInput.host(browser.current?.url.orEmpty()).takeIf { browser.current?.incognito != true && it.isNotEmpty() && !it.contains(':') }
            if (host != null) {
                ClearRow("Clear data for $host", "Cookies and site data for the open page only.", false) {
                    gc().clearDataFromHost(host, StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES or StorageController.ClearFlags.AUTH_SESSIONS)
                }
            }
        }
    }
}

@Composable
private fun PerformancePage(browser: Browser, seen: MutableSet<Any>, listState: androidx.compose.foundation.lazy.LazyListState, onNotice: (String, String) -> Unit, onOpenBrowse: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var calm by remember { mutableStateOf(UiPrefs.calmGlass) }
    var skipHid by remember { mutableStateOf(UiPrefs.skipHidden) }
    var testHide by remember { mutableStateOf(UiPrefs.testHide) }
    var flatPanels by remember { mutableStateOf(UiPrefs.flatPanels) }
    var fastPage by remember { mutableStateOf(Settings.fastPage(ctx)) }
    var realBlocks by remember { mutableStateOf(Settings.realBlocks(ctx)) }
    var cap60 by remember { mutableStateOf(UiPrefs.cap60) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "perf", "Switches") {
            ToggleRow("Fast page drawing", "Stops the engine from reporting the screen to its compositor after every frame. Nothing changes on screen. Takes effect after you swipe Sheer away and open it again.", fastPage, true) {
                fastPage = it; Settings.flag(ctx, "fastpage", it)
            }
            ToggleRow("Real glass on the big blocks", "The blocks in these screens are plain tinted shapes, which scroll smoothly. On gives the real refraction, which makes them lag.", realBlocks, false) {
                realBlocks = it; Settings.flag(ctx, "realblocks", it); UiPrefs.realBlockGlass = it
            }
            ToggleRow("Skip hidden background", "Does not paint the glass background where a page already covers the whole screen. Nothing changes on screen.", skipHid, false) {
                skipHid = it; Settings.flag(ctx, "skiphid", it); UiPrefs.skipHidden = it
            }
            ToggleRow("Calm glass while scrolling", "While a page moves, the bars stop bending it and bring the bend back when it rests.", calm, false) {
                calm = it; Settings.flag(ctx, "calm", it); UiPrefs.calmGlass = it
            }
        }
        Group(1, seen, "perf", "Experiments") {
            ToggleRow("Hide the bars while scrolling", "The bars disappear while a page moves. Only to see whether the glass costs anything.", testHide, true) {
                testHide = it; Settings.flag(ctx, "testhide", it); UiPrefs.testHide = it
            }
            ToggleRow("Flat panels", "The big glass blocks are drawn as plain tinted shapes. Only to see what their glass costs.", flatPanels, false) {
                flatPanels = it; Settings.flag(ctx, "flatpanels", it); UiPrefs.flatPanels = it
            }
            ToggleRow("Run at 60 Hz", "Asks Android for 60 Hz. Some phones ignore it, Smoothness shows what ran.", cap60, false) {
                cap60 = it; Settings.flag(ctx, "cap60", it); UiPrefs.cap60 = it
                (ctx as? android.app.Activity)?.let { a -> applyRefreshCap(a, it) }
            }
        }
        Group(2, seen, "perf", "Tools") {
            LinkRow(Ic.Alert, "Recent stops", true) { onNotice("Recent stops", CrashLog.recent(ctx)) }
            LinkRow(Ic.Info, "Compiled code", false) { onNotice("Compiled code", FrameMeter.compiledReport(ctx)) }
            LinkRow(Ic.Clock, "Smoothness", false) { onNotice("Smoothness", FrameMeter.report()) }
            LinkRow(Ic.Clock, "Plain page test (finger, stock against fix)", false) {
                val t = browser.current
                if (t == null || t.url.isBlank()) {
                    browser.toast("Open a long web page in Browse first, like a Wikipedia article")
                } else {
                    ctx.startActivity(Intent(ctx, PlainTestActivity::class.java).putExtra("url", t.url))
                }
            }
            LinkRow(Ic.Clock, "Page scroll test (about 20 seconds)", false) {
                val t = browser.current
                if (t == null || t.session == null || t.url.isBlank()) {
                    browser.toast("Open a long web page in Browse first, like a Wikipedia article")
                } else {
                    AutoTest.pageRequest++
                    onOpenBrowse()
                }
            }
            LinkRow(Ic.Clock, "Auto test (about 20 seconds)", false) {
                if (!testing) {
                    testing = true
                    browser.toast("Auto test running. Do not touch the screen.")
                    scope.launch {
                        val r = runCatching { AutoTest.run(listState) }.getOrElse { "The test stopped: ${it.message}" }
                        testing = false
                        onNotice("Auto test", r + "\nfps is how many frames per second the screen got while this page scrolled. 60 is smooth.")
                    }
                }
            }
            LinkRow(Ic.Reload, "Reset smoothness counter", false) {
                FrameMeter.reset()
                onNotice("Counter reset", "Go to a page, scroll it for about ten seconds, then open Smoothness.")
            }
        }
    }
}

/** Asks for the GitHub token the updater uses for a private repository. The token is kept locked on this phone. */
private fun askHome(current: String, done: (String) -> Unit) {
    PageAsks.show(
        Ask("Homepage", "Type the address of the page new tabs should open.", "Save", "Cancel", input = current) { yes, text, _ ->
            if (yes) {
                val url = UrlInput.homepage(text)
                if (url == null) PageAsks.show(Ask("Not saved", "That is not a web address. Try something like example.com.") { _, _, _ -> }) else done(url)
            }
        },
    )
}

private fun askToken(ctx: android.content.Context, done: () -> Unit) {
    PageAsks.show(
        Ask(
            "GitHub token",
            "Paste a read-only token for the sheer-browser repository. It stays on this phone, locked with its secure hardware, and goes only to GitHub when you check for updates.",
            "Save", "Cancel", input = "", secret = true,
        ) { yes, text, _ ->
            if (yes) {
                val err = GhToken.set(ctx, text)
                if (err != null) PageAsks.show(Ask("Not saved", err) { _, _, _ -> }) else { done(); Updater.check(ctx) }
            }
        },
    )
}

@Composable
private fun UpdatesPage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    var has by remember { mutableStateOf(GhToken.has(ctx)) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "updates", null) { UpdateRows() }
        Group(1, seen, "updates", "Private repository") {
            if (has) {
                ValueRow("GitHub token", "Saved on this phone", true)
                LinkRow(Ic.Lock, "Replace the token", false) { askToken(ctx) { has = GhToken.has(ctx) } }
                LinkRow(Ic.Trash, "Remove the token", false) { GhToken.clear(ctx); has = false }
            } else {
                LinkRow(Ic.Lock, "Add a GitHub token", true) { askToken(ctx) { has = GhToken.has(ctx) } }
            }
        }
    }
}

@Composable
private fun AboutPage(seen: MutableSet<Any>, onNotice: (String, String) -> Unit) {
    val ctx = LocalContext.current
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?" }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "about", null) {
            ValueRow("Version", version, true)
            ValueRow("Engine", "Gecko", false)
            LinkRow(
                Ic.Info, "What Sheer collects", false,
            ) {
                onNotice(
                    "Nothing",
                    "Sheer has no account, no analytics, no ads and no server of its own. The sites you open see your connection, " +
                        "and the Firefox engine inside also talks to Mozilla for some services. The full list is still being checked. " +
                        "Camera, microphone and location are only used when a site asks and you tap Allow.",
                )
            }
        }
    }
}

@Composable
private fun ImportRows(browser: Browser) {
    val ctx = LocalContext.current
    LinkRow(Ic.File, "Sheer export or another export file, you choose what", true) { DataImport.start(ctx, browser) }
    LinkRow(Ic.Star, "Bookmarks file (.html)", false) { Importer.bookmarksHtml(ctx, browser) }
    LinkRow(Ic.Clock, "History and bookmarks (places.sqlite)", false) { Importer.places(ctx, browser) }
    LinkRow(Ic.Lock, "Passwords file (.csv), into Bitwarden", false) { Importer.passwords(ctx, browser) }
}

// ---------------------------------------------------------------- the hub

/** One live line under each name in the hub, so the list says how things are set without opening them. */
@Composable
private fun summaryOf(page: SetPage): String {
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val a = Bitwarden.version
    @Suppress("UNUSED_VARIABLE") val b = LocalLogins.version
    return when (page) {
        SetPage.APPEARANCE -> THEMES.getOrElse(Settings.theme(ctx)) { "Dark" } + if (UiPrefs.addressTop) ", bars at the top" else ", bars at the bottom"
        SetPage.PASSWORDS ->
            if (Privacy.bitwarden) (if (Bitwarden.hasAccount()) "Bitwarden, " + (if (Bitwarden.unlocked()) "${Bitwarden.count()} logins" else "locked") else "Bitwarden, not set up")
            else "On this phone, ${LocalLogins.count()} logins"
        SetPage.PRIVACY -> when (Privacy.mode) { Privacy.PRIVATE -> "Private"; Privacy.CONVENIENT -> "Convenient"; else -> "Advanced" }
        SetPage.SEARCH -> Settings.engines(ctx).getOrNull(Settings.engine(ctx))?.name ?: "Search engine"
        SetPage.EXPORT -> "Files in Downloads"
        SetPage.TOR -> when (Tor.state) { Tor.State.OFF -> "Off"; Tor.State.CONNECTING -> "Connecting"; Tor.State.ON -> "On, connected"; Tor.State.FAILED -> "Failed" }
        SetPage.SITES -> "Location, camera, microphone, notifications"
        SetPage.BROWSING -> when (Settings.linkApps(ctx)) { 0 -> "Ask before opening other apps"; 1 -> "Open other apps"; else -> "Never open other apps" }
        SetPage.DOWNLOADS -> if (Settings.askDownload(ctx)) "Asks first" else "Saves at once"
        SetPage.IMPORT -> "Choose what to bring in"
        SetPage.CLEAR -> "History, cookies, cache"
        SetPage.PERFORMANCE -> "Smoothness and tests"
        SetPage.UPDATES -> when (val s = Updater.state) {
            is Updater.State.UpToDate -> "Up to date (${s.version})"
            is Updater.State.Available -> "An update is ready"
            is Updater.State.Working -> "Updating..."
            is Updater.State.Failed -> "Last check failed"
            else -> "Tap to check"
        }
        SetPage.ABOUT -> "Sheer " + (runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "")
    }
}

@Composable
fun SettingsTab(browser: Browser, pad: PaddingValues, seen: MutableSet<Any>, active: Boolean, onNotice: (String, String) -> Unit, onOpenBrowse: () -> Unit) {
    var openName by rememberSaveable { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val open = SetPage.values().firstOrNull { it.name == openName }
    var shown by remember { mutableStateOf(SetPage.APPEARANCE) }   // the page that stays on screen while it slides away
    if (open != null) shown = open
    BackHandler(enabled = active && open != null) { openName = null }
    BackHandler(enabled = active && open == null && query.isNotEmpty()) { query = "" }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            open == null,
            enter = fadeIn(tween(220)) + slideInHorizontally(tween(260)) { -it / 6 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(220)) { -it / 6 },
        ) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = pad, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Column(Modifier.staggerIn(0, seen.add("set-head")).padding(bottom = 6.dp)) { PageTitle("Settings", "Kept on this phone only") } }
                item(key = "search") { SettingsSearchBox(query) { query = it } }
                if (query.isBlank()) {
                    SetPage.values().forEachIndexed { i, p ->
                        item(key = p.name) { HubRow(p, summaryOf(p), i + 1, seen) { openName = p.name } }
                    }
                } else {
                    val hits = SettingsSearch.find(query)
                    if (hits.isEmpty()) item(key = "nohit") { BasicText("Nothing in Settings matches that.", Modifier.padding(horizontal = 4.dp, vertical = 12.dp), style = ts(15f, Aura.Muted)) }
                    hits.forEach { h -> item(key = "hit-" + h.page + "/" + h.title) { SearchHitRow(h) { openName = h.page; query = "" } } }
                }
            }
        }
        AnimatedVisibility(
            open != null,
            enter = fadeIn(tween(220)) + slideInHorizontally(tween(260)) { it / 5 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(220)) { it / 5 },
        ) {
            val listState = rememberLazyListState()
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = pad, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                item { PageHead(shown) { openName = null } }
                item {
                    when (shown) {
                        SetPage.APPEARANCE -> AppearancePage(seen)
                        SetPage.PASSWORDS -> PasswordsPage(seen)
                        SetPage.PRIVACY -> PrivacyPage(seen)
                        SetPage.TOR -> TorPage(seen)
                        SetPage.EXPORT -> ExportPage(seen)
                        SetPage.SEARCH -> SearchPage(seen)
                        SetPage.BROWSING -> BrowsingPage(browser, seen, onOpenBrowse)
                        SetPage.SITES -> SitesPage(seen)
                        SetPage.DOWNLOADS -> DownloadsPage(seen)
                        SetPage.IMPORT -> Group(0, seen, "import", null) { ImportRows(browser) }
                        SetPage.CLEAR -> ClearPage(browser, seen)
                        SetPage.PERFORMANCE -> PerformancePage(browser, seen, listState, onNotice, onOpenBrowse)
                        SetPage.UPDATES -> UpdatesPage(seen)
                        SetPage.ABOUT -> AboutPage(seen, onNotice)
                    }
                }
            }
        }
    }
}

/** Every saved answer the engine holds for a site (location, notifications, tracking exceptions) and the camera and microphone answers Sheer holds, each with a way to undo it. */
@Composable
private fun SitesPage(seen: MutableSet<Any>) {
    val ctx = LocalContext.current
    var list by remember { mutableStateOf<List<PermissionDelegate.ContentPermission>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    var mineVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(version) {
        SiteControl.readAll(ctx) { all ->
            list = all?.filter { SiteControl.listed(it) }?.sortedBy { SiteRules.label(SiteRules.originOf(it.uri) ?: it.uri) }
            loaded = true
        }
    }
    val mine = remember(mineVersion) { SitePerms.all(ctx) }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group(0, seen, "sites", "Saved by the engine") {
            val rows = list
            if (!loaded) {
                SiteLine("Looking", "", null)
            } else if (rows == null) {
                SiteLine("Could not read them", "The engine did not answer. Close this page and open it again.", null)
            } else if (rows.isEmpty()) {
                SiteLine("Nothing saved", "Every site asks each time and every site has tracking protection on.", null)
            } else {
                rows.forEachIndexed { i, p ->
                    val host = SiteRules.label(SiteRules.originOf(p.uri) ?: p.uri)
                    val allowed = p.value == PermissionDelegate.ContentPermission.VALUE_ALLOW
                    val what = when (p.permission) {
                        PermissionDelegate.PERMISSION_TRACKING -> "Tracking protection is off"
                        PermissionDelegate.PERMISSION_GEOLOCATION -> "Location: " + if (allowed) "allowed" else "blocked"
                        else -> "Notifications: " + if (allowed) "allowed" else "blocked"
                    }
                    SiteLine(host, what, if (i == 0) null else true) { SiteControl.reset(ctx, p); list = rows - p; version++ }
                }
            }
        }
        Group(1, seen, "sites", "Camera and microphone, saved by Sheer") {
            if (mine.isEmpty()) {
                SiteLine("Nothing saved", "Sites ask each time. Pick \"Always\" in the question to save one.", null)
            } else {
                mine.forEachIndexed { i, (origin, kind, state) ->
                    SiteLine(SiteRules.label(origin), (if (kind == SitePerms.CAMERA) "Camera: " else "Microphone: ") + SiteRules.stateName(state).lowercase(), if (i == 0) null else true) {
                        SitePerms.set(ctx, origin, kind, SiteRules.ASK); mineVersion++
                    }
                }
            }
        }
        Group(2, seen, "sites", null) {
            ClearRow("Let blocked sites ask about notifications again", "Until this version Sheer refused every notification request without asking, and the engine remembered each refusal.", true) {
                list?.filter { it.permission == PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION && it.value == PermissionDelegate.ContentPermission.VALUE_DENY }
                    ?.forEach { SiteControl.reset(ctx, it) }
                version++
            }
            ClearRow("Forget every saved answer", "Location, notifications, camera, microphone and tracking exceptions all go back to asking.", false) {
                list?.forEach { SiteControl.reset(ctx, it) }
                SitePerms.clearAll(ctx)
                mineVersion++
                version++
            }
        }
    }
}

/** One saved answer: the site, what it may do, and a Reset on the right when there is something to undo. */
@Composable
private fun SiteLine(title: String, sub: String, hairline: Boolean?, reset: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (hairline == true) Modifier.topHairline() else Modifier).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(title, style = ts(16f, weight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) BasicText(sub, style = ts(13f, Aura.Muted))
        }
        if (reset != null) {
            Box(Modifier.pressable { reset() }.padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                BasicText("Reset", style = ts(14f, Aura.AccentText, FontWeight.Bold))
            }
        }
    }
}

/** A row that does something when tapped: a title, a quiet line, and a chevron. */
@Composable
private fun PlainAction(title: String, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().pressable(onClick).padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BasicText(title, style = ts(16f, weight = FontWeight.Bold))
        }
        Spacer(Modifier.size(12.dp))
        Icon(Ic.Chevron, Aura.Muted, Modifier.size(16.dp))
    }
}

/** One saved login in the list. Tap opens what can be done with it. */
@Composable
private fun LocalLoginRow(host: String, username: String, first: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.topHairline()).pressable(onOpen).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(host, style = ts(16f, weight = FontWeight.Bold), maxLines = 1)
            BasicText(username.ifEmpty { "(no username)" }, style = ts(13f, Aura.Muted), maxLines = 1)
        }
        Icon(Ic.Chevron, Aura.Muted, Modifier.size(16.dp))
    }
}

/** Runs [then] after the person confirmed with Android's prompt (fingerprint, face or screen lock), or at once when this phone cannot ask. */
private fun withConfirm(ctx: android.content.Context, title: String, then: () -> Unit) {
    val act = ctx as? android.app.Activity
    if (act != null && PrivateLock.available(ctx)) PrivateLock.confirm(act, title) { ok -> if (ok) then() } else then()
}

private fun askEdit(host: String, what: String, initial: String, secret: Boolean, done: (String) -> Unit) {
    PageAsks.show(
        Ask("Edit $what", host, "Save", "Cancel", input = initial, secret = secret) { yes, text, _ -> if (yes) done(text) },
    )
}

private fun notSaved(why: String) {
    PageAsks.show(Ask("Not saved", why) { _, _, _ -> })
}

/** What can be done with one saved login: see or copy the password, change a part of it, or delete it. The password needs the phone's lock first. */
private fun loginMenu(ctx: android.content.Context, id: String) {
    val l = LocalLogins.get(id) ?: return
    val host = BwVault.hostOf(l.origin) ?: l.origin
    val rows = listOf(
        Choice("show", "Show password"), Choice("copypw", "Copy password"), Choice("copyuser", "Copy username"),
        Choice("edituser", "Edit username"), Choice("editpw", "Edit password"), Choice("editsite", "Edit website"), Choice("delete", "Delete login"),
    )
    PageAsks.show(
        Ask(host, l.username.ifEmpty { "(no username)" }, "OK", "Close", choices = rows) { yes, _, picked ->
            val what = if (yes && picked.isNotEmpty()) picked[0] else ""
            when (what) {
                "show" -> withConfirm(ctx, "Show password") { PageAsks.show(Ask(host, "Password: ${l.password}") { _, _, _ -> }) }
                "copypw" -> withConfirm(ctx, "Copy password") { LoginExport.copySecret(ctx, "Password", l.password) }
                "copyuser" -> LoginExport.copySecret(ctx, "Username", l.username)
                "edituser" -> askEdit(host, "username", l.username, false) { v -> LocalLogins.update(id, username = v.trim()) }
                "editpw" -> withConfirm(ctx, "Edit password") {
                    askEdit(host, "password", "", true) { v -> if (!LocalLogins.update(id, password = v)) notSaved("A password cannot be empty.") }
                }
                "editsite" -> askEdit(host, "website", l.origin, false) { v ->
                    val u = UrlInput.homepage(v)
                    if (u == null || !LocalLogins.update(id, origin = u)) notSaved("That is not a web address. Try something like example.com.")
                }
                "delete" -> PageAsks.show(
                    Ask("Delete this login?", "$host, ${l.username.ifEmpty { "no username" }}. This cannot be undone.", "Delete", "Cancel") { y, _, _ -> if (y) LocalLogins.delete(id) },
                )
                else -> {}
            }
        },
    )
}

/** Every export goes through [DataExport.run], which refuses without a screen lock and asks for it. The ones that hold passwords also get a warning first. */
private fun exportAsk(ctx: android.content.Context, kind: DataExport.Kind) {
    if (kind != DataExport.Kind.LOGINS && kind != DataExport.Kind.EVERYTHING) {
        DataExport.run(ctx, kind)
        return
    }
    PageAsks.show(
        Ask(
            if (kind == DataExport.Kind.LOGINS) "Export every login?" else "Export everything?",
            "The file is not encrypted: anyone who gets it can read every password. Import it where you need it, then delete it.", "Export", "Cancel",
        ) { yes, _, _ -> if (yes) DataExport.run(ctx, kind) },
    )
}
