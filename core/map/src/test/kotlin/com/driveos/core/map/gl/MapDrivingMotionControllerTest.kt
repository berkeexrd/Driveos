package com.driveos.core.map.gl

import com.driveos.core.map.MapCameraMode
import com.driveos.core.model.GeoPoint
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.Test

class MapDrivingMotionControllerTest {

    @Test
    fun `continuous zoom and tilt curve has no hard cliffs across speeds and turn distances`() {
        var prevZoom = computeDrivingCameraZoomAndTilt(0f, 1000.0, is3d = true).first
        var prevTilt = computeDrivingCameraZoomAndTilt(0f, 1000.0, is3d = true).second
        for (speed in 5..130 step 5) {
            val (z, t) = computeDrivingCameraZoomAndTilt(speed.toFloat(), 1000.0, is3d = true)
            assertThat(abs(z - prevZoom)).isLessThan(0.18)
            assertThat(abs(t - prevTilt)).isLessThan(1.0)
            prevZoom = z
            prevTilt = t
        }

        var prevTurnZoom = computeDrivingCameraZoomAndTilt(60f, 500.0, is3d = true).first
        for (dist in 480 downTo 0 step 20) {
            val (z, _) = computeDrivingCameraZoomAndTilt(60f, dist.toDouble(), is3d = true)
            assertThat(abs(z - prevTurnZoom)).isLessThan(0.25)
            prevTurnZoom = z
        }
    }

    @Test
    fun `glides puck and camera in exact 1-to-1 lockstep at 120 Hz and settles cleanly at 0 CPU when stationary`() {
        val controller = MapDrivingMotionController()
        val p0 = GeoPoint(41.02250, 28.97560)
        val p1 = GeoPoint(41.02270, 28.97560) // ~22 m north
        val t0 = 1_000_000_000L

        assertThat(
            controller.updateInputs(
                location = p0,
                headingDeg = 0f,
                speedKph = 56f,
                distanceToNextManeuverMeters = 500.0,
                hasRoute = true,
                cameraMode = MapCameraMode.FOLLOW_3D,
                anchorXFraction = 0.57f,
                anchorYFraction = 0.64f,
                nowNanos = t0,
            ),
        ).isTrue()

        val snapFrame = controller.step(0.0)
        assertThat(snapFrame.updatePuck).isTrue()
        assertThat(snapFrame.updateCamera).isTrue()
        assertThat(snapFrame.puckLat).isWithin(1e-7).of(p0.lat)
        assertThat(snapFrame.camLat).isWithin(1e-7).of(p0.lat)

        // Next sample 250 ms later -> glides continuously over ~262.5 ms at 120 Hz (8.33 ms/frame)
        controller.updateInputs(
            location = p1,
            headingDeg = 0f,
            speedKph = 56f,
            distanceToNextManeuverMeters = 478.0,
            hasRoute = true,
            cameraMode = MapCameraMode.FOLLOW_3D,
            anchorXFraction = 0.57f,
            anchorYFraction = 0.64f,
            nowNanos = t0 + 250_000_000L,
        )

        var lastLat = p0.lat
        var midFrame: DrivingMotionFrame? = null
        for (i in 1..30) {
            val frame = controller.step(1.0 / 120.0)
            // Strict monotonic forward progress with zero camera/puck rubber-banding
            assertThat(frame.puckLat).isAtLeast(lastLat)
            assertThat(frame.camLat).isWithin(1e-8).of(frame.puckLat)
            assertThat(frame.camLon).isWithin(1e-8).of(frame.puckLon)
            if (i == 15) midFrame = frame
            lastLat = frame.puckLat
        }
        assertThat(midFrame!!.puckLat).isGreaterThan(p0.lat + 0.00005)
        assertThat(midFrame.puckLat).isLessThan(p1.lat - 0.00005)

        // Advance until settled with no further inputs -> loop sleeps with zero redundant updates
        var settledFrame: DrivingMotionFrame? = null
        repeat(120) {
            settledFrame = controller.step(1.0 / 60.0)
        }
        assertThat(settledFrame!!.puckLat).isWithin(1e-7).of(p1.lat)
        assertThat(settledFrame!!.needsMoreFrames).isFalse()
        val idleFrame = controller.step(1.0 / 60.0)
        assertThat(idleFrame.updatePuck).isFalse()
        assertThat(idleFrame.updateCamera).isFalse()
        assertThat(idleFrame.needsMoreFrames).isFalse()
    }

