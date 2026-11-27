package com.driveos.core.map

import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.Route

/**
 * Coordinates and sample route covered by the bundled z14 OpenFreeMap MVT fixtures
 * (`assets/map/fixtures/14/9510..9511/6140..6141.pbf`, Karaköy / Galata / Taksim, Istanbul).
 */
object MapFixtures {
    val KARAKOY = GeoPoint(41.022633, 28.974502)
    val GALATA_TOWER = GeoPoint(41.025641, 28.974213)
    val TAKSIM = GeoPoint(41.036628, 28.985278)

    val SAMPLE_ROUTE = Route(
        geometry = listOf(
            GeoPoint(41.022633, 28.974502),
            GeoPoint(41.022352, 28.974683),
            GeoPoint(41.021898, 28.974404),
            GeoPoint(41.018256, 28.971771),
            GeoPoint(41.021579, 28.962473),
            GeoPoint(41.025358, 28.967749),
            GeoPoint(41.031026, 28.972908),
            GeoPoint(41.035418, 28.975676),
            GeoPoint(41.036628, 28.985278),
        ),
        distanceMeters = 5576.9,
        durationSec = 505.6,
        maneuvers = listOf(
            Maneuver(ManeuverType.DEPART, 37.7, "Kemeraltı Caddesi", location = KARAKOY),
            Maneuver(ManeuverType.SLIGHT_RIGHT, 55.6, "Galata Köprüsü", location = GeoPoint(41.022352, 28.974683)),
            Maneuver(ManeuverType.ARRIVE, 0.0, "Sıraselviler Caddesi", location = TAKSIM),
        ),
        attribution = "© OpenStreetMap contributors, FOSSGIS OSRM",
    )
}
