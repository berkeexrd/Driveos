package com.driveos.core.vehicle.location

import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.DriveClock
import com.driveos.core.model.LocationAvailability
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.ObdRepository
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VehicleState
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * [VehicleRepository] backed by the platform [LocationManager][android.location.LocationManager] and, when an
 * ELM327 adapter is connected, OBD speed (preferred). GPS interval = [PerformanceMonitor.policy] `gpsIntervalMs`,
 * clamped to ≤ 1 s while built-in navigation is routing/active (contract; battery saver never stops guidance).
 */
@Singleton
class VehicleRepositoryImpl @Inject constructor(
    private val locationSource: PlatformLocationSource,
    private val obd: ObdRepository,
    private val performance: PerformanceMonitor,
    private val navigation: Lazy<NavigationRepository>,
    private val clock: DriveClock,
    @ApplicationScope private val scope: CoroutineScope,
) : VehicleRepository {

    private val permissionEpoch = MutableStateFlow(0)

    private sealed interface Input {
        data class Fix(val fix: LocationFix) : Input
        data class Obd(val speedKph: Int?, val elapsedMs: Long) : Input
        data object ObdGone : Input
        data object Tick : Input
    }

    private val navigating: Flow<Boolean> = flow { emitAll(navigation.get().state) }
        .map { it is NavigationState.Active || it is NavigationState.Routing }
        .onStart { emit(false) }
        .catch { emit(false) }
        .distinctUntilChanged()

    /** Effective request interval. */
    private val intervalMs: Flow<Long> = combine(performance.policy, navigating) { policy, nav ->
        val base = policy.gpsIntervalMs.coerceAtLeast(MIN_INTERVAL_MS)
        if (nav) min(base, NAV_MAX_INTERVAL_MS) else base
    }.distinctUntilChanged()

    private val fixes: Flow<Input> = permissionEpoch
        .flatMapLatest { intervalMs }
        .flatMapLatest { interval -> locationSource.fixes(interval) }
        .map { Input.Fix(it) }

    private val obdInputs: Flow<Input> = obd.connectionState
        .map { it is ObdConnectionState.Connected }
        .distinctUntilChanged()
        .flatMapLatest { connected ->
            if (connected) {
                obd.readings.map { Input.Obd(it.speedKph, clock.elapsedRealtimeMs()) }
            } else {
                flowOf(Input.ObdGone)
            }
        }

    private val ticks: Flow<Input> = flow {
        while (true) {
            delay(TICK_MS)
            emit(Input.Tick)
        }
    }

    override val vehicleState: StateFlow<VehicleState> = flow {
        val fusion = VehicleFusion()
        merge(fixes, obdInputs, ticks).collect { input ->
            when (input) {
                is Input.Fix -> if (!fusion.onFix(input.fix)) return@collect
                is Input.Obd -> fusion.onObdSpeed(input.speedKph, input.elapsedMs)
                Input.ObdGone -> fusion.clearObd()
                Input.Tick -> Unit
            }
            emit(fusion.state(clock.elapsedRealtimeMs()))
        }
    }
        .catch { emit(VehicleState.Unknown) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), VehicleState.Unknown)

    override val locationAvailability: StateFlow<LocationAvailability> = locationSource.availability

    override fun onPermissionsChanged() {
        locationSource.refreshAvailability()
        permissionEpoch.update { it + 1 }
    }

    private companion object {
        const val MIN_INTERVAL_MS = 250L
        const val NAV_MAX_INTERVAL_MS = 1_000L
        const val TICK_MS = 1_000L
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
