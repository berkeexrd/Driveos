package com.driveos.core.map.gl

import com.driveos.core.map.MapCameraMode
import com.driveos.core.map.geo.AngleMath
import com.driveos.core.map.geo.GeoMath
import com.driveos.core.map.settings.CameraViewPreset
import com.driveos.core.model.GeoPoint
import kotlin.math.abs
import kotlin.math.exp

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
 * Unified 60/90/120 Hz VSync motion controller for MapLibre GL driving navigation:
 * - Glides the vehicle puck at constant velocity between incoming GPS or simulation ticks (auto-adapting to the
 *   measured sample cadence from 4–5 Hz simulation down to 1 Hz real GPS).
 * - Moves the 3D/2D follow camera in lockstep with the puck via frame-synced `moveCamera` instead of repeatedly
 *   cancelling competing MapLibre `animateCamera` animations (which causes start-stop rubber-banding stutter).
 * - Smoothly damps heading, speed-adaptive zoom, and 3D pitch with frame-rate-independent exponential filters.
 * - Immediately yields camera control on user touch gestures without waiting for Compose recomposition.
 * - Automatically goes idle (`needsMoreFrames == false`) when stationary so the VSync loop consumes 0% CPU.
 */
internal class MapDrivingMotionController {
    private var hasPuck = false
    private var segStartLat = 0.0
    private var segStartLon = 0.0
    private var segEndLat = 0.0
    private var segEndLon = 0.0
    private var segElapsedSec = 0.0
    private var segDurationSec = 0.0

