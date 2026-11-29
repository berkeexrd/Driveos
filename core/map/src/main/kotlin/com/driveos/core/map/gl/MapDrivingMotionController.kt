package com.driveos.core.map.gl

import com.driveos.core.map.MapCameraMode
import com.driveos.core.map.geo.AngleMath
import com.driveos.core.map.geo.GeoMath
import com.driveos.core.map.settings.CameraViewPreset
import com.driveos.core.model.GeoPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Continuous speed-adaptive and turn-approach driving camera zoom & 3D tilt (Google Maps / Yandex Navi style).
 * Uses smooth piecewise-linear + smoothstep blending instead of hard thresholds so zoom and pitch never jump.
 * Supports [CameraViewPreset.CLOSE_3D] (default driver's-eye cockpit view), [CameraViewPreset.BALANCED_3D],
 * and [CameraViewPreset.WIDE].
 */
internal fun computeDrivingCameraZoomAndTilt(
    speedKph: Float,
    distanceToNextManeuverMeters: Double?,
    is3d: Boolean,
    preset: CameraViewPreset = CameraViewPreset.CLOSE_3D,
): Pair<Double, Double> {
    val speed = speedKph.coerceAtLeast(0f).toDouble()
    val zoomOffset = when (preset) {
        CameraViewPreset.CLOSE_3D -> 0.0
        CameraViewPreset.BALANCED_3D -> -0.7
        CameraViewPreset.WIDE -> -1.4
    }
    val tiltOffset = when (preset) {
        CameraViewPreset.CLOSE_3D -> 0.0
        CameraViewPreset.BALANCED_3D -> -6.0
        CameraViewPreset.WIDE -> -13.0
    }

    // Close driver's-eye zoom curve: keeps forks, ramps, and lane splits unmistakable at real driving speeds.
    val speedZoom = when {
        speed <= 25.0 -> 17.9
        speed <= 55.0 -> lerp(17.9, 17.3, (speed - 25.0) / 30.0)
        speed <= 90.0 -> lerp(17.3, 16.6, (speed - 55.0) / 35.0)
        speed <= 125.0 -> lerp(16.6, 16.0, (speed - 90.0) / 35.0)
        else -> 16.0
    } + zoomOffset

    val speedTilt = (when {
        speed <= 25.0 -> 57.5
        speed <= 60.0 -> lerp(57.5, 60.0, (speed - 25.0) / 35.0)
        speed <= 105.0 -> lerp(60.0, 62.0, (speed - 60.0) / 45.0)
        else -> 62.0
    } + tiltOffset).coerceIn(38.0, 62.0)

    val turnBlend = if (distanceToNextManeuverMeters == null) {
        0.0
    } else {
        val raw = ((TURN_APPROACH_START_M - distanceToNextManeuverMeters) / (TURN_APPROACH_START_M - TURN_APPROACH_PEAK_M))
            .coerceIn(0.0, 1.0)
        raw * raw * (3.0 - 2.0 * raw) // smoothstep
    }

    val turnTargetZoom = (TURN_APPROACH_ZOOM + zoomOffset).coerceAtLeast(15.5)
    val turnTargetTilt = (TURN_APPROACH_TILT + tiltOffset).coerceIn(38.0, 60.0)

    val baseZoom = lerp(speedZoom, maxOf(speedZoom, turnTargetZoom), turnBlend)
    val baseTilt = lerp(speedTilt, turnTargetTilt, turnBlend)

    return if (is3d) {
        baseZoom to baseTilt
    } else {
        (baseZoom - 0.6).coerceAtLeast(13.5) to 0.0
    }
}

private fun lerp(a: Double, b: Double, t: Double): Double = a + (b - a) * t

private const val TURN_APPROACH_START_M = 360.0
private const val TURN_APPROACH_PEAK_M = 100.0
private const val TURN_APPROACH_ZOOM = 18.4
private const val TURN_APPROACH_TILT = 56.5

/**
 * Snapshot produced on each VSync frame by [MapDrivingMotionController].
 * Drives both MapLibre's camera (`moveCamera`) and the vehicle chevron puck in exact 1-to-1 frame lockstep.
 */
internal data class DrivingMotionFrame(
    val hasPuck: Boolean,
    val puckLat: Double,
    val puckLon: Double,
    val puckHeadingDeg: Float,
    val updatePuck: Boolean,
    val updateCamera: Boolean,
    val isCameraLockedToPuck: Boolean,
    val camLat: Double,
    val camLon: Double,
    val camBearingDeg: Double,
    val camZoom: Double,
    val camTilt: Double,
    val anchorXFraction: Float,
    val anchorYFraction: Float,
    val needsMoreFrames: Boolean,
)

/**
 * Precomputed arc-length index over a route polyline for O(log N) continuous 60/90/120 Hz sampling along
 * curves, ramps, and roundabouts without corner-cutting or discrete 1 Hz jumps.
 */
private class RoutePolylineIndex(val points: List<GeoPoint>) {
    val cumulativeMeters = DoubleArray(points.size)
    val totalLengthMeters: Double

    init {
        var acc = 0.0
        for (i in 1 until points.size) {
            acc += GeoMath.haversineMeters(points[i - 1], points[i])
            cumulativeMeters[i] = acc
        }
        totalLengthMeters = acc.coerceAtLeast(1.0)
    }

    fun samplePoint(distanceMeters: Double): GeoPoint {
        val d = distanceMeters.coerceIn(0.0, totalLengthMeters)
        var lo = 0
        var hi = points.lastIndex - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulativeMeters[mid + 1] < d) lo = mid + 1 else hi = mid
        }
        val i = lo
        val start = cumulativeMeters[i]
        val end = cumulativeMeters[i + 1]
        val segLen = (end - start).coerceAtLeast(1e-6)
        val t = ((d - start) / segLen).coerceIn(0.0, 1.0)
        val a = points[i]
        val b = points[i + 1]
        return GeoPoint(
            lat = (a.lat + (b.lat - a.lat) * t).coerceIn(-90.0, 90.0),
            lon = (a.lon + (b.lon - a.lon) * t).coerceIn(-180.0, 180.0),
        )
    }

    /** Samples position + smooth lookahead tangent bearing so turns rotate continuously across vertices. */
    fun samplePointAndBearing(distanceMeters: Double, lookaheadMeters: Double = 10.0): Pair<GeoPoint, Float> {
        val d = distanceMeters.coerceIn(0.0, totalLengthMeters)
        val p = samplePoint(d)
        val aheadD = (d + lookaheadMeters).coerceAtMost(totalLengthMeters)
        val bearing = if (aheadD - d >= 0.5) {
            GeoMath.bearingDeg(p, samplePoint(aheadD)).toFloat()
        } else {
            val behindD = (d - lookaheadMeters).coerceAtLeast(0.0)
            if (d - behindD >= 0.5) GeoMath.bearingDeg(samplePoint(behindD), p).toFloat() else 0f
        }
        return p to bearing
    }
}

