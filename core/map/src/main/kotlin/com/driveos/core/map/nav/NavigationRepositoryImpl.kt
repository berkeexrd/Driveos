package com.driveos.core.map.nav

import com.driveos.core.map.geo.GeoMath
import com.driveos.core.map.settings.MapServiceSettings
import com.driveos.core.map.voice.NavVoiceController
import com.driveos.core.map.voice.NavigationAnnouncement
import com.driveos.core.map.voice.NavigationAnnouncementPlanner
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
import java.util.Locale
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Built-in navigation engine (ADR-010, COMPLIANCE §3):
 * - Forward/reverse geocoding via [NominatimClient] (submit-only, 1 req/s, cached).
 * - Multi-route routing via [RoutingClient] (FOSSGIS OSRM default with alternatives / Valhalla alternate).
 * - Live road-snapped guidance progress from [VehicleRepository.vehicleState] via [RouteProgressTracker]:
 *   remaining distance, trimmed remaining polyline, next & following maneuvers ("Then..."), ETA, arrival detection,
 *   and off-route rerouting (≥ 60 m, ≤ 1 / 20 s).
 * - Live Neural AI turn-by-turn voice announcements via [NavigationAnnouncementPlanner] + [NavVoiceController].
 * - Interactive Route Simulation mode ([startSimulatedDrive]) for full live driving & voice testing indoors.
 * - Home/Work quick destination ETAs from [DestinationRepository], throttled to ≤ 1 refresh / 2 min.
 */