    @Test
    fun `user gesture immediately yields camera even if a stale recomposition arrives before ViewModel updates`() {
        val controller = MapDrivingMotionController()
        val p0 = GeoPoint(41.02250, 28.97560)
        val p1 = GeoPoint(41.02280, 28.97560)
        val t0 = 1_000_000_000L

        controller.updateInputs(p0, 10f, 50f, 400.0, true, MapCameraMode.FOLLOW_3D, 0.5f, 0.64f, t0)
        controller.step(0.0)

        // User touches map -> immediately enters FREE mode synchronously
        controller.onUserGestureImmediate()
        assertThat(controller.currentCameraMode).isEqualTo(MapCameraMode.FREE)

        // Stale Compose recomposition still carries FOLLOW_3D -> must NOT hijack camera back
        controller.updateInputs(p1, 15f, 50f, 370.0, true, MapCameraMode.FOLLOW_3D, 0.5f, 0.64f, t0 + 250_000_000L)
        val frameDuringDrag = controller.step(1.0 / 60.0)
        assertThat(frameDuringDrag.updatePuck).isTrue()
        assertThat(frameDuringDrag.updateCamera).isFalse()

        // ViewModel confirms FREE, then later Recenter switches back to FOLLOW_3D with smooth catchup
        controller.updateInputs(p1, 15f, 50f, 370.0, true, MapCameraMode.FREE, 0.5f, 0.64f, t0 + 300_000_000L)
        controller.requestRecenter(MapCameraMode.FOLLOW_3D)
        assertThat(controller.pendingSeedFromMap).isTrue()

        // Seed from user's panned map position (1 km away) -> smoothly flies back instead of teleporting
        controller.seedCameraFromMap(41.03250, 28.98560, bearingDeg = 0.0, zoom = 14.0, tilt = 0.0, smoothCatchup = true)
        val catchupFrame = controller.step(0.05)
        assertThat(catchupFrame.updateCamera).isTrue()
        assertThat(catchupFrame.camLat).isLessThan(41.03250)
        assertThat(catchupFrame.camLat).isGreaterThan(p1.lat)
        assertThat(catchupFrame.needsMoreFrames).isTrue()
    }

    @Test
    fun `real 1 Hz car GPS locks cadence immediately and glides smoothly across late ticks without freezing`() {
        val controller = MapDrivingMotionController()
        val t0 = 10_000_000_000L
        val p0 = GeoPoint(41.00000, 29.00000)
        val p1 = GeoPoint(41.00015, 29.00000) // ~16.7 m north (60 km/h)
        val p2 = GeoPoint(41.00033, 29.00000) // ~20 m further north (arrives 1.2 s late)

        controller.updateInputs(p0, 0f, 60f, null, false, MapCameraMode.FOLLOW_3D, 0.5f, 0.66f, t0)
        controller.step(0.0)

        // First 1 Hz GPS fix arrives 1.0 s later -> must glide over ~1.05 s, NOT sprint in 0.25 s!
        controller.updateInputs(p1, 0f, 60f, null, false, MapCameraMode.FOLLOW_3D, 0.5f, 0.66f, t0 + 1_000_000_000L)
        repeat(30) { controller.step(1.0 / 60.0) } // 0.50 s elapsed
        val halfSecFrame = controller.step(1.0 / 60.0)
        assertThat(halfSecFrame.puckLat).isGreaterThan(p0.lat + 0.00005)
        assertThat(halfSecFrame.puckLat).isLessThan(p1.lat - 0.00004)

        // Continue 0.70 s more (total 1.20 s > 1.05 s) before p2 arrives -> dead-reckoning keeps gliding past p1 without freezing!
        var prevLat = halfSecFrame.puckLat
        repeat(42) {
            val f = controller.step(1.0 / 60.0)
            assertThat(f.puckLat).isGreaterThan(prevLat)
            assertThat(f.needsMoreFrames).isTrue()
            prevLat = f.puckLat
        }
        assertThat(prevLat).isGreaterThan(p1.lat)

        // Late p2 arrives -> smoothly glides forward toward p2 with zero jump or backward snap
        controller.updateInputs(p2, 0f, 60f, null, false, MapCameraMode.FOLLOW_3D, 0.5f, 0.66f, t0 + 2_200_000_000L)
        val afterP2 = controller.step(1.0 / 60.0)
        assertThat(afterP2.puckLat).isAtLeast(prevLat)
        assertThat(afterP2.puckLat).isLessThan(p2.lat)
    }