/**
 * Unified 60/90/120 Hz VSync motion controller for driving navigation:
 * - **Active on-route mode**: runs a continuous phase-locked velocity controller along the route polyline
 *   arc-length (`curRouteS`), advancing smoothly around curves and ramps at native display refresh rate with
 *   zero 1 Hz stepping, zero freezes when slightly ahead of a delayed GPS fix, and zero corner-cutting.
 * - **Free-drive / off-route mode**: glides smoothly at constant velocity with burst-protected cadence
 *   estimation, zero-freeze phase correction, and heading-aligned dead-reckoning across late 1 Hz GPS epochs.
 * - Moves the 3D/2D follow camera in exact 1-to-1 lockstep with the puck via frame-synced `moveCamera`.
 * - Immediately yields camera control on user touch gestures without waiting for Compose recomposition.
 * - Automatically goes idle (`needsMoreFrames == false`) when stationary so the VSync loop consumes 0% CPU.
 */
internal class MapDrivingMotionController {
    private var hasPuck = false

    // Raw input deduplication (kept strictly separate from interpolated segment endpoints so unrelated
    // Compose recompositions never masquerade as bursty GPS fixes or poison cadence estimation).
    private var lastInputLat = Double.NaN
    private var lastInputLon = Double.NaN
    private var lastInputRouteS = Double.NaN

    // 2D free-drive / off-route interpolation + dead-reckoning state.
    private var segStartLat = 0.0
    private var segStartLon = 0.0
    private var segEndLat = 0.0
    private var segEndLon = 0.0
    private var segElapsedSec = 0.0
    private var segDurationSec = 0.0
    private var segVelLatPerSec = 0.0
    private var segVelLonPerSec = 0.0
    private var deadReckonAllowed = false
    private var deadReckonElapsedSec = 0.0

    // Route-polyline phase-locked continuous motion state.
    private var cachedRoutePoints: List<GeoPoint>? = null
    private var routeIndex: RoutePolylineIndex? = null
    private var routeModeActive = false
    private var routeRealGpsMode = false
    private var curRouteS = 0.0
    private var targetRouteS = 0.0
    private var prevTargetRouteS = Double.NaN
    private var routeTimeSinceFixSec = 0.0
    private var smoothedRoadSpeedMps = 0.0
    private var hasRouteSpeedEstimate = false
    private var curRouteSpeedMps = 0.0
    private var routeSimStartS = 0.0
    private var routeSimElapsedSec = 0.0
    private var routeSimDurationSec = 0.0

    // Sample cadence estimator (burst-protected against duplicate multi-provider callbacks).
    private var lastSampleNanos = Long.MIN_VALUE
    private var hasMeasuredCadence = false
    private var emaSampleIntervalSec = DEFAULT_SAMPLE_INTERVAL_SEC
    private var consecutiveFastSamples = 0

    // Current rendered vehicle puck state.
    private var curPuckLat = 0.0
    private var curPuckLon = 0.0
    private var curPuckHeadingDeg = 0f
    private var hasHeading = false
    private var targetHeadingDeg: Float? = null

    private var lastComposedMode: MapCameraMode? = null
    private var activeCameraMode: MapCameraMode = MapCameraMode.FOLLOW_3D
    private var cameraViewPreset: CameraViewPreset = CameraViewPreset.CLOSE_3D
    private var targetSpeedKph = 0f
    private var targetDistToManeuver: Double? = null
    private var hasRoute = false
    private var anchorXFraction = 0.5f
    private var anchorYFraction = 0.68f
    private var userZoomOffset = 0.0

    private var cameraSeeded = false
    private var needsSeedFromMap = false
    private var camLat = 0.0
    private var camLon = 0.0
    private var camBearingDeg = 0.0
    private var camZoom = 17.6
    private var camTilt = 58.0
    private var camCatchupRemainingSec = 0.0

    // Last rendered values for strict diff-gating (avoid redundant native JNI/GeoJSON calls when stationary).
    private var lastRenderedHasPuck: Boolean? = null
    private var lastRenderedPuckLat = Double.NaN
    private var lastRenderedPuckLon = Double.NaN
    private var lastRenderedPuckHeading = Float.NaN

    private var lastRenderedCamLat = Double.NaN
    private var lastRenderedCamLon = Double.NaN
    private var lastRenderedCamBearing = Double.NaN
    private var lastRenderedCamZoom = Double.NaN
    private var lastRenderedCamTilt = Double.NaN
    private var lastRenderedAnchorX = Float.NaN
    private var lastRenderedAnchorY = Float.NaN

    private var dirty = false

    val currentCameraMode: MapCameraMode get() = activeCameraMode
    val pendingSeedFromMap: Boolean get() = needsSeedFromMap

