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

    @Test
    fun `evaluateAtDistance tracks accurately in O log N and reuses remainingGeometry within trim threshold`() {
        val route = loadOsrmRoute()
        val tracker = RouteProgressTracker(route)
        val now = 1_700_000_000_000L

        val p0 = tracker.evaluateAtDistance(0.0, now)
        val p5 = tracker.evaluateAtDistance(5.0, now + 250L)
        val p30 = tracker.evaluateAtDistance(30.0, now + 1500L)

        // Small 5 m advance reuses identical geometry reference (zero per-tick large list allocation)
        assertThat(p5.remainingGeometry).isSameInstanceAs(p0.remainingGeometry)
        assertThat(p5.remainingMeters).isWithin(0.1).of(p0.remainingMeters - 5.0)
        assertThat(p5.crossTrackErrorMeters).isEqualTo(0.0)

        // Advancing past 18 m rebuilds trimmed remainingGeometry starting at new snapped point
        assertThat(p30.remainingGeometry).isNotSameInstanceAs(p0.remainingGeometry)
        assertThat(p30.remainingGeometry.first()).isEqualTo(p30.snappedPoint)
        assertThat(p30.remainingMeters).isWithin(0.1).of(p0.remainingMeters - 30.0)
    }

    @Test
    fun `continuity hysteresis keeps snapping on current branch when GPS jitters near a returning loop`() {
        // Out-and-back route whose outbound and return legs run 6 m apart
        val loopRoute = com.driveos.core.model.Route(
            distanceMeters = 600.0,
            durationSec = 60.0,
            geometry = listOf(
                GeoPoint(41.00000, 29.00000),
                GeoPoint(41.00270, 29.00000), // 300 m north
                GeoPoint(41.00270, 29.00007), // ~6 m east turnaround
                GeoPoint(41.00000, 29.00007), // 300 m south return leg
            ),
            maneuvers = emptyList(),
        )
        val tracker = RouteProgressTracker(loopRoute)
        val now = 1_700_000_000_000L

        val outbound = tracker.evaluate(GeoPoint(41.00050, 29.00000), now)
        assertThat(outbound.traveledMeters).isLessThan(100.0)

        // GPS drifts 5 m east (slightly closer to the return leg 500 m ahead) -> hysteresis holds outbound leg!
        val jittered = tracker.evaluate(GeoPoint(41.00060, 29.00006), now + 1_000L)
        assertThat(jittered.traveledMeters).isLessThan(120.0)
    }
}
