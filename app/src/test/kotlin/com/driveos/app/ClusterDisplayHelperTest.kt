package com.driveos.app

import android.view.Display
import com.driveos.app.cluster.ClusterDisplayHelper
import com.driveos.app.cluster.DisplayCandidate
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.Gear
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.NavigationState
import com.driveos.core.model.OverspeedAlert
import com.driveos.core.model.OverspeedLevel
import com.driveos.core.model.Route
import com.driveos.core.model.SpeedLimit
import com.driveos.core.model.SpeedLimitSource
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.UnitSettings
import com.driveos.core.model.VehicleState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ClusterDisplayHelperTest {

    @Test
    fun selectSecondaryDisplayId_skipsDefaultAndInvalidDisplays() {
        val candidates = listOf(
            DisplayCandidate(displayId = Display.DEFAULT_DISPLAY, isValid = true),
            DisplayCandidate(displayId = 2, isValid = false),
            DisplayCandidate(displayId = 3, isValid = true),
            DisplayCandidate(displayId = 4, isValid = true),
        )
        assertThat(ClusterDisplayHelper.selectSecondaryDisplayId(candidates)).isEqualTo(3)
    }

    @Test
    fun selectSecondaryDisplayId_returnsNullWhenOnlyDefaultPresent() {
        val candidates = listOf(
            DisplayCandidate(displayId = Display.DEFAULT_DISPLAY, isValid = true),
        )
        assertThat(ClusterDisplayHelper.selectSecondaryDisplayId(candidates)).isNull()
    }

    @Test
    fun buildHudState_formatsSpeedGearLimitAndActiveManeuver() {
        val home = Destination("h", "Home", GeoPoint(41.04, 29.01), DestinationKind.HOME)
        val maneuver = Maneuver(ManeuverType.RIGHT, 250.0, "Barbaros Blv")
        val nav = NavigationState.Active(
            destination = home,
            route = Route(listOf(GeoPoint(41.0, 29.0), home.point), 4200.0, 420.0, listOf(maneuver)),
            nextManeuver = maneuver,
            distanceToNextManeuverMeters = 250.0,
            remainingMeters = 4200.0,
            etaSeconds = 420L,
            arrivalEpochMs = 1_700_000_420_000L,
        )
        val vehicle = VehicleState(
            speedKph = 96f,
            speedSource = SpeedSource.OBD,
            gear = Gear.D,
            gearInferred = false,
            headingDeg = 0f,
            location = GeoPoint(41.0, 29.0),
            accuracyM = 3f,
            timestampMs = 1000L,
        )

        val metric = ClusterDisplayHelper.buildHudState(
            vehicle = vehicle,
            speedLimit = SpeedLimit(80, SpeedLimitSource.OSM),
            overspeedAlert = OverspeedAlert(OverspeedLevel.OVER, 96f, 80, 16f, true),
            navigation = nav,
            units = UnitSettings(speed = SpeedUnit.KPH),
        )
        assertThat(metric.speedText).isEqualTo("96")
        assertThat(metric.speedUnit).isEqualTo("km/h")
        assertThat(metric.speedLimit).isEqualTo(80)
        assertThat(metric.isOverspeed).isTrue()
        assertThat(metric.gear).isEqualTo(Gear.D)
        assertThat(metric.gearInferred).isFalse()
        assertThat(metric.nextManeuverType).isEqualTo(ManeuverType.RIGHT)
        assertThat(metric.nextManeuverDistance).isEqualTo("250")
        assertThat(metric.nextManeuverUnit).isEqualTo("m")
        assertThat(metric.nextManeuverStreet).isEqualTo("Barbaros Blv")

        val imperial = ClusterDisplayHelper.buildHudState(
            vehicle = vehicle,
            speedLimit = SpeedLimit(80, SpeedLimitSource.OSM),
            overspeedAlert = OverspeedAlert.None,
            navigation = NavigationState.Idle,
            units = UnitSettings(speed = SpeedUnit.MPH),
        )
        assertThat(imperial.speedText).isEqualTo("60")
        assertThat(imperial.speedUnit).isEqualTo("mph")
        assertThat(imperial.speedLimit).isEqualTo(50)
        assertThat(imperial.nextManeuverType).isNull()
    }
}
