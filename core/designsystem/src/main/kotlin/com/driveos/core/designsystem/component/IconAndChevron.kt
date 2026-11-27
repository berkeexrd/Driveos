package com.driveos.core.designsystem.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.icon.DriveIcons
import com.driveos.core.designsystem.theme.DriveTheme

/** Draws a DriveOS glyph from the active icon pack ([DriveTheme.iconPack]). */
@Composable
fun DriveIcon(
    glyph: DriveGlyph,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = DriveTheme.colors.textPrimary,
    size: Dp = DriveTheme.dimens.iconSize,
) {
    val pack = DriveTheme.iconPack
    val vector = remember(glyph, pack) { DriveIcons.vector(glyph, pack) }
    Icon(imageVector = vector, contentDescription = contentDescription, tint = tint, modifier = modifier.size(size))
}

/**
 * Returns the unwrapped rotation target that reaches [targetDeg] from [currentUnwrappedDeg] along the shortest
 * arc (e.g. 350° → 10° rotates +20°, not −340°). The result is *unwrapped* (may exceed 360 or go negative) so it
 * can be fed straight into a float animation without a visible spin. Pure; shared with :core:map.
 */
fun shortestRotationTarget(currentUnwrappedDeg: Float, targetDeg: Float): Float {
    val currentNorm = ((currentUnwrappedDeg % 360f) + 360f) % 360f
    val targetNorm = ((targetDeg % 360f) + 360f) % 360f
    var delta = targetNorm - currentNorm
    if (delta > 180f) delta -= 360f
    if (delta < -180f) delta += 360f
    return currentUnwrappedDeg + delta
}

/**
 * Draws the vehicle marker: soft radial accent halo + white directional chevron rotated to [headingDeg]
 * (0 = up/north, clockwise). Pure drawing function so :core:map (Lite Canvas renderer / MapLibre symbol bitmap)
 * renders the identical marker.
 *
 * @param sizePx chevron height in px (halo radius = 1.15 × size).
 */
fun DrawScope.drawVehicleChevron(
    center: Offset,
    sizePx: Float,
    headingDeg: Float,
    accent: Color,
    chevronColor: Color = Color.White,
    outlineColor: Color = Color(0xFF0C0F13),
) {
    val haloRadius = sizePx * 1.15f
    drawCircle(
        brush = Brush.radialGradient(
            0f to accent.copy(alpha = 0.55f),
            0.45f to accent.copy(alpha = 0.22f),
            1f to accent.copy(alpha = 0f),
            center = center,
            radius = haloRadius,
        ),
        radius = haloRadius,
        center = center,
    )
    val half = sizePx / 2f
    val path = Path().apply {
        moveTo(center.x, center.y - half)
        lineTo(center.x + half * 0.74f, center.y + half * 0.82f)
        lineTo(center.x, center.y + half * 0.40f)
        lineTo(center.x - half * 0.74f, center.y + half * 0.82f)
        close()
    }
    rotate(headingDeg, pivot = center) {
        drawPath(path, color = outlineColor.copy(alpha = 0.6f), style = Stroke(width = sizePx * 0.08f, join = StrokeJoin.Round))
        drawPath(path, color = chevronColor)
    }
}

/**
 * Vehicle marker composable with smoothly interpolated heading (shortest-angle, respects animation intensity:
 * OFF snaps). [headingDeg] null keeps the last heading (stationary vehicle).
 */
@Composable
fun VehicleChevron(
    headingDeg: Float?,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    accent: Color = DriveTheme.colors.accent,
) {
    // Plain holder (not state): recomputing with the same heading is idempotent (delta 0).
    val holder = remember { floatArrayOf(headingDeg ?: 0f) }
    val unwrapped = if (headingDeg != null) {
        shortestRotationTarget(holder[0], headingDeg).also { holder[0] = it }
    } else {
        holder[0]
    }
    val motion = DriveTheme.motion
    val animated by animateFloatAsState(unwrapped, motion.spec(450), label = "heading")
    Canvas(modifier.size(size * 2.4f)) {
        drawVehicleChevron(center, size.toPx(), animated, accent)
    }
}
