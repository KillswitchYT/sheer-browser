package com.killswitch.sheer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.Browser
import com.killswitch.sheer.SiteControl
import com.killswitch.sheer.SitePerms
import com.killswitch.sheer.SiteRules
import com.killswitch.sheer.glass.LiquidPanel
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.launch

/**
 * What this site may do, opened from the lock icon in the address bar: tracking protection for the site, and its location, camera,
 * microphone and notification answers. The engine's answers are read back after every change, and the panel says so when it did not keep one.
 */
@Composable
fun SitePanel(browser: Browser, backdrop: Backdrop) {
    val ctx = LocalContext.current
    val enter = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val tab = browser.current
    val private = tab?.incognito == true
    val secure = tab?.secure == true
    val origin = remember { SiteRules.originOf(browser.current?.url) }
    var saved by remember { mutableStateOf<SiteControl.Saved?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var cam by remember { mutableIntStateOf(SiteRules.ASK) }
    var mic by remember { mutableIntStateOf(SiteRules.ASK) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = .78f, stiffness = Spring.StiffnessMediumLow)) }
    LaunchedEffect(origin) {
        if (origin != null && !private) {
            cam = SitePerms.get(ctx, origin, SitePerms.CAMERA)
            mic = SitePerms.get(ctx, origin, SitePerms.MICROPHONE)
            SiteControl.read(ctx, origin) { s ->
                saved = s
                loaded = true
                if (s == null) problem = "Sheer could not read this site's settings from the engine."
            }
        } else {
            loaded = true
        }
    }

    fun close() {
        if (closing) return
        closing = true
        scope.launch {
            enter.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
            UiPrefs.sitePanel = false
            if (reload) browser.reload()
        }
    }
    BackHandler { close() }

    /** Saves one engine answer, reads it back, and says so when the engine did not keep it. */
    fun change(perm: String, value: Int, kept: (SiteControl.Saved) -> Boolean) {
        val o = origin ?: return
        problem = null
        SiteControl.write(ctx, o, perm, value) { s ->
            if (s == null) {
                problem = "Sheer could not reach the engine. Nothing was changed."
            } else {
                saved = s
                if (!kept(s)) problem = "The engine did not keep that change."
            }
        }
    }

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
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 18.dp),
        ) {
            Box(Modifier.fillMaxWidth().padding(bottom = 10.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 44.dp, height = 5.dp).background(Aura.overlay(.35f), RoundedCornerShape(50)))
            }
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (secure) Ic.Lock else Ic.Alert, if (secure) Aura.Muted else Aura.Rose, Modifier.size(22.dp))
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        BasicText(origin?.let { SiteRules.label(it) } ?: "This page", style = ts(19f, weight = FontWeight.ExtraBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        BasicText(if (secure) "Secure connection" else "Not a secure connection", style = ts(13f, Aura.Muted))
                    }
                }
                if (origin == null) {
                    Spacer(Modifier.size(14.dp))
                    BasicText("This page has no site settings.", style = ts(15f, Aura.Muted))
                } else if (private) {
                    Spacer(Modifier.size(14.dp))
                    BasicText("This is a private tab. Sheer keeps no settings for sites here, and the camera and microphone are asked about every time.", style = ts(15f, Aura.Muted))
                } else {
                    Spacer(Modifier.size(8.dp))
                    val off = saved?.trackingOff == true
                    Row(Modifier.fillMaxWidth().topHairline().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            BasicText("Tracking protection", style = ts(16f, weight = FontWeight.Bold))
                            BasicText(
                                if (!loaded) "Checking" else if (saved == null) "Not available right now" else if (off) "Off for this site. Trackers can load here." else "On. Trackers are blocked on this site.",
                                style = ts(13f, Aura.Muted),
                            )
                        }
                        Spacer(Modifier.size(14.dp))
                        PanelSwitch(!off, saved != null) { on ->
                            reload = true
                            change(SiteControl.TRACKING, if (on) 2 else 1) { it.trackingOff == !on }
                        }
                    }
                    if (reload) BasicText("The page reloads when you close this.", style = ts(13f, Aura.AccentText), modifier = Modifier.padding(bottom = 6.dp))
                    BasicText("This site can use", Modifier.padding(top = 6.dp), style = ts(14f, Aura.Muted, FontWeight.Bold))
                    val engineOk = saved != null
                    PermRow("Location", null, saved?.location ?: SiteRules.ASK, engineOk) { s -> change(SiteControl.LOCATION, SiteRules.engineValue(s)) { it.location == s } }
                    PermRow("Camera", null, cam, true) { s -> cam = s; SitePerms.set(ctx, origin, SitePerms.CAMERA, s) }
                    PermRow("Microphone", null, mic, true) { s -> mic = s; SitePerms.set(ctx, origin, SitePerms.MICROPHONE, s) }
                    PermRow("Notifications", "Shown only while Sheer is running.", saved?.notifications ?: SiteRules.ASK, engineOk) { s ->
                        change(SiteControl.NOTIFICATIONS, SiteRules.engineValue(s)) { it.notifications == s }
                    }
                    problem?.let { BasicText(it, Modifier.padding(top = 10.dp), style = ts(13f, Aura.Rose, FontWeight.Bold)) }
                }
            }
        }
    }
}

/** A name, an optional quiet line, and three choices side by side: Ask, Allow, Block. */
@Composable
private fun PermRow(title: String, note: String?, state: Int, enabled: Boolean, onPick: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().topHairline().padding(vertical = 12.dp)) {
        BasicText(title, style = ts(16f, weight = FontWeight.Bold))
        if (note != null) BasicText(note, style = ts(13f, Aura.Muted))
        Spacer(Modifier.size(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Seg("Ask", state == SiteRules.ASK, enabled) { onPick(SiteRules.ASK) }
            Seg("Allow", state == SiteRules.ALLOW, enabled) { onPick(SiteRules.ALLOW) }
            Seg("Block", state == SiteRules.BLOCK, enabled) { onPick(SiteRules.BLOCK) }
        }
    }
}

@Composable
private fun RowScope.Seg(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val fill by animateColorAsState(if (selected) Aura.Accent else Aura.overlay(.12f), tween(180), label = "segFill")
    Box(
        Modifier.weight(1f).graphicsLayer { alpha = if (enabled) 1f else .4f }.background(fill, RoundedCornerShape(50))
            .then(if (enabled) Modifier.pressable(onClick) else Modifier).padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(label, style = ts(14f, if (selected) Aura.OnAccent else Aura.Text, FontWeight.ExtraBold), maxLines = 1) }
}

/** An on or off switch drawn flat in Sheer's colours. The panel is already glass, so the switch is not a second glass layer. */
@Composable
private fun PanelSwitch(on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val t by animateFloatAsState(if (on) 1f else 0f, tween(180), label = "panelSwitch")
    val track by animateColorAsState(if (on) Aura.Accent else Aura.overlay(.22f), tween(180), label = "panelTrack")
    Box(
        Modifier.size(width = 54.dp, height = 32.dp).graphicsLayer { alpha = if (enabled) 1f else .4f }.background(track, RoundedCornerShape(50))
            .then(if (enabled) Modifier.pressable { onChange(!on) } else Modifier).padding(4.dp),
    ) {
        Box(Modifier.size(24.dp).offset(x = 22.dp * t).background(if (on) Aura.OnAccent else Aura.Text, CircleShape))
    }
}
