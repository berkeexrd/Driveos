package com.driveos.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.driveos.core.map.gl.MapLibreMapRenderer
import com.driveos.core.map.gl.MapLibreSupport
import com.driveos.core.map.lite.LiteMapRenderer
import com.driveos.core.map.settings.CameraViewPreset
import com.driveos.core.map.settings.MapDetailLevel
import com.driveos.core.map.settings.MapStylePreset
import com.driveos.core.map.tiles.LocalMapTileSource
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Route
import com.driveos.core.model.VehicleState

/** Interactive camera modes supported by both MapLibre GL and Lite Canvas renderers. */
enum class MapCameraMode {
    /** Heading-up 3D driving perspective (`tilt = 58-62°`, close navigation zoom). */
    FOLLOW_3D,

    /** North-up 2D top-down follow perspective (`tilt = 0°`). */
    FOLLOW_2D,

    /** Full-route north-up overview fitting origin, destination, and route geometry inside visible insets. */
    OVERVIEW,

    /** User has manually panned/zoomed the map; GPS updates move the vehicle puck without hijacking the camera. */
    FREE,
}

/** One-shot camera command sent from floating map controls to the active map renderer. */
@Immutable
data class MapCameraCommand(
    val id: Long,
    val action: MapCameraAction,
)

@Immutable
sealed interface MapCameraAction {
    data object ZoomIn : MapCameraAction
    data object ZoomOut : MapCameraAction
    data object Recenter : MapCameraAction
    data class FocusPoint(val point: GeoPoint, val zoom: Double = 15.5) : MapCameraAction
}

/** Normalized padding fractions `(0..0.6)` describing where HUD chrome occupies the viewport for overview bounds. */
@Immutable
data class MapSafeMargins(
    val leftFraction: Float = 0.06f,
    val topFraction: Float = 0.12f,
    val rightFraction: Float = 0.08f,
    val bottomFraction: Float = 0.14f,
)

/**
 * Everything the map renders. Public contract of :core:map consumed by :feature:dashboard.
 *
 * @property accentArgb route stroke / chevron halo accent ([com.driveos.core.model.ThemeSettings.accentArgb]).
 * @property isNight night (dark tokens) vs day style.
 * @property mapStyle selected visual style preset ([MapStylePreset.AUTO], [MapStylePreset.BRIGHT], [MapStylePreset.DARK], [MapStylePreset.SATELLITE]).
 * @property cameraViewPreset 3D driving camera closeness & pitch preset ([CameraViewPreset.CLOSE_3D], [CameraViewPreset.BALANCED_3D], [CameraViewPreset.WIDE]).
 * @property mapDetailLevel live MapLibre POI & label density ([MapDetailLevel.MINIMAL], [MapDetailLevel.STANDARD], [MapDetailLevel.DETAILED]).
 * @property show3dBuildings whether 3D building extrusions are rendered on the map.
 * @property followVehicle legacy convenience flag (derived from [cameraMode] when true).
 * @property cameraMode active camera tracking / 3D / overview / free-pan mode.
 * @property cameraCommand optional one-shot zoom/recenter/focus command with unique monotonic [MapCameraCommand.id].
 * @property droppedPin optional user long-press pin rendered with a glowing marker on the map.
 * @property safeMargins viewport safe-area fractions so overview bounds & camera anchor avoid HUD overlays.
 * @property maxFps render cap from [com.driveos.core.model.PerformancePolicy.mapMaxFps].
 * @property useLiteRenderer true for [com.driveos.core.model.PerformanceTier.LITE] (cheaper renderer).
 */
@Immutable
data class DriveMapState(
    val vehicle: VehicleState?,
    val route: Route?,
    val accentArgb: Int,
    val isNight: Boolean,
    val followVehicle: Boolean,
    val maxFps: Int,
    val useLiteRenderer: Boolean,
    val anchorXFraction: Float = 0.50f,
    val anchorYFraction: Float = MapDimens.FOLLOW_ANCHOR_Y,
    val cameraMode: MapCameraMode = if (followVehicle) MapCameraMode.FOLLOW_3D else MapCameraMode.OVERVIEW,
    val cameraCommand: MapCameraCommand? = null,
    val droppedPin: GeoPoint? = null,
    val safeMargins: MapSafeMargins = MapSafeMargins(),
    val mapStyle: MapStylePreset = MapStylePreset.AUTO,
    val cameraViewPreset: CameraViewPreset = CameraViewPreset.CLOSE_3D,
    val mapDetailLevel: MapDetailLevel = MapDetailLevel.STANDARD,
    val show3dBuildings: Boolean = true,
    val remainingRouteGeometry: List<GeoPoint>? = null,
    val alternativeRoutes: List<Route> = emptyList(),
    val nextManeuverLocation: GeoPoint? = null,
    val distanceToNextManeuverMeters: Double? = null,
    val snappedLocation: GeoPoint? = null,
    val snappedBearingDeg: Float? = null,
    val drivingSpeedKph: Float? = null,
    val routeTraveledMeters: Double? = null,
    val isOffRoute: Boolean = false,
)

/** Map background token `#0C0F13` (PRODUCT_SPEC map bg). */
internal val MapBackground = Color(0xFF0C0F13)

/**
 * Full-bleed interactive map canvas supporting both:
 * 1. MapLibre GL native 3D renderer (`style_dark.json` / `style_day.json` / `style_satellite.json` on OpenFreeMap vector tiles).
 * 2. Lite Canvas MVT renderer (used when `state.useLiteRenderer` is true, when an offline [LocalMapTileSource]
 *    is injected for tests/screenshots, or automatically when GLES 3.0 / MapLibre native init is unavailable).
 */
@Composable
fun DriveMap(
    state: DriveMapState,
    modifier: Modifier = Modifier,
    onMapReady: () -> Unit = {},
    composeCanvasModifier: Modifier = Modifier,
    onUserGesture: () -> Unit = {},
    onMapLongClick: (GeoPoint) -> Unit = {},
    onSelectAlternativeRoute: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val customTileSource = LocalMapTileSource.current
    var glFailed by remember { mutableStateOf(false) }

    val useLite = state.useLiteRenderer ||
        customTileSource != null ||
        glFailed ||
        !remember(context) { MapLibreSupport.isAvailable(context) }

    if (useLite) {
        LiteMapRenderer(
            state = state,
            modifier = modifier.then(composeCanvasModifier),
            onMapReady = onMapReady,
            onUserGesture = onUserGesture,
            onMapLongClick = onMapLongClick,
        )
    } else {
        MapLibreMapRenderer(
            state = state,
            modifier = modifier,
            onMapReady = onMapReady,
            onFallbackToLite = { glFailed = true },
            onUserGesture = onUserGesture,
            onMapLongClick = onMapLongClick,
            onSelectAlternativeRoute = onSelectAlternativeRoute,
        )
    }
}
