package com.driveos.core.map.nav

import com.driveos.core.map.geo.GeoMath
import com.driveos.core.map.geo.LocalProjection
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.Route
import kotlin.math.hypot
import kotlin.math.roundToLong

/** Result of snapping a vehicle position to a [Route]. Pure, unit-tested. */
internal data class RouteProgress(
    val snappedPoint: GeoPoint,
    val snappedBearingDeg: Float?,
    val crossTrackErrorMeters: Double,
    val traveledMeters: Double,
    val remainingMeters: Double,
    val remainingGeometry: List<GeoPoint>,
    val nextManeuver: Maneuver?,
    val nextManeuverIndex: Int,
    val distanceToNextManeuverMeters: Double?,
    val followingManeuver: Maneuver?,
    val distanceToFollowingManeuverMeters: Double?,
    val etaSeconds: Long,
    val arrivalEpochMs: Long,
    val isOffRoute: Boolean,
    val isArrived: Boolean,
)

/**
 * Pure geometry tracker for active guidance:
 * - Snaps position to the nearest segment on `route.geometry` using [LocalProjection] and computes road bearing.
 * - Computes trimmed [RouteProgress.remainingGeometry], cumulative traveled/remaining distance, next & following
 *   maneuvers ("Then turn..."), ETA & arrival clock.
 * - Flags off-route (`crossTrackErrorMeters >= OFF_ROUTE_METERS`) and arrival (`remainingMeters <= ARRIVAL_METERS`).
 */
internal class RouteProgressTracker(private val route: Route) {
    private val points: List<GeoPoint> = route.geometry
    private val cumulativeMeters: DoubleArray = DoubleArray(points.size)
    private val totalPolylineMeters: Double
    private val maneuverDistances: List<Pair<Maneuver, Double>>

    init {
        var acc = 0.0
        for (i in 1 until points.size) {
            acc += GeoMath.haversineMeters(points[i - 1], points[i])
            cumulativeMeters[i] = acc
        }
        totalPolylineMeters = acc.coerceAtLeast(1.0)
        maneuverDistances = computeManeuverDistances()
    }

    /** Samples an exact point + bearing at [distanceMeters] along the polyline (used by Route Simulator). */
    fun sampleAtDistance(distanceMeters: Double): Pair<GeoPoint, Float> {
        if (points.size < 2) return (points.firstOrNull() ?: GeoPoint(0.0, 0.0)) to 0f
        val d = distanceMeters.coerceIn(0.0, totalPolylineMeters)
        for (i in 0 until points.lastIndex) {
            val start = cumulativeMeters[i]
            val end = cumulativeMeters[i + 1]
            if (d <= end || i == points.lastIndex - 1) {
                val segLen = (end - start).coerceAtLeast(1e-6)
                val t = ((d - start) / segLen).coerceIn(0.0, 1.0)
                val a = points[i]
                val b = points[i + 1]
                val lat = a.lat + (b.lat - a.lat) * t
                val lon = a.lon + (b.lon - a.lon) * t
                val bearing = GeoMath.bearingDeg(a, b).toFloat()
                return GeoPoint(lat.coerceIn(-90.0, 90.0), lon.coerceIn(-180.0, 180.0)) to bearing
            }
        }
        val a = points[points.lastIndex - 1]
        val b = points.last()
        return b to GeoMath.bearingDeg(a, b).toFloat()
    }

    val totalLengthMeters: Double get() = totalPolylineMeters

