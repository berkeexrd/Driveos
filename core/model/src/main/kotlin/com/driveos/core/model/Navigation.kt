package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/** Turn-by-turn maneuver kinds (rendered as original vector arrows by :core:designsystem). */
enum class ManeuverType {
    DEPART,
    STRAIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    LEFT,
    RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    U_TURN,
    MERGE,
    FORK_LEFT,
    FORK_RIGHT,
    RAMP_LEFT,
    RAMP_RIGHT,
    ROUNDABOUT,
    ROUNDABOUT_EXIT,
    ARRIVE,
    UNKNOWN,
}

/**
 * One route step.
 *
 * @property distanceMeters length of the step *leading to* this maneuver (static, from the route);
 *   live "distance to next turn" lives in [NavigationState.Active.distanceToNextManeuverMeters].
 * @property exitNumber roundabout/highway exit number when applicable.
 * @property location point where the maneuver happens.
 */
@Immutable
data class Maneuver(
    val type: ManeuverType,
    val distanceMeters: Double,
    val streetName: String?,
    val exitNumber: Int? = null,
    val instruction: String? = null,
    val location: GeoPoint? = null,
)

/** A computed route. [geometry] is the full polyline (WGS84) drawn with the accent route stroke. */
@Immutable
data class Route(
    val geometry: List<GeoPoint>,
    val distanceMeters: Double,
    val durationSec: Double,
    val maneuvers: List<Maneuver>,
    /** Human readable provider attribution (e.g. "© OpenStreetMap contributors, OSRM"). */
    val attribution: String? = null,
)

/** Kind of saved/suggested destination. Persisted by name. */
@Serializable
enum class DestinationKind { HOME, WORK, FAVORITE, RECENT, SEARCH }

/** A place the driver can navigate to. [id] is stable (UUID or provider id). */
@Immutable
@Serializable
data class Destination(
    val id: String,
    val label: String,
    val point: GeoPoint,
    val kind: DestinationKind,
    val address: String? = null,
)

/** Home/Work chip model. [etaMinutes] null = unknown (no location/route yet or offline). */
@Immutable
data class QuickDestinationEta(
    val destination: Destination,
    val etaMinutes: Int?,
    val distanceMeters: Double?,
)

/** External navigation apps supported by intent hand-off. [packageNames] in preference order. */
@Serializable
enum class NavApp(val packageNames: List<String>) {
    GOOGLE_MAPS(listOf("com.google.android.apps.maps")),
    WAZE(listOf("com.waze")),
    YANDEX_NAVI(listOf("ru.yandex.yandexnavi", "ru.yandex.yandexmaps")),
    OSMAND(listOf("net.osmand.plus", "net.osmand")),

    /** DriveOS's own MapLibre map + routing. */
    BUILT_IN(emptyList()),
}

/** Search / geocoding result. */
@Immutable
data class GeocodeResult(
    val label: String,
    val address: String?,
    val point: GeoPoint,
    val distanceMeters: Double? = null,
    val providerId: String? = null,
) {
    fun toDestination(id: String, kind: DestinationKind = DestinationKind.SEARCH): Destination =
        Destination(id = id, label = label, point = point, kind = kind, address = address)
}

/** Navigation failure reasons. */
enum class NavigationError { NO_LOCATION, NO_ROUTE, NETWORK, PERMISSION_DENIED, SERVICE_UNAVAILABLE, UNKNOWN }

/** Built-in navigation session state. */
sealed interface NavigationState {
    data object Idle : NavigationState

    /** Route is being computed. */
    data class Routing(val destination: Destination) : NavigationState

    /**
     * Active guidance.
     * @property remainingMeters distance to destination along the route.
     * @property etaSeconds remaining duration.
     * @property arrivalEpochMs wall-clock arrival time.
     */
    @Immutable
    data class Active(
        val destination: Destination,
        val route: Route,
        val nextManeuver: Maneuver?,
        val distanceToNextManeuverMeters: Double?,
        val remainingMeters: Double,
        val etaSeconds: Long,
        val arrivalEpochMs: Long,
        val isOffRoute: Boolean = false,
        val followingManeuver: Maneuver? = null,
        val distanceToFollowingManeuverMeters: Double? = null,
        val snappedLocation: GeoPoint? = null,
        val snappedBearingDeg: Float? = null,
        val remainingGeometry: List<GeoPoint> = route.geometry,
        val alternativeRoutes: List<Route> = emptyList(),
        val nextManeuverIndex: Int = 0,
        val isSimulated: Boolean = false,
        val simulatedSpeedKph: Float? = null,
        val traveledMeters: Double? = null,
    ) : NavigationState

    data class Arrived(val destination: Destination) : NavigationState

    data class Error(val destination: Destination?, val error: NavigationError, val message: String? = null) :
        NavigationState
}

/** Result of handing navigation to an external app. */
sealed interface HandoffResult {
    data class Launched(val app: NavApp) : HandoffResult
    data class AppNotInstalled(val app: NavApp) : HandoffResult
    data class Failed(val app: NavApp, val message: String) : HandoffResult
}
