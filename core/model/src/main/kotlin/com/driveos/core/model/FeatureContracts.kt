package com.driveos.core.model

import android.graphics.Bitmap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/*
 * Navigation, media and communication contracts.
 * NavigationRepository / NavigationHandoff: :core:map.
 * MediaRepository / MediaArtworkProvider / CommsRepository: :core:media (which hosts the single
 * NotificationListenerService used for both media sessions and message notifications).
 */

/**
 * Built-in navigation: search/geocoding, routing and live guidance progress.
 *
 * - Network services must be ToS-compliant (e.g. self-hostable OSRM/Nominatim with attribution and
 *   rate limiting); base URLs are configuration, not hardcoded secrets.
 * - While [state] is [NavigationState.Active], progress (remaining distance, next maneuver, ETA) is
 *   recomputed from [VehicleRepository.vehicleState]; off-route triggers re-routing.
 */
interface NavigationRepository {
    val state: StateFlow<NavigationState>

    /** Live ETAs for HOME/WORK (from [DestinationRepository]); refreshed at most every ~2 min. */
    val quickDestinationEtas: Flow<List<QuickDestinationEta>>

    /** Forward geocoding biased to [near] (usually current location). Empty list = no results. */
    suspend fun search(query: String, near: GeoPoint?, limit: Int = 8): Result<List<GeocodeResult>>

    suspend fun reverseGeocode(point: GeoPoint): Result<GeocodeResult?>

    /** Computes a route from the current location and starts guidance; also records a RECENT destination. */
    suspend fun startRoute(destination: Destination): Result<Route>

    /** Switches active guidance to one of the alternative routes computed for the current destination. */
    suspend fun selectAlternativeRoute(index: Int): Boolean = false

    /** Starts an interactive simulated drive along the real computed route (for indoor / demo testing). */
    suspend fun startSimulatedDrive(destination: Destination): Result<Route> = startRoute(destination)

    /** Stops guidance and returns to [NavigationState.Idle]. */
    suspend fun stop()
}

/**
 * Intent/deep-link hand-off to external navigation apps (`google.navigation:q=lat,lon`, `waze://?ll=..&navigate=yes`,
 * `yandexnavi://build_route_on_map?lat_to=..&lon_to=..`, OsmAnd `osmand.navigation:q=` / `geo:` with package).
 */
interface NavigationHandoff {
    /** Installed supported apps (package visibility declared via `<queries>`); always includes BUILT_IN. */
    suspend fun installedApps(): List<NavApp>

    /** Launches navigation to [destination]. BUILT_IN delegates to [NavigationRepository.startRoute]. */
    suspend fun launch(destination: Destination, app: NavApp): HandoffResult
}

/**
 * Universal media controller over other apps' sessions (Spotify, YouTube Music, Poweramp, ...),
 * via `MediaSessionManager.getActiveSessions` with the NotificationListenerService component.
 * Without notification access, [state] stays [MediaState.Empty] and [accessState] is NOT_GRANTED.
 */
interface MediaRepository {
    val state: StateFlow<MediaState>

    val accessState: StateFlow<MediaAccessState>

    /** All apps with active sessions; the controlled one is [MediaState.source]. */
    val sources: StateFlow<List<MediaSourceInfo>>

    /** @return false if there is no controllable session or the command is not supported. */
    suspend fun send(command: MediaCommand): Boolean

    /** Pins control to [packageName] (otherwise the most recently playing session is controlled). */
    suspend fun selectSource(packageName: String)

    /** Re-checks notification-listener access (call from onResume after returning from Settings). */
    fun refreshAccess()
}

/**
 * Loads artwork for [MediaTrack.artworkKey], downsampled to fit [maxSizePx] (strict bitmap budget:
 * implementations keep a small LRU, e.g. 4 entries). Returns null when unavailable.
 */
interface MediaArtworkProvider {
    suspend fun artwork(artworkKey: String, maxSizePx: Int): Bitmap?
}

/**
 * Quick calls, call state and distraction-safe message notifications.
 * - [messages] only contains messaging-category notifications, newest first, previews truncated
 *   (<= 120 chars) and never shown while moving beyond [UxRestrictions.maxMessagePreviewChars].
 * - [call] uses ACTION_CALL when CALL_PHONE is granted, otherwise opens the dialer (ACTION_DIAL).
 */
interface CommsRepository {
    /** Favorites of the active profile (stored in [DriverProfile.favoriteContacts]). */
    val favorites: Flow<List<FavoriteContact>>

    val messages: StateFlow<List<MessageNotification>>

    val callState: StateFlow<CallState>

    val access: StateFlow<CommsAccess>

    suspend fun call(contact: FavoriteContact): CallResult

    suspend fun addFavorite(contact: FavoriteContact)

    suspend fun removeFavorite(contactId: String)

    /** Cancels the notification in the source app (NotificationListenerService.cancelNotification). */
    suspend fun dismiss(key: String)

    /** Sends a reply via the notification's RemoteInput; false if not supported. */
    suspend fun reply(key: String, text: String): Boolean

    /** Re-checks permissions/access (call from onResume). */
    fun refreshAccess()
}
