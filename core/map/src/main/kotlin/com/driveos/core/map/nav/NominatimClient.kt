package com.driveos.core.map.nav

import com.driveos.core.map.geo.GeoMath
import com.driveos.core.map.net.HttpRequest
import com.driveos.core.map.net.HttpTransport
import com.driveos.core.map.net.UrlConnectionTransport
import com.driveos.core.map.settings.MapServiceSettings
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.GeocodeResult
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * OSMF Nominatim geocoding client (COMPLIANCE §3, A-013):
 * - Explicit submit only (never search-as-you-type autocomplete).
 * - Client-side ≤ 1 req/s rate limit.
 * - Identifying User-Agent header; endpoint switchable via [MapServiceSettings] without an app update.
 * - Bounded in-memory LRU cache to avoid redundant network hits.
 */
@Singleton
class NominatimClient internal constructor(
    private val settings: MapServiceSettings,
    private val clock: DriveClock,
    private val io: CoroutineDispatcher,
    private val transport: HttpTransport,
) {
    @Inject
    constructor(
        settings: MapServiceSettings,
        clock: DriveClock,
        @Dispatcher(DriveDispatchers.IO) io: CoroutineDispatcher,
    ) : this(settings, clock, io, UrlConnectionTransport())

    private val rateMutex = Mutex()
    private var lastRequestElapsedMs: Long = Long.MIN_VALUE

    private val searchCache = object : LinkedHashMap<String, List<GeocodeResult>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<GeocodeResult>>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val reverseCache = object : LinkedHashMap<String, GeocodeResult?>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GeocodeResult?>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    suspend fun search(query: String, near: GeoPoint?, limit: Int = 8): Result<List<GeocodeResult>> = withContext(io) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext Result.success(emptyList())
        val ep = settings.endpoints.value
        val clampedLimit = limit.coerceIn(1, 20)
        val cacheKey = buildString {
            append(ep.nominatimUrl).append('|').append(trimmed.lowercase(Locale.ROOT)).append('|').append(clampedLimit)
            near?.let {
                append('|').append(String.format(Locale.ROOT, "%.2f,%.2f", it.lat, it.lon))
            }
        }
        synchronized(searchCache) { searchCache[cacheKey] }?.let { return@withContext Result.success(it) }

        val url = buildSearchUrl(ep.nominatimUrl, trimmed, near, clampedLimit)
        runCatching {
            val response = executeThrottled(url, ep.userAgent)
            if (!response.isSuccessful) throw IOException("Nominatim HTTP ${response.code}")
            parseSearchJson(response.bodyString(), near).also { results ->
                synchronized(searchCache) { searchCache[cacheKey] = results }
            }
        }
    }

    suspend fun reverse(point: GeoPoint): Result<GeocodeResult?> = withContext(io) {
        val ep = settings.endpoints.value
        val cacheKey = String.format(Locale.ROOT, "%s|%.5f,%.5f", ep.nominatimUrl, point.lat, point.lon)
        synchronized(reverseCache) {
            if (reverseCache.containsKey(cacheKey)) return@withContext Result.success(reverseCache[cacheKey])
        }
        val url = buildReverseUrl(ep.nominatimUrl, point)
        runCatching {
            val response = executeThrottled(url, ep.userAgent)
            if (!response.isSuccessful) throw IOException("Nominatim reverse HTTP ${response.code}")
            parseReverseJson(response.bodyString()).also { res ->
                synchronized(reverseCache) { reverseCache[cacheKey] = res }
            }
        }
    }

    private suspend fun executeThrottled(url: String, userAgent: String) = rateMutex.withLock {
        val now = clock.elapsedRealtimeMs()
        if (lastRequestElapsedMs != Long.MIN_VALUE) {
            val wait = MIN_INTERVAL_MS - (now - lastRequestElapsedMs)
            if (wait > 0) delay(wait)
        }
        lastRequestElapsedMs = clock.elapsedRealtimeMs()
        transport.execute(
            HttpRequest(
                url = url,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "Accept" to "application/json",
                ),
            ),
        )
    }

    companion object {
        private const val MIN_INTERVAL_MS = 1_050L
        private const val MAX_CACHE_ENTRIES = 64
        private val json = Json { ignoreUnknownKeys = true }

        internal fun buildSearchUrl(baseUrl: String, query: String, near: GeoPoint?, limit: Int): String = buildString {
            append(baseUrl.trimEnd('/')).append("/search?format=jsonv2&q=")
            append(URLEncoder.encode(query, "UTF-8"))
            append("&limit=").append(limit)
            if (near != null) {
                // Soft viewbox (~0.3 deg bias without bounded=1 so distant exact matches still return).
                val west = (near.lon - 0.3).coerceIn(-180.0, 180.0)
                val east = (near.lon + 0.3).coerceIn(-180.0, 180.0)
                val north = (near.lat + 0.3).coerceIn(-90.0, 90.0)
                val south = (near.lat - 0.3).coerceIn(-90.0, 90.0)
                append(String.format(Locale.ROOT, "&viewbox=%.4f,%.4f,%.4f,%.4f", west, north, east, south))
            }
        }

        internal fun buildReverseUrl(baseUrl: String, point: GeoPoint): String = String.format(
            Locale.ROOT,
            "%s/reverse?format=jsonv2&lat=%.6f&lon=%.6f",
            baseUrl.trimEnd('/'),
            point.lat,
            point.lon,
        )

        internal fun parseSearchJson(body: String, near: GeoPoint?): List<GeocodeResult> {
            val arr = json.parseToJsonElement(body).jsonArray
            return arr.mapNotNull { elem -> parseObject(elem.jsonObject, near) }
        }

        internal fun parseReverseJson(body: String): GeocodeResult? {
            val obj = json.parseToJsonElement(body).jsonObject
            if (obj["error"] != null) return null
            return parseObject(obj, near = null)
        }

        private fun parseObject(obj: JsonObject, near: GeoPoint?): GeocodeResult? {
            val lat = obj["lat"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                ?: obj["lat"]?.jsonPrimitive?.doubleOrNull
                ?: return null
            val lon = obj["lon"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                ?: obj["lon"]?.jsonPrimitive?.doubleOrNull
                ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            val point = GeoPoint(lat, lon)
            val displayName = obj["display_name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val rawName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val label = rawName ?: displayName?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }
                ?: String.format(Locale.ROOT, "%.5f, %.5f", lat, lon)
            val address = displayName?.let { full ->
                if (rawName != null && full.startsWith("$rawName,")) full.removePrefix("$rawName,").trim() else full
            }
            val placeId = obj["place_id"]?.jsonPrimitive?.longOrNull?.toString()
                ?: obj["place_id"]?.jsonPrimitive?.contentOrNull
            val dist = near?.let { GeoMath.haversineMeters(it, point) }
            return GeocodeResult(
                label = label,
                address = address,
                point = point,
                distanceMeters = dist,
                providerId = placeId?.let { "nominatim:$it" },
            )
        }
    }
}
