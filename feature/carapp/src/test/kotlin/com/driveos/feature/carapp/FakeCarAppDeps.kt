package com.driveos.feature.carapp

import com.driveos.core.model.AmbientRepository
import com.driveos.core.model.AmbientSource
import com.driveos.core.model.AmbientState
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.DeviceCapabilities
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.GeocodeResult
import com.driveos.core.model.LocationAvailability
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.QuickDestinationEta
import com.driveos.core.model.Route
import com.driveos.core.model.TemperatureSource
import com.driveos.core.model.ThermalSnapshot
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VehicleState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

internal class FakeNavigationRepository(
    initial: NavigationState = NavigationState.Idle,
) : NavigationRepository {
    val mutableState = MutableStateFlow(initial)
    override val state: StateFlow<NavigationState> = mutableState
    override val quickDestinationEtas: Flow<List<QuickDestinationEta>> = flowOf(emptyList())

    val startedDestinations = mutableListOf<Destination>()
    var stopCalls = 0

    override suspend fun search(query: String, near: GeoPoint?, limit: Int): Result<List<GeocodeResult>> =
        Result.success(emptyList())

    override suspend fun reverseGeocode(point: GeoPoint): Result<GeocodeResult?> =
        Result.success(null)

    override suspend fun startRoute(destination: Destination): Result<Route> {
        startedDestinations += destination
        val route = Route(
            geometry = listOf(GeoPoint(41.0, 29.0), destination.point),
            distanceMeters = 5_000.0,
            durationSec = 420.0,
            maneuvers = emptyList(),
        )
        mutableState.value = NavigationState.Active(
            destination = destination,
            route = route,
            nextManeuver = null,
            distanceToNextManeuverMeters = 500.0,
            remainingMeters = 5_000.0,
            etaSeconds = 420L,
            arrivalEpochMs = 1_700_000_420_000L,
        )
        return Result.success(route)
    }

    override suspend fun stop() {
        stopCalls++
        mutableState.value = NavigationState.Idle
    }
}

internal class FakeVehicleRepository(
    initial: VehicleState = VehicleState.Unknown,
    initialAvailability: LocationAvailability = LocationAvailability.AVAILABLE,
) : VehicleRepository {
    val mutableVehicle = MutableStateFlow(initial)
    val mutableAvailability = MutableStateFlow(initialAvailability)
    override val vehicleState: StateFlow<VehicleState> = mutableVehicle
    override val locationAvailability: StateFlow<LocationAvailability> = mutableAvailability
    var permissionRefreshCalls = 0
    override fun onPermissionsChanged() { permissionRefreshCalls++ }
}

internal class FakeDestinationRepository(
    home: Destination? = null,
    work: Destination? = null,
    favorites: List<Destination> = emptyList(),
    recents: List<Destination> = emptyList(),
) : DestinationRepository {
    val mutableHome = MutableStateFlow(home)
    val mutableWork = MutableStateFlow(work)
    val mutableFavorites = MutableStateFlow(favorites)
    val mutableRecents = MutableStateFlow(recents)

    override val home: Flow<Destination?> = mutableHome
    override val work: Flow<Destination?> = mutableWork
    override val favorites: Flow<List<Destination>> = mutableFavorites
    override val recents: Flow<List<Destination>> = mutableRecents

    override suspend fun save(destination: Destination) = Unit
    override suspend fun recordRecent(destination: Destination) = Unit
    override suspend fun remove(destinationId: String) = Unit
    override suspend fun all(): List<Destination> =
        listOfNotNull(mutableHome.value, mutableWork.value) + mutableFavorites.value + mutableRecents.value
    override suspend fun replaceAll(destinations: List<Destination>, merge: Boolean) = Unit
}

internal class FakePerformanceMonitor(
    policy: PerformancePolicy = PerformancePolicy.Full,
    thermal: ThermalSnapshot = ThermalSnapshot.Nominal.copy(deviceTempC = 36f),
) : PerformanceMonitor {
    override val deviceCapabilities = DeviceCapabilities(
        isLowRam = false,
        totalRamMb = 4096,
        glEsVersion = 0x00030002,
        sdkInt = 34,
        supportsRenderEffect = true,
        cpuCores = 8,
        refreshRateHz = 60f,
    )
    override val thermal: StateFlow<ThermalSnapshot> = MutableStateFlow(thermal)
    override val policy: StateFlow<PerformancePolicy> = MutableStateFlow(policy)
}

internal class FakeAmbientRepository(
    initial: AmbientState = AmbientState(
        outsideTempC = 22f,
        temperatureSource = TemperatureSource.WEATHER_SERVICE,
        isNight = true,
        sunriseEpochMs = null,
        sunsetEpochMs = null,
        lux = 10f,
        source = AmbientSource.SOLAR_CALCULATION,
    ),
) : AmbientRepository {
    override val state: StateFlow<AmbientState> = MutableStateFlow(initial)
}

internal fun createFakeDeps(
    nav: FakeNavigationRepository = FakeNavigationRepository(),
    vehicle: FakeVehicleRepository = FakeVehicleRepository(),
    destinations: FakeDestinationRepository = FakeDestinationRepository(),
    performance: FakePerformanceMonitor = FakePerformanceMonitor(),
    ambient: FakeAmbientRepository = FakeAmbientRepository(),
): CarAppDependencies = CarAppDependencies(
    navigationRepository = nav,
    vehicleRepository = vehicle,
    destinationRepository = destinations,
    performanceMonitor = performance,
    ambientRepository = ambient,
)
