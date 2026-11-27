package com.driveos.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Geometry tokens (spec "Geometry & Radii"): panels `24dp`, dock `28dp`, buttons `18–20dp`, outer margins `24dp`,
 * dock targets >= `76dp`. Radii are multiplied by [com.driveos.core.model.ThemeSettings.cornerRadiusScale];
 * touch targets and margins never scale down (safety).
 */
@Immutable
data class DriveDimens(
    val panelRadius: Dp,
    val dockRadius: Dp,
    val buttonRadius: Dp,
    val chipRadius: Dp,
    val outerMargin: Dp,
    val compactOuterMargin: Dp,
    val gutter: Dp,
    val panelPadding: Dp,
    val dockTarget: Dp,
    val minTouchTarget: Dp,
    val iconSize: Dp,
    val dockIconSize: Dp,
    val hairline: Dp,
    val glassBorder: Dp,
    val glassElevation: Dp,
    val focusRingWidth: Dp,
    val focusHaloWidth: Dp,
    val infoPanelWidth: Dp,
    val ultraWideZoneMaxWidth: Dp,
    val dockMaxWidth: Dp,
    val miniPlayerWidth: Dp,
    val speedSignSize: Dp,
    val playButtonSize: Dp,
) {
    val panelShape: RoundedCornerShape get() = RoundedCornerShape(panelRadius)
    val dockShape: RoundedCornerShape get() = RoundedCornerShape(dockRadius)
    val buttonShape: RoundedCornerShape get() = RoundedCornerShape(buttonRadius)
    val chipShape: RoundedCornerShape get() = RoundedCornerShape(chipRadius)
}

/** Builds dimension tokens for a corner-radius scale (clamped by the caller to CORNER_SCALE_RANGE). */
fun driveDimens(cornerRadiusScale: Float = 1f): DriveDimens {
    val r = cornerRadiusScale
    return DriveDimens(
        panelRadius = 24.dp * r,
        dockRadius = 28.dp * r,
        buttonRadius = 19.dp * r,
        chipRadius = 20.dp * r,
        outerMargin = 24.dp,
        compactOuterMargin = 16.dp,
        gutter = 16.dp,
        panelPadding = 20.dp,
        dockTarget = 76.dp,
        minTouchTarget = 56.dp,
        iconSize = 24.dp,
        dockIconSize = 28.dp,
        hairline = 1.dp,
        glassBorder = 1.dp,
        glassElevation = 18.dp,
        focusRingWidth = 3.dp,
        focusHaloWidth = 2.dp,
        infoPanelWidth = 340.dp,
        ultraWideZoneMaxWidth = 400.dp,
        dockMaxWidth = 720.dp,
        miniPlayerWidth = 380.dp,
        speedSignSize = 64.dp,
        playButtonSize = 60.dp,
    )
}
