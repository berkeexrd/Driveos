package com.driveos.core.projection.abr

import com.driveos.core.model.ProjectionTransport
import kotlin.math.max

/** Glass-to-glass stage. Order = pipeline order. */
enum class LatencyStage { RENDER, ENCODE, TRANSPORT, DECODE, DISPLAY }

/**
 * Inputs to the latency budget model. Measured values are optional; missing ones fall back to the documented
 * baseline pipeline estimates and are flagged as estimated.
 *
 * @property captureToArrivalMs local arrival time − capture pts converted to the local clock (clock-synced via
 *   PING/PONG). Covers encode + sender queue + transport.
 * @property sourceEncodeMs source-reported mean encode latency (CONTROL/SOURCE_STATS).
 * @property decodeMs measured receiver decode latency (queue input → output buffer available).
 */
data class LatencyInputs(
    val transport: ProjectionTransport,
    val sourceFps: Int,
    val receiverRefreshHz: Float,
    val captureToArrivalMs: Double? = null,
    val sourceEncodeMs: Double? = null,
    val rttMs: Double? = null,
    val decodeMs: Double? = null,
)

data class LatencyComponent(val stage: LatencyStage, val ms: Double, val measured: Boolean)

data class LatencyEstimate(
    val components: List<LatencyComponent>,
    val targetMs: Double,
) {
    val totalMs: Double get() = components.sumOf { it.ms }
    val withinTarget: Boolean get() = totalMs <= targetMs
    val dominant: LatencyStage get() = components.maxBy { it.ms }.stage
    val measuredShare: Double get() = components.filter { it.measured }.sumOf { it.ms } / totalMs.coerceAtLeast(1e-9)
    fun ms(stage: LatencyStage): Double = components.first { it.stage == stage }.ms
}

/**
 * Pure glass-to-glass latency model toward the < 80 ms target (spec). Used by the receiver stats overlay.
 *
 * - RENDER: up to one UI frame into the virtual-display surface = 1000 / sourceFps (always estimated).
 * - ENCODE: source-reported, else 8 ms (single-frame HW encode, FEASIBILITY §6 midpoint).
 * - TRANSPORT: clock-synced (captureToArrival − encode) when available, else RTT/2, else per-transport default
 *   (USB 2 ms, ADB 3 ms, Wi-Fi 10 ms, Wi-Fi Direct 8 ms).
 * - DECODE: measured, else 12 ms.
 * - DISPLAY: 1.5 refresh intervals (half a vsync average wait + one scan-out) on the receiver.
 */
object LatencyBudgetModel {
    const val TARGET_MS: Double = 80.0
    const val DEFAULT_ENCODE_MS: Double = 8.0
    const val DEFAULT_DECODE_MS: Double = 12.0

    fun defaultTransportMs(t: ProjectionTransport): Double = when (t) {
        ProjectionTransport.USB_AOA -> 2.0
        ProjectionTransport.ADB_SOCKET -> 3.0
        ProjectionTransport.TCP_WIFI -> 10.0
        ProjectionTransport.WIFI_DIRECT -> 8.0
    }

    fun estimate(i: LatencyInputs, targetMs: Double = TARGET_MS): LatencyEstimate {
        val render = 1000.0 / i.sourceFps.coerceAtLeast(1)
        val encode = i.sourceEncodeMs?.takeIf { it >= 0 }
        val encodeMs = encode ?: DEFAULT_ENCODE_MS
        val transport: LatencyComponent = when {
            i.captureToArrivalMs != null && i.captureToArrivalMs >= 0 ->
                LatencyComponent(LatencyStage.TRANSPORT, max(0.0, i.captureToArrivalMs - encodeMs), true)
            i.rttMs != null && i.rttMs >= 0 -> LatencyComponent(LatencyStage.TRANSPORT, i.rttMs / 2.0, true)
            else -> LatencyComponent(LatencyStage.TRANSPORT, defaultTransportMs(i.transport), false)
        }
        val decode = i.decodeMs?.takeIf { it >= 0 }
        val refresh = if (i.receiverRefreshHz > 1f) i.receiverRefreshHz.toDouble() else 60.0
        val display = 1.5 * 1000.0 / refresh
        return LatencyEstimate(
            components = listOf(
                LatencyComponent(LatencyStage.RENDER, render, false),
                LatencyComponent(LatencyStage.ENCODE, encodeMs, encode != null),
                transport,
                LatencyComponent(LatencyStage.DECODE, decode ?: DEFAULT_DECODE_MS, decode != null),
                LatencyComponent(LatencyStage.DISPLAY, display, false),
            ),
            targetMs = targetMs,
        )
    }
}
