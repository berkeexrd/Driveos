package com.driveos.core.map

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.driveos.core.map.settings.MapStylePreset

/**
 * Map color tokens (ADR-009). Kept local to :core:map so the map does not depend on :core:designsystem.
 * Provides crisp dark automotive cartography, bright Google/Yandex-style daylight, and satellite-inspired fallback.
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
    val labelMajor: Color,
    val labelWater: Color,
    val labelHalo: Color,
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
            label = Color(0xFFC2D0E3),
            labelMajor = Color(0xFFF0F5FC),
            labelWater = Color(0xFF6BAEEB),
            labelHalo = Color(0xEB0A0F17),
            routeCasing = Color(0xFF0F2A66),
            chevron = Color(0xFFFFFFFF),
            chevronOutline = Color(0xCC0C0F13),
        )

        val Day = MapPalette(
            background = Color(0xFFF3F2EE),
            building = Color(0xFFDEDAD1),
            minorRoad = Color(0xFFFFFFFF),
            midRoad = Color(0xFFFFF6D1),
            majorRoad = Color(0xFFFFB84D),
            roadCasing = Color(0xFFD4C6A1),
            water = Color(0xFF9BC8F7),
            park = Color(0xFFC3E4BA),
            label = Color(0xFF334155),
            labelMajor = Color(0xFF0F172A),
            labelWater = Color(0xFF2465A3),
            labelHalo = Color(0xF0FFFFFF),
            routeCasing = Color(0xFF0F2A66),
            chevron = Color(0xFFFFFFFF),
            chevronOutline = Color(0xCC0F2A66),
        )

        val SatelliteFallback = MapPalette(
            background = Color(0xFF18241C),
            building = Color(0xFF28352C),
            minorRoad = Color(0x99FFFFFF),
            midRoad = Color(0xCCFFF6CC),
            majorRoad = Color(0xE6FFAE42),
            roadCasing = Color(0x990A1018),
            water = Color(0xFF0B2846),
            park = Color(0xFF1E3A26),
            label = Color(0xFFF1F5F9),
            labelMajor = Color(0xFFFFFFFF),
            labelWater = Color(0xFF9BD2FF),
            labelHalo = Color(0xF0050A12),
            routeCasing = Color(0xFF0F2A66),
            chevron = Color(0xFFFFFFFF),
            chevronOutline = Color(0xCC0C0F13),
        )

        fun of(isNight: Boolean, style: MapStylePreset = MapStylePreset.AUTO): MapPalette = when (style) {
            MapStylePreset.AUTO -> if (isNight) Night else Day
            MapStylePreset.BRIGHT -> Day
            MapStylePreset.DARK -> Night
            MapStylePreset.SATELLITE -> SatelliteFallback
        }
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
