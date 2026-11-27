package com.driveos.core.adaptive

import androidx.compose.runtime.Immutable
import com.driveos.core.model.LayoutMode

/** Foldable posture input for the classifier (derived from Jetpack WindowManager `FoldingFeature`). */
@Immutable
sealed interface Posture {
    /** No fold, a non-separating flat fold, or no WindowManager information. */
    data object Normal : Posture

    /**
     * A hinge/fold that splits the window.
     * @property horizontal true when the hinge runs horizontally (tabletop: panes above/below).
     * @property halfOpened FoldingFeature.State.HALF_OPENED (true) vs FLAT + isSeparating (false).
     * @property hingeStartDp / [hingeEndDp] hinge bounds along the split axis (y for horizontal, x for vertical),
     *   in window dp. Equal values = zero-width fold line.
     */
    data class Hinge(
        val horizontal: Boolean,
        val halfOpened: Boolean,
        val hingeStartDp: Float,
        val hingeEndDp: Float,
    ) : Posture
}

/** Variant of the resolved mode (ADR-005 P1/P2). */
enum class LayoutVariant { NONE, HINGE_SPLIT, TWO_PANE }

/**
 * Which composition the dashboard renders. Usually equals the mode; SQUARE_FALLBACK (rule 2) resolves to
 * either the compact-landscape composition or the portrait composition with a 50 % map.
 */
enum class LayoutComposition { COMPACT, STANDARD, ULTRA_WIDE, PORTRAIT }

/**
 * Output of [LayoutModeResolver.resolve].
 *
 * @property ruleId the ADR-005 row that matched ("P1", "P2", "P3", "1".."6").
 * @property mapFraction share of the window height (portrait compositions) the map occupies; 1 = full-bleed.
 * @property collapseSecondary T1 tiny-window rule or compact composition: only map, speed and dock essentials.
 */
@Immutable
data class LayoutResolution(
    val mode: LayoutMode,
    val composition: LayoutComposition,
    val variant: LayoutVariant,
    val ruleId: String,
    val aspect: Float,
    val mapFraction: Float,
    val collapseSecondary: Boolean,
)

/**
 * Deterministic 5-mode adaptive layout classifier (pure Kotlin, no Android dependencies).
 *
 * Inputs: window size in dp (`w`, `h`, Float), `aspect = w / h`, optional [Posture]. Lower bounds inclusive,
 * upper bounds exclusive; rules evaluated top to bottom, first match wins (boundary values belong to the
 * higher bucket, T6).
 *
 * | # | Condition | Mode | Composition |
 * |---|---|---|---|
 * | P1 | hinge HALF_OPENED, horizontal (tabletop) | PORTRAIT / HINGE_SPLIT | map above hinge, info+media below |
 * | P2 | hinge HALF_OPENED, vertical (book) | ULTRA_WIDE / TWO_PANE | start pane map, end pane info+media |
 * | P3 | FLAT + isSeparating | as P1 (horizontal) / P2 (vertical) | dual-screen devices |
 * | 1 | aspect < 0.85 | PORTRAIT | map 58 % (clamped 55–60 %), search top, info+media sheet, dock |
 * | 2 | 0.85 ≤ aspect < 1.25 | SQUARE_FALLBACK | min(w,h) < 600 → compact composition, else portrait composition with 50 % map |
 * | 3 | aspect ≥ 2.2 and w ≥ 960 and h ≥ 320 | ULTRA_WIDE | three zones (≤ 400dp side zones), centred dock ≤ 720dp |
 * | 4 | aspect ≥ 2.2 (guards of 3 failed) | COMPACT_LANDSCAPE | e.g. phone landscape 914×411 |
 * | 5 | 1.25 ≤ aspect < 2.2 and (h < 640 or w < 960) | COMPACT_LANDSCAPE | single compact card + dock |
 * | 6 | otherwise | STANDARD_LANDSCAPE | left panel, pill, search+chips, dock, mini player |
 *
 * Tie-breaks: T1 `min(w,h) < 320` keeps the mode but sets `collapseSecondary`; T2 split-screen uses the window
 * size; T3 insets never classify; T4 pure/no hysteresis (callers `distinctUntilChanged`); T5 Mode B/D surfaces
 * are classified like windows; T6 Float aspect, no rounding.
 */
