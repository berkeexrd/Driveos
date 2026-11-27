package com.driveos.feature.carapp

import android.content.Context
import com.driveos.core.model.AmbientRepository
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.VehicleRepository
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Optional

/**
 * Hilt optional binding so app modules (`:automotive`, `:app`) can provide a real MVT-backed
 * [CarMapVectorProvider] while keeping `:feature:carapp` free of any `:core:map` dependency.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class CarAppVectorOptionalModule {
    @BindsOptionalOf
    abstract fun optionalCarMapVectorProvider(): CarMapVectorProvider
}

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
    fun carMapVectorProvider(): Optional<CarMapVectorProvider>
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
    val mapVectorProvider: CarMapVectorProvider? = null,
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
                mapVectorProvider = ep.carMapVectorProvider().orElse(null),
            )
        }
    }
}
