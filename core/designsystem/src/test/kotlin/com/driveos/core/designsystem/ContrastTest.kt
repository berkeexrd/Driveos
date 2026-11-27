package com.driveos.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.driveos.core.designsystem.component.shortestRotationTarget
import com.driveos.core.designsystem.glass.GlassTier
import com.driveos.core.designsystem.glass.StackBlur
import com.driveos.core.designsystem.glass.resolveGlassTier
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.icon.DriveIcons
import com.driveos.core.designsystem.theme.DayTokens
import com.driveos.core.designsystem.theme.MapPalette
import com.driveos.core.designsystem.theme.NightTokens
import com.driveos.core.designsystem.theme.blendOver
import com.driveos.core.designsystem.theme.contrastRatio
import com.driveos.core.designsystem.theme.dayColors
import com.driveos.core.designsystem.theme.driveDimens
import com.driveos.core.designsystem.theme.driveTypography
import com.driveos.core.designsystem.theme.ensureContrast
import com.driveos.core.designsystem.theme.nightColors
import com.driveos.core.designsystem.theme.onColorFor
import com.driveos.core.model.IconPack
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.PerformanceTier
import com.driveos.core.model.ThemeSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ContrastTest {

    @Test
    fun nightTextTokens_meetWcagAA_overGlassAndLiteGlass() {
        val colors = nightColors()
        val translucentBg = colors.glassFill.blendOver(MapPalette.Background)
        val liteBg = colors.glassFillLite.blendOver(MapPalette.Background)

        for (bg in listOf(translucentBg, liteBg)) {
            assertThat(contrastRatio(colors.textPrimary, bg)).isAtLeast(4.5f)
            assertThat(contrastRatio(colors.textSecondary, bg)).isAtLeast(4.5f)
            assertThat(contrastRatio(colors.textMuted, bg)).isAtLeast(4.5f)
        }
    }

    @Test
    fun dayTextTokens_meetWcagAA_overGlassAndLiteGlass() {
        val colors = dayColors()
        val translucentBg = colors.glassFill.blendOver(MapPalette.Background)
        val liteBg = colors.glassFillLite.blendOver(MapPalette.Background)

        for (bg in listOf(translucentBg, liteBg)) {
            assertThat(contrastRatio(colors.textPrimary, bg)).isAtLeast(4.5f)
            assertThat(contrastRatio(colors.textSecondary, bg)).isAtLeast(4.5f)
            assertThat(contrastRatio(colors.textMuted, bg)).isAtLeast(4.5f)
        }
    }

    @Test
    fun speedLimitSign_numeralsOnWhiteDisc_highContrast() {
        val colors = nightColors()
        assertThat(contrastRatio(colors.speedSignNumerals, colors.speedSignDisc)).isAtLeast(15f)
    }

    @Test
    fun onColorFor_andEnsureContrast_pickAccessibleForeground() {
        val accents = listOf(
            Color(ThemeSettings.DEFAULT_ACCENT_ARGB),
            Color(0xFF2ED573),
            Color(0xFFFFA502),
            Color(0xFFFF4757),
            Color(0xFF9B59B6),
            Color(0xFFE0F7FA),
        )
        for (accent in accents) {
            val onAccent = onColorFor(accent)
            assertThat(contrastRatio(onAccent, accent)).isAtLeast(4.5f)

            val dayBg = DayTokens.GlassFill.blendOver(MapPalette.Background)
            val adjusted = ensureContrast(accent, dayBg, min = 3f)
            assertThat(contrastRatio(adjusted, dayBg)).isAtLeast(3f)
        }
    }

    @Test
    fun exactSpecColorTokens_matchProductSpec() {
        assertThat(MapPalette.Background).isEqualTo(Color(0xFF0C0F13))
        assertThat(MapPalette.Buildings).isEqualTo(Color(0xFF12161B))
        assertThat(MapPalette.MinorRoads).isEqualTo(Color(0xFF1A1F26))
        assertThat(MapPalette.MajorRoads).isEqualTo(Color(0xFF232933))
        assertThat(MapPalette.Water).isEqualTo(Color(0xFF0A1420))
        assertThat(MapPalette.Parks).isEqualTo(Color(0xFF0F1814))
        assertThat(MapPalette.RouteCasing).isEqualTo(Color(0xFF0F2A66))
        assertThat(MapPalette.ROUTE_STROKE_DP).isEqualTo(9f)
        assertThat(NightTokens.TextPrimary).isEqualTo(Color(0xFFF4F6F8))
        assertThat(NightTokens.TextSecondary).isEqualTo(Color(0xFFC3CAD3))
        assertThat(NightTokens.TextMuted).isEqualTo(Color(0xFF8E97A3))
    }

    @Test
    fun exactSpecTypographyAndDimens_matchProductSpec() {
        val type = driveTypography(fontScale = 1f)
        assertThat(type.speed.fontSize).isEqualTo(104.sp)
        assertThat(type.speed.letterSpacing).isEqualTo((-2).sp)
        assertThat(type.turnDistance.fontSize).isEqualTo(40.sp)
        assertThat(type.eta.fontSize).isEqualTo(26.sp)
        assertThat(type.labelSmall.fontSize.value).isAtLeast(14f)
        assertThat(type.labelLarge.fontSize.value).isAtMost(17f)

        val dimens = driveDimens(cornerRadiusScale = 1f)
        assertThat(dimens.panelRadius).isEqualTo(24.dp)
        assertThat(dimens.dockRadius).isEqualTo(28.dp)
        assertThat(dimens.buttonRadius.value).isAtLeast(18f)
        assertThat(dimens.buttonRadius.value).isAtMost(20f)
        assertThat(dimens.outerMargin).isEqualTo(24.dp)
        assertThat(dimens.dockTarget).isEqualTo(76.dp)
    }

    @Test
    fun resolveGlassTier_respectsApiLevelThermalAndOverrides() {
        assertThat(resolveGlassTier(31, PerformancePolicy.Full, userBlurEnabled = true, liteMode = false))
            .isEqualTo(GlassTier.BLUR)
        assertThat(resolveGlassTier(30, PerformancePolicy.Full, userBlurEnabled = true, liteMode = false))
            .isEqualTo(GlassTier.CACHED_BLUR)
        assertThat(resolveGlassTier(26, PerformancePolicy.Full, userBlurEnabled = true, liteMode = false))
            .isEqualTo(GlassTier.CACHED_BLUR)
        assertThat(resolveGlassTier(34, PerformancePolicy.Balanced, userBlurEnabled = true, liteMode = false))
            .isEqualTo(GlassTier.CACHED_BLUR)
        assertThat(resolveGlassTier(34, PerformancePolicy.Full, userBlurEnabled = false, liteMode = false))
            .isEqualTo(GlassTier.TRANSLUCENT)
        assertThat(resolveGlassTier(34, PerformancePolicy.Full, userBlurEnabled = true, liteMode = true))
            .isEqualTo(GlassTier.TRANSLUCENT)
        assertThat(
            resolveGlassTier(
                34,
                PerformancePolicy.forTier(PerformanceTier.LITE),
                userBlurEnabled = true,
                liteMode = false,
            ),
        ).isEqualTo(GlassTier.TRANSLUCENT)
    }

    @Test
    fun stackBlur_preservesUniformImageAndSmoothsImpulse() {
        val uniform = IntArray(16 * 16) { 0xFF336699.toInt() }
        StackBlur.blur(uniform, 16, 16, radius = 2)
        assertThat(uniform.all { it == 0xFF336699.toInt() }).isTrue()

        val impulse = IntArray(9 * 9) { 0xFF000000.toInt() }
        impulse[4 * 9 + 4] = 0xFFFFFFFF.toInt()
        StackBlur.blur(impulse, 9, 9, radius = 2)
        val centerRed = (impulse[4 * 9 + 4] ushr 16) and 0xFF
        val neighborRed = (impulse[4 * 9 + 5] ushr 16) and 0xFF
        assertThat(centerRed).isLessThan(255)
        assertThat(neighborRed).isGreaterThan(0)
    }

    @Test
    fun shortestRotationTarget_wrapsAcrossZeroDegrees() {
        assertThat(shortestRotationTarget(350f, 10f)).isWithin(0.01f).of(370f)
        assertThat(shortestRotationTarget(10f, 350f)).isWithin(0.01f).of(-10f)
        assertThat(shortestRotationTarget(90f, 90f)).isWithin(0.01f).of(90f)
    }

    @Test
    fun driveIcons_buildsEveryGlyphInEveryPack() {
        for (pack in IconPack.entries) {
            for (glyph in DriveGlyph.entries) {
                val vector = DriveIcons.vector(glyph, pack)
                assertThat(vector.viewportWidth).isEqualTo(24f)
                assertThat(vector.viewportHeight).isEqualTo(24f)
            }
            for (maneuver in ManeuverType.entries) {
                val vector = DriveIcons.maneuver(maneuver, pack)
                assertThat(vector.name).isNotEmpty()
            }
        }
    }
}