    /**
     * Pushes latest Compose/navigation state into the motion controller without triggering recomposition.
     * Returns `true` if the VSync loop should wake up to animate or render a change.
     */
    fun updateInputs(
        location: GeoPoint?,
        headingDeg: Float?,
        speedKph: Float,
        distanceToNextManeuverMeters: Double?,
        hasRoute: Boolean,
        cameraMode: MapCameraMode,
        anchorXFraction: Float,
        anchorYFraction: Float,
        nowNanos: Long,
        cameraViewPreset: CameraViewPreset = CameraViewPreset.CLOSE_3D,
        routeGeometry: List<GeoPoint>? = null,
        routeTraveledMeters: Double? = null,
        isOffRoute: Boolean = false,
    ): Boolean {
        var woke = false

        // Refresh precomputed route polyline index only when route identity changes (O(N) once per route).
        if (routeGeometry !== cachedRoutePoints) {
            cachedRoutePoints = routeGeometry
            routeIndex = if (routeGeometry != null && routeGeometry.size >= 2) {
                RoutePolylineIndex(routeGeometry)
            } else {
                null
            }
            if (routeIndex == null) {
                resetRouteMotionState()
            } else if (routeModeActive) {
                // Reroute or alternative route switch: re-anchor cleanly on next sample.
                routeModeActive = false
                prevTargetRouteS = Double.NaN
                lastInputRouteS = Double.NaN
            }
        }

        // Only adopt Compose's cameraMode when it actually changed from the last composed mode,
        // preventing an in-flight stale recomposition from overriding an immediate user pan gesture.
        if (lastComposedMode != cameraMode) {
            val prevActive = activeCameraMode
            lastComposedMode = cameraMode
            activeCameraMode = cameraMode
            if (isTrackedMode(cameraMode) && !isTrackedMode(prevActive)) {
                needsSeedFromMap = cameraSeeded
                camCatchupRemainingSec = if (cameraSeeded) CATCHUP_DURATION_SEC else 0.0
                woke = true
            } else if (cameraMode != prevActive) {
                if (!isTrackedMode(cameraMode)) {
                    camCatchupRemainingSec = 0.0
                    needsSeedFromMap = false
                }
                woke = true
            }
        }

        if (this.targetSpeedKph != speedKph ||
            this.targetDistToManeuver != distanceToNextManeuverMeters ||
            this.hasRoute != hasRoute ||
            this.anchorXFraction != anchorXFraction ||
            this.anchorYFraction != anchorYFraction ||
            this.cameraViewPreset != cameraViewPreset
        ) {
            this.targetSpeedKph = speedKph
            this.targetDistToManeuver = distanceToNextManeuverMeters
            this.hasRoute = hasRoute
            this.anchorXFraction = anchorXFraction
            this.anchorYFraction = anchorYFraction
            this.cameraViewPreset = cameraViewPreset
            if (isTrackedMode(activeCameraMode) && hasPuck) {
                woke = true
            }
        }

        val activeRouteIdx = if (!isOffRoute && routeTraveledMeters != null) routeIndex else null
        if (activeRouteIdx == null && routeModeActive) {
            // Transitioned off-route or stopped guidance: seamlessly continue 2D motion from current puck position.
            resetRouteMotionState()
            if (hasPuck) {
                segStartLat = curPuckLat
                segStartLon = curPuckLon
                segEndLat = curPuckLat
                segEndLon = curPuckLon
                segElapsedSec = 0.0
                segDurationSec = 0.0
                deadReckonAllowed = false
                deadReckonElapsedSec = 0.0
            }
        }

        if (location == null) {
            if (hasPuck) {
                hasPuck = false
                lastInputLat = Double.NaN
                lastInputLon = Double.NaN
                lastInputRouteS = Double.NaN
                segDurationSec = 0.0
                segElapsedSec = 0.0
                hasMeasuredCadence = false
                consecutiveFastSamples = 0
                deadReckonAllowed = false
                deadReckonElapsedSec = 0.0
                segVelLatPerSec = 0.0
                segVelLonPerSec = 0.0
                resetRouteMotionState()
                woke = true
            }
        } else {
            val isNewTarget = if (activeRouteIdx != null && routeTraveledMeters != null) {
                !hasPuck ||
                    !routeModeActive ||
                    routeTraveledMeters != lastInputRouteS ||
                    location.lat != lastInputLat ||
                    location.lon != lastInputLon
            } else {
                !hasPuck || location.lat != lastInputLat || location.lon != lastInputLon
            }

            if (isNewTarget) {
                val measuredSec = if (lastSampleNanos != Long.MIN_VALUE && nowNanos > lastSampleNanos) {
                    (nowNanos - lastSampleNanos) / 1_000_000_000.0
                } else {
                    Double.NaN
                }
                lastInputLat = location.lat
                lastInputLon = location.lon
                lastInputRouteS = routeTraveledMeters ?: Double.NaN

                if (activeRouteIdx != null && routeTraveledMeters != null) {
                    handleRouteSample(
                        idx = activeRouteIdx,
                        traveledM = routeTraveledMeters,
                        headingDeg = headingDeg,
                        speedKph = speedKph,
                        measuredSec = measuredSec,
                    )
                } else {
                    handleFreeDriveSample(
                        location = location,
                        headingDeg = headingDeg,
                        speedKph = speedKph,
                        measuredSec = measuredSec,
                    )
                }
                lastSampleNanos = nowNanos
                woke = true
            } else if (routeModeActive && routeRealGpsMode && speedKph < STATIONARY_SPEED_KPH && smoothedRoadSpeedMps > 0.0) {
                // Speed dropped to zero between identical GPS fixes (e.g. OBD or quick stop update) -> decelerate smoothly.
                smoothedRoadSpeedMps = 0.0
                woke = true
            }
        }

        if (headingDeg != null && !(routeModeActive && curRouteSpeedMps >= ROUTE_BEARING_MIN_MPS)) {
            if (!hasHeading) {
                curPuckHeadingDeg = AngleMath.normalize(headingDeg)
                targetHeadingDeg = curPuckHeadingDeg
                hasHeading = true
                woke = true
            } else if (targetHeadingDeg != headingDeg) {
                targetHeadingDeg = headingDeg
                woke = true
            }
        }

        if (woke) dirty = true
        return woke
    }

