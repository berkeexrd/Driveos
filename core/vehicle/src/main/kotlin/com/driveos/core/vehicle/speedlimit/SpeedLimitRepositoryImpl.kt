package com.driveos.core.vehicle.speedlimit

import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.SpeedLimit
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.SpeedLimitSource
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VehicleState
import com.driveos.core.vehicle.VehicleServiceSettings
import com.driveos.core.vehicle.util.HttpStatusException
import com.driveos.core.vehicle.util.SimpleHttp
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Overpass API access (POST, identifying UA, endpoint from [VehicleServiceSettings]). */
@Singleton
class OverpassClient @Inject constructor(
    private val settings: VehicleServiceSettings,
    @Dispatcher(DriveDispatchers.IO) private val io: CoroutineDispatcher,
) {
    suspend fun fetchWays(key: SpeedTileKey): List<RoadWay> = withContext(io) {
        val query = OverpassParser.query(key.south, key.west, key.north, key.east)
        val body = SimpleHttp.request(
            url = settings.config.value.overpassUrl,
            userAgent = settings.userAgent,
            method = "POST",
            body = "data=" + URLEncoder.encode(query, "UTF-8"),
            readTimeoutMs = 20_000,
        )
        OverpassParser.parse(body)
    }
}

/**
 * Speed limit from OSM `maxspeed` via Overpass (A-015, honest sources only):
 * - Ways are fetched per z15 tile (~1 km²) around the vehicle and cached (LRU 24 tiles, TTL 6 h), so a drive
 *   costs roughly one request per km of new area; adjacent tiles are prefetched near tile edges.
 * - Throttle: ≥ 5 s between requests, one in flight, back-off 60 s on failure (5 min on HTTP 429/504).
 * - Offline / no data / unmatched road / road without `maxspeed` → `null` (UI hides the sign).
 */
@Singleton
class SpeedLimitRepositoryImpl @Inject constructor(
    vehicle: VehicleRepository,
    private val client: OverpassClient,
    private val settings: VehicleServiceSettings,
    private val clock: DriveClock,
    @ApplicationScope private val scope: CoroutineScope,
) : SpeedLimitRepository {

    private class CachedTile(val ways: List<RoadWay>, val fetchedAtMs: Long)

    private val cache = object : LinkedHashMap<SpeedTileKey, CachedTile>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SpeedTileKey, CachedTile>?): Boolean =
            size > MAX_TILES
    }
    private val lock = Mutex()
    private var inFlight: SpeedTileKey? = null
    private var lastRequestMs = 0L
    private var backoffUntilMs = 0L
    private var lastLimit: SpeedLimit? = null
    private var lastLimitAtMs = 0L

    /** Bumped when a tile arrives so the current position is re-matched even if the vehicle is stationary. */
    private val cacheVersion = MutableStateFlow(0)

    override val speedLimit: StateFlow<SpeedLimit?> = combine(
        vehicle.vehicleState,
        settings.config.map { it.speedLimitLookupEnabled }.distinctUntilChanged(),
        cacheVersion,
    ) { state, enabled, _ -> if (enabled) resolve(state) else null }
        .catch { emit(null) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private suspend fun resolve(state: VehicleState): SpeedLimit? {
        val loc = state.location ?: return null
        val now = clock.nowEpochMs()
        val key = SpeedTileKey.of(loc.lat, loc.lon)
        val needed = buildList {
            add(key)
            addAll(adjacentNearEdge(key, loc.lat, loc.lon))
        }
        val ways = lock.withLock {
            needed.forEach { k ->
                val t = cache[k]
                if (t == null || now - t.fetchedAtMs > TTL_MS) requestTile(k, now)
            }
            needed.flatMap { cache[it]?.ways.orEmpty() }
        }
        val match = WayMatcher.match(ways, loc.lat, loc.lon, state.headingDeg, state.speedKph, state.accuracyM)
        val limit = match?.limitKph()?.let { SpeedLimit(it, SpeedLimitSource.OSM) }
        if (match != null) {
            lastLimit = limit
            lastLimitAtMs = now
            return limit
        }
        // Brief match losses (intersections, GPS jumps) keep the previous value for a few seconds.
        return if (now - lastLimitAtMs <= HOLD_MS) lastLimit else null
    }

    /** Must be called under [lock]. Starts at most one background fetch respecting throttle/back-off. */
    private fun requestTile(key: SpeedTileKey, now: Long) {
        if (inFlight != null || now < backoffUntilMs || now - lastRequestMs < MIN_REQUEST_GAP_MS) return
        inFlight = key
        lastRequestMs = now
        scope.launch {
            val result = runCatching { client.fetchWays(key) }
            lock.withLock {
                inFlight = null
                result.onSuccess {
                    cache[key] = CachedTile(it, clock.nowEpochMs())
                    cacheVersion.update { v -> v + 1 }
                }
                result.onFailure { e ->
                    val code = (e as? HttpStatusException)?.code
                    backoffUntilMs = clock.nowEpochMs() + if (code == 429 || code == 504) 300_000L else 60_000L
                }
            }
        }
    }

    private fun adjacentNearEdge(key: SpeedTileKey, lat: Double, lon: Double): List<SpeedTileKey> {
        val latSpan = key.north - key.south
        val lonSpan = key.east - key.west
        val edgeLat = latSpan * EDGE_FRACTION
        val edgeLon = lonSpan * EDGE_FRACTION
        val max = (1 shl key.z) - 1
        val out = ArrayList<SpeedTileKey>(2)
        if (lat - key.south < edgeLat && key.y < max) out += key.copy(y = key.y + 1)
        if (key.north - lat < edgeLat && key.y > 0) out += key.copy(y = key.y - 1)
        if (lon - key.west < edgeLon && key.x > 0) out += key.copy(x = key.x - 1)
        if (key.east - lon < edgeLon && key.x < max) out += key.copy(x = key.x + 1)
        return out
    }

    private companion object {
        const val MAX_TILES = 24
        const val TTL_MS = 6 * 60 * 60_000L
        const val MIN_REQUEST_GAP_MS = 5_000L
        const val HOLD_MS = 8_000L
        const val EDGE_FRACTION = 0.12
    }
}
