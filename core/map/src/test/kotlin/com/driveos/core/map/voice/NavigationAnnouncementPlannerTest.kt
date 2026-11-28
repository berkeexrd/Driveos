package com.driveos.core.map.voice

import com.driveos.core.map.gl.computeDrivingCameraZoomAndTilt
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.NavigationState
import com.driveos.core.model.Route
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NavigationAnnouncementPlannerTest {

    private val dummyRoute = Route(
        geometry = listOf(GeoPoint(41.0, 29.0), GeoPoint(41.01, 29.01)),
        distanceMeters = 1500.0,
        durationSec = 180.0,
        maneuvers = emptyList(),
    )

    private val dummyDest = Destination(
        id = "dest-1",
        label = "Taksim",
        point = GeoPoint(41.01, 29.01),
        kind = DestinationKind.SEARCH,
    )

    private fun activeState(
        maneuver: Maneuver,
        distMeters: Double,
        index: Int = 1,
    ) = NavigationState.Active(
        destination = dummyDest,
        route = dummyRoute,
        nextManeuver = maneuver,
        distanceToNextManeuverMeters = distMeters,
        remainingMeters = 1000.0,
        etaSeconds = 120L,
        arrivalEpochMs = 1_700_000_120_000L,
        nextManeuverIndex = index,
    )

    @Test
    fun `stages 500m 200m and immediate prompts once per maneuver and resets on next maneuver`() {
        val planner = NavigationAnnouncementPlanner()
        val startTr = planner.onRouteStarted(isTurkish = true)
        assertThat(startTr.clipId).isEqualTo("route_start")
        assertThat(startTr.chime).isEqualTo(ChimeKind.TURN)
        assertThat(startTr.spokenText).contains("Rota başlatıldı")

        val rightTurn = Maneuver(ManeuverType.RIGHT, 600.0, "İstiklal Cd")

        // Too far (900m) -> silent
        assertThat(planner.onProgress(activeState(rightTurn, 900.0), isTurkish = true)).isNull()

        // 500m stage fires once
        val far = planner.onProgress(activeState(rightTurn, 510.0), isTurkish = true)
        assertThat(far).isNotNull()
        assertThat(far!!.clipId).isEqualTo("dist_500_right")
        assertThat(far.spokenText).contains("500 metre sonra")
        assertThat(far.spokenText).contains("İstiklal Cd")
        assertThat(planner.onProgress(activeState(rightTurn, 480.0), isTurkish = true)).isNull()

        // 200m stage fires once
        val near = planner.onProgress(activeState(rightTurn, 200.0), isTurkish = true)
        assertThat(near).isNotNull()
        assertThat(near!!.clipId).isEqualTo("dist_200_right")
        assertThat(planner.onProgress(activeState(rightTurn, 180.0), isTurkish = true)).isNull()

        // Immediate turn fires once
        val now = planner.onProgress(activeState(rightTurn, 45.0), isTurkish = true)
        assertThat(now).isNotNull()
        assertThat(now!!.clipId).isEqualTo("now_right")
        assertThat(planner.onProgress(activeState(rightTurn, 25.0), isTurkish = true)).isNull()

        // Advancing to next maneuver (roundabout exit 2) speaks immediate roundabout_2 clip
        val roundabout = Maneuver(ManeuverType.ROUNDABOUT, 200.0, "Cumhuriyet Cd", exitNumber = 2)
        val rbNow = planner.onProgress(activeState(roundabout, 40.0, index = 2), isTurkish = true)
        assertThat(rbNow).isNotNull()
        assertThat(rbNow!!.clipId).isEqualTo("now_roundabout_2")
        assertThat(rbNow.spokenText).contains("ikinci")
    }

    @Test
    fun `rate limits off-route announcements and deduplicates arrival`() {
        val planner = NavigationAnnouncementPlanner()

        val firstOff = planner.onOffRoute(nowElapsedMs = 10_000L, isTurkish = false)
        assertThat(firstOff).isNotNull()
        assertThat(firstOff!!.clipId).isEqualTo("rerouting")
        assertThat(firstOff.chime).isEqualTo(ChimeKind.REROUTE)

        // Within 15s cooldown -> suppressed
        assertThat(planner.onOffRoute(nowElapsedMs = 20_000L, isTurkish = false)).isNull()

        // After 15s cooldown -> speaks again
        assertThat(planner.onOffRoute(nowElapsedMs = 26_000L, isTurkish = false)).isNotNull()

        val arrived = planner.onArrived("Taksim", isTurkish = true)
        assertThat(arrived).isNotNull()
        assertThat(arrived!!.clipId).isEqualTo("arrived")
        assertThat(arrived.chime).isEqualTo(ChimeKind.ARRIVE)
        assertThat(arrived.spokenText).contains("Taksim")
        assertThat(planner.onArrived("Taksim", isTurkish = true)).isNull()
    }

    @Test
    fun `driving camera adapts zoom and 3d tilt for highway vs city vs turn approach`() {
        val (highwayZoom, highwayTilt) = computeDrivingCameraZoomAndTilt(
            speedKph = 110f,
            distanceToNextManeuverMeters = 2000.0,
            is3d = true,
        )
        val (cityZoom, cityTilt) = computeDrivingCameraZoomAndTilt(
            speedKph = 30f,
            distanceToNextManeuverMeters = 500.0,
            is3d = true,
        )
        val (turnZoom, turnTilt) = computeDrivingCameraZoomAndTilt(
            speedKph = 60f,
            distanceToNextManeuverMeters = 90.0,
            is3d = true,
        )
        val (twoDZoom, twoDTilt) = computeDrivingCameraZoomAndTilt(
            speedKph = 60f,
            distanceToNextManeuverMeters = 90.0,
            is3d = false,
        )

        assertThat(highwayZoom).isLessThan(cityZoom)
        assertThat(highwayTilt).isGreaterThan(cityTilt)
        assertThat(turnZoom).isGreaterThan(cityZoom)
        assertThat(turnTilt).isGreaterThan(40.0)
        assertThat(twoDTilt).isEqualTo(0.0)
        assertThat(twoDZoom).isLessThan(turnZoom)
    }
}
