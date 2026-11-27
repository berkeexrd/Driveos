package com.driveos.feature.carapp

import android.content.Context
import com.driveos.core.model.AmbientRepository
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.VehicleRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Hilt entry point used by [DriveOsCarAppService] / [DriveOsCarSession] because `CarAppService`
 * and `Session` are instantiated by the Car App Library framework rather than Hilt constructors.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DriveOsCarAppEntryPoint {
    fun navigationRepository(): NavigationRepository
    fun vehicleRepository(): VehicleRepository
    fun destinationRepository(): DestinationRepository
    fun performanceMonitor(): PerformanceMonitor
    fun ambientRepository(): AmbientRepository
}

/**
 * Plain dependency bundle passed into [DriveOsCarSession] and Car App screens.
 * Separates Hilt lookup ([from]) from screen logic so unit tests can inject fakes directly.
 */
data class CarAppDependencies(
    val navigationRepository: NavigationRepository,
    val vehicleRepository: VehicleRepository,
    val destinationRepository: DestinationRepository,
    val performanceMonitor: PerformanceMonitor,
    val ambientRepository: AmbientRepository,
) {
    companion object {
        fun from(context: Context): CarAppDependencies {
            val ep = EntryPointAccessors.fromApplication(
                context.applicationContext,
                DriveOsCarAppEntryPoint::class.java,
            )
            return CarAppDependencies(
                navigationRepository = ep.navigationRepository(),
                vehicleRepository = ep.vehicleRepository(),
                destinationRepository = ep.destinationRepository(),
                performanceMonitor = ep.performanceMonitor(),
                ambientRepository = ep.ambientRepository(),
            )
        }
    }
}
