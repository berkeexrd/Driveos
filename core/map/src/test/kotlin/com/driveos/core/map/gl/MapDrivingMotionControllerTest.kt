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
}
