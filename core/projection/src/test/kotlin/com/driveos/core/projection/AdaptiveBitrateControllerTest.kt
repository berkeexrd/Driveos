package com.driveos.core.projection

import com.driveos.core.model.ThermalLevel
import com.driveos.core.projection.abr.AbrReason
import com.driveos.core.projection.abr.AdaptiveBitrateController
import com.driveos.core.projection.abr.LinkSample
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AdaptiveBitrateControllerTest {

    @Test
    fun healthyLinkIncreasesBitrateByAimdAndStepsUpAfterHysteresis() {
        val abr = AdaptiveBitrateController(
            displayWidth = 1920,
            displayHeight = 1080,
            displayDensityDpi = 240,
            initialBitrateBps = 4_000_000,
            maxFps = 60,
        )
        // Force down to rung 1 via thermal MODERATE then recover to NONE
        val capped = abr.onThermal(ThermalLevel.MODERATE, isPowerSave = false, nowMs = 0L)
        assertThat(capped.rungIndex).isEqualTo(1)
        assertThat(capped.reason).isEqualTo(AbrReason.THERMAL_CAP)

        abr.onThermal(ThermalLevel.NONE, isPowerSave = false, nowMs = 1_000L)
        val startBitrate = abr.current.bitrateBps

        // Feed healthy samples every 2 s until bitrate hits >= 90% of rung ceiling and 10 s hysteresis passes
        var t = 1_000L
        var steppedUp = false
        repeat(35) {
            t += 2_000L
            val d = abr.onSample(LinkSample(nowMs = t, rttMs = 10.0, sendQueueDelayMs = 4, droppedFramesDelta = 0))
            if (d.reason == AbrReason.STEP_UP) steppedUp = true
        }
        assertThat(abr.current.bitrateBps).isGreaterThan(startBitrate)
        assertThat(steppedUp).isTrue()
        assertThat(abr.rungIndex).isEqualTo(0)
    }

    @Test
    fun sustainedCongestionDecreasesBitrateAndStepsDownLadder() {
        val abr = AdaptiveBitrateController(
            displayWidth = 1920,
            displayHeight = 1080,
            displayDensityDpi = 160,
            initialBitrateBps = 10_000_000,
            maxFps = 60,
        )
        // Establish baseline RTT
        abr.onSample(LinkSample(nowMs = 1_000, rttMs = 8.0, sendQueueDelayMs = 2, droppedFramesDelta = 0))
        val initialBps = abr.current.bitrateBps

        // Trigger congestion via queue delay > 40 ms
        val d1 = abr.onSample(LinkSample(nowMs = 2_000, rttMs = 8.0, sendQueueDelayMs = 60, droppedFramesDelta = 0))
        assertThat(d1.reason).isEqualTo(AbrReason.CONGESTION_DECREASE)
        assertThat(d1.bitrateBps).isLessThan(initialBps)
        assertThat(d1.rungIndex).isEqualTo(0)

        // Sustain congestion past 3000 ms stepDownAfterMs
        var stepDown = d1
        for (ms in listOf(3_000L, 4_000L, 5_100L)) {
            stepDown = abr.onSample(LinkSample(nowMs = ms, rttMs = 80.0, sendQueueDelayMs = 70, droppedFramesDelta = 2))
        }
        assertThat(stepDown.reason).isEqualTo(AbrReason.STEP_DOWN)
        assertThat(stepDown.resolutionChanged).isTrue()
        assertThat(stepDown.rungIndex).isEqualTo(1)
    }

    @Test
    fun thermalTiersAndPowerSaveEnforceAdr017Caps() {
        val abr = AdaptiveBitrateController(
            displayWidth = 1920,
            displayHeight = 1080,
            displayDensityDpi = 160,
            initialBitrateBps = 12_000_000,
            maxFps = 60,
        )
        assertThat(abr.onThermal(ThermalLevel.MODERATE, false, 100).rungIndex).isEqualTo(1) // 720p60
        assertThat(abr.onThermal(ThermalLevel.SEVERE, false, 200).rungIndex).isEqualTo(2) // 720p30
        assertThat(abr.current.fps).isEqualTo(30)
        assertThat(abr.onThermal(ThermalLevel.CRITICAL, false, 300).rungIndex).isEqualTo(3) // 540p30
        assertThat(abr.current.width).isAtMost(960)

        val powerSaverAbr = AdaptiveBitrateController(1920, 1080, 160, 12_000_000, 60)
        assertThat(powerSaverAbr.onThermal(ThermalLevel.NONE, isPowerSave = true, nowMs = 100).rungIndex).isEqualTo(2)
    }
}
