// Adapted from the glass dialog in Kyant0/AndroidLiquidGlass (Apache License 2.0), catalog/destinations/DialogContent.kt: the same shape,
// colorControls, blur, lens, highlight and surface recipe. Only the two colours follow Aura's theme instead of the system's, and the
// corner and padding are parameters. See third_party/AndroidLiquidGlass-LICENSE.
package com.killswitch.sheer.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.killswitch.sheer.ui.Aura
import com.killswitch.sheer.ui.UiPrefs
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

/**
 * A panel of real library glass, for a group of rows.
 *
 * [overScene] is for panels that sit over the plain background scene (the Settings blocks). Even with only the lens left, a big
 * block costs the GPU a full-size pass every frame while it scrolls (42 to 46 fps in the Auto test, 57 flat). So those blocks are
 * painted instead: the tint, a soft band along the inside of the edge where the lens would bend the background, and the library's own
 * highlight line, all plain shapes. [UiPrefs.realBlockGlass] brings the real lens back for them.
 *
 * [UiPrefs.panelMode] is only for the Auto test: -1 as shipped, 0 the whole chain, 1 flat, 4 lens only, 6 lens and colour boost,
 * 7 painted with the soft inner band (0.1.54, laggy on the owner's phone), 8 flat plus a thin edge (0.1.56; the owner still felt a difference against flat, so the Settings blocks are plain flat now, mode 1).
 */
@Composable
fun LiquidPanel(
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    corner: Dp = 32.dp,
    overScene: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val isLightTheme = !Aura.isDark
    val containerColor =
        if (isLightTheme) Color(0xFFFAFAFA).copy(0.6f)
        else Color(0xFF121212).copy(0.4f)
    val mode = if (UiPrefs.flatPanels) 1 else if (UiPrefs.panelMode >= 0) UiPrefs.panelMode else if (overScene) (if (UiPrefs.realBlockGlass) 6 else 1) else 0
    val glass = if (mode == 1) {
        Modifier.clip(RoundedCornerShape(corner)).background(containerColor)
    } else if (mode == 8) {
        // Built exactly like the flat panel (a clip and a fill, the only thing the owner found smooth) plus one thin bright edge.
        val shape = RoundedCornerShape(corner)
        Modifier.clip(shape).background(containerColor).border(0.5.dp, Color.White.copy(0.35f), shape)
    } else if (mode == 7) {
        Modifier.paintedGlass(corner, containerColor, isLightTheme)
    } else {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { RoundedRectangle(corner) },
            effects = {
                if (mode == 0 || mode == 6) {
                    colorControls(
                        brightness = if (isLightTheme) 0.2f else 0f,
                        saturation = 1.5f
                    )
                }
                if (mode == 0) blur(if (isLightTheme) 16f.dp.toPx() else 8f.dp.toPx())
                lens(24f.dp.toPx(), 48f.dp.toPx(), depthEffect = true)
            },
            highlight = { Highlight.Plain },
            onDrawSurface = { drawRect(containerColor) }
        )
    }
    Column(
        modifier.then(glass).padding(contentPadding),
        content = content,
    )
}

/**
 * The look of a glass block drawn with plain shapes and no GPU effect pass: the tint, a soft band along the inside of the edge (where
 * the lens bends the background), and the library's plain highlight, a 0.5 dp white line at 38% added to what is below.
 */
private fun Modifier.paintedGlass(corner: Dp, tint: Color, light: Boolean): Modifier = drawBehind {
    val r = corner.toPx()
    drawRoundRect(tint, cornerRadius = CornerRadius(r))
    val edge = if (light) Color.Black else Color.White
    val band = 6f.dp.toPx()
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(edge.copy(0.07f), edge.copy(0.02f), edge.copy(0.05f))),
        topLeft = Offset(band / 2f, band / 2f),
        size = Size(size.width - band, size.height - band),
        cornerRadius = CornerRadius((r - band / 2f).coerceAtLeast(0f)),
        style = Stroke(band),
    )
    val w = 0.5f.dp.toPx().coerceAtLeast(1f)
    drawRoundRect(
        color = Color.White.copy(0.38f),
        topLeft = Offset(w / 2f, w / 2f),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius((r - w / 2f).coerceAtLeast(0f)),
        style = Stroke(w),
        blendMode = BlendMode.Plus,
    )
}

/** A glass pill for typing in, with the same effects as the library's buttons. */
@Composable
fun LiquidField(
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val isLightTheme = !Aura.isDark
    val frosted = UiPrefs.frosted
    Row(
        modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = { Capsule() },
                effects = {
                    vibrancy()
                    if (frosted) {
                        // Frosted: the page behind is blurred hard and only the rim bends, so the text on top stays easy to read.
                        blur(14f.dp.toPx())
                        lens(8f.dp.toPx(), 14f.dp.toPx())
                    } else {
                        // Clear glass: no blur at all, so the page behind stays sharp, and a strong lens that bends it at the rim.
                        lens(16f.dp.toPx(), 32f.dp.toPx(), depthEffect = true, chromaticAberration = true)
                    }
                },
                highlight = { Highlight.Default },
                innerShadow = { if (frosted) null else InnerShadow(radius = 6f.dp, alpha = 0.25f) },
                onDrawSurface = {
                    drawRect(
                        if (frosted) (if (isLightTheme) Color.White.copy(0.68f) else Color(0xFF0E1522).copy(0.64f))
                        else (if (isLightTheme) Color.Black.copy(0.05f) else Color.Black.copy(0.17f))
                    )
                }
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
