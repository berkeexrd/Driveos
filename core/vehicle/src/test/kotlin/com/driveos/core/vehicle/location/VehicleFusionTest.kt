package com.driveos.core.vehicle.location

import android.location.LocationManager
import com.driveos.core.model.DrivingState
import com.driveos.core.model.Gear
import com.driveos.core.model.SpeedSource
import com.driveos.core.vehicle.driving.DrivingStateMachine
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class VehicleFusionTest {
    @Test
    fun `prefers GPS over network until silence timeout and prefers OBD speed over GPS`() {
        val fusion = VehicleFusion(gpsSilenceMs = 4_000L)
        val gps1 = LocationFix(41.0, 29.0, speedMps = 10f, bearingDeg = 90f, accuracyM = 5f, timeMs = 1_000L, elapsedMs = 1_000L, provider = LocationManager.GPS_PROVIDER)
        val netBlocked = LocationFix(41.1, 29.1, speedMps = 5f, bearingDeg = 0f, accuracyM = 20f, timeMs = 2_000L, elapsedMs = 2_000L, provider = LocationManager.NETWORK_PROVIDER)
        val netAllowed = netBlocked.copy(elapsedMs = 6_000L, timeMs = 6_000L)

        assertThat(fusion.onFix(gps1)).isTrue()
        assertThat(fusion.onFix(netBlocked)).isFalse()

        val stateGps = fusion.state(1_500L)
        assertThat(stateGps.speedSource).isEqualTo(SpeedSource.GPS)
        assertThat(stateGps.speedKph).isWithin(0.1f).of(36f)
        assertThat(stateGps.headingDeg).isWithin(0.1f).of(90f)
        assertThat(stateGps.gear).isEqualTo(Gear.D)
        assertThat(stateGps.gearInferred).isTrue()

        fusion.onObdSpeed(54, 1_800L)
        val stateObd = fusion.state(2_000L)
        assertThat(stateObd.speedSource).isEqualTo(SpeedSource.OBD)
        assertThat(stateObd.speedKph).isEqualTo(54f)

        // Network fix accepted once GPS silent >= 4s
        assertThat(fusion.onFix(netAllowed)).isTrue()
    }

    @Test
    fun `heading freezes while stationary and smooths across north wrap`() {
        val fusion = VehicleFusion(headingAlpha = 0.5)
        fusion.onFix(LocationFix(41.0, 29.0, speedMps = 10f, bearingDeg = 350f, accuracyM = 5f, timeMs = 1_000L, elapsedMs = 1_000L, provider = LocationManager.GPS_PROVIDER))
        fusion.onFix(LocationFix(41.0001, 29.0, speedMps = 10f, bearingDeg = 10f, accuracyM = 5f, timeMs = 2_000L, elapsedMs = 2_000L, provider = LocationManager.GPS_PROVIDER))
        val afterWrap = fusion.state(2_000L).headingDeg!!
        // Halfway between 350 and 10 via north is ~0 (or 360)
        assertThat(afterWrap < 5f || afterWrap > 355f).isTrue()

        // Stationary fix with wild bearing must not jump heading
        fusion.onFix(LocationFix(41.0001, 29.0, speedMps = 0f, bearingDeg = 180f, accuracyM = 5f, timeMs = 3_000L, elapsedMs = 3_000L, provider = LocationManager.GPS_PROVIDER))
        assertThat(fusion.state(3_000L).headingDeg).isEqualTo(afterWrap)
    }

    @Test
    fun `driving state machine applies moving and parked dwell hysteresis`() {
        val m = DrivingStateMachine(movingKph = 8f, movingHoldMs = 2_000L, parkedKph = 3f, parkedHoldMs = 5_000L)
        assertThat(m.state).isEqualTo(DrivingState.UNKNOWN)
        assertThat(m.update(10f, Gear.D, gearInferred = true, nowMs = 0L)).isEqualTo(DrivingState.UNKNOWN)
        assertThat(m.update(10f, Gear.D, gearInferred = true, nowMs = 2_000L)).isEqualTo(DrivingState.MOVING)

        // Brief slow down stays MOVING
        assertThat(m.update(1f, Gear.D, gearInferred = true, nowMs = 3_000L)).isEqualTo(DrivingState.MOVING)
        assertThat(m.update(1f, Gear.D, gearInferred = true, nowMs = 7_999L)).isEqualTo(DrivingState.MOVING)
        // Sustained standstill transitions to PARKED
        assertThat(m.update(1f, Gear.D, gearInferred = true, nowMs = 8_000L)).isEqualTo(DrivingState.PARKED)

        // Real gear P immediately transitions to PARKED
        m.update(20f, Gear.D, gearInferred = true, nowMs = 10_000L)
        m.update(20f, Gear.D, gearInferred = true, nowMs = 13_000L)
        assertThat(m.state).isEqualTo(DrivingState.MOVING)
        assertThat(m.update(0f, Gear.P, gearInferred = false, nowMs = 13_500L)).isEqualTo(DrivingState.PARKED)
    }

    @Test
    fun `cold start and garage signal loss remain parked while tunnel loss mid-drive stays locked`() {
        val m = DrivingStateMachine(
            movingKph = 8f,
            movingHoldMs = 2_000L,
            parkedKph = 3f,
            parkedHoldMs = 5_000L,
            unknownAfterMs = 10_000L,
            treatInitialNoSignalAsParked = true,
        )
        // Cold start indoors / without GPS permission must not force driving lockout
        assertThat(m.state).isEqualTo(DrivingState.PARKED)
        assertThat(m.update(null, Gear.UNKNOWN, gearInferred = false, nowMs = 0L)).isEqualTo(DrivingState.PARKED)
        assertThat(m.update(null, Gear.UNKNOWN, gearInferred = false, nowMs = 30_000L)).isEqualTo(DrivingState.PARKED)

        // Real driving >= 8 kph engages MOVING lockout
        assertThat(m.update(25f, Gear.D, gearInferred = true, nowMs = 31_000L)).isEqualTo(DrivingState.PARKED)
        assertThat(m.update(25f, Gear.D, gearInferred = true, nowMs = 33_000L)).isEqualTo(DrivingState.MOVING)

        // Tunnel GPS drop while MOVING transitions to UNKNOWN (stays locked)
        assertThat(m.update(null, Gear.UNKNOWN, gearInferred = false, nowMs = 43_000L)).isEqualTo(DrivingState.UNKNOWN)

        // Coming to a stop returns to PARKED; subsequent underground garage GPS drop stays PARKED
        assertThat(m.update(0f, Gear.D, gearInferred = true, nowMs = 44_000L)).isEqualTo(DrivingState.UNKNOWN)
        assertThat(m.update(0f, Gear.D, gearInferred = true, nowMs = 49_000L)).isEqualTo(DrivingState.PARKED)
        assertThat(m.update(null, Gear.UNKNOWN, gearInferred = false, nowMs = 65_000L)).isEqualTo(DrivingState.PARKED)
    }

    @Test
    fun `rejects single-fix multipath teleport spikes and coarse cell-tower fallbacks after GPS lock`() {
        val fusion = VehicleFusion(gpsSilenceMs = 4_000L)
        val g1 = LocationFix(41.0000, 29.0000, speedMps = 12f, bearingDeg = 0f, accuracyM = 6f, timeMs = 1_000L, elapsedMs = 1_000L, provider = LocationManager.GPS_PROVIDER)
        assertThat(fusion.onFix(g1)).isTrue()

        // Sudden 180 m teleport in 1 s (648 km/h) -> rejected as single multipath spike
        val spike = LocationFix(41.0016, 29.0000, speedMps = 12f, bearingDeg = 0f, accuracyM = 10f, timeMs = 2_000L, elapsedMs = 2_000L, provider = LocationManager.GPS_PROVIDER)
        assertThat(fusion.onFix(spike)).isFalse()
        assertThat(fusion.state(2_000L).location!!.lat).isWithin(1e-6).of(41.0000)

        // Normal 12 m progression resumes cleanly
        val g2 = LocationFix(41.00011, 29.0000, speedMps = 12f, bearingDeg = 0f, accuracyM = 6f, timeMs = 3_000L, elapsedMs = 3_000L, provider = LocationManager.GPS_PROVIDER)
        assertThat(fusion.onFix(g2)).isTrue()
        assertThat(fusion.state(3_000L).location!!.lat).isWithin(1e-6).of(41.00011)

        // Coarse 350 m cell-tower fix after GPS silence must NOT hijack map position
        val coarseNet = LocationFix(41.0100, 29.0100, speedMps = null, bearingDeg = null, accuracyM = 350f, timeMs = 9_000L, elapsedMs = 9_000L, provider = LocationManager.NETWORK_PROVIDER)
        assertThat(fusion.onFix(coarseNet)).isFalse()
        assertThat(fusion.state(9_000L).location!!.lat).isWithin(1e-6).of(41.00011)
    }

    @Test
    fun `anchors position steady when stopped at a traffic light despite raw GPS jitter`() {
        val fusion = VehicleFusion()
        val stopped1 = LocationFix(41.02000, 29.01000, speedMps = 0f, bearingDeg = 45f, accuracyM = 8f, timeMs = 1_000L, elapsedMs = 1_000L, provider = LocationManager.GPS_PROVIDER)
        assertThat(fusion.onFix(stopped1)).isTrue()

        // ~4 m GPS drift while still stopped -> accepted for freshness, but position stays anchored
        val jitter = LocationFix(41.020035, 29.010015, speedMps = 0.2f, bearingDeg = 210f, accuracyM = 9f, timeMs = 2_000L, elapsedMs = 2_000L, provider = LocationManager.GPS_PROVIDER)
        assertThat(fusion.onFix(jitter)).isTrue()
        val loc = fusion.state(2_000L).location!!
        assertThat(loc.lat).isWithin(1e-7).of(41.02000)
        assertThat(loc.lon).isWithin(1e-7).of(29.01000)
    }

    @Test
    fun `computes road speed from displacement when head-unit GPS HAL reports zero speed while moving and drops exact duplicates`() {
        val fusion = VehicleFusion()
        val f1 = LocationFix(41.00000, 29.00000, speedMps = 0f, bearingDeg = null, accuracyM = 5f, timeMs = 1_000L, elapsedMs = 1_000L, provider = LocationManager.GPS_PROVIDER)
        assertThat(fusion.onFix(f1)).isTrue()
        // Exact duplicate callback at same timestamp & coordinates -> ignored
        assertThat(fusion.onFix(f1)).isFalse()

        // 1 s later, car moved ~20 m north (~72 km/h) even though broken HAL still reports speedMps = 0f
        val f2 = LocationFix(41.00018, 29.00000, speedMps = 0f, bearingDeg = null, accuracyM = 5f, timeMs = 2_000L, elapsedMs = 2_000L, provider = LocationManager.GPS_PROVIDER)
        assertThat(fusion.onFix(f2)).isTrue()
        val state = fusion.state(2_000L)
        assertThat(state.speedKph!!).isGreaterThan(60f)
        assertThat(state.headingDeg).isNotNull()
        assertThat(state.gear).isEqualTo(Gear.D)
    }
}
