package com.driveos.core.map

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Map color tokens (ADR-009). Kept local to :core:map so the map does not depend on :core:designsystem.
 * Provides crisp dark automotive cartography and daylight equivalents with road casings for depth.
 */
@Immutable
internal data class MapPalette(
    val background: Color,
    val building: Color,
    val minorRoad: Color,
    val midRoad: Color,
    val majorRoad: Color,
    val roadCasing: Color,
    val water: Color,
    val park: Color,
    val label: Color,
    val routeCasing: Color,
    val chevron: Color,
    val chevronOutline: Color,
) {
    companion object {
        val Night = MapPalette(
            background = Color(0xFF0E141D),
            building = Color(0xFF18212E),
            minorRoad = Color(0xFF232F40),
            midRoad = Color(0xFF33445C),
            majorRoad = Color(0xFF4C6B96),
            roadCasing = Color(0xFF101824),
            water = Color(0xFF0A223D),
            park = Color(0xFF122B20),
            label = Color(0xFF9EB0C5),
            routeCasing = Color(0xFF0F2A66),
            chevron = Color(0xFFFFFFFF),
            chevronOutline = Color(0xCC0C0F13),
        )

        val Day = MapPalette(
            background = Color(0xFFEDF1F6),
            building = Color(0xFFD5DFEC),
            minorRoad = Color(0xFFFFFFFF),
            midRoad = Color(0xFFFFFFFF),
            majorRoad = Color(0xFFF6C66A),
            roadCasing = Color(0xFFCBD5E1),
            water = Color(0xFF9AC7EC),
            park = Color(0xFFC2E3C5),
            label = Color(0xFF475569),
            routeCasing = Color(0xFF0F2A66),
            chevron = Color(0xFFFFFFFF),
            chevronOutline = Color(0xCC0F2A66),
        )

        fun of(isNight: Boolean): MapPalette = if (isNight) Night else Day
    }
}

/** Shared map dimensions (dp at zoom 16) for both renderers. */
internal object MapDimens {
    const val ROUTE_LINE_DP = 9f
    const val ROUTE_CASING_DP = 13f
    const val FOLLOW_ZOOM = 16.0
    const val CAMERA_ANIMATION_MS = 900
    const val HEADING_ANIMATION_MS = 450

    /** Vertical anchor of the vehicle in follow (heading-up) mode: more road ahead than behind. */
    const val FOLLOW_ANCHOR_Y = 0.68f

    const val ATTRIBUTION = "© OpenFreeMap © OpenMapTiles © OpenStreetMap contributors"
}
