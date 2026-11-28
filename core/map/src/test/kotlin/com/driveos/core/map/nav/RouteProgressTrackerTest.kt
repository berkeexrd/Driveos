package com.driveos.core.map.nav

import com.driveos.core.model.GeoPoint
import com.driveos.core.model.ManeuverType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RouteProgressTrackerTest {
    private fun loadOsrmRoute() = RoutingClient.parseOsrmRoute(
        requireNotNull(javaClass.classLoader?.getResourceAsStream("nav/osrm_route_karakoy_taksim.json"))
            .bufferedReader()
            .use { it.readText() },
    )

    @Test
    fun `snaps vehicle along route tracks next maneuver and detects off-route and arrival`() {
        val route = loadOsrmRoute()
        val tracker = RouteProgressTracker(route)
        val now = 1_700_000_000_000L

        val startProgress = tracker.evaluate(route.geometry.first(), now)
        assertThat(startProgress.isOffRoute).isFalse()
        assertThat(startProgress.isArrived).isFalse()
        assertThat(startProgress.crossTrackErrorMeters).isLessThan(5.0)
        assertThat(startProgress.nextManeuver).isNotNull()
        assertThat(startProgress.nextManeuver!!.type).isNotEqualTo(ManeuverType.DEPART)
        assertThat(startProgress.etaSeconds).isGreaterThan(400L)

        // Midpoint along polyline
        val midPoint = route.geometry[route.geometry.size / 2]
        val midProgress = tracker.evaluate(midPoint, now)
        assertThat(midProgress.remainingMeters).isLessThan(startProgress.remainingMeters)
        assertThat(midProgress.etaSeconds).isLessThan(startProgress.etaSeconds)
        assertThat(midProgress.isOffRoute).isFalse()
        assertThat(midProgress.snappedBearingDeg).isNotNull()
        assertThat(midProgress.remainingGeometry.size).isLessThan(startProgress.remainingGeometry.size)
        assertThat(midProgress.remainingGeometry.first()).isEqualTo(midProgress.snappedPoint)

        // Route simulator sampling stays cleanly on route
        val (simPt, simBearing) = tracker.sampleAtDistance(tracker.totalLengthMeters * 0.4)
        val simProgress = tracker.evaluate(simPt, now)
        assertThat(simProgress.crossTrackErrorMeters).isLessThan(5.0)
        assertThat(simBearing).isAtLeast(0f)
        assertThat(simBearing).isLessThan(360f)

        // 500 m east of route -> off-route
        val deviated = GeoPoint(midPoint.lat, midPoint.lon + 0.008)
        val offRouteProgress = tracker.evaluate(deviated, now)
        assertThat(offRouteProgress.isOffRoute).isTrue()
        assertThat(offRouteProgress.crossTrackErrorMeters).isAtLeast(RouteProgressTracker.OFF_ROUTE_METERS)

        // At destination -> arrived
        val arrivedProgress = tracker.evaluate(route.geometry.last(), now)
        assertThat(arrivedProgress.isArrived).isTrue()
        assertThat(arrivedProgress.etaSeconds).isEqualTo(0L)
    }
}
