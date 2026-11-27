package com.driveos.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.driveos.core.model.ThemeSettings

/**
 * Exact map palette tokens from PRODUCT_SPEC "Design Language". The map module (MapLibre style + Lite Canvas
 * renderer) uses these values verbatim; the map stays dark in day mode too (ASSUMPTIONS A-021) — the day palette
 * only changes the floating glass panels.
 */
object MapPalette {
    val Background = Color(0xFF0C0F13)
    val Buildings = Color(0xFF12161B)
    val MinorRoads = Color(0xFF1A1F26)
    val MajorRoads = Color(0xFF232933)
    val Water = Color(0xFF0A1420)
    val Parks = Color(0xFF0F1814)

    /** Route casing under the accent route stroke (`9dp` stroke, round caps/joins). */
    val RouteCasing = Color(0xFF0F2A66)

    /** Route stroke width from the spec. */
    const val ROUTE_STROKE_DP: Float = 9f

    /** Casing extends this many dp beyond the route stroke on each side. */
    const val ROUTE_CASING_EXTRA_DP: Float = 2f
}

/** Raw night tokens (spec values). */
object NightTokens {
    /** `rgba(20, 23, 28, 0.74)`. */
    val GlassFill = Color(red = 20, green = 23, blue = 28, alpha = (0.74f * 255).toInt())

    /** Lite Mode fill `rgba(20, 23, 28, 0.90)` (ADR-007) — compensates for missing blur. */
    val GlassFillLite = Color(red = 20, green = 23, blue = 28, alpha = (0.90f * 255).toInt())

    /** `1dp` border `rgba(255, 255, 255, 0.08)`. */
    val GlassBorder = Color(red = 255, green = 255, blue = 255, alpha = (0.08f * 255).toInt())

    val TextPrimary = Color(0xFFF4F6F8)
    val TextSecondary = Color(0xFFC3CAD3)
    val TextMuted = Color(0xFF8E97A3)

    /** Active dock pill: 12 % white. */
    val ActivePill = Color.White.copy(alpha = 0.12f)
}

/** Day palette (own design): light frosted glass with dark ink; still >= 4.5:1 for every text role. */
object DayTokens {
    /** `rgba(246, 247, 249, 0.86)` — enough opacity to stay light over the dark map canvas. */
    val GlassFill = Color(red = 246, green = 247, blue = 249, alpha = (0.86f * 255).toInt())
    val GlassFillLite = Color(red = 246, green = 247, blue = 249, alpha = (0.95f * 255).toInt())

    /** `rgba(12, 15, 19, 0.10)` hairline. */
    val GlassBorder = Color(red = 12, green = 15, blue = 19, alpha = (0.10f * 255).toInt())

    val TextPrimary = Color(0xFF0E1116)
    val TextSecondary = Color(0xFF2F3742)
    val TextMuted = Color(0xFF4F5865)
    val ActivePill = Color(0xFF0C0F13).copy(alpha = 0.10f)
}

/** Regulatory sign colors (Vienna convention style: white disc, red ring, black numerals). */
object SpeedSignTokens {
    val Disc = Color(0xFFFFFFFF)
    val Ring = Color(0xFFD7262E)
    val Numerals = Color(0xFF0B0D10)
}

/**
 * Resolved color scheme exposed via [LocalDriveColors]. One instance per (night/day, accent, lite) combination.
 *
 * @property accent user accent (runtime customizable, default `#4C8DFF`).
 * @property onAccent text/icon color on top of [accent] fills (picked for contrast).
 * @property glassFill fill used by glass surfaces in the current tier (translucent or lite).
 * @property activePill dock active destination highlight (spec: 12 % white).
 * @property focusRing high-visibility ring (accent) and [focusHalo] dark outer halo (ADR-019).
 */