    private var lastSampleNanos = Long.MIN_VALUE
    private var hasMeasuredCadence = false
    private var emaSampleIntervalSec = DEFAULT_SAMPLE_INTERVAL_SEC
    private var segVelLatPerSec = 0.0
    private var segVelLonPerSec = 0.0
    private var deadReckonAllowed = false
    private var deadReckonElapsedSec = 0.0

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
    ): Boolean {
        var woke = false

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

        if (location == null) {
            if (hasPuck) {
                hasPuck = false
                segDurationSec = 0.0
                segElapsedSec = 0.0
                hasMeasuredCadence = false
                deadReckonAllowed = false
                deadReckonElapsedSec = 0.0
                segVelLatPerSec = 0.0
                segVelLonPerSec = 0.0
                woke = true
            }
        } else {
            val isNewTarget = !hasPuck || location.lat != segEndLat || location.lon != segEndLon
            if (isNewTarget) {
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
                    deadReckonAllowed = false
                    deadReckonElapsedSec = 0.0
                    segVelLatPerSec = 0.0
                    segVelLonPerSec = 0.0
                    if (!cameraSeeded && isTrackedMode(activeCameraMode)) {
                        val is3d = activeCameraMode == MapCameraMode.FOLLOW_3D
                        val (z, tilt) = desiredZoomAndTilt(is3d)
                        camLat = location.lat
                        camLon = location.lon
                        camBearingDeg = if (is3d) (headingDeg ?: 0f).toDouble() else 0.0
                        camZoom = z
                        camTilt = tilt
                        cameraSeeded = true
                        needsSeedFromMap = false
                        camCatchupRemainingSec = 0.0
                    } else if (jumpMeters > SNAP_TELEPORT_METERS && isTrackedMode(activeCameraMode)) {
                        // Starting a route / simulation at a distant origin: snap camera cleanly.
                        val is3d = activeCameraMode == MapCameraMode.FOLLOW_3D
                        val (z, tilt) = desiredZoomAndTilt(is3d)
                        camLat = location.lat
                        camLon = location.lon
                        camBearingDeg = if (is3d) (headingDeg ?: 0f).toDouble() else 0.0
                        camZoom = z
                        camTilt = tilt
                        cameraSeeded = true
                        needsSeedFromMap = false
                        camCatchupRemainingSec = 0.0
                    }
                } else {
                    if (lastSampleNanos != Long.MIN_VALUE && nowNanos > lastSampleNanos) {
                        val measuredSec = (nowNanos - lastSampleNanos) / 1_000_000_000.0
                        if (measuredSec in 0.08..2.6) {
                            // Lock immediately on the first real measured interval (e.g. 1.0 s real car GPS vs
                            // 0.25 s simulation) so the first several fixes never sprint-and-freeze.
                            emaSampleIntervalSec = if (!hasMeasuredCadence) {
                                hasMeasuredCadence = true
                                measuredSec.coerceIn(MIN_SAMPLE_INTERVAL_SEC, MAX_SAMPLE_INTERVAL_SEC)
                            } else {
                                (emaSampleIntervalSec * 0.65 + measuredSec * 0.35)
                                    .coerceIn(MIN_SAMPLE_INTERVAL_SEC, MAX_SAMPLE_INTERVAL_SEC)
                            }
                        }
                    }

                    // Guard against small backward jerks if dead-reckoning slightly led a delayed 1 Hz GPS fix.
                    val dLatToTarget = location.lat - curPuckLat
                    val dLonToTarget = location.lon - curPuckLon
                    val ledSlightlyPastFix = deadReckonElapsedSec > 0.0 &&
                        jumpMeters < MAX_BACKWARD_GUARD_METERS &&
                        speedKph >= DEAD_RECKON_MIN_SPEED_KPH &&
                        (dLatToTarget * segVelLatPerSec + dLonToTarget * segVelLonPerSec) < 0.0

                    if (ledSlightlyPastFix) {
                        segStartLat = curPuckLat
                        segStartLon = curPuckLon
                        segEndLat = curPuckLat
                        segEndLon = curPuckLon
                        segElapsedSec = 0.0
                        segDurationSec = 0.0
                        deadReckonAllowed = false
                        deadReckonElapsedSec = 0.0
                    } else {
                        segStartLat = curPuckLat
                        segStartLon = curPuckLon
                        segEndLat = location.lat
                        segEndLon = location.lon
                        segElapsedSec = 0.0
                        deadReckonElapsedSec = 0.0
                        // Before the first interval is measured, estimate glide time from physical road speed
                        // so Fix 1 -> Fix 2 glides at natural speed instead of a 250 ms burst.
                        val baseDurationSec = if (hasMeasuredCadence) {
                            emaSampleIntervalSec * 1.05
                        } else if (speedKph >= 4f && jumpMeters >= 1.5) {
                            jumpMeters / (speedKph / 3.6)
                        } else {
                            emaSampleIntervalSec * 1.05
                        }
                        segDurationSec = baseDurationSec.coerceIn(MIN_SAMPLE_INTERVAL_SEC, MAX_GLIDE_SEC)

                        // Enable bounded dead-reckoning for ~1 Hz real GNSS cadences so late fixes never freeze.
                        if (hasMeasuredCadence &&
                            emaSampleIntervalSec >= REAL_GPS_CADENCE_THRESHOLD_SEC &&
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
                }
                lastSampleNanos = nowNanos
                woke = true
            }
        }

        if (headingDeg != null) {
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

        // 1. Advance constant-velocity linear glide (+ bounded dead-reckoning for 1 Hz real GPS).
        if (hasPuck) {
            if (segDurationSec > 1e-6 && segElapsedSec < segDurationSec) {
                segElapsedSec = (segElapsedSec + dt).coerceAtMost(segDurationSec)
                val t = (segElapsedSec / segDurationSec).coerceIn(0.0, 1.0)
                curPuckLat = segStartLat + (segEndLat - segStartLat) * t
                curPuckLon = segStartLon + (segEndLon - segStartLon) * t
                if (t < 1.0 || (deadReckonAllowed && targetSpeedKph >= DEAD_RECKON_MIN_SPEED_KPH)) {
                    motionActive = true
                }
            } else if (deadReckonAllowed &&
                targetSpeedKph >= DEAD_RECKON_MIN_SPEED_KPH &&
                deadReckonElapsedSec < MAX_DEAD_RECKON_SEC
            ) {
                val decay = exp(-deadReckonElapsedSec / DEAD_RECKON_DECAY_TAU_SEC)
                curPuckLat = (curPuckLat + segVelLatPerSec * decay * dt).coerceIn(-90.0, 90.0)
                curPuckLon = (curPuckLon + segVelLonPerSec * decay * dt).coerceIn(-180.0, 180.0)
                deadReckonElapsedSec += dt
                if (deadReckonElapsedSec < MAX_DEAD_RECKON_SEC) {
                    motionActive = true
                }
            } else if (!deadReckonAllowed) {
                curPuckLat = segEndLat
                curPuckLon = segEndLon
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

        dirty = motionActive
        return DrivingMotionFrame(
            hasPuck = hasPuck,
            puckLat = curPuckLat,
            puckLon = curPuckLon,
            puckHeadingDeg = normalizedPuckHeading,
            updatePuck = updatePuck,
            updateCamera = updateCamera,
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

        private const val REAL_GPS_CADENCE_THRESHOLD_SEC = 0.55
        private const val DEAD_RECKON_MIN_SPEED_KPH = 5.0f
        private const val DEAD_RECKON_MIN_MOVE_METERS = 1.5
        private const val MAX_DEAD_RECKON_SEC = 0.85
        private const val DEAD_RECKON_DECAY_TAU_SEC = 0.55
        private const val MAX_BACKWARD_GUARD_METERS = 10.0

        private const val PUCK_HEADING_TAU_SEC = 0.20
        private const val CAM_BEARING_TAU_SEC = 0.28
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