    @Test
    fun `active route 1 Hz car GPS at 72 kph glides continuously around curves with zero freezes or 20m jumps`() {
        val controller = MapDrivingMotionController()
        // L-shaped curved route: 100 m north, smooth bend, then 100 m east (~200 m total).
        val route = listOf(
            GeoPoint(41.00000, 29.00000),
            GeoPoint(41.00045, 29.00000), // ~50 m N
            GeoPoint(41.00080, 29.00000), // ~89 m N
            GeoPoint(41.00090, 29.00012), // ~103 m NE curve
            GeoPoint(41.00095, 29.00035), // ~123 m E
            GeoPoint(41.00095, 29.00125), // ~199 m E
        )
        val tracker = com.driveos.core.map.nav.RouteProgressTracker(
            com.driveos.core.model.Route(
                distanceMeters = 200.0,
                durationSec = 10.0,
                geometry = route,
                maneuvers = emptyList(),
            ),
        )

        // Real car GPS ticks (~20 m apart, jittery intervals, plus a slowdown where prediction leads slightly).
        val fixes = listOf(
            Triple(0L, 0.0, 72f),
            Triple(1_000_000_000L, 20.0, 72f),
            Triple(2_000_000_000L, 40.0, 72f),
            Triple(3_250_000_000L, 65.0, 72f), // 1.25 s late fix
            Triple(4_200_000_000L, 80.0, 54f), // car slowed down slightly -> prediction leads by ~4 m!
            Triple(5_200_000_000L, 96.0, 54f), // entering bend
            Triple(6_250_000_000L, 114.0, 54f), // rounding bend east
            Triple(7_250_000_000L, 130.0, 58f),
        )

        val baseNanos = 50_000_000_000L
        var simTimeNanos = baseNanos
        val (p0, b0) = tracker.sampleAtDistance(0.0)
        controller.updateInputs(
            location = p0,
            headingDeg = b0,
            speedKph = 72f,
            distanceToNextManeuverMeters = 90.0,
            hasRoute = true,
            cameraMode = MapCameraMode.FOLLOW_3D,
            anchorXFraction = 0.57f,
            anchorYFraction = 0.64f,
            nowNanos = simTimeNanos,
            routeGeometry = route,
            routeTraveledMeters = 0.0,
            isOffRoute = false,
        )
        var lastFrame = controller.step(0.0)
        assertThat(lastFrame.isCameraLockedToPuck).isTrue()

        val dtSec = 1.0 / 60.0
        val dtNanos = 16_666_667L
        var maxSingleFrameJumpM = 0.0
        var frozenFramesAfterStart = 0
        var checkedFrames = 0

        for (fixIdx in 1 until fixes.size) {
            val (offsetNanos, traveledM, speedKph) = fixes[fixIdx]
            val targetTimeNanos = baseNanos + offsetNanos
            // Step 60 Hz frames until this fix arrives (including unrelated Compose recompositions with identical fix!)
            var subFrame = 0
            while (simTimeNanos < targetTimeNanos) {
                simTimeNanos += dtNanos
                subFrame++
                if (subFrame % 10 == 0 && fixIdx > 1) {
                    // Simulate unrelated UI recomposition (clock/speed/media) carrying the previous GPS fix!
                    val (prevPt, prevBrg) = tracker.sampleAtDistance(fixes[fixIdx - 1].second)
                    controller.updateInputs(
                        location = prevPt,
                        headingDeg = prevBrg,
                        speedKph = fixes[fixIdx - 1].third,
                        distanceToNextManeuverMeters = 90.0,
                        hasRoute = true,
                        cameraMode = MapCameraMode.FOLLOW_3D,
                        anchorXFraction = 0.57f,
                        anchorYFraction = 0.64f,
                        nowNanos = simTimeNanos,
                        routeGeometry = route,
                        routeTraveledMeters = fixes[fixIdx - 1].second,
                        isOffRoute = false,
                    )
                }
                val frame = controller.step(dtSec)
                if (fixIdx >= 2) {
                    val stepM = com.driveos.core.map.geo.GeoMath.haversineMeters(
                        GeoPoint(lastFrame.puckLat, lastFrame.puckLon),
                        GeoPoint(frame.puckLat, frame.puckLon),
                    )
                    if (stepM > maxSingleFrameJumpM) maxSingleFrameJumpM = stepM
                    if (stepM < 0.04) frozenFramesAfterStart++
                    checkedFrames++
                    assertThat(frame.isCameraLockedToPuck).isTrue()
                    assertThat(frame.needsMoreFrames).isTrue()
                }
                lastFrame = frame
            }

            // Deliver next 1 Hz GPS fix
            val (pt, brg) = tracker.sampleAtDistance(traveledM)
            controller.updateInputs(
                location = pt,
                headingDeg = brg,
                speedKph = speedKph,
                distanceToNextManeuverMeters = (90.0 - traveledM).coerceAtLeast(0.0),
                hasRoute = true,
                cameraMode = MapCameraMode.FOLLOW_3D,
                anchorXFraction = 0.57f,
                anchorYFraction = 0.64f,
                nowNanos = simTimeNanos,
                routeGeometry = route,
                routeTraveledMeters = traveledM,
                isOffRoute = false,
            )
            // Also inject a rogue 90 ms burst duplicate fix on fixIdx == 3 -> must NOT poison cadence!
            if (fixIdx == 3) {
                controller.updateInputs(
                    location = pt,
                    headingDeg = brg,
                    speedKph = speedKph,
                    distanceToNextManeuverMeters = 25.0,
                    hasRoute = true,
                    cameraMode = MapCameraMode.FOLLOW_3D,
                    anchorXFraction = 0.57f,
                    anchorYFraction = 0.64f,
                    nowNanos = simTimeNanos + 90_000_000L,
                    routeGeometry = route,
                    routeTraveledMeters = traveledM,
                    isOffRoute = false,
                )
            }
        }

        // Every single 60 Hz frame across 6+ seconds of real 1 Hz GPS moved smoothly (< 0.8 m/frame, 0 freezes!)
        assertThat(checkedFrames).isGreaterThan(300)
        assertThat(maxSingleFrameJumpM).isLessThan(0.80)
        assertThat(frozenFramesAfterStart).isEqualTo(0)
        // Vehicle smoothly rounded the 90-degree curve heading east (~90 deg)
        assertThat(lastFrame.puckHeadingDeg).isWithin(25f).of(90f)
    }

