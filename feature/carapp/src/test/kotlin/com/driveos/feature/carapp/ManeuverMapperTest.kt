package com.driveos.feature.carapp

import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.SpeedUnit
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ManeuverMapperTest {

    @Test
    fun mapsEveryManeuverTypeWithoutThrowing() {
        for (type in ManeuverType.entries) {
            val mapped = ManeuverMapper.toCarManeuver(
                Maneuver(type = type, distanceMeters = 150.0, streetName = "Main St", exitNumber = 2),
            )
            assertThat(mapped.type).isEqualTo(ManeuverMapper.toCarManeuverType(type))
        }
        assertThat(ManeuverMapper.toCarManeuverType(ManeuverType.LEFT)).isEqualTo(CarManeuver.TYPE_TURN_NORMAL_LEFT)
        assertThat(ManeuverMapper.toCarManeuverType(ManeuverType.RIGHT)).isEqualTo(CarManeuver.TYPE_TURN_NORMAL_RIGHT)
        assertThat(ManeuverMapper.toCarManeuverType(ManeuverType.ARRIVE)).isEqualTo(CarManeuver.TYPE_DESTINATION)
        assertThat(ManeuverMapper.toCarManeuverType(ManeuverType.U_TURN)).isEqualTo(CarManeuver.TYPE_U_TURN_LEFT)
    }

    @Test
    fun roundaboutPreservesExitNumber() {
        val m = ManeuverMapper.toCarManeuver(
            Maneuver(type = ManeuverType.ROUNDABOUT, distanceMeters = 300.0, streetName = "Ring Rd", exitNumber = 3),
        )
        assertThat(m.type).isEqualTo(CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW)
        assertThat(m.roundaboutExitNumber).isEqualTo(3)
    }

    @Test
    fun formatsMetricAndImperialDistances() {
        val m350 = ManeuverMapper.toCarDistance(350.0, SpeedUnit.KPH)
        assertThat(m350.displayUnit).isEqualTo(Distance.UNIT_METERS)
        assertThat(m350.displayDistance).isWithin(0.1).of(350.0)

        val km25 = ManeuverMapper.toCarDistance(2_500.0, SpeedUnit.KPH)
        assertThat(km25.displayUnit).isEqualTo(Distance.UNIT_KILOMETERS_P1)
        assertThat(km25.displayDistance).isWithin(0.05).of(2.5)

        val km15 = ManeuverMapper.toCarDistance(15_000.0, SpeedUnit.KPH)
        assertThat(km15.displayUnit).isEqualTo(Distance.UNIT_KILOMETERS)

        val ft = ManeuverMapper.toCarDistance(100.0, SpeedUnit.MPH)
        assertThat(ft.displayUnit).isEqualTo(Distance.UNIT_FEET)

        val mi = ManeuverMapper.toCarDistance(3_218.688, SpeedUnit.MPH)
        assertThat(mi.displayUnit).isEqualTo(Distance.UNIT_MILES_P1)
        assertThat(mi.displayDistance).isWithin(0.05).of(2.0)
    }
}
