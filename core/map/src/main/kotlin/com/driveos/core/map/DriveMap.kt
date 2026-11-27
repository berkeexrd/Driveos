package com.driveos.core.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
)

/** Map background token `#0C0F13` (PRODUCT_SPEC map bg). */
internal val MapBackground = Color(0xFF0C0F13)

/**
 * Full-bleed map canvas.
 */
// Initial map composable placeholder.
@Composable
fun DriveMap(
    state: DriveMapState,
    modifier: Modifier = Modifier,
    onMapReady: () -> Unit = {},
) {
    Box(modifier = modifier.background(MapBackground))
}
