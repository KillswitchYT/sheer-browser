package com.killswitch.sheer.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.BTab
import com.killswitch.sheer.Browser
import com.killswitch.sheer.GoogleTranslate
import com.killswitch.sheer.Privacy
import com.killswitch.sheer.Translate

private const val INFO = 0
private const val FAILED = 1
private const val BUSY = 2
private const val SHOWN = 3
private const val READY = 4

/**
 * The part of the quick menu that opens under the Translate tile: what language the page is in, what it costs, and the button. What it
 * does depends on the privacy choice: on the phone with downloaded language files (private), or through Google Translate (convenient).
 */
@Composable
fun TranslatePanel(browser: Browser, tab: BTab?, close: (() -> Unit) -> Unit) {
    val ctx = LocalContext.current
    val online = Privacy.onlineTranslate
    val tr = tab?.translation
    val problem = tab?.translateError ?: if (!online && tr?.error != null) "Translation hit a problem. Try again." else null
    val busy = !online && tab != null && (tab.translateBusy || (tr != null && tr.requested && !tr.visible && tr.error == null))
    val from = tr?.from
    val to = tr?.to ?: Translate.deviceLanguage
    val wrapped = tab != null && GoogleTranslate.isWrapped(tab.url)
    val canWrap = tab != null && GoogleTranslate.wrap(tab.url, to) != null

    var bytes by remember(from, to) { mutableStateOf<Long?>(null) }
    LaunchedEffect(from, to, tr?.supported, online) {
        if (!online && from != null && tr?.supported == true && from != to) Translate.size(from, to) { bytes = it }
    }

    val engineOff = !online && Translate.engine == false
    val noPage = tab == null || tab.url.isEmpty()
    val phase = when {
        engineOff || noPage -> INFO
        online && wrapped -> SHOWN
        problem != null -> FAILED
        busy -> BUSY
        online -> if ((from != null && from == to) || !canWrap) INFO else READY
        tr?.visible == true -> SHOWN
        tr != null && from != null && tr.supported && from != to -> READY
        else -> INFO
    }

    Crossfade(phase, Modifier.padding(top = 6.dp).fillMaxWidth().animateContentSize(tween(200)), tween(200), label = "translatePhase") { shown ->
        Column(Modifier.fillMaxWidth().background(Aura.overlay(.05f), RoundedCornerShape(22.dp)).padding(horizontal = 18.dp, vertical = 16.dp)) {
            val fromName = if (from != null) Translate.name(from) else "this page"
            val toName = Translate.name(to)
            val size = bytes
            when (shown) {
                FAILED -> {
                    Line(problem ?: "Translation failed. Try again.")
                    if (!online && tab != null && from != null) Action("Try again") { Translate.run(tab, from, to) }
                }
                BUSY -> {
                    Line("Translating from $fromName")
                    Sub(if (size != null && size > 0) "Getting about ${sizeLabel(size)} of language files first. It keeps going if you close this." else "This can take a moment.")
                    Box(Modifier.padding(top = 12.dp)) { ProgressLine(-1f) }
                    if (tab != null) Action("Stop", primary = false) { Translate.restore(tab) }
                }
                SHOWN -> if (online) {
                    Line("Translated by Google Translate")
                    Sub("The page is shown through Google. Links you follow stay translated.")
                    if (tab != null) Action("Show original", primary = false) { close { Translate.showOriginal(browser, tab) } }
                } else {
                    Line("Translated from $fromName to $toName")
                    if (tab != null) Action("Show original", primary = false) { Translate.restore(tab) }
                }
                READY -> if (online) {
                    Line(if (from != null) "$fromName \u2192 $toName" else "Translate this page to $toName")
                    Sub("Google fetches and translates the page, so it sees the address and the text. Pages you are logged in to will not work.")
                    if (tab != null) Action("Translate") { close { Translate.runOnline(browser, tab, to) } }
                } else {
                    val metered = remember { Translate.metered(ctx) }
                    Line("$fromName \u2192 $toName")
                    if (size != null && size > 0) {
                        Sub("One-time download of ${sizeLabel(size)} from Mozilla's servers." + if (metered == true) " You are on mobile data." else "")
                    }
                    if (tab != null && from != null) Action(if (size != null && size > 0) "Download and translate" else "Translate") { Translate.run(tab, from, to) }
                }
                else -> Line(
                    when {
                        engineOff -> "Translation is not available on this phone."
                        noPage -> "Open a page first."
                        online && from != null && from == to -> "This page is already in $toName."
                        online -> "Google cannot translate this address."
                        tr == null -> "Reading the page language. If this stays put, this page can't be translated."
                        from == null -> "Could not tell which language this page is in."
                        from == to -> "This page is already in $toName."
                        else -> "$fromName is not supported yet."
                    },
                )
            }
        }
    }
}

@Composable
private fun Line(text: String) {
    BasicText(text, style = tsg(16f, Aura.Text, FontWeight.Bold))
}

@Composable
private fun Sub(text: String) {
    BasicText(text, modifier = Modifier.padding(top = 4.dp), style = tsg(14f, Aura.Text.copy(alpha = .85f), FontWeight.Medium))
}

@Composable
private fun Action(label: String, primary: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.padding(top = 12.dp).background(if (primary) Aura.Accent else Aura.overlay(.14f), RoundedCornerShape(50))
            .pressable(onClick).padding(horizontal = 22.dp, vertical = 12.dp),
    ) { BasicText(label, style = ts(15f, if (primary) Aura.OnAccent else Aura.Text, FontWeight.ExtraBold), maxLines = 1) }
}