    private fun handleRouteSample(
        idx: RoutePolylineIndex,
        traveledM: Double,
        headingDeg: Float?,
        speedKph: Float,
        measuredSec: Double,
    ) {
        val newTargetS = traveledM.coerceIn(0.0, idx.totalLengthMeters)
        val (snappedPt, roadBearing) = idx.samplePointAndBearing(newTargetS)
        val jumpFromCurrentM = if (hasPuck) {
            GeoMath.haversineMeters(GeoPoint(curPuckLat, curPuckLon), snappedPt)
        } else {
            Double.MAX_VALUE
        }
        val shouldSnap = !hasPuck ||
            jumpFromCurrentM > SNAP_TELEPORT_METERS ||
            (routeModeActive && newTargetS < curRouteS - MAX_ROUTE_BACKWARD_HOLD_M)

        if (shouldSnap) {
            val wasFirstPuck = !hasPuck
            hasPuck = true
            routeModeActive = true
            curRouteS = newTargetS
            targetRouteS = newTargetS
            prevTargetRouteS = newTargetS
            routeTimeSinceFixSec = 0.0
            curPuckLat = snappedPt.lat
            curPuckLon = snappedPt.lon
            smoothedRoadSpeedMps = 0.0
            hasRouteSpeedEstimate = false
            curRouteSpeedMps = 0.0
            hasMeasuredCadence = false
            emaSampleIntervalSec = DEFAULT_SAMPLE_INTERVAL_SEC
            consecutiveFastSamples = 0
            // Wait for a second live fix before predictive coasting so stale last-known fixes never ghost-drive.
            routeRealGpsMode = false
            routeSimStartS = newTargetS
            routeSimElapsedSec = 0.0
            routeSimDurationSec = 0.0
            targetHeadingDeg = roadBearing
            if (!hasHeading) {
                curPuckHeadingDeg = AngleMath.normalize(headingDeg ?: roadBearing)
                hasHeading = true
            }
            if ((wasFirstPuck || jumpFromCurrentM > SNAP_TELEPORT_METERS) && isTrackedMode(activeCameraMode)) {
                snapCameraTo(snappedPt.lat, snappedPt.lon, headingDeg ?: roadBearing)
            }
            return
        }

        if (!routeModeActive) {
            // Smoothly enter route-polyline mode from nearby 2D free-drive without snapping camera.
            routeModeActive = true
            curRouteS = newTargetS
            prevTargetRouteS = newTargetS
            curRouteSpeedMps = (speedKph / 3.6).coerceAtLeast(0.0)
            smoothedRoadSpeedMps = curRouteSpeedMps
            hasRouteSpeedEstimate = curRouteSpeedMps >= ROUTE_MIN_CRUISE_MPS
            routeSimStartS = newTargetS
            routeSimElapsedSec = 0.0
            routeSimDurationSec = 0.0
        }

        updateMeasuredCadence(measuredSec)

        val deltaS = if (prevTargetRouteS.isFinite()) newTargetS - prevTargetRouteS else 0.0
        val gpsMps = (speedKph / 3.6).coerceAtLeast(0.0)
        val impliedMps = if (measuredSec.isFinite() && measuredSec in 0.20..3.5 && deltaS > 0.3) {
            (deltaS / measuredSec).coerceIn(0.0, MAX_PLAUSIBLE_MPS)
        } else {
            null
        }
        val rawRoadMps = when {
            gpsMps >= 1.0 && impliedMps != null -> gpsMps * 0.60 + impliedMps * 0.40
            gpsMps >= 1.0 -> gpsMps
            impliedMps != null -> impliedMps
            else -> gpsMps
        }

        if (rawRoadMps < 0.6 && deltaS < 1.0) {
            smoothedRoadSpeedMps = 0.0
            hasRouteSpeedEstimate = true
        } else if (!hasRouteSpeedEstimate) {
            smoothedRoadSpeedMps = rawRoadMps
            hasRouteSpeedEstimate = true
        } else {
            val alpha = if (rawRoadMps < smoothedRoadSpeedMps) 0.55 else 0.40
            smoothedRoadSpeedMps += (rawRoadMps - smoothedRoadSpeedMps) * alpha
        }

        routeRealGpsMode = if (hasMeasuredCadence) {
            emaSampleIntervalSec >= REAL_GPS_CADENCE_THRESHOLD_SEC
        } else if (deltaS >= 2.0 && gpsMps >= 1.2) {
            (deltaS / gpsMps) >= REAL_GPS_CADENCE_THRESHOLD_SEC
        } else {
            gpsMps >= IMMEDIATE_ROUTE_PREDICT_MPS
        }

        targetRouteS = newTargetS
        prevTargetRouteS = newTargetS
        routeTimeSinceFixSec = 0.0

        if (!routeRealGpsMode) {
            routeSimStartS = curRouteS
            routeSimElapsedSec = 0.0
            routeSimDurationSec = (emaSampleIntervalSec * 1.05).coerceIn(MIN_SAMPLE_INTERVAL_SEC, MAX_GLIDE_SEC)
        }
    }

    private fun handleFreeDriveSample(
        location: GeoPoint,
        headingDeg: Float?,
        speedKph: Float,
        measuredSec: Double,
    ) {
        val jumpMeters = if (hasPuck) {
            GeoMath.haversineMeters(GeoPoint(curPuckLat, curPuckLon), location)
        } else {
            Double.MAX_VALUE
        }
        if (!hasPuck || jumpMeters > SNAP_TELEPORT_METERS) {
            hasPuck = true
            segStartLat = location.lat
            segStartLon = location.lon
            segEndLat = location.lat
            segEndLon = location.lon
            curPuckLat = location.lat
            curPuckLon = location.lon
            segElapsedSec = 0.0
            segDurationSec = 0.0
            hasMeasuredCadence = false
            emaSampleIntervalSec = DEFAULT_SAMPLE_INTERVAL_SEC
            consecutiveFastSamples = 0
            deadReckonAllowed = false
            deadReckonElapsedSec = 0.0
            segVelLatPerSec = 0.0
            segVelLonPerSec = 0.0
            if ((!cameraSeeded || jumpMeters > SNAP_TELEPORT_METERS) && isTrackedMode(activeCameraMode)) {
                snapCameraTo(location.lat, location.lon, headingDeg ?: 0f)
            }
            return
        }

        updateMeasuredCadence(measuredSec)

        // Guard against backward jerks when dead-reckoning slightly led a delayed/slower 1 Hz GPS fix.
        // CRITICAL: Never freeze (segDurationSec = 0 / deadReckonAllowed = false)! Keep gliding smoothly
        // forward at reduced cruise speed so the next GPS fix catches up seamlessly with zero frameskip.
        val dLatToTarget = location.lat - curPuckLat
        val dLonToTarget = location.lon - curPuckLon
        val ledSlightlyPastFix = deadReckonElapsedSec > 0.0 &&
            jumpMeters < MAX_BACKWARD_GUARD_METERS &&
            speedKph >= DEAD_RECKON_MIN_SPEED_KPH &&
            (dLatToTarget * segVelLatPerSec + dLonToTarget * segVelLonPerSec) < 0.0

        if (ledSlightlyPastFix) {
            val leadFraction = (jumpMeters / MAX_BACKWARD_GUARD_METERS).coerceIn(0.0, 1.0)
            val easeFactor = lerp(0.76, 0.42, leadFraction)
            val speedMps = (speedKph / 3.6) * easeFactor
            val hdgRad = Math.toRadians((headingDeg ?: targetHeadingDeg ?: curPuckHeadingDeg).toDouble())
            val metersPerDegLat = 111_320.0
            val metersPerDegLon = (111_320.0 * cos(Math.toRadians(curPuckLat))).coerceAtLeast(1_000.0)
            segVelLatPerSec = (cos(hdgRad) * speedMps) / metersPerDegLat
            segVelLonPerSec = (sin(hdgRad) * speedMps) / metersPerDegLon
            segStartLat = curPuckLat
            segStartLon = curPuckLon
            segEndLat = curPuckLat
            segEndLon = curPuckLon
            segElapsedSec = 0.0
            segDurationSec = 0.0
            deadReckonAllowed = true
            deadReckonElapsedSec = 0.0
            return
        }

        segStartLat = curPuckLat
        segStartLon = curPuckLon
        segEndLat = location.lat
        segEndLon = location.lon
        segElapsedSec = 0.0
        deadReckonElapsedSec = 0.0

        val baseDurationSec = if (hasMeasuredCadence) {
            emaSampleIntervalSec * 1.05
        } else if (speedKph >= 4f && jumpMeters >= 1.5) {
            jumpMeters / (speedKph / 3.6)
        } else {
            emaSampleIntervalSec * 1.05
        }
        segDurationSec = baseDurationSec.coerceIn(MIN_SAMPLE_INTERVAL_SEC, MAX_GLIDE_SEC)

        val realGpsCadence = (hasMeasuredCadence && emaSampleIntervalSec >= REAL_GPS_CADENCE_THRESHOLD_SEC) ||
            (!hasMeasuredCadence && segDurationSec >= REAL_GPS_CADENCE_THRESHOLD_SEC)
        if (realGpsCadence &&
            speedKph >= DEAD_RECKON_MIN_SPEED_KPH &&
            jumpMeters >= DEAD_RECKON_MIN_MOVE_METERS
        ) {
            val rawSpeedMps = jumpMeters / segDurationSec
            val maxSpeedMps = (speedKph / 3.6) * 1.12
            val scale = if (rawSpeedMps > maxSpeedMps && rawSpeedMps > 1e-6) {
                maxSpeedMps / rawSpeedMps
            } else {
                1.0
            }
            segVelLatPerSec = ((segEndLat - segStartLat) / segDurationSec) * scale
            segVelLonPerSec = ((segEndLon - segStartLon) / segDurationSec) * scale
            deadReckonAllowed = true
        } else {
            segVelLatPerSec = 0.0
            segVelLonPerSec = 0.0
            deadReckonAllowed = false
        }
    }

