package com.killswitch.sheer.ui

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.PrivateLock

/** Shown in place of a private page while the private tab lock is closed. It asks for the confirm prompt as soon as it appears. */
@Composable
fun PrivateCover(modifier: Modifier) {
    val act = LocalContext.current as? Activity
    LaunchedEffect(Unit) { if (act != null) PrivateLock.unlock(act) }
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Ic.Lock, Aura.AccentText, Modifier.size(40.dp))
            Spacer(Modifier.size(14.dp))
            BasicText("Private tabs are locked", style = ts(20f, weight = FontWeight.ExtraBold))
            Spacer(Modifier.size(6.dp))
            BasicText("Confirm it is you to see them.", style = ts(14f, Aura.Muted))
            Spacer(Modifier.size(18.dp))
            AccentPill("Unlock", { if (act != null) PrivateLock.unlock(act) })
        }
    }
}
