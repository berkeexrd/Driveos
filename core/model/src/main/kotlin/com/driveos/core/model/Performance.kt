package com.driveos.core.model

import androidx.compose.runtime.Immutable

/** Mirrors `PowerManager.THERMAL_STATUS_*` (API 29+); derived from battery temperature on API 26–28. */
enum class ThermalLevel { NONE, LIGHT, MODERATE, SEVERE, CRITICAL, EMERGENCY, SHUTDOWN }

/** Rendering/performance tier. LITE = translucent fills instead of blur, low map FPS, minimal animation. */
enum class PerformanceTier { FULL, BALANCED, LITE }

/** Why the current [PerformancePolicy] was chosen (for the "Adaptive performance" footer + telemetry). */
enum class PolicyReason { DEFAULT, LOW_RAM_DEVICE, LOW_GPU_TIER, THERMAL, POWER_SAVE, USER_OVERRIDE }

/**
 * Static device capability probe (computed once per process).
 *
 * @property glEsVersion e.g. 0x00030002 for GLES 3.2 (`ConfigurationInfo.reqGlEsVersion`).
 * @property supportsRenderEffect true when API >= 31 (real-time `RenderEffect` blur available).
 */
@Immutable
data class DeviceCapabilities(
    val isLowRam: Boolean,
    val totalRamMb: Int,
    val glEsVersion: Int,
    val sdkInt: Int,
    val supportsRenderEffect: Boolean,
    val cpuCores: Int,
    val refreshRateHz: Float,
)

/** Current thermal/power reading. Temperatures are null when the platform does not expose them. */
@Immutable
data class ThermalSnapshot(
    val level: ThermalLevel,
    val deviceTempC: Float?,
    val batteryTempC: Float?,
    val isPowerSave: Boolean,
    val timestampMs: Long,
) {
    companion object {
        val Nominal = ThermalSnapshot(ThermalLevel.NONE, null, null, isPowerSave = false, timestampMs = 0L)
    }
}

/**
 * Effective runtime budget consumed by every subsystem:
 * - `:core:map` caps rendering at [mapMaxFps] and switches to the lite renderer for [PerformanceTier.LITE].
 * - `:core:designsystem` glass uses real blur only if [blurEnabled] (else pre-rendered/translucent fill)
 *   with at most [blurPasses] passes.
 * - `:core:vehicle` requests GPS fixes every [gpsIntervalMs] (never stops during active navigation).
 * - UI multiplies motion by [animationScale] (also multiplied by [AnimationIntensity.scale]).
 *
 * The presets below are starting points; thermal severity levels adjust caps dynamically
 * (e.g. CRITICAL → `Lite.copy(mapMaxFps = 20)`). Blur tiers of ADR-007 map as FULL = blurEnabled/2 passes
 * (RenderEffect), REDUCED = blurEnabled/1 pass (cached CPU blur), LITE = blurEnabled false.
 */
@Immutable
data class PerformancePolicy(
    val tier: PerformanceTier,
    val mapMaxFps: Int,
    val blurEnabled: Boolean,
    val blurPasses: Int,
    val gpsIntervalMs: Long,
    val animationScale: Float,
    val reason: PolicyReason,
) {
    companion object {
        val Full = PerformancePolicy(PerformanceTier.FULL, 60, true, 2, 1_000L, 1f, PolicyReason.DEFAULT)
        val Balanced = PerformancePolicy(PerformanceTier.BALANCED, 45, true, 1, 2_000L, 0.75f, PolicyReason.DEFAULT)
        val Lite = PerformancePolicy(PerformanceTier.LITE, 30, false, 0, 3_000L, 0.5f, PolicyReason.DEFAULT)

        fun forTier(tier: PerformanceTier, reason: PolicyReason = PolicyReason.DEFAULT): PerformancePolicy =
            when (tier) {
                PerformanceTier.FULL -> Full
                PerformanceTier.BALANCED -> Balanced
                PerformanceTier.LITE -> Lite
            }.copy(reason = reason)
    }
}

/** Source of the ambient day/night decision. */
enum class AmbientSource { SOLAR_CALCULATION, LIGHT_SENSOR, TIME_OF_DAY_FALLBACK }

/** Where [AmbientState.outsideTempC] came from. WEATHER_SERVICE = network weather (e.g. Open-Meteo) for the last fix. */
enum class TemperatureSource { OBD, VEHICLE, DEVICE_SENSOR, WEATHER_SERVICE, NONE }

/**
 * Ambient conditions for the status pill and automatic day/night switching.
 *
 * @property isNight final AUTO decision (solar position at current location, refined by light sensor).
 * @property sunriseEpochMs/sunsetEpochMs today's events at the last known location; null if unknown/polar.
 */
@Immutable
data class AmbientState(
    val outsideTempC: Float?,
    val temperatureSource: TemperatureSource,
    val isNight: Boolean,
    val sunriseEpochMs: Long?,
    val sunsetEpochMs: Long?,
    val lux: Float?,
    val source: AmbientSource,
)

/** One thermal/perf telemetry row recorded by [TelemetryLogger]. */
@Immutable
data class TelemetrySample(
    val timestampMs: Long,
    val thermalLevel: ThermalLevel,
    val deviceTempC: Float?,
    val batteryTempC: Float?,
    val tier: PerformanceTier,
    val fps: Float?,
    val jankPercent: Float?,
    val cpuPercent: Float?,
    val javaHeapMb: Float?,
    val nativeHeapMb: Float?,
    val note: String? = null,
)
