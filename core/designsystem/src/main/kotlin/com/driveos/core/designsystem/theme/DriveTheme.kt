package com.driveos.core.designsystem.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.driveos.core.designsystem.glass.GlassStyle
import com.driveos.core.designsystem.glass.LocalGlassStyle
import com.driveos.core.designsystem.glass.glassStyleFor
import com.driveos.core.designsystem.glass.resolveGlassTier
import com.driveos.core.model.IconPack
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.PerformanceTier
import com.driveos.core.model.ThemeSettings

/**
 * Motion tokens. [scale] = `AnimationIntensity.scale × PerformancePolicy.animationScale`; 0 disables motion
 * (every spec becomes [snap]) — used by layout transitions, the chevron heading and overspeed pulses.
 */
@Immutable
data class DriveMotion(val scale: Float) {
    val enabled: Boolean get() = scale > 0f

    fun durationMs(baseMs: Int): Int = (baseMs * scale).toInt()

    fun <T> spec(baseMs: Int = 320): FiniteAnimationSpec<T> =
        if (!enabled) snap() else tween(durationMillis = durationMs(baseMs), easing = FastOutSlowInEasing)

    companion object {
        val Standard = DriveMotion(1f)
        val Off = DriveMotion(0f)
    }
}

val LocalDriveColors = staticCompositionLocalOf { nightColors() }
val LocalDriveTypography = staticCompositionLocalOf { driveTypography() }
val LocalDriveDimens = staticCompositionLocalOf { driveDimens() }
val LocalIconPack = staticCompositionLocalOf { IconPack.LINE }
val LocalDriveMotion = staticCompositionLocalOf { DriveMotion.Standard }

/** True when Lite Mode is active (translucent fills, minimal animation, lite map renderer). */
val LocalLiteMode = staticCompositionLocalOf { false }

/** Accessors mirroring `MaterialTheme.colorScheme` style. */
object DriveTheme {
    val colors: DriveColors
        @Composable @ReadOnlyComposable get() = LocalDriveColors.current
    val typography: DriveTypography
        @Composable @ReadOnlyComposable get() = LocalDriveTypography.current
    val dimens: DriveDimens
        @Composable @ReadOnlyComposable get() = LocalDriveDimens.current
    val glass: GlassStyle
        @Composable @ReadOnlyComposable get() = LocalGlassStyle.current
    val iconPack: IconPack
        @Composable @ReadOnlyComposable get() = LocalIconPack.current
    val motion: DriveMotion
        @Composable @ReadOnlyComposable get() = LocalDriveMotion.current
    val liteMode: Boolean
        @Composable @ReadOnlyComposable get() = LocalLiteMode.current
}

/**
 * Root theme of every DriveOS surface (dashboard, Mode B presentation, previews, screenshot tests).
 *
 * @param themeSettings live-preview theme engine values (accent, font scale, icon pack, radius, animation, blur).
 * @param isNight resolved day/night (see `resolveIsNight`).
 * @param performancePolicy global budget from `PerformanceMonitor` — gates glass blur and motion.
 * @param liteMode Lite Mode (defaults to `policy.tier == LITE`; `ThemeSettings.liteModeOverride` is already folded
 *   into the policy by `PerformanceMonitor`).
 * @param sdkInt injectable for tests of the glass tier selection.
 */
@Composable
fun DriveTheme(
    themeSettings: ThemeSettings = ThemeSettings(),
    isNight: Boolean = true,
    performancePolicy: PerformancePolicy = PerformancePolicy.Full,
    liteMode: Boolean = performancePolicy.tier == PerformanceTier.LITE,
    sdkInt: Int = Build.VERSION.SDK_INT,
    content: @Composable () -> Unit,
) {
    val settings = remember(themeSettings) { themeSettings.normalized() }
    val motion = remember(settings.animationIntensity, performancePolicy.animationScale, liteMode) {
        DriveMotion(settings.animationIntensity.scale * performancePolicy.animationScale)
    }
    val targetAccent = Color(settings.accentArgb)
    val accent by animateColorAsState(targetAccent, motion.spec(240), label = "accent")
    val colors = remember(isNight, accent) { if (isNight) nightColors(accent) else dayColors(accent) }
    val typography = remember(settings.fontScale) { driveTypography(settings.fontScale) }
    val dimens = remember(settings.cornerRadiusScale) { driveDimens(settings.cornerRadiusScale) }
    val tier = resolveGlassTier(sdkInt, performancePolicy, settings.glassBlurEnabled, liteMode)
    val glass = remember(tier, colors, dimens) { glassStyleFor(tier, colors, dimens) }

    val scheme = remember(colors) {
        if (colors.isNight) {
            darkColorScheme(
                primary = colors.accent,
                onPrimary = colors.onAccent,
                secondary = colors.accent,
                background = colors.mapBackground,
                onBackground = colors.textPrimary,
                surface = Color(0xFF14171C),
                onSurface = colors.textPrimary,
                surfaceVariant = Color(0xFF1E232A),
                onSurfaceVariant = colors.textSecondary,
                outline = colors.textMuted,
                error = colors.overspeed,
            )
        } else {
            lightColorScheme(
                primary = colors.accent,
                onPrimary = colors.onAccent,
                secondary = colors.accent,
                background = Color(0xFFF6F7F9),
                onBackground = colors.textPrimary,
                surface = Color(0xFFF6F7F9),
                onSurface = colors.textPrimary,
                surfaceVariant = Color(0xFFE6E9ED),
                onSurfaceVariant = colors.textSecondary,
                outline = colors.textMuted,
                error = colors.overspeed,
            )
        }
    }
    val m3Typography = remember(typography) {
        Typography(
            titleLarge = typography.title,
            titleMedium = typography.heading,
            bodyLarge = typography.body,
            bodyMedium = typography.label,
            labelLarge = typography.labelLarge,
            labelMedium = typography.labelSmall,
        )
    }
    MaterialTheme(colorScheme = scheme, typography = m3Typography) {
        CompositionLocalProvider(
            LocalDriveColors provides colors,
            LocalDriveTypography provides typography,
            LocalDriveDimens provides dimens,
            LocalGlassStyle provides glass,
            LocalIconPack provides settings.iconPack,
            LocalDriveMotion provides motion,
            LocalLiteMode provides liteMode,
            LocalContentColor provides colors.textPrimary,
            LocalIndication provides ripple(color = colors.textPrimary),
            content = content,
        )
    }
}
