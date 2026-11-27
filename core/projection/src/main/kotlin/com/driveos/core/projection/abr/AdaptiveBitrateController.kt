package com.driveos.core.projection.abr

import com.driveos.core.model.ThermalLevel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One step of the resolution/FPS ladder, expressed as a pixel budget so it adapts to any aspect ratio. */
data class LadderRung(val label: String, val maxPixels: Long, val fps: Int)

/** Adaptive bitrate controller tunables. */
data class AbrConfig(
    val ladder: List<LadderRung> = DEFAULT_LADDER,
    val minBitrateBps: Int = 500_000,
    val maxBitrateBps: Int = 20_000_000,
    /** Multiplicative increase per [increaseIntervalMs] while healthy (+5 %). */
    val increaseFactor: Double = 1.05,
    val increaseIntervalMs: Long = 2_000,
    /** Multiplicative decrease on a congestion signal (×0.7). */
    val decreaseFactor: Double = 0.7,
    /** Minimum spacing between two decreases (avoid collapsing on one burst). */
    val decreaseIntervalMs: Long = 500,
    /** Sender queue age above this = congestion (part of the 80 ms glass-to-glass budget). */
    val queueLatencyBudgetMs: Long = 40,
    /** RTT is "inflated" when above max(base × factor, base + margin). */
    val rttInflationFactor: Double = 2.0,
    val rttInflationMarginMs: Double = 30.0,
    /** Sustained congestion before stepping down a rung. */
    val stepDownAfterMs: Long = 3_000,
    /** Sustained health before stepping up a rung. */
    val stepUpAfterMs: Long = 10_000,
    /** Bits per pixel per frame used to derive a rung's bitrate ceiling (H.264 screen content). */
    val bitsPerPixel: Double = 0.1,
) {
    companion object {
        val DEFAULT_LADDER = listOf(
            LadderRung("1080p60", 1920L * 1080, 60),
            LadderRung("720p60", 1280L * 720, 60),
            LadderRung("720p30", 1280L * 720, 30),
            LadderRung("540p30", 960L * 540, 30),
        )
    }
}

/** Link health sample, fed every ~500 ms (receiver FEEDBACK and/or local timer). */
data class LinkSample(
    val nowMs: Long,
    /** Latest smoothed RTT, null if unknown. */
    val rttMs: Double?,
    /** Age of the oldest frame waiting in the sender queue (ms). */
    val sendQueueDelayMs: Long,
    /** Frames dropped since the previous sample (sender queue drops + receiver drops). */
    val droppedFramesDelta: Long,
    /** Frames waiting inside the receiver decoder (FEEDBACK). */
    val receiverQueueDepth: Int = 0,
)

enum class AbrReason { INITIAL, HEALTHY_INCREASE, CONGESTION_DECREASE, STEP_DOWN, STEP_UP, THERMAL_CAP, HOLD }

/**
 * Effective stream parameters chosen by the controller.
 * [resolutionChanged] means the virtual display + encoder must be reconfigured (and an IDR sent);
 * [bitrateChanged] alone is applied live with `PARAMETER_KEY_VIDEO_BITRATE`.
 */
data class AbrDecision(
    val rungIndex: Int,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val fps: Int,
    val bitrateBps: Int,
    val reason: AbrReason,
    val resolutionChanged: Boolean,
    val bitrateChanged: Boolean,
)

/**
 * Pure-Kotlin adaptive bitrate controller (ADR-014): AIMD bitrate on RTT inflation / sender queue age / drops,
 * then resolution/FPS ladder steps with hysteresis, capped by thermal state (ADR-017 projection column).
 *
 * The geometry is aspect-preserving: each rung's pixel budget scales the sink display size, and density scales with
 * it so the projected UI keeps the same dp layout.
 *
 * Not thread-safe; call from one coroutine.
 */
