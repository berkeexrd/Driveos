package com.driveos.core.map.nav

import com.driveos.core.map.MapFixtures
import com.driveos.core.map.net.HttpRequest
import com.driveos.core.map.net.HttpResponse
import com.driveos.core.map.settings.InMemoryMapServiceSettings
import com.driveos.core.map.settings.MapEndpoints
import com.driveos.core.map.settings.RoutingProvider
import com.driveos.core.model.DriveClock
import com.driveos.core.model.ManeuverType
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NavClientsFixtureTest {
    private fun loadFixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("nav/$name")) { "Missing fixture $name" }
            .bufferedReader()
            .use { it.readText() }

    @Test
    fun `parses nominatim search and reverse JSON fixtures`() {
        val searchJson = loadFixture("nominatim_search_galata.json")
        val results = NominatimClient.parseSearchJson(searchJson, near = MapFixtures.KARAKOY)
        assertThat(results).hasSize(1)
        val galata = results.first()
        assertThat(galata.label).isEqualTo("Galata Tower")
        assertThat(galata.point.lat).isWithin(0.001).of(41.0256)
        assertThat(galata.point.lon).isWithin(0.001).of(28.9742)
        assertThat(galata.distanceMeters).isGreaterThan(100.0)
        assertThat(galata.providerId).isEqualTo("nominatim:59762850")

        val reverseJson = loadFixture("nominatim_reverse.json")
        val rev = NominatimClient.parseReverseJson(reverseJson)
        assertThat(rev).isNotNull()
        assertThat(rev!!.label).isEqualTo("Kuledibi")
        assertThat(rev.address).contains("Beyoğlu")
    }

    @Test
    fun `parses captured FOSSGIS OSRM Karakoy-Taksim fixture`() {
        val osrmJson = loadFixture("osrm_route_karakoy_taksim.json")
        val route = RoutingClient.parseOsrmRoute(osrmJson)
        assertThat(route.distanceMeters).isWithin(1.0).of(5576.9)
        assertThat(route.durationSec).isWithin(1.0).of(505.6)
        assertThat(route.geometry.size).isGreaterThan(100)
        assertThat(route.maneuvers.first().type).isEqualTo(ManeuverType.DEPART)
        assertThat(route.maneuvers.last().type).isEqualTo(ManeuverType.ARRIVE)
        assertThat(route.maneuvers.any { it.streetName == "Galata Köprüsü" }).isTrue()
        assertThat(route.attribution).contains("OpenStreetMap")
    }

    @Test
    fun `parses captured FOSSGIS Valhalla Karakoy-Taksim fixture and sends X-Client-Id header`() = runTest {
        val valhallaJson = loadFixture("valhalla_route_karakoy_taksim.json")
        val route = RoutingClient.parseValhallaRoute(valhallaJson)
        assertThat(route.distanceMeters).isWithin(10.0).of(5019.0)
        assertThat(route.durationSec).isWithin(1.0).of(833.452)
        assertThat(route.geometry.size).isGreaterThan(100)
        assertThat(route.geometry.first().lat).isWithin(0.01).of(41.0225)
        assertThat(route.maneuvers.first().type).isEqualTo(ManeuverType.DEPART)
        assertThat(route.maneuvers.last().type).isEqualTo(ManeuverType.ARRIVE)
        assertThat(route.maneuvers.any { it.type == ManeuverType.U_TURN }).isTrue()

        val seenRequests = mutableListOf<HttpRequest>()
        val settings = InMemoryMapServiceSettings(MapEndpoints(routingProvider = RoutingProvider.VALHALLA))
        val clock = object : DriveClock {
            override fun nowEpochMs(): Long = 10_000L
            override fun elapsedRealtimeMs(): Long = 10_000L
        }
        val client = RoutingClient(
            settings = settings,
            clock = clock,
            io = StandardTestDispatcher(testScheduler),
            transport = { req ->
                seenRequests += req
                HttpResponse(200, emptyMap(), valhallaJson.toByteArray())
            },
        )
        val result = client.computeRoute(MapFixtures.KARAKOY, MapFixtures.TAKSIM)
        assertThat(result.isSuccess).isTrue()
        assertThat(seenRequests).hasSize(1)
        assertThat(seenRequests.first().headers["X-Client-Id"]).isEqualTo(RoutingClient.VALHALLA_CLIENT_ID)
        assertThat(seenRequests.first().headers["User-Agent"]).contains("DriveOS/")
    }
}
