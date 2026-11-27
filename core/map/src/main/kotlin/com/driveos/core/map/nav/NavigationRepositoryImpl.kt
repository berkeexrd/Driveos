package com.driveos.core.map.nav

import com.driveos.core.map.geo.GeoMath
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.GeocodeResult
import com.driveos.core.model.LocationAvailability
import com.driveos.core.model.NavigationError
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.QuickDestinationEta
import com.driveos.core.model.Route
import com.driveos.core.model.VehicleRepository
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Built-in navigation engine (ADR-010, COMPLIANCE §3):
 * - Forward/reverse geocoding via [NominatimClient] (submit-only, 1 req/s, cached).
 * - Routing via [RoutingClient] (FOSSGIS OSRM default / Valhalla alternate).
 * - Live guidance progress from [VehicleRepository.vehicleState] via [RouteProgressTracker]:
 *   remaining distance, next maneuver, ETA, arrival detection, and off-route rerouting (≥ 60 m, ≤ 1 / 20 s).
 * - Home/Work quick destination ETAs from [DestinationRepository], throttled to ≤ 1 refresh / 2 min.
 */
@Singleton
class NavigationRepositoryImpl @Inject constructor(
    private val vehicleRepository: VehicleRepository,
    private val destinationRepository: DestinationRepository,
    private val nominatim: NominatimClient,
    private val routing: RoutingClient,
    private val clock: DriveClock,
    @ApplicationScope private val scope: CoroutineScope,
    @Dispatcher(DriveDispatchers.IO) private val io: CoroutineDispatcher,
) : NavigationRepository {

    private val _state = MutableStateFlow<NavigationState>(NavigationState.Idle)
    override val state: StateFlow<NavigationState> = _state.asStateFlow()

    private val routeMutex = Mutex()
    private var guidanceJob: Job? = null

    private val quickTargets: Flow<List<Destination>> = combine(
        destinationRepository.home,
        destinationRepository.work,
    ) { home, work -> listOfNotNull(home, work) }.distinctUntilChanged()

    private val quickTicker: Flow<Long> = flow {
        while (true) {
            emit(clock.elapsedRealtimeMs())
            delay(QUICK_ETA_POLL_MS)
        }
    }

    override val quickDestinationEtas: Flow<List<QuickDestinationEta>> = run {
        var lastRefreshMs = Long.MIN_VALUE
        var lastOrigin: GeoPoint? = null
        var lastTargetIds: List<String> = emptyList()
        var cachedEtas: List<QuickDestinationEta> = emptyList()

        combine(
            quickTargets,
            vehicleRepository.vehicleState.map { it.location }.distinctUntilChanged(),
            quickTicker,
        ) { targets, origin, nowElapsed ->
            Triple(targets, origin, nowElapsed)
        }
            .map { (targets, origin, nowElapsed) ->
                if (targets.isEmpty()) {
                    cachedEtas = emptyList()
                    lastTargetIds = emptyList()
                    return@map emptyList()
                }
                if (origin == null) {
                    return@map targets.map { QuickDestinationEta(it, etaMinutes = null, distanceMeters = null) }
                }
                val targetIds = targets.map { it.id }
                val targetsChanged = targetIds != lastTargetIds
                val elapsedOk = lastRefreshMs == Long.MIN_VALUE || nowElapsed - lastRefreshMs >= QUICK_ETA_INTERVAL_MS
                val movedFar = lastOrigin?.let { GeoMath.haversineMeters(it, origin) >= QUICK_ETA_MOVE_M } ?: true

                if (targetsChanged || (elapsedOk && movedFar) || cachedEtas.isEmpty()) {
                    val computed = targets.map { dest ->
                        val res = routing.computeRoute(origin, dest.point).getOrNull()
                        if (res != null) {
                            QuickDestinationEta(
                                destination = dest,
                                etaMinutes = ceil(res.durationSec / 60.0).toInt().coerceAtLeast(1),
                                distanceMeters = res.distanceMeters,
                            )
                        } else {
                            QuickDestinationEta(dest, etaMinutes = null, distanceMeters = null)
                        }
                    }
                    cachedEtas = computed
                    lastRefreshMs = nowElapsed
                    lastOrigin = origin
                    lastTargetIds = targetIds
                }
                cachedEtas
            }
            .catch { emit(emptyList()) }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    override suspend fun search(query: String, near: GeoPoint?, limit: Int): Result<List<GeocodeResult>> =
        nominatim.search(query, near ?: vehicleRepository.vehicleState.value.location, limit)

    override suspend fun reverseGeocode(point: GeoPoint): Result<GeocodeResult?> =
        nominatim.reverse(point)

    override suspend fun startRoute(destination: Destination): Result<Route> = withContext(io) {
        routeMutex.withLock {
            guidanceJob?.cancel()
            guidanceJob = null

            val origin = vehicleRepository.vehicleState.value.location
            if (origin == null) {
                val err = if (vehicleRepository.locationAvailability.value == LocationAvailability.PERMISSION_DENIED) {
                    NavigationError.PERMISSION_DENIED
                } else {
                    NavigationError.NO_LOCATION
                }
                _state.value = NavigationState.Error(destination, err, "Current location unavailable")
                return@withContext Result.failure(IllegalStateException("Current location unavailable"))
            }

            _state.value = NavigationState.Routing(destination)
            val routeResult = routing.computeRoute(origin, destination.point)
            val route = routeResult.getOrElse { ex ->
                val errorKind = classifyError(ex)
                _state.value = NavigationState.Error(destination, errorKind, ex.message)
                return@withContext Result.failure(ex)
            }

            runCatching { destinationRepository.recordRecent(destination) }
            val tracker = RouteProgressTracker(route)
            val initialProgress = tracker.evaluate(origin, clock.nowEpochMs())
            _state.value = if (initialProgress.isArrived) {
                NavigationState.Arrived(destination)
            } else {
                initialProgress.toActiveState(destination, route)
            }
            if (!initialProgress.isArrived) {
                guidanceJob = scope.launch(io) { trackGuidance(destination, route, tracker) }
            }
            Result.success(route)
        }
    }

    override suspend fun stop() = withContext(io) {
        routeMutex.withLock {
            guidanceJob?.cancel()
            guidanceJob = null
            _state.value = NavigationState.Idle
        }
    }

    private suspend fun trackGuidance(
        destination: Destination,
        initialRoute: Route,
        initialTracker: RouteProgressTracker,
    ) {
        var currentRoute = initialRoute
        var tracker = initialTracker
        var lastRerouteElapsedMs = Long.MIN_VALUE

        try {
            vehicleRepository.vehicleState
                .map { it.location }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { loc ->
                    val progress = tracker.evaluate(loc, clock.nowEpochMs())
                    if (progress.isArrived) {
                        _state.value = NavigationState.Arrived(destination)
                        return@collect
                    }
                    _state.value = progress.toActiveState(destination, currentRoute)

                    if (progress.isOffRoute) {
                        val nowElapsed = clock.elapsedRealtimeMs()
                        val canReroute = lastRerouteElapsedMs == Long.MIN_VALUE ||
                            nowElapsed - lastRerouteElapsedMs >= REROUTE_MIN_INTERVAL_MS
                        if (canReroute) {
                            lastRerouteElapsedMs = nowElapsed
                            val rerouted = routing.computeRoute(loc, destination.point).getOrNull()
                            if (rerouted != null) {
                                currentRoute = rerouted
                                tracker = RouteProgressTracker(rerouted)
                                val updated = tracker.evaluate(loc, clock.nowEpochMs())
                                _state.value = if (updated.isArrived) {
                                    NavigationState.Arrived(destination)
                                } else {
                                    updated.toActiveState(destination, rerouted)
                                }
                            }
                        }
                    }
                }
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    private fun RouteProgress.toActiveState(destination: Destination, route: Route): NavigationState.Active =
        NavigationState.Active(
            destination = destination,
            route = route,
            nextManeuver = nextManeuver,
            distanceToNextManeuverMeters = distanceToNextManeuverMeters,
            remainingMeters = remainingMeters,
            etaSeconds = etaSeconds,
            arrivalEpochMs = arrivalEpochMs,
            isOffRoute = isOffRoute,
        )

    private fun classifyError(ex: Throwable): NavigationError {
        val msg = ex.message.orEmpty()
        return when {
            msg.contains("NoRoute", ignoreCase = true) || msg.contains("no routes", ignoreCase = true) ->
                NavigationError.NO_ROUTE
            msg.contains("HTTP 5", ignoreCase = true) || msg.contains("HTTP 429", ignoreCase = true) ->
                NavigationError.SERVICE_UNAVAILABLE
            ex is IOException -> NavigationError.NETWORK
            else -> NavigationError.UNKNOWN
        }
    }

    private companion object {
        /** COMPLIANCE §3: off-route reroute ≤ 1 per 20 s. */
        const val REROUTE_MIN_INTERVAL_MS = 20_000L
        /** Quick destination ETAs refreshed at most every 2 minutes. */
        const val QUICK_ETA_INTERVAL_MS = 120_000L
        const val QUICK_ETA_POLL_MS = 30_000L
        const val QUICK_ETA_MOVE_M = 500.0
    }
}
