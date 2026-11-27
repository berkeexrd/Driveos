package com.driveos.core.vehicle.perf

import com.driveos.core.model.DeviceCapabilities
import com.driveos.core.model.LiteModeOverride
import com.driveos.core.model.PerformanceTier
import com.driveos.core.model.PolicyReason
import com.driveos.core.model.ThermalLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PerformancePolicyEngineTest {
    private val highEnd = DeviceCapabilities(
        isLowRam = false,
        totalRamMb = 8192,
        glEsVersion = 0x30002,
        sdkInt = 34,
        supportsRenderEffect = true,
        cpuCores = 8,
        refreshRateHz = 90f,
    )

    private val lowEndHeadUnit = DeviceCapabilities(
        isLowRam = true,
        totalRamMb = 2048,
        glEsVersion = 0x20000,
        sdkInt = 27,
        supportsRenderEffect = false,
        cpuCores = 4,
        refreshRateHz = 60f,
    )

    @Test
    fun `high end nominal yields FULL with display refresh rate`() {
        val policy = PerformancePolicyEngine.target(
            PolicyInputs(highEnd, ThermalLevel.NONE, powerSave = false, LiteModeOverride.AUTO),
        )
        assertThat(policy.tier).isEqualTo(PerformanceTier.FULL)
        assertThat(policy.mapMaxFps).isEqualTo(90)
        assertThat(policy.blurEnabled).isTrue()
        assertThat(policy.reason).isEqualTo(PolicyReason.DEFAULT)
    }

    @Test
    fun `low ram and low gpu force LITE tier`() {
        val lowRamPolicy = PerformancePolicyEngine.target(
            PolicyInputs(lowEndHeadUnit, ThermalLevel.NONE, powerSave = false, LiteModeOverride.AUTO),
        )
        assertThat(lowRamPolicy.tier).isEqualTo(PerformanceTier.LITE)
        assertThat(lowRamPolicy.blurEnabled).isFalse()
        assertThat(lowRamPolicy.reason).isEqualTo(PolicyReason.LOW_RAM_DEVICE)

        val lowGpuCaps = lowEndHeadUnit.copy(isLowRam = false, totalRamMb = 2048, glEsVersion = 0x20000)
        val lowGpuPolicy = PerformancePolicyEngine.target(
            PolicyInputs(lowGpuCaps, ThermalLevel.NONE, powerSave = false, LiteModeOverride.AUTO),
        )
        assertThat(lowGpuPolicy.tier).isEqualTo(PerformanceTier.LITE)
        assertThat(lowGpuPolicy.reason).isEqualTo(PolicyReason.LOW_GPU_TIER)
    }

    @Test
    fun `critical thermal overrides even USER_OVERRIDE OFF`() {
        val policy = PerformancePolicyEngine.target(
            PolicyInputs(highEnd, ThermalLevel.CRITICAL, powerSave = false, LiteModeOverride.OFF),
        )
        assertThat(policy.tier).isEqualTo(PerformanceTier.LITE)
        assertThat(policy.mapMaxFps).isEqualTo(20)
        assertThat(policy.reason).isEqualTo(PolicyReason.THERMAL)
    }

    @Test
    fun `downgrades apply immediately while upgrades require hold duration`() {
        val engine = PerformancePolicyEngine(upgradeHoldMs = 30_000L)
        val nominal = PolicyInputs(highEnd, ThermalLevel.NONE, powerSave = false, LiteModeOverride.AUTO)
        val moderate = nominal.copy(thermal = ThermalLevel.MODERATE)

        assertThat(engine.evaluate(nominal, 0L).tier).isEqualTo(PerformanceTier.FULL)
        // Downgrade applies right away
        assertThat(engine.evaluate(moderate, 1_000L).tier).isEqualTo(PerformanceTier.BALANCED)
        // Recovery before 30s stays BALANCED
        assertThat(engine.evaluate(nominal, 10_000L).tier).isEqualTo(PerformanceTier.BALANCED)
        assertThat(engine.evaluate(nominal, 39_999L).tier).isEqualTo(PerformanceTier.BALANCED)
        // After 30s sustained, upgrades back to FULL
        assertThat(engine.evaluate(nominal, 40_000L).tier).isEqualTo(PerformanceTier.FULL)
    }

    @Test
    fun `battery thermal mapper applies 1C step-down hysteresis`() {
        val mapper = BatteryThermalMapper(hysteresisC = 1f)
        assertThat(mapper.update(38f)).isEqualTo(ThermalLevel.NONE)
        assertThat(mapper.update(42.5f)).isEqualTo(ThermalLevel.MODERATE)
        // 41.5 is inside 1C hysteresis below 42C lower bound -> stays MODERATE
        assertThat(mapper.update(41.5f)).isEqualTo(ThermalLevel.MODERATE)
        // Drops below 41C -> steps down to LIGHT
        assertThat(mapper.update(40.8f)).isEqualTo(ThermalLevel.LIGHT)
        assertThat(mapper.update(49f)).isEqualTo(ThermalLevel.CRITICAL)
    }
}
