package com.driveos.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OverspeedAlertTest {
    private val settings = SpeedAlertSettings(enabled = true, toleranceKph = 3, audioEnabled = true)
    private val limit50 = SpeedLimit(50, SpeedLimitSource.OSM)

    @Test
    fun withinTolerance_noAlert() {
        assertThat(OverspeedAlert.evaluate(53f, limit50, settings).isOverspeed).isFalse()
    }

    @Test
    fun overTolerance_alerts_chimeOnlyOnEdge_withHysteresis() {
        val first = OverspeedAlert.evaluate(54f, limit50, settings)
        assertThat(first.isOverspeed).isTrue()
        assertThat(first.shouldPlayChime).isTrue()
        assertThat(first.overByKph).isEqualTo(4f)
        val second = OverspeedAlert.evaluate(52f, limit50, settings, previous = first)
        assertThat(second.isOverspeed).isTrue() // hysteresis: stays until <= limit
        assertThat(second.shouldPlayChime).isFalse()
        assertThat(OverspeedAlert.evaluate(50f, limit50, settings, previous = second).isOverspeed).isFalse()
    }

    @Test
    fun unknownInputs_orDisabled_noAlert() {
        assertThat(OverspeedAlert.evaluate(null, limit50, settings)).isEqualTo(OverspeedAlert.None)
        assertThat(OverspeedAlert.evaluate(90f, null, settings)).isEqualTo(OverspeedAlert.None)
        assertThat(OverspeedAlert.evaluate(90f, limit50, settings.copy(enabled = false))).isEqualTo(OverspeedAlert.None)
        assertThat(OverspeedAlert.evaluate(90f, limit50, settings.copy(audioEnabled = false)).shouldPlayChime).isFalse()
    }

    @Test
    fun resolveIsNight_rules() {
        assertThat(resolveIsNight(DayNightMode.DAY, null)).isFalse()
        assertThat(resolveIsNight(DayNightMode.NIGHT, null)).isTrue()
        assertThat(resolveIsNight(DayNightMode.AUTO, null)).isTrue()
    }

    @Test
    fun mediaPosition_estimation() {
        val s = MediaState.Empty.copy(
            track = MediaTrack("t", null, null, 10_000, null),
            status = PlaybackStatus.PLAYING, positionMs = 1_000, positionUpdatedElapsedMs = 100,
        )
        assertThat(s.estimatedPositionMs(1_100)).isEqualTo(2_000)
        assertThat(s.estimatedPositionMs(100_000)).isEqualTo(10_000)
        assertThat(s.copy(status = PlaybackStatus.PAUSED).estimatedPositionMs(5_000)).isEqualTo(1_000)
    }
}