    private fun updateMeasuredCadence(measuredSec: Double) {
        if (!measuredSec.isFinite() || measuredSec !in 0.08..3.0) return
        if (!hasMeasuredCadence) {
            hasMeasuredCadence = true
            emaSampleIntervalSec = measuredSec.coerceIn(MIN_SAMPLE_INTERVAL_SEC, MAX_SAMPLE_INTERVAL_SEC)
            consecutiveFastSamples = if (measuredSec < BURST_FAST_THRESHOLD_SEC) 1 else 0
            return
        }
        if (emaSampleIntervalSec >= REAL_GPS_CADENCE_THRESHOLD_SEC && measuredSec < BURST_FAST_THRESHOLD_SEC) {
            // Require two consecutive fast ticks before dropping a real 1 Hz GPS cadence into simulation speed,
            // so a single multi-provider or NMEA burst cannot collapse glide duration into sprint-and-freeze.
            consecutiveFastSamples++
            if (consecutiveFastSamples < 2) return
        } else {
            consecutiveFastSamples = 0
        }
        emaSampleIntervalSec = (emaSampleIntervalSec * 0.65 + measuredSec * 0.35)
            .coerceIn(MIN_SAMPLE_INTERVAL_SEC, MAX_SAMPLE_INTERVAL_SEC)
    }

    private fun snapCameraTo(lat: Double, lon: Double, bearingDeg: Float) {
        val is3d = activeCameraMode == MapCameraMode.FOLLOW_3D
        val (z, tilt) = desiredZoomAndTilt(is3d)
        camLat = lat
        camLon = lon
        camBearingDeg = if (is3d) bearingDeg.toDouble() else 0.0
        camZoom = z
        camTilt = tilt
        cameraSeeded = true
        needsSeedFromMap = false
        camCatchupRemainingSec = 0.0
    }

    private fun resetRouteMotionState() {
        routeModeActive = false
        routeRealGpsMode = false
        curRouteS = 0.0
        targetRouteS = 0.0
        prevTargetRouteS = Double.NaN
        routeTimeSinceFixSec = 0.0
        smoothedRoadSpeedMps = 0.0
        hasRouteSpeedEstimate = false
        curRouteSpeedMps = 0.0
        routeSimStartS = 0.0
        routeSimElapsedSec = 0.0
        routeSimDurationSec = 0.0
    }

    /** Called synchronously from MapLibre's gesture listener so the VSync loop never fights user touch panning. */
    fun onUserGestureImmediate() {
        activeCameraMode = MapCameraMode.FREE
        camCatchupRemainingSec = 0.0
        needsSeedFromMap = false
    }

    /** Seeds camera state from MapLibre's live camera position right before flying back into tracked follow. */
    fun seedCameraFromMap(
        lat: Double,
        lon: Double,
        bearingDeg: Double,
        zoom: Double,
        tilt: Double,
        smoothCatchup: Boolean,
    ) {
        camLat = lat
        camLon = lon
        camBearingDeg = bearingDeg
        camZoom = zoom
        camTilt = tilt
        cameraSeeded = true
        needsSeedFromMap = false
        camCatchupRemainingSec = if (smoothCatchup) CATCHUP_DURATION_SEC else 0.0
        dirty = true
    }

    /** Explicitly requests smooth recenter to the vehicle and clears any manual zoom offset. */
    fun requestRecenter(targetMode: MapCameraMode) {
        userZoomOffset = 0.0
        activeCameraMode = targetMode
        lastComposedMode = targetMode
        if (cameraSeeded) {
            needsSeedFromMap = true
            camCatchupRemainingSec = CATCHUP_DURATION_SEC
        }
        dirty = true
    }

    /** Adjusts user zoom preference smoothly while staying in tracked follow mode. */
    fun adjustFollowZoom(delta: Double) {
        userZoomOffset = (userZoomOffset + delta).coerceIn(-4.0, 2.5)
        dirty = true
    }

    /** Forces next frame to re-push vehicle overlay after a style reload. */
    fun invalidateRenderedPuck() {
        lastRenderedHasPuck = null
        lastRenderedPuckLat = Double.NaN
        lastRenderedPuckLon = Double.NaN
        lastRenderedPuckHeading = Float.NaN
        dirty = true
    }

    /** Forces next frame to re-apply camera padding after MapView size/layout changes. */
    fun invalidateRenderedCamera() {
        lastRenderedAnchorX = Float.NaN
        lastRenderedAnchorY = Float.NaN
        dirty = true
    }