    @Test
    fun `free-drive slight dead-reckoning lead eases smoothly forward without 1-second freeze or backward snap`() {
        val controller = MapDrivingMotionController()
        val t0 = 20_000_000_000L
        val p0 = GeoPoint(41.00000, 29.00000)
        val p1 = GeoPoint(41.00018, 29.00000) // ~20 m north (72 km/h)
        // Suppose car slowed slightly so p2 arrives at 41.00021 while dead-reckoning led to ~41.00023
        val p2 = GeoPoint(41.00021, 29.00000)

        controller.updateInputs(p0, 0f, 72f, null, false, MapCameraMode.FOLLOW_3D, 0.5f, 0.66f, t0)
        controller.step(0.0)
        controller.updateInputs(p1, 0f, 72f, null, false, MapCameraMode.FOLLOW_3D, 0.5f, 0.66f, t0 + 1_000_000_000L)

        // Advance 1.30 s -> finishes 1.05 s segment + 0.25 s dead-reckoning (~4.8 m past p1 -> ~41.000223)
        var lastLat = p0.lat
        repeat(78) {
            val f = controller.step(1.0 / 60.0)
            assertThat(f.puckLat).isGreaterThan(lastLat)
            lastLat = f.puckLat
        }
        assertThat(lastLat).isGreaterThan(p2.lat)

        // Now p2 arrives slightly behind dead-reckoned position -> MUST keep moving forward smoothly, NEVER freeze!
        controller.updateInputs(p2, 0f, 54f, null, false, MapCameraMode.FOLLOW_3D, 0.5f, 0.66f, t0 + 2_300_000_000L)
        repeat(30) {
            val f = controller.step(1.0 / 60.0)
            assertThat(f.puckLat).isGreaterThan(lastLat)
            assertThat(f.needsMoreFrames).isTrue()
            lastLat = f.puckLat
        }
    }
}
