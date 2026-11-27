package com.driveos.core.vehicle.perf

import com.driveos.core.model.DeviceCapabilities
import com.driveos.core.model.LiteModeOverride
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.PerformanceTier
import com.driveos.core.model.PolicyReason
import com.driveos.core.model.ThermalLevel
import kotlin.math.roundToInt

/** Inputs of one policy evaluation. */
data class PolicyInputs(
    val capabilities: DeviceCapabilities,
    val thermal: ThermalLevel,
    val powerSave: Boolean,
    val liteOverride: LiteModeOverride,
)

/**
 * Pure policy engine (ADR-007 blur tiers, ADR-017 thermal table) with hysteresis:
 * - Downgrades (towards LITE / lower FPS) apply immediately.
 * - Upgrades only after the better condition held for [upgradeHoldMs] (prevents FULL↔BALANCED flapping when
 *   the thermal status oscillates around a boundary).
 *
 * Mapping (first match wins):
 * 1. thermal ≥ CRITICAL → LITE, map 20 FPS, GPS 5 s idle (reason THERMAL) — even with a user override.
 * 2. user override ON → LITE / OFF → FULL (reason USER_OVERRIDE).
 * 3. static: `isLowRamDevice` → LITE (LOW_RAM_DEVICE); total RAM < 3 GB with GLES < 3.0 → LITE (LOW_GPU_TIER).
 * 4. thermal SEVERE → LITE (THERMAL); battery saver → LITE capped at 30 FPS (POWER_SAVE); MODERATE → BALANCED.
 * 5. otherwise FULL with the map FPS cap raised to the display refresh rate (90/120 Hz panels, max 120).
 * Battery saver/thermal never stop location updates; the vehicle repository additionally clamps GPS to ≤ 1 s
 * while navigating.
 */
class PerformancePolicyEngine(private val upgradeHoldMs: Long = 30_000L) {
    private var current: PerformancePolicy? = null
    private var pendingUpgrade: PerformancePolicy? = null
    private var pendingSinceMs: Long = 0L

    fun evaluate(inputs: PolicyInputs, nowMs: Long): PerformancePolicy {
        val target = target(inputs)
        val cur = current
        if (cur == null || severity(target) >= severity(cur) || target.reason == PolicyReason.USER_OVERRIDE) {
            // Downgrade, same level, or explicit user choice: apply immediately.
            current = target
            pendingUpgrade = null
            return target
        }
        // Upgrade: require the condition to hold.
        if (pendingUpgrade != target) {
            pendingUpgrade = target
            pendingSinceMs = nowMs
        }
        if (nowMs - pendingSinceMs >= upgradeHoldMs) {
            current = target
            pendingUpgrade = null
            return target
        }
        return cur
    }

    companion object {
        const val LOW_RAM_THRESHOLD_MB = 3 * 1024
        const val GLES_3_0 = 0x30000

        fun target(inputs: PolicyInputs): PerformancePolicy {
            val caps = inputs.capabilities
            val t = inputs.thermal
            if (t >= ThermalLevel.CRITICAL) {
                return PerformancePolicy.forTier(PerformanceTier.LITE, PolicyReason.THERMAL)
                    .copy(mapMaxFps = 20, gpsIntervalMs = 5_000L)
            }
            when (inputs.liteOverride) {
                LiteModeOverride.ON -> return PerformancePolicy.forTier(PerformanceTier.LITE, PolicyReason.USER_OVERRIDE)
                LiteModeOverride.OFF -> return fullFor(caps).copy(reason = PolicyReason.USER_OVERRIDE)
                LiteModeOverride.AUTO -> Unit
            }
            if (caps.isLowRam) return PerformancePolicy.forTier(PerformanceTier.LITE, PolicyReason.LOW_RAM_DEVICE)
            if (caps.totalRamMb < LOW_RAM_THRESHOLD_MB && caps.glEsVersion < GLES_3_0) {
                return PerformancePolicy.forTier(PerformanceTier.LITE, PolicyReason.LOW_GPU_TIER)
            }
            if (t == ThermalLevel.SEVERE) return PerformancePolicy.forTier(PerformanceTier.LITE, PolicyReason.THERMAL)
            if (inputs.powerSave) {
                return PerformancePolicy.forTier(PerformanceTier.LITE, PolicyReason.POWER_SAVE).copy(mapMaxFps = 30)
            }
            if (t == ThermalLevel.MODERATE) {
                return PerformancePolicy.forTier(PerformanceTier.BALANCED, PolicyReason.THERMAL)
            }
            return fullFor(caps)
        }

        private fun fullFor(caps: DeviceCapabilities): PerformancePolicy {
            val fps = caps.refreshRateHz.roundToInt().coerceIn(60, 120)
            return PerformancePolicy.Full.copy(mapMaxFps = fps)
        }

        /** Higher = more constrained. Used to decide downgrade vs upgrade. */
        fun severity(p: PerformancePolicy): Int {
            val tierScore = when (p.tier) {
                PerformanceTier.FULL -> 0
                PerformanceTier.BALANCED -> 1000
                PerformanceTier.LITE -> 2000
            }
            return tierScore + (200 - p.mapMaxFps.coerceIn(0, 200))
        }
    }
}

/**
 * Battery-temperature → [ThermalLevel] for API 26–28 (ADR-017: < 40 °C NONE, 40–42 LIGHT, 42–45 MODERATE,
 * 45–48 SEVERE, ≥ 48 CRITICAL) with 1 °C hysteresis on the way down.
 */
class BatteryThermalMapper(private val hysteresisC: Float = 1f) {
    private var level = ThermalLevel.NONE

    fun update(tempC: Float): ThermalLevel {
        val raw = rawLevel(tempC)
        level = if (raw >= level) raw else {
            // Only step down once the temperature is below the current band's lower bound minus hysteresis.
            val lower = lowerBound(level)
            if (tempC < lower - hysteresisC) raw else level
        }
        return level
    }

    companion object {
        fun rawLevel(tempC: Float): ThermalLevel = when {
            tempC >= 48f -> ThermalLevel.CRITICAL
            tempC >= 45f -> ThermalLevel.SEVERE
            tempC >= 42f -> ThermalLevel.MODERATE
            tempC >= 40f -> ThermalLevel.LIGHT
            else -> ThermalLevel.NONE
        }

        private fun lowerBound(level: ThermalLevel): Float = when (level) {
            ThermalLevel.NONE -> Float.NEGATIVE_INFINITY
            ThermalLevel.LIGHT -> 40f
            ThermalLevel.MODERATE -> 42f
            ThermalLevel.SEVERE -> 45f
            else -> 48f
        }
    }
}
