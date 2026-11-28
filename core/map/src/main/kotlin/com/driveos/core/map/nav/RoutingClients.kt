package com.driveos.core.map.nav

import com.driveos.core.map.net.HttpRequest
import com.driveos.core.map.net.HttpTransport
import com.driveos.core.map.net.UrlConnectionTransport
import com.driveos.core.map.settings.MapEndpoints
import com.driveos.core.map.settings.MapServiceSettings
import com.driveos.core.map.settings.RoutingProvider
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.Route
import java.io.IOException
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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Routing backend client supporting FOSSGIS OSRM (default) and FOSSGIS Valhalla (alternate) per COMPLIANCE §3 / A-012.
 *
 * - Sends identifying User-Agent on every request; sends `X-Client-Id: driveos` on Valhalla requests.
 * - Enforces client-side ≤ 1 req/s rate limit.
 * - Pure JSON parsers ([parseOsrmRoute], [parseValhallaRoute]) are unit-tested against captured Istanbul fixtures.
 */
@Singleton
class RoutingClient internal constructor(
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

    suspend fun computeRoute(origin: GeoPoint, destination: GeoPoint): Result<Route> =
        computeRoutes(origin, destination).map { it.first() }

    suspend fun computeRoutes(origin: GeoPoint, destination: GeoPoint): Result<List<Route>> = withContext(io) {
        val ep = settings.endpoints.value
        runCatching {
            when (ep.routingProvider) {
                RoutingProvider.OSRM -> requestOsrmRoutes(ep, origin, destination)
                RoutingProvider.VALHALLA -> listOf(requestValhalla(ep, origin, destination))
            }
        }
    }

    private suspend fun requestOsrmRoutes(ep: MapEndpoints, origin: GeoPoint, destination: GeoPoint): List<Route> {
        val url = buildOsrmUrl(ep.osrmUrl, origin, destination, alternatives = true)
        val resp = executeThrottled(
            HttpRequest(
                url = url,
                method = "GET",
                headers = mapOf(
                    "User-Agent" to ep.userAgent,
                    "Accept" to "application/json",
                ),
            ),
        )
        if (!resp.isSuccessful) throw IOException("OSRM HTTP ${resp.code}")
        return parseOsrmRoutes(resp.bodyString())
    }

    private suspend fun requestValhalla(ep: MapEndpoints, origin: GeoPoint, destination: GeoPoint): Route {
        val url = "${ep.valhallaUrl.trimEnd('/')}/route"
        val payload = buildValhallaPayload(origin, destination)
        val resp = executeThrottled(
            HttpRequest(
                url = url,
                method = "POST",
                headers = mapOf(
                    "User-Agent" to ep.userAgent,
                    "X-Client-Id" to VALHALLA_CLIENT_ID,
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                ),
                body = payload.toByteArray(Charsets.UTF_8),
            ),
        )
        if (!resp.isSuccessful) throw IOException("Valhalla HTTP ${resp.code}")
        return parseValhallaRoute(resp.bodyString())
    }

    private suspend fun executeThrottled(request: HttpRequest) = rateMutex.withLock {
        val now = clock.elapsedRealtimeMs()
        if (lastRequestElapsedMs != Long.MIN_VALUE) {
            val wait = MIN_INTERVAL_MS - (now - lastRequestElapsedMs)
            if (wait > 0) delay(wait)
        }
        lastRequestElapsedMs = clock.elapsedRealtimeMs()
        transport.execute(request)
    }

    companion object {
        const val VALHALLA_CLIENT_ID = "driveos"
        const val OSRM_ATTRIBUTION = "© OpenStreetMap contributors, FOSSGIS OSRM"
        const val VALHALLA_ATTRIBUTION = "© OpenStreetMap contributors, FOSSGIS Valhalla"
        private const val MIN_INTERVAL_MS = 1_050L
        private val json = Json { ignoreUnknownKeys = true }

        internal fun buildOsrmUrl(
            baseUrl: String,
            origin: GeoPoint,
            destination: GeoPoint,
            alternatives: Boolean = false,
        ): String = String.format(
            Locale.ROOT,
            "%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true%s",
            baseUrl.trimEnd('/'),
            origin.lon,
            origin.lat,
            destination.lon,
            destination.lat,
            if (alternatives) "&alternatives=true" else "",
        )

        internal fun buildValhallaPayload(origin: GeoPoint, destination: GeoPoint): String = String.format(
            Locale.ROOT,
            """{"locations":[{"lat":%.6f,"lon":%.6f},{"lat":%.6f,"lon":%.6f}],"costing":"auto","directions_options":{"units":"kilometers"}}""",
            origin.lat,
            origin.lon,
            destination.lat,
            destination.lon,
        )

        internal fun parseOsrmRoute(body: String): Route = parseOsrmRoutes(body).first()

        internal fun parseOsrmRoutes(body: String): List<Route> {
            val root = json.parseToJsonElement(body).jsonObject
            val code = root["code"]?.jsonPrimitive?.contentOrNull
            if (code != null && !code.equals("Ok", ignoreCase = true)) {
                throw IOException("OSRM error: $code")
            }
            val routesArr = root["routes"]?.jsonArray
            if (routesArr.isNullOrEmpty()) throw IOException("OSRM response contains no routes")

            val parsed = routesArr.take(3).mapNotNull { el ->
                val routeObj = el.jsonObject
                val distance = routeObj["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                val duration = routeObj["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                val geometry = parseOsrmGeometry(routeObj["geometry"])
                if (geometry.size < 2) return@mapNotNull null

                val maneuvers = ArrayList<Maneuver>()
                val legs = routeObj["legs"]?.jsonArray.orEmpty()
                for (legEl in legs) {
                    val steps = legEl.jsonObject["steps"]?.jsonArray.orEmpty()
                    for (stepEl in steps) {
                        val step = stepEl.jsonObject
                        val mObj = step["maneuver"]?.jsonObject ?: continue
                        val stepDist = step["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                        val streetName = step["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                            ?: step["destinations"]?.jsonPrimitive?.contentOrNull?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }
                        val mType = mapOsrmManeuver(
                            type = mObj["type"]?.jsonPrimitive?.contentOrNull,
                            modifier = mObj["modifier"]?.jsonPrimitive?.contentOrNull,
                        )
                        val exitNum = mObj["exit"]?.jsonPrimitive?.intOrNull
                        val locArr = mObj["location"]?.jsonArray
                        val loc = if (locArr != null && locArr.size >= 2) {
                            val lon = locArr[0].jsonPrimitive.doubleOrNull
                            val lat = locArr[1].jsonPrimitive.doubleOrNull
                            if (lat != null && lon != null) GeoPoint(lat.coerceIn(-90.0, 90.0), lon.coerceIn(-180.0, 180.0)) else null
                        } else {
                            null
                        }
                        maneuvers += Maneuver(
                            type = mType,
                            distanceMeters = stepDist,
                            streetName = streetName,
                            exitNumber = exitNum,
                            instruction = null,
                            location = loc,
                        )
                    }
                }
                Route(
                    geometry = geometry,
                    distanceMeters = distance,
                    durationSec = duration,
                    maneuvers = maneuvers,
                    attribution = OSRM_ATTRIBUTION,
                )
            }
            if (parsed.isEmpty()) throw IOException("OSRM route geometry is empty")
            return parsed
        }

        private fun parseOsrmGeometry(el: kotlinx.serialization.json.JsonElement?): List<GeoPoint> {
            if (el == null) return emptyList()
            if (el is JsonObject) {
                val coords = el["coordinates"]?.jsonArray ?: return emptyList()
                return coords.mapNotNull { pair ->
                    val arr = pair.jsonArray
                    val lon = arr.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    val lat = arr.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    GeoPoint(lat.coerceIn(-90.0, 90.0), lon.coerceIn(-180.0, 180.0))
                }
            }
            val encoded = el.jsonPrimitive.contentOrNull ?: return emptyList()
            return PolylineDecoder.decode(encoded, precision = 5)
        }

        internal fun mapOsrmManeuver(type: String?, modifier: String?): ManeuverType {
            val t = type?.lowercase(Locale.ROOT)
            val m = modifier?.lowercase(Locale.ROOT)
            return when (t) {
                "depart" -> ManeuverType.DEPART
                "arrive" -> ManeuverType.ARRIVE
                "merge" -> ManeuverType.MERGE
                "roundabout", "rotary", "roundabout turn" -> ManeuverType.ROUNDABOUT
                "exit roundabout", "exit rotary" -> ManeuverType.ROUNDABOUT_EXIT
                "fork" -> when (m) {
                    "left", "slight left", "sharp left" -> ManeuverType.FORK_LEFT
                    "right", "slight right", "sharp right" -> ManeuverType.FORK_RIGHT
                    else -> ManeuverType.STRAIGHT
                }
                "on ramp", "off ramp" -> when (m) {
                    "left", "slight left", "sharp left" -> ManeuverType.RAMP_LEFT
                    "right", "slight right", "sharp right" -> ManeuverType.RAMP_RIGHT
                    else -> ManeuverType.MERGE
                }
                "new name", "continue", "notification" -> when (m) {
                    "uturn" -> ManeuverType.U_TURN
                    "slight left" -> ManeuverType.SLIGHT_LEFT
                    "slight right" -> ManeuverType.SLIGHT_RIGHT
                    "left" -> ManeuverType.LEFT
                    "right" -> ManeuverType.RIGHT
                    "sharp left" -> ManeuverType.SHARP_LEFT
                    "sharp right" -> ManeuverType.SHARP_RIGHT
                    else -> ManeuverType.STRAIGHT
                }
                "turn", "end of road", "use lane" -> when (m) {
                    "uturn" -> ManeuverType.U_TURN
                    "slight left" -> ManeuverType.SLIGHT_LEFT
                    "slight right" -> ManeuverType.SLIGHT_RIGHT
                    "left" -> ManeuverType.LEFT
                    "right" -> ManeuverType.RIGHT
                    "sharp left" -> ManeuverType.SHARP_LEFT
                    "sharp right" -> ManeuverType.SHARP_RIGHT
                    "straight" -> ManeuverType.STRAIGHT
                    else -> ManeuverType.UNKNOWN
                }
                else -> ManeuverType.UNKNOWN
            }
        }

        internal fun parseValhallaRoute(body: String): Route {
            val root = json.parseToJsonElement(body).jsonObject
            val trip = root["trip"]?.jsonObject ?: throw IOException("Valhalla response missing trip")
            val summary = trip["summary"]?.jsonObject
            val units = trip["units"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.ROOT) ?: "kilometers"
            val lengthMultiplier = if (units.startsWith("mi")) 1609.344 else 1000.0
            val totalDistanceM = (summary?.get("length")?.jsonPrimitive?.doubleOrNull ?: 0.0) * lengthMultiplier
            val totalDurationSec = summary?.get("time")?.jsonPrimitive?.doubleOrNull ?: 0.0

            val legs = trip["legs"]?.jsonArray.orEmpty()
            val geometry = ArrayList<GeoPoint>()
            val maneuvers = ArrayList<Maneuver>()

            for (legEl in legs) {
                val leg = legEl.jsonObject
                val shapeStr = leg["shape"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val legPoints = PolylineDecoder.decode(shapeStr, precision = 6)
                val baseOffset = geometry.size
                if (geometry.isNotEmpty() && legPoints.isNotEmpty() && geometry.last() == legPoints.first()) {
                    geometry.addAll(legPoints.drop(1))
                } else {
                    geometry.addAll(legPoints)
                }

                for (mEl in leg["maneuvers"]?.jsonArray.orEmpty()) {
                    val m = mEl.jsonObject
                    val typeCode = m["type"]?.jsonPrimitive?.intOrNull ?: 0
                    val lengthM = (m["length"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * lengthMultiplier
                    val street = m["street_names"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
                        ?.trim()?.takeIf { it.isNotEmpty() }
                    val instruction = m["instruction"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    val exitNum = m["roundabout_exit_count"]?.jsonPrimitive?.intOrNull
                    val beginIdx = m["begin_shape_index"]?.jsonPrimitive?.intOrNull
                    val loc = beginIdx?.let { legPoints.getOrNull(it) ?: geometry.getOrNull(baseOffset + it) }
                    maneuvers += Maneuver(
                        type = mapValhallaManeuver(typeCode),
                        distanceMeters = lengthM,
                        streetName = street,
                        exitNumber = exitNum,
                        instruction = instruction,
                        location = loc,
                    )
                }
            }
            if (geometry.size < 2) throw IOException("Valhalla route geometry is empty")
            return Route(
                geometry = geometry,
                distanceMeters = totalDistanceM,
                durationSec = totalDurationSec,
                maneuvers = maneuvers,
                attribution = VALHALLA_ATTRIBUTION,
            )
        }

        /** Valhalla maneuver type codes: https://valhalla.github.io/valhalla/api/turn-by-turn/api-reference/ */
        internal fun mapValhallaManeuver(code: Int): ManeuverType = when (code) {
            1, 2, 3 -> ManeuverType.DEPART
            4, 5, 6 -> ManeuverType.ARRIVE
            7, 8, 22 -> ManeuverType.STRAIGHT
            9 -> ManeuverType.SLIGHT_RIGHT
            10 -> ManeuverType.RIGHT
            11 -> ManeuverType.SHARP_RIGHT
            12, 13 -> ManeuverType.U_TURN
            14 -> ManeuverType.SHARP_LEFT
            15 -> ManeuverType.LEFT
            16 -> ManeuverType.SLIGHT_LEFT
            17, 18, 20 -> ManeuverType.RAMP_RIGHT
            19, 21 -> ManeuverType.RAMP_LEFT
            23 -> ManeuverType.FORK_RIGHT
            24 -> ManeuverType.FORK_LEFT
            25 -> ManeuverType.MERGE
            26 -> ManeuverType.ROUNDABOUT
            27 -> ManeuverType.ROUNDABOUT_EXIT
            else -> ManeuverType.UNKNOWN
        }
    }
}
