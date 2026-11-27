package com.driveos.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.driveos.core.designsystem.R

/**
 * Inter (SIL OFL 1.1, rsms/inter v4.0 static TTFs, license in `assets/licenses/Inter-OFL.txt`).
 * Weights 300/400/500/600/700 bundled in `res/font`.
 */
val InterFontFamily: FontFamily = FontFamily(
    Font(R.font.inter_light, FontWeight.Light),
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

/**
 * DriveOS type ramp (spec): speed `104sp` Light with `-2sp` tracking, turn distance `40sp` Regular, ETA `26sp`
 * Medium, labels `14–17sp`. Every size is multiplied by [com.driveos.core.model.ThemeSettings.fontScale]
 * (on top of the system font scale, which `sp` already applies).
 */
@Immutable
data class DriveTypography(
    /** Current speed numerals (104sp Light, -2sp). */
    val speed: TextStyle,
    /** Compact-mode speed numerals (72sp Light, -1.5sp) for 480dp-tall screens. */
    val speedCompact: TextStyle,
    /** Next-turn distance (40sp Regular). */
    val turnDistance: TextStyle,
    /** ETA minutes (26sp Medium). */
    val eta: TextStyle,
    /** Screen titles in dock destination screens (24sp SemiBold). */
    val title: TextStyle,
    /** Section headers (17sp SemiBold). */
    val heading: TextStyle,
    /** Primary labels (17sp Medium) — street names, track titles. */
    val labelLarge: TextStyle,
    /** Standard labels (15sp Regular). */
    val label: TextStyle,
    /** Small labels/units (14sp Medium) — the spec's minimum label size. */
    val labelSmall: TextStyle,
    /** Body copy for parked-only screens (16sp Regular). */
    val body: TextStyle,
    /** Status pill clock (17sp SemiBold, tabular figures). */
    val clock: TextStyle,
    /** Speed-limit sign numerals (bold, sized by the sign). */
    val signNumerals: TextStyle,
)

private val NoTrim = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both)

private fun style(
    family: FontFamily,
    size: Float,
    weight: FontWeight,
    scale: Float,
    tracking: TextUnit = 0.sp,
    lineHeightFactor: Float = 1.25f,
    features: String? = null,
) = TextStyle(
    fontFamily = family,
    fontWeight = weight,
    fontSize = (size * scale).sp,
    letterSpacing = tracking,
    lineHeight = (size * scale * lineHeightFactor).sp,
    lineHeightStyle = NoTrim,
    fontFeatureSettings = features,
)

/** Builds the ramp for a user font scale (clamped to ThemeSettings.FONT_SCALE_RANGE by the caller). */
fun driveTypography(fontScale: Float = 1f, family: FontFamily = InterFontFamily): DriveTypography {
    val s = fontScale
    return DriveTypography(
        speed = style(family, 104f, FontWeight.Light, s, tracking = (-2).sp, lineHeightFactor = 1.0f, features = "tnum"),
        speedCompact = style(family, 72f, FontWeight.Light, s, tracking = (-1.5).sp, lineHeightFactor = 1.0f, features = "tnum"),
        turnDistance = style(family, 40f, FontWeight.Normal, s, tracking = (-0.5).sp, lineHeightFactor = 1.1f, features = "tnum"),
        eta = style(family, 26f, FontWeight.Medium, s, lineHeightFactor = 1.15f, features = "tnum"),
        title = style(family, 24f, FontWeight.SemiBold, s),
        heading = style(family, 17f, FontWeight.SemiBold, s),
        labelLarge = style(family, 17f, FontWeight.Medium, s),
        label = style(family, 15f, FontWeight.Normal, s),
        labelSmall = style(family, 14f, FontWeight.Medium, s, tracking = 0.1.sp),
        body = style(family, 16f, FontWeight.Normal, s, lineHeightFactor = 1.4f),
        clock = style(family, 17f, FontWeight.SemiBold, s, features = "tnum"),
        signNumerals = style(family, 22f, FontWeight.Bold, s, tracking = (-0.5).sp, lineHeightFactor = 1.0f, features = "tnum"),
    )
}
