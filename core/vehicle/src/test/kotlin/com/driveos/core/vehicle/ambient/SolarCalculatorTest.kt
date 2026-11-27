package com.driveos.core.vehicle.ambient

import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Test

class SolarCalculatorTest {
    @Test
    fun `istanbul equinox sunrise and sunset are within expected UTC window`() {
        // 2025-03-20 at Istanbul (41.0082 N, 28.9784 E)
        // Sunrise ~ 04:08 UTC, Sunset ~ 16:17 UTC
        val sun = SolarCalculator.sunTimes(LocalDate.of(2025, 3, 20), 41.0082, 28.9784)
        assertThat(sun.polar).isEqualTo(PolarCondition.NONE)
        val rise = Instant.ofEpochMilli(sun.sunriseEpochMs!!).atOffset(ZoneOffset.UTC)
        val set = Instant.ofEpochMilli(sun.sunsetEpochMs!!).atOffset(ZoneOffset.UTC)
        val riseMinutes = rise.hour * 60 + rise.minute
        val setMinutes = set.hour * 60 + set.minute

        assertThat(riseMinutes).isIn(240..255) // 04:00..04:15 UTC
        assertThat(setMinutes).isIn(970..985) // 16:10..16:25 UTC

        val noon = LocalDate.of(2025, 3, 20).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val midnight = LocalDate.of(2025, 3, 20).atTime(2, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertThat(sun.isNight(noon)).isFalse()
        assertThat(sun.isNight(midnight)).isTrue()
    }

    @Test
    fun `polar day and polar night handled cleanly`() {
        // Tromso, Norway (69.65 N, 18.95 E)
        val summer = SolarCalculator.sunTimes(LocalDate.of(2025, 6, 21), 69.65, 18.95)
        assertThat(summer.polar).isEqualTo(PolarCondition.POLAR_DAY)
        assertThat(summer.sunriseEpochMs).isNull()
        assertThat(summer.isNight(0L)).isFalse()

        val winter = SolarCalculator.sunTimes(LocalDate.of(2025, 12, 21), 69.65, 18.95)
        assertThat(winter.polar).isEqualTo(PolarCondition.POLAR_NIGHT)
        assertThat(winter.sunsetEpochMs).isNull()
        assertThat(winter.isNight(0L)).isTrue()
    }

    @Test
    fun `lux hysteresis prevents flapping on transient shadows`() {
        val h = LuxHysteresis(nightBelowLux = 10f, dayAboveLux = 40f, dwellMs = 5_000L)
        // Initial decision takes half dwell (2.5s)
        assertThat(h.update(5f, 0L)).isNull()
        assertThat(h.update(5f, 2_500L)).isTrue()

        // Dead band (20 lux) holds current night state
        assertThat(h.update(20f, 10_000L)).isTrue()

        // Brief bright flash < 5s does not flip to day
        assertThat(h.update(100f, 11_000L)).isTrue()
        assertThat(h.update(100f, 14_000L)).isTrue()
        assertThat(h.update(5f, 15_000L)).isTrue()

        // Sustained bright light >= 5s flips to day
        assertThat(h.update(100f, 20_000L)).isTrue()
        assertThat(h.update(100f, 25_000L)).isFalse()
    }
}