    /** Advances puck glide + camera tracking by [dtSec] seconds and returns the unified frame state. */
    fun step(dtSec: Double): DrivingMotionFrame {
        val dt = dtSec.coerceIn(0.0, MAX_FRAME_DT_SEC)
        var motionActive = false

        // 1. Advance vehicle puck smoothly via route-polyline PLL or 2D continuous road glider.
        if (hasPuck) {
            val activeIdx = if (routeModeActive) routeIndex else null
            if (activeIdx != null) {
                motionActive = stepRoutePolylineMotion(activeIdx, dt) || motionActive
            } else {
                motionActive = stepFreeDriveMotion(dt) || motionActive
            }

            // 2. Smooth shortest-arc heading filter.
            val tgtHeading = targetHeadingDeg
            if (tgtHeading != null) {
                val unwrapped = AngleMath.unwrappedTarget(curPuckHeadingDeg, tgtHeading)
                val diff = unwrapped - curPuckHeadingDeg
                if (abs(diff) > HEADING_SETTLE_EPS_DEG) {
                    val alpha = expAlpha(dt, PUCK_HEADING_TAU_SEC)
                    curPuckHeadingDeg += diff * alpha.toFloat()
                    motionActive = true
                } else {
                    curPuckHeadingDeg = unwrapped
                }
            }
        }

        val normalizedPuckHeading = if (hasHeading) AngleMath.normalize(curPuckHeadingDeg) else 0f

        // 3. Unified camera tracking in FOLLOW_3D / FOLLOW_2D (1:1 lockstep with puck once caught up).
        val trackingCamera = isTrackedMode(activeCameraMode) && hasPuck
        if (trackingCamera) {
            val is3d = activeCameraMode == MapCameraMode.FOLLOW_3D
            val (desiredZoom, desiredTilt) = desiredZoomAndTilt(is3d)
            val desiredBearingRaw = if (is3d) normalizedPuckHeading.toDouble() else 0.0

            if (!cameraSeeded) {
                camLat = curPuckLat
                camLon = curPuckLon
                camBearingDeg = desiredBearingRaw
                camZoom = desiredZoom
                camTilt = desiredTilt
                cameraSeeded = true
            } else {
                val inCatchup = camCatchupRemainingSec > 0.0
                if (inCatchup) {
                    camCatchupRemainingSec = (camCatchupRemainingSec - dt).coerceAtLeast(0.0)
                    val posAlpha = expAlpha(dt, CATCHUP_POS_TAU_SEC)
                    camLat += (curPuckLat - camLat) * posAlpha
                    camLon += (curPuckLon - camLon) * posAlpha
                    val errDeg = abs(curPuckLat - camLat) + abs(curPuckLon - camLon)
                    if (camCatchupRemainingSec <= 0.0 && errDeg < POS_LOCK_EPS_DEG) {
                        camLat = curPuckLat
                        camLon = curPuckLon
                    } else if (errDeg >= POS_LOCK_EPS_DEG) {
                        // Extend softly until visually converged so lock-in has zero snap.
                        if (camCatchupRemainingSec <= 0.0) camCatchupRemainingSec = 0.05
                        motionActive = true
                    } else {
                        camCatchupRemainingSec = 0.0
                        camLat = curPuckLat
                        camLon = curPuckLon
                    }
                } else {
                    // Exact 1:1 lockstep with the interpolated vehicle puck: zero rubber-banding!
                    camLat = curPuckLat
                    camLon = curPuckLon
                }

                val bearingTau = if (inCatchup) CATCHUP_BEARING_TAU_SEC else CAM_BEARING_TAU_SEC
                val unwrappedCamTarget = AngleMath.unwrappedTarget(camBearingDeg.toFloat(), desiredBearingRaw.toFloat()).toDouble()
                val bearingDiff = unwrappedCamTarget - camBearingDeg
                if (abs(bearingDiff) > CAM_BEARING_SETTLE_EPS_DEG) {
                    camBearingDeg += bearingDiff * expAlpha(dt, bearingTau)
                    motionActive = true
                } else {
                    camBearingDeg = unwrappedCamTarget
                }

                val zoomTau = if (inCatchup) CATCHUP_ZOOM_TAU_SEC else CAM_ZOOM_TAU_SEC
                val zoomDiff = desiredZoom - camZoom
                if (abs(zoomDiff) > CAM_ZOOM_SETTLE_EPS) {
                    camZoom += zoomDiff * expAlpha(dt, zoomTau)
                    motionActive = true
                } else {
                    camZoom = desiredZoom
                }

                val tiltTau = if (inCatchup) CATCHUP_TILT_TAU_SEC else CAM_TILT_TAU_SEC
                val tiltDiff = desiredTilt - camTilt
                if (abs(tiltDiff) > CAM_TILT_SETTLE_EPS) {
                    camTilt += tiltDiff * expAlpha(dt, tiltTau)
                    motionActive = true
                } else {
                    camTilt = desiredTilt
                }
            }
        }

        // 4. Diff-gate native updates so stationary frames send zero JNI / GeoJSON traffic.
        val updatePuck = lastRenderedHasPuck != hasPuck ||
            (hasPuck && (
                lastRenderedPuckLat.isNaN() ||
                    abs(curPuckLat - lastRenderedPuckLat) > RENDER_POS_EPS_DEG ||
                    abs(curPuckLon - lastRenderedPuckLon) > RENDER_POS_EPS_DEG ||
                    lastRenderedPuckHeading.isNaN() ||
                    abs(AngleMath.shortestDelta(lastRenderedPuckHeading, normalizedPuckHeading)) > RENDER_HEADING_EPS_DEG
                ))

        if (updatePuck) {
            lastRenderedHasPuck = hasPuck
            if (hasPuck) {
                lastRenderedPuckLat = curPuckLat
                lastRenderedPuckLon = curPuckLon
                lastRenderedPuckHeading = normalizedPuckHeading
            }
        }

        val normalizedCamBearing = AngleMath.normalize(camBearingDeg.toFloat()).toDouble()
        val updateCamera = trackingCamera && (
            lastRenderedCamLat.isNaN() ||
                abs(camLat - lastRenderedCamLat) > RENDER_POS_EPS_DEG ||
                abs(camLon - lastRenderedCamLon) > RENDER_POS_EPS_DEG ||
                lastRenderedCamBearing.isNaN() ||
                abs(AngleMath.shortestDelta(lastRenderedCamBearing.toFloat(), normalizedCamBearing.toFloat())) > RENDER_CAM_BEARING_EPS_DEG ||
                lastRenderedCamZoom.isNaN() ||
                abs(camZoom - lastRenderedCamZoom) > RENDER_CAM_ZOOM_EPS ||
                lastRenderedCamTilt.isNaN() ||
                abs(camTilt - lastRenderedCamTilt) > RENDER_CAM_TILT_EPS ||
                lastRenderedAnchorX != anchorXFraction ||
                lastRenderedAnchorY != anchorYFraction
            )

        if (updateCamera) {
            lastRenderedCamLat = camLat
            lastRenderedCamLon = camLon
            lastRenderedCamBearing = normalizedCamBearing
            lastRenderedCamZoom = camZoom
            lastRenderedCamTilt = camTilt
            lastRenderedAnchorX = anchorXFraction
            lastRenderedAnchorY = anchorYFraction
        }

        val isCameraLockedToPuck = trackingCamera &&
            camCatchupRemainingSec <= 0.0 &&
            abs(camLat - curPuckLat) <= 1e-7 &&
            abs(camLon - curPuckLon) <= 1e-7

        dirty = motionActive
        return DrivingMotionFrame(
            hasPuck = hasPuck,
            puckLat = curPuckLat,
            puckLon = curPuckLon,
            puckHeadingDeg = normalizedPuckHeading,
            updatePuck = updatePuck,
            updateCamera = updateCamera,
            isCameraLockedToPuck = isCameraLockedToPuck,
            camLat = camLat,
            camLon = camLon,
            camBearingDeg = normalizedCamBearing,
            camZoom = camZoom,
            camTilt = camTilt,
            anchorXFraction = anchorXFraction,
            anchorYFraction = anchorYFraction,
            needsMoreFrames = motionActive,
        )
    }

