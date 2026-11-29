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

    private var lastSimGeomTraveled = Double.NEGATIVE_INFINITY
    private var lastSimRemainingGeom: List<GeoPoint>? = null
    private var lastEvalGeomTraveled = Double.NEGATIVE_INFINITY
    private var lastEvalRemainingGeom: List<GeoPoint>? = null
    private var lastEvaluatedTraveledMeters = Double.NEGATIVE_INFINITY

    init {
        var acc = 0.0
        for (i in 1 until points.size) {
            acc += GeoMath.haversineMeters(points[i - 1], points[i])
            cumulativeMeters[i] = acc
        }
        totalPolylineMeters = acc.coerceAtLeast(1.0)
        maneuverDistances = computeManeuverDistances()
    }

    /** Samples an exact point + bearing at [distanceMeters] along the polyline in O(log N). */
    fun sampleAtDistance(distanceMeters: Double): Pair<GeoPoint, Float> {
        val sample = sampleSegmentAtDistance(distanceMeters)
        return sample.point to sample.bearingDeg
    }

    private data class DistanceSample(
        val point: GeoPoint,
        val bearingDeg: Float,
        val segmentIndex: Int,
        val clampedDistance: Double,
    )

    private fun sampleSegmentAtDistance(distanceMeters: Double): DistanceSample {
        if (points.size < 2) {
            return DistanceSample(points.firstOrNull() ?: GeoPoint(0.0, 0.0), 0f, 0, 0.0)
        }
        val d = distanceMeters.coerceIn(0.0, totalPolylineMeters)
        var lo = 0
        var hi = points.lastIndex - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulativeMeters[mid + 1] < d) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        val i = lo
        val start = cumulativeMeters[i]
        val end = cumulativeMeters[i + 1]
        val segLen = (end - start).coerceAtLeast(1e-6)
        val t = ((d - start) / segLen).coerceIn(0.0, 1.0)
        val a = points[i]
        val b = points[i + 1]
        val lat = (a.lat + (b.lat - a.lat) * t).coerceIn(-90.0, 90.0)
        val lon = (a.lon + (b.lon - a.lon) * t).coerceIn(-180.0, 180.0)
        val bearing = GeoMath.bearingDeg(a, b).toFloat()
        return DistanceSample(GeoPoint(lat, lon), bearing, i, d)
    }

    val totalLengthMeters: Double get() = totalPolylineMeters

    /**
     * O(log N) progress evaluator for route simulation where exact traveled distance along the polyline is known.
     * Avoids O(N) segment-projection scans and reuses `remainingGeometry` between 18 m trim thresholds so the UI
     * and MapLibre GeoJSON worker aren't flooded with redundant polyline copies.
     */
    fun evaluateAtDistance(distanceMeters: Double, nowEpochMs: Long): RouteProgress {
        if (points.size < 2) return emptyRouteProgress(points.firstOrNull() ?: GeoPoint(0.0, 0.0), nowEpochMs)
        val sample = sampleSegmentAtDistance(distanceMeters)
        val remaining = (totalPolylineMeters - sample.clampedDistance).coerceAtLeast(0.0)
        val isArrived = remaining <= ARRIVAL_METERS

        val existingGeom = lastSimRemainingGeom
        val remainingGeom = if (
            existingGeom != null &&
            kotlin.math.abs(sample.clampedDistance - lastSimGeomTraveled) < SIM_GEOM_REBUILD_METERS
        ) {
            existingGeom
        } else {
            buildRemainingGeometry(sample.point, sample.segmentIndex).also {
                lastSimRemainingGeom = it
                lastSimGeomTraveled = sample.clampedDistance
            }
        }

        return buildProgress(
            snappedPoint = sample.point,
            snappedBearingDeg = sample.bearingDeg,
            crossTrackErrorMeters = 0.0,
            traveledMeters = sample.clampedDistance,
            remainingMeters = remaining,
            remainingGeometry = remainingGeom,
            isOffRoute = false,
            isArrived = isArrived,
            nowEpochMs = nowEpochMs,
        )
    }

    fun evaluate(position: GeoPoint, nowEpochMs: Long): RouteProgress {
        if (points.size < 2) return emptyRouteProgress(position, nowEpochMs)

        val proj = LocalProjection(position)
        var bestScore = Double.MAX_VALUE
        var bestDist = Double.MAX_VALUE
        var bestTraveled = 0.0
        var bestSnapped = points.first()
        var bestSegmentIdx = 0
        val prevTraveled = lastEvaluatedTraveledMeters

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
            val segLen = cumulativeMeters[i + 1] - cumulativeMeters[i]
            val candidateTraveled = cumulativeMeters[i] + t * segLen
            val continuityPenalty = if (
                prevTraveled.isFinite() &&
                (candidateTraveled < prevTraveled - CONTINUITY_BACKWARD_M ||
                    candidateTraveled > prevTraveled + CONTINUITY_FORWARD_M)
            ) {
                CONTINUITY_PENALTY_M
            } else {
                0.0
            }
            val score = err + continuityPenalty
            if (score < bestScore) {
                bestScore = score
                bestDist = err
                bestSegmentIdx = i
                bestTraveled = candidateTraveled
                bestSnapped = GeoPoint(
                    lat = proj.lat(py).coerceIn(-90.0, 90.0),
                    lon = proj.lon(px).coerceIn(-180.0, 180.0),
                )
            }
        }
        lastEvaluatedTraveledMeters = bestTraveled

        val segBearing = GeoMath.bearingDeg(points[bestSegmentIdx], points[bestSegmentIdx + 1]).toFloat()
        val remaining = (totalPolylineMeters - bestTraveled).coerceAtLeast(0.0)
        val directToDest = GeoMath.haversineMeters(position, points.last())
        val isArrived = remaining <= ARRIVAL_METERS || directToDest <= ARRIVAL_METERS
        val isOffRoute = !isArrived && bestDist >= OFF_ROUTE_METERS
        val existingGeom = lastEvalRemainingGeom
        val remainingGeom = if (
            existingGeom != null &&
            kotlin.math.abs(bestTraveled - lastEvalGeomTraveled) < EVAL_GEOM_REBUILD_METERS
        ) {
            existingGeom
        } else {
            buildRemainingGeometry(bestSnapped, bestSegmentIdx).also {
                lastEvalRemainingGeom = it
                lastEvalGeomTraveled = bestTraveled
            }
        }

        return buildProgress(
            snappedPoint = bestSnapped,
            snappedBearingDeg = segBearing,
            crossTrackErrorMeters = bestDist,
            traveledMeters = bestTraveled,
            remainingMeters = remaining,
            remainingGeometry = remainingGeom,
            isOffRoute = isOffRoute,
            isArrived = isArrived,
            nowEpochMs = nowEpochMs,
        )
    }

    private fun buildRemainingGeometry(snapped: GeoPoint, segmentIdx: Int): List<GeoPoint> {
        val remainingGeom = ArrayList<GeoPoint>((points.size - segmentIdx).coerceAtLeast(2))
        remainingGeom += snapped
        for (i in (segmentIdx + 1) until points.size) {
            remainingGeom += points[i]
        }
        return remainingGeom
    }

    private fun buildProgress(
        snappedPoint: GeoPoint,
        snappedBearingDeg: Float?,
        crossTrackErrorMeters: Double,
        traveledMeters: Double,
        remainingMeters: Double,
        remainingGeometry: List<GeoPoint>,
        isOffRoute: Boolean,
        isArrived: Boolean,
        nowEpochMs: Long,
    ): RouteProgress {
        // Find the first maneuver strictly ahead of the vehicle (skipping DEPART once we've moved past it).
        val upcomingIdx = maneuverDistances.indexOfFirst { (m, distAlong) ->
            distAlong > traveledMeters + MANEUVER_PASSED_TOLERANCE_M && m.type != ManeuverType.DEPART
        }.let { idx -> if (idx >= 0) idx else (maneuverDistances.size - 1).coerceAtLeast(0) }

        val upcoming = maneuverDistances.getOrNull(upcomingIdx)
        val distToNext = upcoming?.let { (_, distAlong) -> (distAlong - traveledMeters).coerceAtLeast(0.0) }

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

        val fractionRemaining = (remainingMeters / totalPolylineMeters).coerceIn(0.0, 1.0)
        val etaSec = if (isArrived) 0L else (route.durationSec * fractionRemaining).roundToLong().coerceAtLeast(0L)

        return RouteProgress(
            snappedPoint = snappedPoint,
            snappedBearingDeg = snappedBearingDeg,
            crossTrackErrorMeters = crossTrackErrorMeters,
            traveledMeters = traveledMeters,
            remainingMeters = remainingMeters,
            remainingGeometry = remainingGeometry,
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

    private fun emptyRouteProgress(position: GeoPoint, nowEpochMs: Long) = RouteProgress(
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
        private const val SIM_GEOM_REBUILD_METERS = 18.0
        private const val EVAL_GEOM_REBUILD_METERS = 30.0
        private const val CONTINUITY_BACKWARD_M = 30.0
        private const val CONTINUITY_FORWARD_M = 220.0
        private const val CONTINUITY_PENALTY_M = 14.0
    }
}
