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
import com.driveos.core.map.tiles.LocalMapTileSource
import com.driveos.core.model.Route
import com.driveos.core.model.VehicleState

/**
 * Everything the map renders. Public contract of :core:map consumed by :feature:dashboard.
 *
 * @property accentArgb route stroke / chevron halo accent ([com.driveos.core.model.ThemeSettings.accentArgb]).
 * @property isNight night (dark tokens) vs day style.
 * @property followVehicle camera tracks the vehicle with heading-up bearing when true.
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
)

/** Map background token `#0C0F13` (PRODUCT_SPEC map bg). */
internal val MapBackground = Color(0xFF0C0F13)

/**
 * Full-bleed map canvas supporting both:
 * 1. MapLibre GL native renderer (`style_dark.json` / `style_day.json` on OpenFreeMap vector tiles).
 * 2. Lite Canvas MVT renderer (used when `state.useLiteRenderer` is true, when an offline [LocalMapTileSource]
 *    is injected for tests/screenshots, or automatically when GLES 3.0 / MapLibre native init is unavailable).
 */
@Composable
fun DriveMap(
    state: DriveMapState,
    modifier: Modifier = Modifier,
    onMapReady: () -> Unit = {},
    composeCanvasModifier: Modifier = Modifier,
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
        )
    } else {
        MapLibreMapRenderer(
            state = state,
            modifier = modifier,
            onMapReady = onMapReady,
            onFallbackToLite = { glFailed = true },
        )
    }
}