    fun evaluate(position: GeoPoint, nowEpochMs: Long): RouteProgress {
        if (points.size < 2) {
            return RouteProgress(
                snappedPoint = position,
                snappedBearingDeg = null,
                crossTrackErrorMeters = 0.0,
                traveledMeters = 0.0,
                remainingMeters = 0.0,
                remainingGeometry = points,
                nextManeuver = route.maneuvers.lastOrNull(),
                nextManeuverIndex = (route.maneuvers.size - 1).coerceAtLeast(0),
                distanceToNextManeuverMeters = 0.0,
                followingManeuver = null,
                distanceToFollowingManeuverMeters = null,
                etaSeconds = 0L,
                arrivalEpochMs = nowEpochMs,
                isOffRoute = false,
                isArrived = true,
            )
        }

        val proj = LocalProjection(position)
        var bestDist = Double.MAX_VALUE
        var bestTraveled = 0.0
        var bestSnapped = points.first()
        var bestSegmentIdx = 0

        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val b = points[i + 1]
            val ax = proj.xMeters(a.lon)
            val ay = proj.yMeters(a.lat)
            val bx = proj.xMeters(b.lon)
            val by = proj.yMeters(b.lat)
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq <= 1e-9) 0.0 else ((-ax * dx - ay * dy) / lenSq).coerceIn(0.0, 1.0)
            val px = ax + t * dx
            val py = ay + t * dy
            val err = hypot(px, py)
            if (err < bestDist) {
                bestDist = err
                bestSegmentIdx = i
                val segLen = cumulativeMeters[i + 1] - cumulativeMeters[i]
                bestTraveled = cumulativeMeters[i] + t * segLen
                bestSnapped = GeoPoint(
                    lat = proj.lat(py).coerceIn(-90.0, 90.0),
                    lon = proj.lon(px).coerceIn(-180.0, 180.0),
                )
            }
        }

        val segBearing = GeoMath.bearingDeg(points[bestSegmentIdx], points[bestSegmentIdx + 1]).toFloat()
        val remaining = (totalPolylineMeters - bestTraveled).coerceAtLeast(0.0)
        val directToDest = GeoMath.haversineMeters(position, points.last())
        val isArrived = remaining <= ARRIVAL_METERS || directToDest <= ARRIVAL_METERS
        val isOffRoute = !isArrived && bestDist >= OFF_ROUTE_METERS

        // Build trimmed remaining geometry starting right at the snapped position so the route shrinks ahead of the car.
        val remainingGeom = ArrayList<GeoPoint>((points.size - bestSegmentIdx).coerceAtLeast(2))
        remainingGeom += bestSnapped
        for (i in (bestSegmentIdx + 1) until points.size) {
            remainingGeom += points[i]
        }

        // Find the first maneuver strictly ahead of the vehicle (skipping DEPART once we've moved past it).
        val upcomingIdx = maneuverDistances.indexOfFirst { (m, distAlong) ->
            distAlong > bestTraveled + MANEUVER_PASSED_TOLERANCE_M && m.type != ManeuverType.DEPART
        }.let { idx -> if (idx >= 0) idx else (maneuverDistances.size - 1).coerceAtLeast(0) }

        val upcoming = maneuverDistances.getOrNull(upcomingIdx)
        val distToNext = upcoming?.let { (_, distAlong) -> (distAlong - bestTraveled).coerceAtLeast(0.0) }

        // Surface a "Then turn..." secondary maneuver if the next step after upcoming is close (<= 350 m).
        val followingPair = maneuverDistances.getOrNull(upcomingIdx + 1)
        val gapToFollowing = if (upcoming != null && followingPair != null) {
            (followingPair.second - upcoming.second).coerceAtLeast(0.0)
        } else {
            null
        }
        val showFollowing = followingPair != null &&
            gapToFollowing != null &&
            gapToFollowing <= FOLLOWING_MANEUVER_MAX_GAP_M &&
            followingPair.first.type != ManeuverType.ARRIVE

        val fractionRemaining = (remaining / totalPolylineMeters).coerceIn(0.0, 1.0)
        val etaSec = if (isArrived) 0L else (route.durationSec * fractionRemaining).roundToLong().coerceAtLeast(0L)

        return RouteProgress(
            snappedPoint = bestSnapped,
            snappedBearingDeg = segBearing,
            crossTrackErrorMeters = bestDist,
            traveledMeters = bestTraveled,
            remainingMeters = remaining,
            remainingGeometry = remainingGeom,
            nextManeuver = upcoming?.first,
            nextManeuverIndex = upcomingIdx,
            distanceToNextManeuverMeters = distToNext,
            followingManeuver = if (showFollowing) followingPair?.first else null,
            distanceToFollowingManeuverMeters = if (showFollowing) gapToFollowing else null,
            etaSeconds = etaSec,
            arrivalEpochMs = nowEpochMs + etaSec * 1_000L,
            isOffRoute = isOffRoute,
            isArrived = isArrived,
        )
    }

    private fun computeManeuverDistances(): List<Pair<Maneuver, Double>> {
        if (route.maneuvers.isEmpty()) return emptyList()
        var cursorIdx = 0
        var fallbackAcc = 0.0
        return route.maneuvers.map { m ->
            val loc = m.location
            val dist = if (loc != null && points.size >= 2) {
                var bestIdx = cursorIdx
                var bestD = Double.MAX_VALUE
                for (i in cursorIdx until points.size) {
                    val d = GeoMath.haversineMeters(loc, points[i])
                    if (d < bestD) {
                        bestD = d
                        bestIdx = i
                    }
                    // Stop scanning far ahead once we passed a very close vertex.
                    if (bestD < 15.0 && d > 80.0) break
                }
                cursorIdx = bestIdx
                cumulativeMeters[bestIdx]
            } else {
                val at = fallbackAcc.coerceAtMost(totalPolylineMeters)
                fallbackAcc += m.distanceMeters
                at
            }
            m to dist
        }
    }

    companion object {
        /** COMPLIANCE §3: off-route recalculation threshold >= 60 m. */
        const val OFF_ROUTE_METERS = 60.0
        const val ARRIVAL_METERS = 35.0
        private const val MANEUVER_PASSED_TOLERANCE_M = 8.0
        private const val FOLLOWING_MANEUVER_MAX_GAP_M = 350.0
    }
}
