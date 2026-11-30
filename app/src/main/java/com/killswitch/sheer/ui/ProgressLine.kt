package com.killswitch.sheer.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A thin progress bar. [fraction] 0..1 fills it smoothly; a negative value means "no idea how long", and a short bar slides across. */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Dp = 6.dp) {
    val track = Aura.overlay(.14f)
    val fill = Aura.Accent
    if (fraction < 0f) {
        val slide by rememberInfiniteTransition(label = "progressSweep").animateFloat(
            0f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing)), label = "progressSlide",
        )
        Box(
            modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(track).drawBehind {
                val w = size.width * .38f
                drawRoundRect(fill, Offset((size.width + w) * slide - w, 0f), Size(w, size.height), CornerRadius(size.height / 2))
            },
        )
    } else {
        val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(240, easing = LinearOutSlowInEasing), label = "progressFill")
        Box(
            modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(track).drawBehind {
                drawRoundRect(fill, Offset.Zero, Size(size.width * shown, size.height), CornerRadius(size.height / 2))
            },
        )
    }
}
