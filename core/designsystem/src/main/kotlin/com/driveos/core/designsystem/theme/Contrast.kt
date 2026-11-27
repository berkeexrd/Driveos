package com.driveos.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/*
 * WCAG 2.x contrast math (https://www.w3.org/TR/WCAG21/#dfn-contrast-ratio). Pure functions on sRGB components so
 * they can be unit-tested without Android.
 */

private fun channel(c: Float): Float =
    if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()

/** Relative luminance of an opaque sRGB color (alpha ignored). */
fun relativeLuminance(color: Color): Float =
    0.2126f * channel(color.red) + 0.7152f * channel(color.green) + 0.0722f * channel(color.blue)

/** Contrast ratio between two colors; translucent [foreground] is composited over [background] first. */
fun contrastRatio(foreground: Color, background: Color): Float {
    val bg = if (background.alpha < 1f) background.blendOver(Color.Black) else background
    val fg = if (foreground.alpha < 1f) foreground.blendOver(bg) else foreground
    val l1 = relativeLuminance(fg)
    val l2 = relativeLuminance(bg)
    return (max(l1, l2) + 0.05f) / (min(l1, l2) + 0.05f)
}

/** Source-over compositing of this (possibly translucent) color over an opaque [background]. */
fun Color.blendOver(background: Color): Color {
    val a = alpha
    return Color(
        red = red * a + background.red * (1f - a),
        green = green * a + background.green * (1f - a),
        blue = blue * a + background.blue * (1f - a),
        alpha = 1f,
    )
}
