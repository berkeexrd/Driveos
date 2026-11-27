package com.driveos.app.di

import com.driveos.core.map.lite.MvtViewportProjector
import com.driveos.core.model.GeoPoint
import com.driveos.feature.carapp.CarMapVectorLayer
import com.driveos.feature.carapp.CarMapVectorProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/** Bridges `:core:map`'s [MvtViewportProjector] into `:feature:carapp`'s [CarMapVectorProvider] for Mode D. */
@Singleton
class AppMvtCarMapVectorProvider @Inject constructor(
    private val projector: MvtViewportProjector,
) : CarMapVectorProvider {
    override suspend fun loadViewportVectors(
        center: GeoPoint,
        widthPx: Int,
        heightPx: Int,
        bearingDeg: Float,
    ): CarMapVectorLayer? = projector.projectViewport(center, widthPx, heightPx, bearingDeg)?.let { v ->
        CarMapVectorLayer(
            waterPolygons = v.waterPolygons,
            parkPolygons = v.parkPolygons,
            buildingPolygons = v.buildingPolygons,
            minorRoads = v.minorRoads,
            majorRoads = v.majorRoads,
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AppCarMapModule {
    @Binds
    @Singleton
    abstract fun bindCarMapVectorProvider(impl: AppMvtCarMapVectorProvider): CarMapVectorProvider
}
