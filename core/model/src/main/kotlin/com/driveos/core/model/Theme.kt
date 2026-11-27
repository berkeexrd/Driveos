package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/** Icon pack choices for the customization engine (all original 1.5dp-stroke vector sets). Persisted by name. */
@Serializable
enum class IconPack { LINE, ROUNDED, BOLD }

/** Animation intensity; [scale] multiplies all motion durations/distances (0 = no animation). */
@Serializable
enum class AnimationIntensity(val scale: Float) {
    OFF(0f),
    REDUCED(0.5f),
    STANDARD(1f),
    EXPRESSIVE(1.25f),
}

/** Day/night theme selection. AUTO = sunrise/sunset + ambient light (see [resolveIsNight]). */
@Serializable
enum class DayNightMode { AUTO, DAY, NIGHT }

/** User override for Lite Mode. AUTO = decided by [PerformanceMonitor] (RAM/GPU tier/thermal). */
@Serializable
enum class LiteModeOverride { AUTO, ON, OFF }

/**
 * Live-preview theme engine settings (part of each [DriverProfile]).
 *
 * @property accentArgb single user accent as ARGB int (default `#4C8DFF`).
 * @property fontScale multiplier on top of the system font scale, clamped to [FONT_SCALE_RANGE].
 * @property cornerRadiusScale multiplier on spec radii (panel 24dp, dock 28dp...), clamped to [CORNER_SCALE_RANGE].
 * @property glassBlurEnabled user toggle; even when true the effective blur is gated by [PerformancePolicy.blurEnabled].
 */
@Immutable
@Serializable
data class ThemeSettings(
    val accentArgb: Int = DEFAULT_ACCENT_ARGB,
    val fontScale: Float = 1f,
    val iconPack: IconPack = IconPack.LINE,
    val cornerRadiusScale: Float = 1f,
    val animationIntensity: AnimationIntensity = AnimationIntensity.STANDARD,
    val glassBlurEnabled: Boolean = true,
    val dayNightMode: DayNightMode = DayNightMode.AUTO,
    val liteModeOverride: LiteModeOverride = LiteModeOverride.AUTO,
) {
    /** Copy with numeric fields clamped to supported ranges and accent forced opaque. */
    fun normalized(): ThemeSettings = copy(
        accentArgb = accentArgb or 0xFF000000.toInt(),
        fontScale = fontScale.coerceIn(FONT_SCALE_RANGE),
        cornerRadiusScale = cornerRadiusScale.coerceIn(CORNER_SCALE_RANGE),
    )

    companion object {
        const val DEFAULT_ACCENT_ARGB: Int = 0xFF4C8DFF.toInt()
        val FONT_SCALE_RANGE: ClosedFloatingPointRange<Float> = 0.85f..1.3f
        val CORNER_SCALE_RANGE: ClosedFloatingPointRange<Float> = 0.5f..1.5f
    }
}

/**
 * Resolves whether the night theme should be active.
 * DAY/NIGHT are explicit; AUTO uses [AmbientState.isNight] (solar + light sensor, computed by [AmbientRepository]).
 */
fun resolveIsNight(mode: DayNightMode, ambient: AmbientState?): Boolean = when (mode) {
    DayNightMode.DAY -> false
    DayNightMode.NIGHT -> true
    DayNightMode.AUTO -> ambient?.isNight ?: true // dark map is the safe default for driving
}