    private fun stepRoutePolylineMotion(idx: RoutePolylineIndex, dt: Double): Boolean {
        if (!routeRealGpsMode) {
            // High-cadence simulation (4–5 Hz): smooth exact interpolation along the route polyline.
            var active = false
            if (routeSimDurationSec > 1e-6 && routeSimElapsedSec < routeSimDurationSec) {
                routeSimElapsedSec = (routeSimElapsedSec + dt).coerceAtMost(routeSimDurationSec)
                val t = (routeSimElapsedSec / routeSimDurationSec).coerceIn(0.0, 1.0)
                curRouteS = lerp(routeSimStartS, targetRouteS, t).coerceIn(0.0, idx.totalLengthMeters)
                active = t < 1.0
            } else {
                curRouteS = targetRouteS.coerceIn(0.0, idx.totalLengthMeters)
            }
            val (pt, roadBearing) = idx.samplePointAndBearing(curRouteS)
            curPuckLat = pt.lat
            curPuckLon = pt.lon
            curRouteSpeedMps = if (active) smoothedRoadSpeedMps else 0.0
            if (active || !hasHeading) {
                targetHeadingDeg = roadBearing
                if (!hasHeading) {
                    curPuckHeadingDeg = AngleMath.normalize(roadBearing)
                    hasHeading = true
                }
            }
            return active
        }

        // Real 1 Hz car GPS: continuous phase-locked velocity controller along the exact route polyline.
        routeTimeSinceFixSec += dt
        val coastSpeedMps: Double
        val predictedAdvanceM: Double
        if (smoothedRoadSpeedMps >= ROUTE_MIN_CRUISE_MPS) {
            if (routeTimeSinceFixSec <= ROUTE_FULL_COAST_SEC) {
                coastSpeedMps = smoothedRoadSpeedMps
                predictedAdvanceM = smoothedRoadSpeedMps * routeTimeSinceFixSec
            } else if (routeTimeSinceFixSec < ROUTE_MAX_COAST_SEC) {
                val extraT = routeTimeSinceFixSec - ROUTE_FULL_COAST_SEC
                val decay = exp(-extraT / ROUTE_COAST_DECAY_TAU_SEC)
                coastSpeedMps = smoothedRoadSpeedMps * decay
                predictedAdvanceM = smoothedRoadSpeedMps * (
                    ROUTE_FULL_COAST_SEC +
                        ROUTE_COAST_DECAY_TAU_SEC * (1.0 - decay)
                    )
            } else {
                coastSpeedMps = 0.0
                val maxDecay = exp(-(ROUTE_MAX_COAST_SEC - ROUTE_FULL_COAST_SEC) / ROUTE_COAST_DECAY_TAU_SEC)
                predictedAdvanceM = smoothedRoadSpeedMps * (
                    ROUTE_FULL_COAST_SEC +
                        ROUTE_COAST_DECAY_TAU_SEC * (1.0 - maxDecay)
                    )
            }
        } else {
            coastSpeedMps = 0.0
            predictedAdvanceM = 0.0
        }

        val desiredS = (targetRouteS + predictedAdvanceM).coerceIn(0.0, idx.totalLengthMeters)
        val errorM = desiredS - curRouteS
        val phaseCorrectionMps = errorM / ROUTE_PHASE_LOCK_TAU_SEC
        val rawCmdSpeed = coastSpeedMps + phaseCorrectionMps

        // Never go backwards on a forward route; keep a smooth positive floor while moving even if we
        // slightly led a delayed/slower fix so the vehicle eases smoothly instead of freezing!
        val minForwardSpeed = if (coastSpeedMps >= 2.0 && errorM > -22.0) {
            coastSpeedMps * 0.35
        } else {
            0.0
        }
        val maxForwardSpeed = maxOf(coastSpeedMps * 1.55, coastSpeedMps + 8.0, 12.0)
        val targetCmdSpeed = rawCmdSpeed.coerceIn(minForwardSpeed, maxForwardSpeed)

        // Smooth C1 speed adjustment across GPS updates so velocity changes feel hydraulic, never jerky.
        if (dt > 0.0) {
            val speedAlpha = expAlpha(dt, ROUTE_SPEED_SMOOTH_TAU_SEC)
            curRouteSpeedMps += (targetCmdSpeed - curRouteSpeedMps) * speedAlpha
            curRouteS = (curRouteS + curRouteSpeedMps * dt).coerceIn(0.0, idx.totalLengthMeters)
        } else if (curRouteSpeedMps <= 0.0 && targetCmdSpeed > 0.0) {
            curRouteSpeedMps = targetCmdSpeed
        }

        val (pt, roadBearing) = idx.samplePointAndBearing(curRouteS)
        curPuckLat = pt.lat
        curPuckLon = pt.lon
        if (curRouteSpeedMps >= ROUTE_BEARING_MIN_MPS || !hasHeading) {
            targetHeadingDeg = roadBearing
            if (!hasHeading) {
                curPuckHeadingDeg = AngleMath.normalize(roadBearing)
                hasHeading = true
            }
        }

        val atRouteEnd = curRouteS >= idx.totalLengthMeters - 0.1
        val stillMoving = !atRouteEnd && (
            coastSpeedMps >= 0.15 ||
                curRouteSpeedMps >= 0.08 ||
                errorM > 0.15
            )
        if (!stillMoving) {
            curRouteSpeedMps = 0.0
        }
        return stillMoving
    }