class AdaptiveBitrateController(
    private val displayWidth: Int,
    private val displayHeight: Int,
    private val displayDensityDpi: Int,
    initialBitrateBps: Int,
    private val maxFps: Int,
    private val maxWidth: Int = 0,
    private val maxHeight: Int = 0,
    private val config: AbrConfig = AbrConfig(),
    /** Optional user cap on the pixel budget (e.g. config 1280×720). */
    private val userPixelCap: Long = Long.MAX_VALUE,
) {
    private var rung: Int = firstRungWithin(userPixelCap)
    private var bitrate: Int = clampBitrate(initialBitrateBps, rung)
    private var thermal: ThermalLevel = ThermalLevel.NONE
    private var powerSave: Boolean = false
    private var baseRttMs: Double? = null
    private var congestedSinceMs: Long? = null
    private var healthySinceMs: Long? = null
    private var lastIncreaseMs: Long = NEVER
    private var lastDecreaseMs: Long = NEVER

    var current: AbrDecision = decision(AbrReason.INITIAL, resolutionChanged = true, bitrateChanged = true)
        private set

    val rungIndex: Int get() = rung

    /** Highest-quality rung allowed by the thermal state (ADR-017). */
    fun thermalCapRung(): Int {
        val byThermal = when (thermal) {
            ThermalLevel.NONE, ThermalLevel.LIGHT -> 0
            ThermalLevel.MODERATE -> 1
            ThermalLevel.SEVERE -> 2
            ThermalLevel.CRITICAL, ThermalLevel.EMERGENCY, ThermalLevel.SHUTDOWN -> 3
        }
        val bySaver = if (powerSave) 2 else 0
        return min(config.ladder.lastIndex, max(max(byThermal, bySaver), firstRungWithin(userPixelCap)))
    }

    /** Applies a thermal / battery-saver change. Steps down immediately if above the new cap; never steps up here. */
    fun onThermal(level: ThermalLevel, isPowerSave: Boolean, nowMs: Long): AbrDecision {
        thermal = level
        powerSave = isPowerSave
        val cap = thermalCapRung()
        if (rung < cap) {
            moveToRung(cap)
            healthySinceMs = nowMs
            congestedSinceMs = null
            current = decision(AbrReason.THERMAL_CAP, resolutionChanged = true, bitrateChanged = true)
        }
        return current
    }

    fun onSample(s: LinkSample): AbrDecision {
        s.rttMs?.let { rtt -> baseRttMs = baseRttMs?.let { min(it, rtt) } ?: rtt }
        val congested = isCongested(s)
        var reason = AbrReason.HOLD
        var resChanged = false
        var brChanged = false
        if (congested) {
            healthySinceMs = null
            if (congestedSinceMs == null) congestedSinceMs = s.nowMs
            if (s.nowMs - lastDecreaseMs >= config.decreaseIntervalMs) {
                val next = clampBitrate((bitrate * config.decreaseFactor).roundToInt(), rung)
                if (next != bitrate) {
                    bitrate = next
                    brChanged = true
                    reason = AbrReason.CONGESTION_DECREASE
                }
                lastDecreaseMs = s.nowMs
            }
            val sustained = s.nowMs - (congestedSinceMs ?: s.nowMs) >= config.stepDownAfterMs
            if (sustained && rung < config.ladder.lastIndex) {
                moveToRung(rung + 1)
                congestedSinceMs = s.nowMs
                resChanged = true
                brChanged = true
                reason = AbrReason.STEP_DOWN
            }
        } else {
            congestedSinceMs = null
            if (healthySinceMs == null) healthySinceMs = s.nowMs
            if (s.nowMs - lastIncreaseMs >= config.increaseIntervalMs && s.nowMs - lastDecreaseMs >= config.increaseIntervalMs) {
                val next = clampBitrate((bitrate * config.increaseFactor).roundToInt().coerceAtLeast(bitrate + 1), rung)
                if (next != bitrate) {
                    bitrate = next
                    brChanged = true
                    reason = AbrReason.HEALTHY_INCREASE
                }
                lastIncreaseMs = s.nowMs
            }
            val healthyFor = s.nowMs - (healthySinceMs ?: s.nowMs)
            val nearCeiling = bitrate >= rungCeiling(rung) * 0.9
            if (healthyFor >= config.stepUpAfterMs && nearCeiling && rung > thermalCapRung()) {
                moveToRung(rung - 1)
                healthySinceMs = s.nowMs
                resChanged = true
                brChanged = true
                reason = AbrReason.STEP_UP
            }
        }
        current = decision(reason, resChanged, brChanged)
        return current
    }

    internal fun isCongested(s: LinkSample): Boolean {
        if (s.droppedFramesDelta > 0) return true
        if (s.sendQueueDelayMs > config.queueLatencyBudgetMs) return true
        if (s.receiverQueueDepth > 3) return true
        val base = baseRttMs
        val rtt = s.rttMs
        if (base != null && rtt != null) {
            val threshold = max(base * config.rttInflationFactor, base + config.rttInflationMarginMs)
            if (rtt > threshold) return true
        }
        return false
    }

    private fun moveToRung(target: Int) {
        val oldPixels = rungGeometry(rung).let { it.first.toLong() * it.second * rungFps(rung) }
        rung = target.coerceIn(0, config.ladder.lastIndex)
        val newPixels = rungGeometry(rung).let { it.first.toLong() * it.second * rungFps(rung) }
        // Keep bits-per-pixel roughly constant across the step.
        val scaled = if (oldPixels > 0) (bitrate.toDouble() * newPixels / oldPixels).roundToInt() else bitrate
        bitrate = clampBitrate(scaled, rung)
    }

    private fun firstRungWithin(cap: Long): Int {
        val idx = config.ladder.indexOfFirst { it.maxPixels <= cap }
        return if (idx < 0) config.ladder.lastIndex else idx
    }

    private fun rungFps(index: Int) = min(config.ladder[index].fps, maxFps).coerceAtLeast(1)

    /** Aspect-preserving even geometry for a rung, never upscaling the display or exceeding codec max sizes. */
    internal fun rungGeometry(index: Int): Pair<Int, Int> {
        val budget = min(config.ladder[index].maxPixels, userPixelCap)
        val area = displayWidth.toLong() * displayHeight
        var scale = if (area > budget) sqrt(budget.toDouble() / area) else 1.0
        if (maxWidth > 0) scale = min(scale, maxWidth.toDouble() / displayWidth)
        if (maxHeight > 0) scale = min(scale, maxHeight.toDouble() / displayHeight)
        val w = ((displayWidth * scale).toInt() and 1.inv()).coerceAtLeast(16)
        val h = ((displayHeight * scale).toInt() and 1.inv()).coerceAtLeast(16)
        return w to h
    }

    internal fun rungCeiling(index: Int): Int {
        val (w, h) = rungGeometry(index)
        val bps = w.toDouble() * h * rungFps(index) * config.bitsPerPixel
        return bps.roundToInt().coerceIn(config.minBitrateBps, config.maxBitrateBps)
    }

    private fun clampBitrate(bps: Int, rungIdx: Int): Int = bps.coerceIn(config.minBitrateBps, rungCeiling(rungIdx))

    private fun decision(reason: AbrReason, resolutionChanged: Boolean, bitrateChanged: Boolean): AbrDecision {
        val (w, h) = rungGeometry(rung)
        val density = max(1, (displayDensityDpi * (w.toDouble() / displayWidth)).roundToInt())
        return AbrDecision(rung, w, h, density, rungFps(rung), bitrate, reason, resolutionChanged, bitrateChanged)
    }

    private companion object {
        /** "Long ago" sentinel that cannot overflow when subtracted from a realistic clock value. */
        const val NEVER: Long = Long.MIN_VALUE / 4
    }
}
