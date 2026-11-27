package com.driveos.core.designsystem.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Tiny absolute-coordinate path DSL on a 24×24 grid. Commands are recorded first so a glyph can be emitted
 * mirrored horizontally (left/right turn arrows share one definition) and with pack-specific corner radii.
 */
internal class GlyphPath(private val mirror: Boolean, private val cornerFactor: Float) {
    private val ops = ArrayList<PathBuilder.() -> Unit>()

    private fun tx(v: Float) = if (mirror) 24f - v else v

    fun m(x: Float, y: Float) { val ax = tx(x); ops += { moveTo(ax, y) } }
    fun l(x: Float, y: Float) { val ax = tx(x); ops += { lineTo(ax, y) } }
    fun h(x: Float) { val ax = tx(x); ops += { horizontalLineTo(ax) } }
    fun v(y: Float) { ops += { verticalLineTo(y) } }
    fun q(x1: Float, y1: Float, x2: Float, y2: Float) {
        val a = tx(x1); val b = tx(x2); ops += { quadTo(a, y1, b, y2) }
    }
    fun c(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        val a = tx(x1); val b = tx(x2); val d = tx(x3); ops += { curveTo(a, y1, b, y2, d, y3) }
    }

    /** SVG-style elliptical arc to (x, y). Mirroring flips the sweep direction. */
    fun a(r: Float, large: Boolean, sweep: Boolean, x: Float, y: Float) {
        val ax = tx(x); val s = if (mirror) !sweep else sweep
        ops += { arcTo(r, r, 0f, large, s, ax, y) }
    }

    fun z() { ops += { close() } }

    fun circle(cx: Float, cy: Float, r: Float) {
        m(cx - r, cy)
        a(r, large = true, sweep = true, x = cx + r, y = cy)
        a(r, large = true, sweep = true, x = cx - r, y = cy)
        z()
    }

    /** Rounded rectangle; [radius] is scaled by the icon pack's corner factor (clamped to half the short side). */
    fun rrect(left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
        val r = (radius * cornerFactor).coerceAtMost(minOf(right - left, bottom - top) / 2f)
        m(left + r, top)
        h(right - r); a(r, false, true, right, top + r)
        v(bottom - r); a(r, false, true, right - r, bottom)
        h(left + r); a(r, false, true, left, bottom - r)
        v(top + r); a(r, false, true, left + r, top)
        z()
    }

    fun emit(builder: PathBuilder) { ops.forEach { it(builder) } }
}

/** One drawable layer of a glyph. */
internal class GlyphLayer(val filled: Boolean, val alpha: Float, val draw: GlyphPath.() -> Unit)

/** Glyph = list of layers drawn with the pack's stroke. */
internal class GlyphScope {
    val layers = ArrayList<GlyphLayer>()
    fun stroke(alpha: Float = 1f, draw: GlyphPath.() -> Unit) { layers += GlyphLayer(false, alpha, draw) }
    fun fill(alpha: Float = 1f, draw: GlyphPath.() -> Unit) { layers += GlyphLayer(true, alpha, draw) }
}

internal fun buildGlyph(
    name: String,
    strokeWidth: Float,
    cornerFactor: Float,
    mirror: Boolean,
    block: GlyphScope.() -> Unit,
): ImageVector {
    val scope = GlyphScope().apply(block)
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
    scope.layers.forEach { layer ->
        val gp = GlyphPath(mirror, cornerFactor).apply(layer.draw)
        if (layer.filled) {
            builder.path(
                fill = SolidColor(Color.Black),
                fillAlpha = layer.alpha,
                stroke = SolidColor(Color.Black),
                strokeAlpha = layer.alpha,
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathFillType = PathFillType.NonZero,
            ) { gp.emit(this) }
        } else {
            builder.path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeAlpha = layer.alpha,
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) { gp.emit(this) }
        }
    }
    return builder.build()
}