    private fun stepFreeDriveMotion(dt: Double): Boolean {
        if (segDurationSec > 1e-6 && segElapsedSec < segDurationSec) {
            segElapsedSec = (segElapsedSec + dt).coerceAtMost(segDurationSec)
            val t = (segElapsedSec / segDurationSec).coerceIn(0.0, 1.0)
            curPuckLat = segStartLat + (segEndLat - segStartLat) * t
            curPuckLon = segStartLon + (segEndLon - segStartLon) * t
            return t < 1.0 || (deadReckonAllowed && targetSpeedKph >= DEAD_RECKON_MIN_SPEED_KPH)
        }
        if (deadReckonAllowed &&
            targetSpeedKph >= DEAD_RECKON_MIN_SPEED_KPH &&
            deadReckonElapsedSec < MAX_DEAD_RECKON_SEC
        ) {
            // Hold full cruise velocity across normal late 1 Hz GPS jitter (0.65 s), then decay gently up to 2.4 s.
            val decay = if (deadReckonElapsedSec <= FREE_DRIVE_FULL_COAST_SEC) {
                1.0
            } else {
                exp(-(deadReckonElapsedSec - FREE_DRIVE_FULL_COAST_SEC) / DEAD_RECKON_DECAY_TAU_SEC)
            }
            curPuckLat = (curPuckLat + segVelLatPerSec * decay * dt).coerceIn(-90.0, 90.0)
            curPuckLon = (curPuckLon + segVelLonPerSec * decay * dt).coerceIn(-180.0, 180.0)
            deadReckonElapsedSec += dt
            return deadReckonElapsedSec < MAX_DEAD_RECKON_SEC
        }
        if (!deadReckonAllowed) {
            curPuckLat = segEndLat
            curPuckLon = segEndLon
        }
        return false
    }

    private fun desiredZoomAndTilt(is3d: Boolean): Pair<Double, Double> {
        val (baseZoom, baseTilt) = computeDrivingCameraZoomAndTilt(
            speedKph = targetSpeedKph,
            distanceToNextManeuverMeters = if (hasRoute) targetDistToManeuver else null,
            is3d = is3d,
            preset = cameraViewPreset,
        )
        return (baseZoom + userZoomOffset).coerceIn(11.5, 19.2) to baseTilt
    }

    private fun isTrackedMode(mode: MapCameraMode): Boolean =
        mode == MapCameraMode.FOLLOW_3D || mode == MapCameraMode.FOLLOW_2D

    private fun expAlpha(dt: Double, tau: Double): Double =
        if (dt <= 0.0) 0.0 else (1.0 - exp(-dt / tau)).coerceIn(0.0, 1.0)

    companion object {
        private const val DEFAULT_SAMPLE_INTERVAL_SEC = 0.25
        private const val MIN_SAMPLE_INTERVAL_SEC = 0.16
        private const val MAX_SAMPLE_INTERVAL_SEC = 1.60
        private const val MAX_GLIDE_SEC = 1.75
        private const val SNAP_TELEPORT_METERS = 350.0
        private const val MAX_FRAME_DT_SEC = 0.05
        private const val MAX_PLAUSIBLE_MPS = 75.0

        private const val REAL_GPS_CADENCE_THRESHOLD_SEC = 0.55
        private const val BURST_FAST_THRESHOLD_SEC = 0.42
        private const val DEAD_RECKON_MIN_SPEED_KPH = 5.0f
        private const val DEAD_RECKON_MIN_MOVE_METERS = 1.5
        private const val FREE_DRIVE_FULL_COAST_SEC = 0.65
        private const val MAX_DEAD_RECKON_SEC = 2.40
        private const val DEAD_RECKON_DECAY_TAU_SEC = 1.20
        private const val MAX_BACKWARD_GUARD_METERS = 18.0

        private const val STATIONARY_SPEED_KPH = 2.0f
        private const val ROUTE_MIN_CRUISE_MPS = 1.1
        private const val IMMEDIATE_ROUTE_PREDICT_MPS = 2.2
        private const val ROUTE_BEARING_MIN_MPS = 0.8
        private const val ROUTE_FULL_COAST_SEC = 1.40
        private const val ROUTE_MAX_COAST_SEC = 3.00
        private const val ROUTE_COAST_DECAY_TAU_SEC = 1.10
        private const val ROUTE_PHASE_LOCK_TAU_SEC = 0.70
        private const val ROUTE_SPEED_SMOOTH_TAU_SEC = 0.14
        private const val MAX_ROUTE_BACKWARD_HOLD_M = 60.0

        private const val PUCK_HEADING_TAU_SEC = 0.18
        private const val CAM_BEARING_TAU_SEC = 0.26
        private const val CAM_ZOOM_TAU_SEC = 0.50
        private const val CAM_TILT_TAU_SEC = 0.45

        private const val CATCHUP_DURATION_SEC = 0.42
        private const val CATCHUP_POS_TAU_SEC = 0.11
        private const val CATCHUP_BEARING_TAU_SEC = 0.13
        private const val CATCHUP_ZOOM_TAU_SEC = 0.15
        private const val CATCHUP_TILT_TAU_SEC = 0.15

        private const val POS_LOCK_EPS_DEG = 2e-6 // ~20 cm
        private const val HEADING_SETTLE_EPS_DEG = 0.15f
        private const val CAM_BEARING_SETTLE_EPS_DEG = 0.12
        private const val CAM_ZOOM_SETTLE_EPS = 0.004
        private const val CAM_TILT_SETTLE_EPS = 0.08

        private const val RENDER_POS_EPS_DEG = 2e-7 // ~2 cm
        private const val RENDER_HEADING_EPS_DEG = 0.12f
        private const val RENDER_CAM_BEARING_EPS_DEG = 0.10f
        private const val RENDER_CAM_ZOOM_EPS = 0.002
        private const val RENDER_CAM_TILT_EPS = 0.05
    }
}