object LayoutModeResolver {
    const val PORTRAIT_MAX_ASPECT = 0.85f
    const val LANDSCAPE_MIN_ASPECT = 1.25f
    const val ULTRA_WIDE_MIN_ASPECT = 2.2f
    const val ULTRA_WIDE_MIN_WIDTH_DP = 960f
    const val ULTRA_WIDE_MIN_HEIGHT_DP = 320f
    const val STANDARD_MIN_HEIGHT_DP = 640f
    const val STANDARD_MIN_WIDTH_DP = 960f
    const val SQUARE_PORTRAIT_MIN_SIDE_DP = 600f
    const val TINY_WINDOW_MIN_SIDE_DP = 320f
    const val PORTRAIT_MAP_FRACTION = 0.58f
    const val SQUARE_MAP_FRACTION = 0.5f

    fun resolve(widthDp: Float, heightDp: Float, posture: Posture = Posture.Normal): LayoutResolution {
        require(widthDp > 0f && heightDp > 0f) { "window must be non-empty: ${widthDp}x$heightDp" }
        val aspect = widthDp / heightDp
        val tiny = minOf(widthDp, heightDp) < TINY_WINDOW_MIN_SIDE_DP

        if (posture is Posture.Hinge) {
            val id = if (posture.halfOpened) (if (posture.horizontal) "P1" else "P2") else "P3"
            return if (posture.horizontal) {
                LayoutResolution(
                    mode = LayoutMode.PORTRAIT,
                    composition = LayoutComposition.PORTRAIT,
                    variant = LayoutVariant.HINGE_SPLIT,
                    ruleId = id,
                    aspect = aspect,
                    mapFraction = (posture.hingeStartDp / heightDp).coerceIn(0.2f, 0.8f),
                    collapseSecondary = tiny,
                )
            } else {
                LayoutResolution(
                    mode = LayoutMode.ULTRA_WIDE,
                    composition = LayoutComposition.ULTRA_WIDE,
                    variant = LayoutVariant.TWO_PANE,
                    ruleId = id,
                    aspect = aspect,
                    mapFraction = 1f,
                    collapseSecondary = tiny,
                )
            }
        }

        fun res(mode: LayoutMode, comp: LayoutComposition, rule: String, map: Float = 1f, collapse: Boolean = tiny) =
            LayoutResolution(mode, comp, LayoutVariant.NONE, rule, aspect, map, collapse)

        return when {
            aspect < PORTRAIT_MAX_ASPECT ->
                res(LayoutMode.PORTRAIT, LayoutComposition.PORTRAIT, "1", PORTRAIT_MAP_FRACTION.coerceIn(0.55f, 0.60f))
            aspect < LANDSCAPE_MIN_ASPECT ->
                if (minOf(widthDp, heightDp) < SQUARE_PORTRAIT_MIN_SIDE_DP) {
                    res(LayoutMode.SQUARE_FALLBACK, LayoutComposition.COMPACT, "2", collapse = true)
                } else {
                    res(LayoutMode.SQUARE_FALLBACK, LayoutComposition.PORTRAIT, "2", SQUARE_MAP_FRACTION)
                }
            aspect >= ULTRA_WIDE_MIN_ASPECT && widthDp >= ULTRA_WIDE_MIN_WIDTH_DP && heightDp >= ULTRA_WIDE_MIN_HEIGHT_DP ->
                res(LayoutMode.ULTRA_WIDE, LayoutComposition.ULTRA_WIDE, "3")
            aspect >= ULTRA_WIDE_MIN_ASPECT ->
                res(LayoutMode.COMPACT_LANDSCAPE, LayoutComposition.COMPACT, "4", collapse = true)
            heightDp < STANDARD_MIN_HEIGHT_DP || widthDp < STANDARD_MIN_WIDTH_DP ->
                res(LayoutMode.COMPACT_LANDSCAPE, LayoutComposition.COMPACT, "5", collapse = true)
            else -> res(LayoutMode.STANDARD_LANDSCAPE, LayoutComposition.STANDARD, "6")
        }
    }

    /** Convenience for px panels: dp = px / density. */
    fun resolvePx(widthPx: Int, heightPx: Int, density: Float, posture: Posture = Posture.Normal): LayoutResolution =
        resolve(widthPx / density, heightPx / density, posture)
}