@Singleton
class NavigationRepositoryImpl @Inject constructor(
    private val vehicleRepository: VehicleRepository,
    private val destinationRepository: DestinationRepository,
    private val nominatim: NominatimClient,
    private val routing: RoutingClient,
    private val voiceController: NavVoiceController,
    private val mapServiceSettings: MapServiceSettings,
    private val clock: DriveClock,
    @ApplicationScope private val scope: CoroutineScope,
    @Dispatcher(DriveDispatchers.IO) private val io: CoroutineDispatcher,
) : NavigationRepository {

    private val _state = MutableStateFlow<NavigationState>(NavigationState.Idle)
    override val state: StateFlow<NavigationState> = _state.asStateFlow()

    private val routeMutex = Mutex()
    private val announcementPlanner = NavigationAnnouncementPlanner()
    private var guidanceJob: Job? = null
    private var voiceJob: Job? = null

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
            cancelActiveGuidanceLocked()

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
            val routes = routing.computeRoutes(origin, destination.point).getOrElse { ex ->
                val errorKind = classifyError(ex)
                _state.value = NavigationState.Error(destination, errorKind, ex.message)
                return@withContext Result.failure(ex)
            }
            val primary = routes.first()
            val alternatives = routes.drop(1)

            runCatching { destinationRepository.recordRecent(destination) }
            val tracker = RouteProgressTracker(primary)
            val initialProgress = tracker.evaluate(origin, clock.nowEpochMs())
            val isTr = isTurkishLocale()
            if (initialProgress.isArrived) {
                _state.value = NavigationState.Arrived(destination)
                announcementPlanner.onArrived(destination.label, isTr)?.let { speakAsync(it) }
            } else {
                val active = initialProgress.toActiveState(
                    destination = destination,
                    route = primary,
                    alternatives = alternatives,
                    isSimulated = false,
                    simulatedSpeedKph = null,
                )
                _state.value = active
                announcementPlanner.onRouteStarted(isTr, mapServiceSettings.endpoints.value.voiceDetailLevel)
                    ?.let { speakAsync(it) }
                guidanceJob = scope.launch(io) {
                    trackGuidance(destination, primary, alternatives, tracker)
                }
            }
            Result.success(primary)
        }
    }

    override suspend fun startSimulatedDrive(destination: Destination): Result<Route> = withContext(io) {
        routeMutex.withLock {
            cancelActiveGuidanceLocked()

            val liveLoc = vehicleRepository.vehicleState.value.location
            val origin = when {
                liveLoc != null && GeoMath.haversineMeters(liveLoc, destination.point) > 120.0 -> liveLoc
                GeoMath.haversineMeters(SIM_DEFAULT_ORIGIN, destination.point) > 150.0 -> SIM_DEFAULT_ORIGIN
                else -> SIM_FALLBACK_ORIGIN
            }

            _state.value = NavigationState.Routing(destination)
            val routes = routing.computeRoutes(origin, destination.point).getOrElse { ex ->
                val errorKind = classifyError(ex)
                _state.value = NavigationState.Error(destination, errorKind, ex.message)
                return@withContext Result.failure(ex)
            }
            val primary = routes.first()
            val alternatives = routes.drop(1)

            runCatching { destinationRepository.recordRecent(destination) }
            val tracker = RouteProgressTracker(primary)
            val initialProgress = tracker.evaluateAtDistance(0.0, clock.nowEpochMs())
            val isTr = isTurkishLocale()
            val active = initialProgress.toActiveState(
                destination = destination,
                route = primary,
                alternatives = alternatives,
                isSimulated = true,
                simulatedSpeedKph = SIM_CRUISE_KPH,
            )
            _state.value = active
            announcementPlanner.onRouteStarted(isTr, mapServiceSettings.endpoints.value.voiceDetailLevel)
                ?.let { speakAsync(it) }
            guidanceJob = scope.launch(io) {
                runSimulatedDrive(destination, primary, alternatives, tracker)
            }
            Result.success(primary)
        }
    }

    override suspend fun selectAlternativeRoute(index: Int): Boolean = withContext(io) {
        routeMutex.withLock {
            val current = _state.value as? NavigationState.Active ?: return@withContext false
            val chosen = current.alternativeRoutes.getOrNull(index) ?: return@withContext false
            val remainingAlternatives = buildList {
                add(current.route)
                current.alternativeRoutes.forEachIndexed { idx, r ->
                    if (idx != index) add(r)
                }
            }
            guidanceJob?.cancel()
            guidanceJob = null
            announcementPlanner.reset()

            val tracker = RouteProgressTracker(chosen)
            val anchor = current.snappedLocation
                ?: vehicleRepository.vehicleState.value.location
                ?: chosen.geometry.firstOrNull()
                ?: return@withContext false
            val progress = tracker.evaluate(anchor, clock.nowEpochMs())
            _state.value = progress.toActiveState(
                destination = current.destination,
                route = chosen,
                alternatives = remainingAlternatives,
                isSimulated = current.isSimulated,
                simulatedSpeedKph = if (current.isSimulated) (current.simulatedSpeedKph ?: SIM_CRUISE_KPH) else null,
            )
            guidanceJob = if (current.isSimulated) {
                scope.launch(io) {
                    runSimulatedDrive(
                        destination = current.destination,
                        route = chosen,
                        alternatives = remainingAlternatives,
                        tracker = tracker,
                        initialTraveledMeters = progress.traveledMeters,
                    )
                }
            } else {
                scope.launch(io) {
                    trackGuidance(current.destination, chosen, remainingAlternatives, tracker)
                }
            }
            true
        }
    }

    override suspend fun stop() = withContext(io) {
        routeMutex.withLock {
            cancelActiveGuidanceLocked()
            _state.value = NavigationState.Idle
        }
    }

    private fun cancelActiveGuidanceLocked() {
        guidanceJob?.cancel()
        guidanceJob = null
        voiceJob?.cancel()
        voiceJob = null
        voiceController.stop()
        announcementPlanner.reset()
    }

    private fun speakAsync(announcement: NavigationAnnouncement) {
        voiceJob?.cancel()
        voiceJob = scope.launch(io) {
            runCatching { voiceController.announce(announcement) }
        }
    }

    private suspend fun trackGuidance(
        destination: Destination,
        initialRoute: Route,
        initialAlternatives: List<Route>,
        initialTracker: RouteProgressTracker,
    ) {
        var currentRoute = initialRoute
        var currentAlternatives = initialAlternatives
        var tracker = initialTracker
        var lastRerouteElapsedMs = Long.MIN_VALUE

        try {
            vehicleRepository.vehicleState
                .map { it.location }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { loc ->
                    val isTr = isTurkishLocale()
                    val progress = tracker.evaluate(loc, clock.nowEpochMs())
                    if (progress.isArrived) {
                        _state.value = NavigationState.Arrived(destination)
                        announcementPlanner.onArrived(destination.label, isTr)?.let { speakAsync(it) }
                        return@collect
                    }
                    val active = progress.toActiveState(
                        destination = destination,
                        route = currentRoute,
                        alternatives = currentAlternatives,
                        isSimulated = false,
                        simulatedSpeedKph = null,
                    )
                    _state.value = active

                    if (progress.isOffRoute) {
                        val nowElapsed = clock.elapsedRealtimeMs()
                        announcementPlanner.onOffRoute(nowElapsed, isTr)?.let { speakAsync(it) }
                        val canReroute = lastRerouteElapsedMs == Long.MIN_VALUE ||
                            nowElapsed - lastRerouteElapsedMs >= REROUTE_MIN_INTERVAL_MS
                        if (canReroute) {
                            lastRerouteElapsedMs = nowElapsed
                            val reroutedList = routing.computeRoutes(loc, destination.point).getOrNull()
                            if (!reroutedList.isNullOrEmpty()) {
                                currentRoute = reroutedList.first()
                                currentAlternatives = reroutedList.drop(1)
                                tracker = RouteProgressTracker(currentRoute)
                                announcementPlanner.reset()
                                val updated = tracker.evaluate(loc, clock.nowEpochMs())
                                _state.value = if (updated.isArrived) {
                                    announcementPlanner.onArrived(destination.label, isTr)?.let { speakAsync(it) }
                                    NavigationState.Arrived(destination)
                                } else {
                                    updated.toActiveState(
                                        destination = destination,
                                        route = currentRoute,
                                        alternatives = currentAlternatives,
                                        isSimulated = false,
                                        simulatedSpeedKph = null,
                                    )
                                }
                            }
                        }
                    } else {
                        announcementPlanner.onProgress(
                            active = active,
                            isTurkish = isTr,
                            detail = mapServiceSettings.endpoints.value.voiceDetailLevel,
                        )?.let { speakAsync(it) }
                    }
                }
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    private suspend fun runSimulatedDrive(
        destination: Destination,
        route: Route,
        alternatives: List<Route>,
        tracker: RouteProgressTracker,
        initialTraveledMeters: Double = 0.0,
    ) {
        var traveled = initialTraveledMeters
        var speedKph = SIM_CRUISE_KPH
        val totalLen = tracker.totalLengthMeters
        var lastElapsedMs = clock.elapsedRealtimeMs()
        try {
            while (scope.isActive) {
                delay(SIM_TICK_MS)
                val nowElapsedMs = clock.elapsedRealtimeMs()
                val dtSec = ((nowElapsedMs - lastElapsedMs) / 1_000.0).coerceIn(0.05, 0.50)
                lastElapsedMs = nowElapsedMs

                val progress = tracker.evaluateAtDistance(traveled, clock.nowEpochMs())
                val isTr = isTurkishLocale()

                // Realistic automotive speed profile: faster on long straights, smoothly slowing before turns.
                val distTurn = progress.distanceToNextManeuverMeters ?: 300.0
                val targetSpeedKph = when {
                    progress.remainingMeters <= 100.0 -> 24f
                    distTurn <= 90.0 -> 28f
                    distTurn <= 220.0 -> 46f
                    distTurn >= 600.0 -> 78f
                    else -> SIM_CRUISE_KPH
                }
                speedKph += (targetSpeedKph - speedKph) * 0.25f
                traveled = (traveled + (speedKph / 3.6) * dtSec).coerceAtMost(totalLen)

                if (progress.isArrived || traveled >= totalLen - RouteProgressTracker.ARRIVAL_METERS) {
                    _state.value = NavigationState.Arrived(destination)
                    announcementPlanner.onArrived(destination.label, isTr)?.let { speakAsync(it) }
                    return
                }

                val active = progress.toActiveState(
                    destination = destination,
                    route = route,
                    alternatives = alternatives,
                    isSimulated = true,
                    simulatedSpeedKph = kotlin.math.round(speedKph),
                )
                _state.value = active
                announcementPlanner.onProgress(
                    active = active,
                    isTurkish = isTr,
                    detail = mapServiceSettings.endpoints.value.voiceDetailLevel,
                )?.let { speakAsync(it) }
            }
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    private fun RouteProgress.toActiveState(
        destination: Destination,
        route: Route,
        alternatives: List<Route>,
        isSimulated: Boolean,
        simulatedSpeedKph: Float?,
        bearingOverride: Float? = null,
    ): NavigationState.Active = NavigationState.Active(
        destination = destination,
        route = route,
        nextManeuver = nextManeuver,
        distanceToNextManeuverMeters = distanceToNextManeuverMeters,
        remainingMeters = remainingMeters,
        etaSeconds = etaSeconds,
        arrivalEpochMs = arrivalEpochMs,
        isOffRoute = isOffRoute,
        followingManeuver = followingManeuver,
        distanceToFollowingManeuverMeters = distanceToFollowingManeuverMeters,
        snappedLocation = snappedPoint,
        snappedBearingDeg = bearingOverride ?: snappedBearingDeg,
        remainingGeometry = remainingGeometry,
        alternativeRoutes = alternatives,
        nextManeuverIndex = nextManeuverIndex,
        isSimulated = isSimulated,
        simulatedSpeedKph = simulatedSpeedKph,
        traveledMeters = traveledMeters,
    )

    private fun isTurkishLocale(): Boolean = Locale.getDefault().language.equals("tr", ignoreCase = true)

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
        const val SIM_TICK_MS = 250L
        const val SIM_CRUISE_KPH = 56f
        val SIM_DEFAULT_ORIGIN = GeoPoint(41.0225, 28.9756) // Karaköy
        val SIM_FALLBACK_ORIGIN = GeoPoint(41.0082, 28.9784) // Sultanahmet
    }
}
