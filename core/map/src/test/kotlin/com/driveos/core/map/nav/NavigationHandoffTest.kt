package com.driveos.core.map.nav

import com.driveos.core.map.MapFixtures
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.NavApp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NavigationHandoffTest {
    private val destination = Destination(
        id = "taksim",
        label = "Taksim Square",
        point = MapFixtures.TAKSIM,
        kind = DestinationKind.SEARCH,
    )

    @Test
    fun `builds exact deep link URIs for supported external navigation apps and geo fallback`() {
        assertThat(NavHandoffUris.primaryUri(destination, NavApp.GOOGLE_MAPS))
            .isEqualTo("google.navigation:q=41.036628,28.985278")
        assertThat(NavHandoffUris.primaryUri(destination, NavApp.WAZE))
            .isEqualTo("https://waze.com/ul?ll=41.036628,28.985278&navigate=yes")
        assertThat(NavHandoffUris.primaryUri(destination, NavApp.YANDEX_NAVI))
            .isEqualTo("yandexnavi://build_route_on_map?lat_to=41.036628&lon_to=28.985278")
        assertThat(NavHandoffUris.primaryUri(destination, NavApp.OSMAND))
            .isEqualTo("osmand.navigation:q=41.036628,28.985278")
        assertThat(NavHandoffUris.geoFallbackUri(destination))
            .isEqualTo("geo:41.036628,28.985278?q=41.036628,28.985278(Taksim+Square)")
    }
}