@Immutable
data class DriveColors(
    val isNight: Boolean,
    val mapBackground: Color,
    val glassFill: Color,
    val glassFillLite: Color,
    val glassBorder: Color,
    val glassShadow: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val routeCasing: Color,
    val activePill: Color,
    val hairline: Color,
    val overspeed: Color,
    val warning: Color,
    val success: Color,
    val focusRing: Color,
    val focusHalo: Color,
    val scrim: Color,
    val speedSignDisc: Color = SpeedSignTokens.Disc,
    val speedSignRing: Color = SpeedSignTokens.Ring,
    val speedSignNumerals: Color = SpeedSignTokens.Numerals,
)

/** Night (default) scheme with the given accent. */
fun nightColors(accent: Color = Color(ThemeSettings.DEFAULT_ACCENT_ARGB)): DriveColors = DriveColors(
    isNight = true,
    mapBackground = MapPalette.Background,
    glassFill = NightTokens.GlassFill,
    glassFillLite = NightTokens.GlassFillLite,
    glassBorder = NightTokens.GlassBorder,
    glassShadow = Color.Black.copy(alpha = 0.55f),
    textPrimary = NightTokens.TextPrimary,
    textSecondary = NightTokens.TextSecondary,
    textMuted = NightTokens.TextMuted,
    accent = accent,
    onAccent = onColorFor(accent),
    routeCasing = MapPalette.RouteCasing,
    activePill = NightTokens.ActivePill,
    hairline = Color.White.copy(alpha = 0.08f),
    overspeed = Color(0xFFFF5A5F),
    warning = Color(0xFFFFB547),
    success = Color(0xFF4CD39B),
    focusRing = accent,
    focusHalo = Color(0xFF05070A),
    scrim = Color.Black.copy(alpha = 0.55f),
)

/** Day scheme with the given accent (accent is darkened if needed to keep >= 3:1 on light glass). */
fun dayColors(accent: Color = Color(ThemeSettings.DEFAULT_ACCENT_ARGB)): DriveColors {
    val dayAccent = ensureContrast(accent, background = DayTokens.GlassFill.blendOver(MapPalette.Background), min = 3f)
    return DriveColors(
        isNight = false,
        mapBackground = MapPalette.Background,
        glassFill = DayTokens.GlassFill,
        glassFillLite = DayTokens.GlassFillLite,
        glassBorder = DayTokens.GlassBorder,
        glassShadow = Color.Black.copy(alpha = 0.35f),
        textPrimary = DayTokens.TextPrimary,
        textSecondary = DayTokens.TextSecondary,
        textMuted = DayTokens.TextMuted,
        accent = dayAccent,
        onAccent = onColorFor(dayAccent),
        routeCasing = MapPalette.RouteCasing,
        activePill = DayTokens.ActivePill,
        hairline = Color(0xFF0C0F13).copy(alpha = 0.10f),
        overspeed = Color(0xFFC81E29),
        warning = Color(0xFF9A5B00),
        success = Color(0xFF13734B),
        focusRing = dayAccent,
        focusHalo = Color.White,
        scrim = Color.Black.copy(alpha = 0.40f),
    )
}

/** Picks near-black or near-white for content drawn on top of [background]. */
fun onColorFor(background: Color): Color {
    val dark = Color(0xFF0B0D10)
    val light = Color(0xFFFFFFFF)
    return if (contrastRatio(light, background) >= contrastRatio(dark, background)) light else dark
}

/** Darkens/lightens [color] in small steps until it reaches [min] contrast on [background] (max 20 steps). */
fun ensureContrast(color: Color, background: Color, min: Float): Color {
    var c = color
    val darken = relativeLuminance(background) > 0.5f
    repeat(20) {
        if (contrastRatio(c, background) >= min) return c
        val f = 0.9f
        c = if (darken) {
            Color(c.red * f, c.green * f, c.blue * f, c.alpha)
        } else {
            Color(1f - (1f - c.red) * f, 1f - (1f - c.green) * f, 1f - (1f - c.blue) * f, c.alpha)
        }
    }
    return c
}
