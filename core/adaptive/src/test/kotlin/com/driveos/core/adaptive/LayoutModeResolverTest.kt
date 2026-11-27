package com.driveos.core.adaptive

import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.unit.dp
import com.driveos.core.designsystem.theme.DriveMotion
import com.driveos.core.model.LayoutMode
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class LayoutModeResolverTest {

    /**
     * Covers ALL 16 rows of the authoritative ADR-005 verification matrix verbatim.
     */
    @Test
    fun adr005VerificationMatrix_all16Rows() {
        data class Case(
            val label: String,
            val wPx: Int,
            val hPx: Int,
            val density: Float,
            val expectedMode: LayoutMode,
            val expectedComp: LayoutComposition,
            val expectedMapFraction: Float? = null,
        )

        val matrix = listOf(
            Case("800x480 mdpi", 800, 480, 1.0f, LayoutMode.COMPACT_LANDSCAPE, LayoutComposition.COMPACT),
            Case("1024x600 mdpi", 1024, 600, 1.0f, LayoutMode.COMPACT_LANDSCAPE, LayoutComposition.COMPACT),
            Case("1280x720 mdpi", 1280, 720, 1.0f, LayoutMode.STANDARD_LANDSCAPE, LayoutComposition.STANDARD),
            Case("1280x800 mdpi", 1280, 800, 1.0f, LayoutMode.STANDARD_LANDSCAPE, LayoutComposition.STANDARD),
            Case("1920x1080 hdpi", 1920, 1080, 1.5f, LayoutMode.STANDARD_LANDSCAPE, LayoutComposition.STANDARD),
            Case("1920x1080 xhdpi", 1920, 1080, 2.0f, LayoutMode.COMPACT_LANDSCAPE, LayoutComposition.COMPACT),
            Case("1920x720 mdpi", 1920, 720, 1.0f, LayoutMode.ULTRA_WIDE, LayoutComposition.ULTRA_WIDE),
            Case("1920x720 hdpi", 1920, 720, 1.5f, LayoutMode.ULTRA_WIDE, LayoutComposition.ULTRA_WIDE),
            Case("2560x720 mdpi", 2560, 720, 1.0f, LayoutMode.ULTRA_WIDE, LayoutComposition.ULTRA_WIDE),
            Case("1080x2400 2.625", 1080, 2400, 2.625f, LayoutMode.PORTRAIT, LayoutComposition.PORTRAIT, 0.58f),
            Case("1200x1920 xhdpi", 1200, 1920, 2.0f, LayoutMode.PORTRAIT, LayoutComposition.PORTRAIT, 0.58f),
            Case("2400x1080 phone landscape", 2400, 1080, 2.625f, LayoutMode.COMPACT_LANDSCAPE, LayoutComposition.COMPACT),
            Case("1024x768 mdpi", 1024, 768, 1.0f, LayoutMode.STANDARD_LANDSCAPE, LayoutComposition.STANDARD),
            Case("768x1024 mdpi", 768, 1024, 1.0f, LayoutMode.PORTRAIT, LayoutComposition.PORTRAIT, 0.58f),
            Case("1080x1080 xhdpi square compact", 1080, 1080, 2.0f, LayoutMode.SQUARE_FALLBACK, LayoutComposition.COMPACT),
            Case("1200x1100 mdpi square portrait", 1200, 1100, 1.0f, LayoutMode.SQUARE_FALLBACK, LayoutComposition.PORTRAIT, 0.5f),
        )

        assertThat(matrix).hasSize(16)
        for (c in matrix) {
            val res = LayoutModeResolver.resolvePx(c.wPx, c.hPx, c.density)
            assertWithMessage("${c.label} mode").that(res.mode).isEqualTo(c.expectedMode)
            assertWithMessage("${c.label} composition").that(res.composition).isEqualTo(c.expectedComp)
            if (c.expectedMapFraction != null) {
                assertWithMessage("${c.label} mapFraction").that(res.mapFraction).isWithin(0.001f).of(c.expectedMapFraction)
            }
        }
    }

    @Test
    fun square720x720_andUnusualRatios_resolveDeterministically() {
        val sq720 = LayoutModeResolver.resolve(720f, 720f)
        assertThat(sq720.mode).isEqualTo(LayoutMode.SQUARE_FALLBACK)
        assertThat(sq720.composition).isEqualTo(LayoutComposition.PORTRAIT)
        assertThat(sq720.mapFraction).isWithin(0.001f).of(0.5f)
        assertThat(sq720.ruleId).isEqualTo("2")

        val tallSkinny = LayoutModeResolver.resolve(360f, 1080f) // aspect 0.33
        assertThat(tallSkinny.mode).isEqualTo(LayoutMode.PORTRAIT)
        assertThat(tallSkinny.mapFraction).isAtLeast(0.55f)
        assertThat(tallSkinny.mapFraction).isAtMost(0.60f)

        val superWide = LayoutModeResolver.resolve(3000f, 700f) // aspect 4.28
        assertThat(superWide.mode).isEqualTo(LayoutMode.ULTRA_WIDE)
        assertThat(superWide.ruleId).isEqualTo("3")

        val wideShort = LayoutModeResolver.resolve(1100f, 300f) // aspect 3.67, h < 320 -> rule 4 + T1 tiny
        assertThat(wideShort.mode).isEqualTo(LayoutMode.COMPACT_LANDSCAPE)
        assertThat(wideShort.ruleId).isEqualTo("4")
        assertThat(wideShort.collapseSecondary).isTrue()
    }

    @Test
    fun boundaryValues_followT6HigherBucketRule() {
        // Exact 0.85 -> SQUARE_FALLBACK (lower bound inclusive)
        val b085 = LayoutModeResolver.resolve(850f, 1000f)
        assertThat(b085.mode).isEqualTo(LayoutMode.SQUARE_FALLBACK)
        assertThat(b085.ruleId).isEqualTo("2")

        // Exact 1.25 -> landscape (STANDARD since w >= 960 and h >= 640)
        val b125 = LayoutModeResolver.resolve(1000f, 800f)
        assertThat(b125.mode).isEqualTo(LayoutMode.STANDARD_LANDSCAPE)
        assertThat(b125.ruleId).isEqualTo("6")

        // Exact 2.2 with w=960, h=436 -> ULTRA_WIDE
        val b220 = LayoutModeResolver.resolve(1100f, 500f)
        assertThat(b220.mode).isEqualTo(LayoutMode.ULTRA_WIDE)
        assertThat(b220.ruleId).isEqualTo("3")

        // Exact w=960, h=640 (aspect 1.5) -> STANDARD_LANDSCAPE
        val bStd = LayoutModeResolver.resolve(960f, 640f)
        assertThat(bStd.mode).isEqualTo(LayoutMode.STANDARD_LANDSCAPE)
        assertThat(bStd.ruleId).isEqualTo("6")

        // Just below h=640 -> COMPACT_LANDSCAPE (rule 5)
        val belowH = LayoutModeResolver.resolve(960f, 639f)
        assertThat(belowH.mode).isEqualTo(LayoutMode.COMPACT_LANDSCAPE)
        assertThat(belowH.ruleId).isEqualTo("5")

        // Just below w=960 -> COMPACT_LANDSCAPE (rule 5)
        val belowW = LayoutModeResolver.resolve(959f, 640f)
        assertThat(belowW.mode).isEqualTo(LayoutMode.COMPACT_LANDSCAPE)
        assertThat(belowW.ruleId).isEqualTo("5")
    }

    @Test
    fun foldablePostures_tabletopBookAndDualScreen() {
        // P1: Tabletop (HALF_OPENED horizontal)
        val tabletop = LayoutModeResolver.resolve(
            widthDp = 800f,
            heightDp = 900f,
            posture = Posture.Hinge(horizontal = true, halfOpened = true, hingeStartDp = 440f, hingeEndDp = 460f),
        )
        assertThat(tabletop.mode).isEqualTo(LayoutMode.PORTRAIT)
        assertThat(tabletop.variant).isEqualTo(LayoutVariant.HINGE_SPLIT)
        assertThat(tabletop.ruleId).isEqualTo("P1")
        assertThat(tabletop.mapFraction).isWithin(0.01f).of(440f / 900f)

        // P2: Book (HALF_OPENED vertical)
        val book = LayoutModeResolver.resolve(
            widthDp = 840f,
            heightDp = 700f,
            posture = Posture.Hinge(horizontal = false, halfOpened = true, hingeStartDp = 410f, hingeEndDp = 430f),
        )
        assertThat(book.mode).isEqualTo(LayoutMode.ULTRA_WIDE)
        assertThat(book.variant).isEqualTo(LayoutVariant.TWO_PANE)
        assertThat(book.ruleId).isEqualTo("P2")

        // P3: Dual-screen FLAT + isSeparating
        val dualHorizontal = LayoutModeResolver.resolve(
            widthDp = 800f,
            heightDp = 900f,
            posture = Posture.Hinge(horizontal = true, halfOpened = false, hingeStartDp = 450f, hingeEndDp = 470f),
        )
        assertThat(dualHorizontal.mode).isEqualTo(LayoutMode.PORTRAIT)
        assertThat(dualHorizontal.variant).isEqualTo(LayoutVariant.HINGE_SPLIT)
        assertThat(dualHorizontal.ruleId).isEqualTo("P3")

        val dualVertical = LayoutModeResolver.resolve(
            widthDp = 1200f,
            heightDp = 800f,
            posture = Posture.Hinge(horizontal = false, halfOpened = false, hingeStartDp = 590f, hingeEndDp = 610f),
        )
        assertThat(dualVertical.mode).isEqualTo(LayoutMode.ULTRA_WIDE)
        assertThat(dualVertical.variant).isEqualTo(LayoutVariant.TWO_PANE)
        assertThat(dualVertical.ruleId).isEqualTo("P3")
    }

    @Test
    fun tieBreaks_tinyWindowSplitScreenAndInsetsIndependence() {
        // T1: Tiny window keeps selected mode but collapses secondary
        val tinyPortrait = LayoutModeResolver.resolve(260f, 500f)
        assertThat(tinyPortrait.mode).isEqualTo(LayoutMode.PORTRAIT)
        assertThat(tinyPortrait.collapseSecondary).isTrue()

        // T2: 50/50 split of 1280x720 -> 640x720 (aspect 0.89) -> SQUARE_FALLBACK portrait
        val splitHalf = LayoutModeResolver.resolve(640f, 720f)
        assertThat(splitHalf.mode).isEqualTo(LayoutMode.SQUARE_FALLBACK)
        assertThat(splitHalf.composition).isEqualTo(LayoutComposition.PORTRAIT)
        assertThat(splitHalf.mapFraction).isWithin(0.001f).of(0.5f)

        // T3: Insets never change layout mode; only pad content
        val noInsets = AdaptiveLayoutInfo.forSize(1280f, 720f, safeInsets = SafeInsets.Zero)
        val largeInsets = AdaptiveLayoutInfo.forSize(
            1280f,
            720f,
            safeInsets = SafeInsets(start = 48.dp, top = 36.dp, end = 48.dp, bottom = 56.dp, roundedCorner = 12.dp),
        )
        assertThat(largeInsets.mode).isEqualTo(noInsets.mode)
        assertThat(largeInsets.widthSizeClass).isEqualTo(WindowWidthSizeClass.Expanded)
        assertThat(largeInsets.heightSizeClass).isEqualTo(WindowHeightSizeClass.Medium)

        val padded = largeInsets.safeInsets.contentPadding(margin = 24.dp)
        assertThat(padded.start).isEqualTo(60.dp)
        assertThat(padded.top).isEqualTo(48.dp)
        assertThat(padded.bottom).isEqualTo(68.dp)
    }

    @Test
    fun adaptiveAnimationSpec_respectsMotionIntensity() {
        val off = adaptiveAnimationSpec<Int>(DriveMotion.Off)
        val std = adaptiveAnimationSpec<Int>(DriveMotion.Standard)
        assertThat(off).isNotNull()
        assertThat(std).isNotNull()
        assertThat(DriveMotion.Off.enabled).isFalse()
        assertThat(DriveMotion.Standard.durationMs(320)).isEqualTo(320)
        assertThat(DriveMotion(0.5f).durationMs(320)).isEqualTo(160)
    }
}
