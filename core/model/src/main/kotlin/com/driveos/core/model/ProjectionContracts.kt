package com.driveos.core.model

import android.view.Surface
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * Mode B projection contracts implemented in :core:projection.
 * Wire protocol, transports and the adaptive bitrate controller are implementation details of that module.
 */

/**
 * Phone side (SOURCE): captures the DriveOS UI (VirtualDisplay / MediaProjection) into a hardware
 * `MediaCodec` surface encoder and streams it to a sink; applies [inputEvents] from the back-channel.
 *
 * - Low latency: `KEY_LOW_LATENCY` (API 30+) / small I-frame interval, no B-frames, frame-differencing skip
 *   on static screens, adaptive bitrate/FPS/resolution driven by [stats] and [PerformanceMonitor.policy].
 * - Transports that cannot work on the device report [ProjectionSessionState.Unavailable] with a reason.
 */
interface ProjectionController {
    val state: StateFlow<ProjectionSessionState>

    val stats: StateFlow<ProjectionStats>

    /** Back-channel input received from the sink (consumers inject it into the projected UI). */
    val inputEvents: SharedFlow<ProjectionInputEvent>

    /** Transports usable on this device right now. */
    fun supportedTransports(): Set<ProjectionTransport>

    /** Codecs with a hardware encoder on this device. */
    fun supportedCodecs(): Set<VideoCodec>

    /** Starts listening/connecting and streaming. Idempotent while already started. */
    suspend fun start(config: ProjectionConfig, transport: ProjectionTransport): Result<Unit>

    suspend fun stop()
}

/**
 * Head-unit side (SINK): receives the stream, decodes with hardware `MediaCodec` into the given [Surface]
 * and sends touch/key/rotary input back.
 */
interface ProjectionReceiver {
    val state: StateFlow<ProjectionSessionState>

    val stats: StateFlow<ProjectionStats>

    /** Starts listening on [transport]; decoding begins once a surface is attached. */
    suspend fun start(transport: ProjectionTransport): Result<Unit>

    /** Attaches/replaces the decoder output surface (null detaches, e.g. surface destroyed). */
    fun attachSurface(surface: Surface?)

    /** Sends input to the source. Returns false when not streaming. */
    fun sendInput(event: ProjectionInputEvent): Boolean

    suspend fun stop()
}
