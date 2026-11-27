package com.driveos.core.map

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Map color tokens (ADR-009). Kept local to :core:map so the map does not depend on :core:designsystem.
 * Night values are the exact PRODUCT_SPEC map tokens; day values are DriveOS-chosen light equivalents.
 */
@Immutable
internal data class MapPalette(
    val background: Color,
    val building: Color,
    val minorRoad: Color,
    val majorRoad: Color,
    val water: Color,
    val park: Color,
    val label: Color,
    val routeCasing: Color,
    val chevron: Color,
    val chevronOutline: Color,
) {
    companion object {
        val Night = MapPalette(
            background = Color(0xFF0C0F13),
            building = Color(0xFF12161B),
            minorRoad = Color(0xFF1A1F26),
            majorRoad = Color(0xFF232933),
            water = Color(0xFF0A1420),
            park = Color(0xFF0F1814),
            label = Color(0xFF8E97A3),
            routeCasing = Color(0xFF0F2A66),
            chevron = Color(0xFFFFFFFF),
            chevronOutline = Color(0x990C0F13),
        )

        val Day = MapPalette(
            background = Color(0xFFEEF0F3),
            building = Color(0xFFDCE0E6),
            minorRoad = Color(0xFFFFFFFF),
            majorRoad = Color(0xFFFBE3A6),
            water = Color(0xFFB7D0EA),
            park = Color(0xFFD4E6D1),
            label = Color(0xFF5B6573),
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
