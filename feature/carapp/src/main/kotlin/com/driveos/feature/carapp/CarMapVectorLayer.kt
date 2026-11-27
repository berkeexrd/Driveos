package com.driveos.feature.carapp

import androidx.compose.runtime.Immutable
import com.driveos.core.model.GeoPoint

/**
 * Projected vector map geometry in Car App surface screen coordinates (`px`), ready for
 * [CarMapSurfaceRenderer] to paint onto the host [android.graphics.Canvas].
 */
@Immutable
data class CarMapVectorLayer(
    val waterPolygons: List<List<Pair<Float, Float>>> = emptyList(),
    val parkPolygons: List<List<Pair<Float, Float>>> = emptyList(),
    val buildingPolygons: List<List<Pair<Float, Float>>> = emptyList(),
    val minorRoads: List<List<Pair<Float, Float>>> = emptyList(),
    val majorRoads: List<List<Pair<Float, Float>>> = emptyList(),
) {
    val isEmpty: Boolean
        get() = waterPolygons.isEmpty() &&
            parkPolygons.isEmpty() &&
            buildingPolygons.isEmpty() &&
            minorRoads.isEmpty() &&
            majorRoads.isEmpty()
}

/**
 * Optional vector tile provider bridged into `:feature:carapp` via Hilt `@BindsOptionalOf` so
 * `:feature:carapp` stays decoupled from `:core:map`.
 *
 * Returning `null` (or an empty [CarMapVectorLayer]) causes [CarMapSurfaceRenderer] to fall back
 * gracefully to its subtle dark vector grid.
 */
interface CarMapVectorProvider {
    suspend fun loadViewportVectors(
        center: GeoPoint,
        widthPx: Int,
        heightPx: Int,
        bearingDeg: Float,
    ): CarMapVectorLayer?
}
