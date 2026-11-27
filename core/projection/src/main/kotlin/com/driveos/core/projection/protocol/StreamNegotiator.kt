package com.driveos.core.projection.protocol

import com.driveos.core.model.ProjectionConfig
import com.driveos.core.model.VideoCodec
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure negotiation of the stream from the user's [ProjectionConfig] and both peers' [Capabilities].
 *
 * Rules (ADR-351):
 * - Codec: [ProjectionConfig.codec] is the preference; used only if the source encoder **and** the sink decoder
 *   support it, otherwise H.264 (mandatory baseline). Fails if either side lacks H.264 and no common codec exists.
 * - Size: the sink's display aspect ratio is preserved (B1 renders the head unit's geometry). The size is scaled
 *   down to fit within the user's cap ([ProjectionConfig.width] × [ProjectionConfig.height] *pixel budget*), the
 *   encoder and decoder max sizes; even-aligned. Density scales by the same factor so the virtual display keeps
 *   the sink's **dp** geometry (layout mode never changes when resolution is reduced).
 * - FPS: min(config, sink maxFps, source maxFps). Bitrate: config value.
 */
object StreamNegotiator {

    sealed interface Result {
        data class Ok(val config: StreamConfig) : Result
        data class Incompatible(val reason: String) : Result
    }

    fun negotiate(requested: ProjectionConfig, source: Capabilities, sink: Capabilities): Result {
        val common = source.codecs intersect sink.codecs
        val codec = when {
            requested.codec in common -> requested.codec
            VideoCodec.H264 in common -> VideoCodec.H264
            common.isNotEmpty() -> common.first()
            else -> return Result.Incompatible(
                "no common codec (source=${source.codecs}, sink=${sink.codecs})",
            )
        }
        val displayW = if (sink.displayWidthPx > 0) sink.displayWidthPx else requested.width
        val displayH = if (sink.displayHeightPx > 0) sink.displayHeightPx else requested.height
        val density = if (sink.densityDpi > 0) sink.densityDpi else requested.densityDpi
        val pixelBudget = requested.width.toLong() * requested.height
        val maxW = positiveMin(source.maxWidth, sink.maxWidth)
        val maxH = positiveMin(source.maxHeight, sink.maxHeight)
        val size = fitSize(displayW, displayH, pixelBudget, maxW, maxH)
            ?: return Result.Incompatible("cannot fit ${displayW}x$displayH into codec limits ${maxW}x$maxH")
        val scale = size.first.toFloat() / displayW
        val fps = listOf(requested.fps, sink.maxFps, source.maxFps).filter { it > 0 }.minOrNull() ?: requested.fps
        return Result.Ok(
            StreamConfig(
                codec = codec,
                width = size.first,
                height = size.second,
                fps = fps,
                bitrateBps = requested.bitrateBps,
                densityDpi = max(1, (density * scale).roundToInt()),
                iFrameIntervalSec = requested.iFrameIntervalSec,
            ),
        )
    }

    /**
     * Largest even size with the aspect of [w]×[h] that fits [pixelBudget] (area) and [maxW]×[maxH]
     * (0 = unlimited), never upscaling. Null if nothing ≥ 16×16 fits.
     */
    fun fitSize(w: Int, h: Int, pixelBudget: Long, maxW: Int, maxH: Int): Pair<Int, Int>? {
        if (w <= 0 || h <= 0) return null
        var scale = 1.0
        if (pixelBudget > 0 && w.toLong() * h > pixelBudget) scale = min(scale, sqrt(pixelBudget.toDouble() / (w.toLong() * h)))
        if (maxW > 0) scale = min(scale, maxW.toDouble() / w)
        if (maxH > 0) scale = min(scale, maxH.toDouble() / h)
        val outW = even((w * scale).toInt())
        val outH = even((h * scale).toInt())
        return if (outW >= 16 && outH >= 16) outW to outH else null
    }

    private fun even(v: Int) = v and 1.inv()

    private fun positiveMin(a: Int, b: Int): Int = when {
        a <= 0 -> b
        b <= 0 -> a
        else -> min(a, b)
    }
}

/**
 * NTP-style clock offset / RTT estimator over PING/PONG (ADR-013).
 *
 * For a probe sent at local `t0`, answered with peer times `t1` (receive) and `t2` (send) and received at local
 * `t3`: `rtt = (t3 - t0) - (t2 - t1)`, `offset = ((t1 - t0) + (t2 - t3)) / 2` (= peerClock − localClock).
 * The offset of the minimum-RTT sample in a sliding window is used (least queuing error).
 */
class ClockSync(private val windowSize: Int = 16) {
    private data class Sample(val rttUs: Long, val offsetUs: Long)

    private val samples = ArrayDeque<Sample>()

    /** Last measured RTT (µs), null before the first PONG. */
    var lastRttUs: Long? = null
        private set

    /** Smoothed RTT (EWMA α = 1/8, like TCP SRTT), µs. */
    var smoothedRttUs: Long? = null
        private set

    @Synchronized
    fun onPong(t0: Long, t1: Long, t2: Long, t3: Long) {
        val rtt = (t3 - t0) - (t2 - t1)
        if (rtt < 0) return // clock went backwards or bogus peer timestamps
        val offset = ((t1 - t0) + (t2 - t3)) / 2
        samples.addLast(Sample(rtt, offset))
        while (samples.size > windowSize) samples.removeFirst()
        lastRttUs = rtt
        smoothedRttUs = smoothedRttUs?.let { it + (rtt - it) / 8 } ?: rtt
    }

    /** peerClock − localClock in µs from the best (minimum RTT) sample; null before the first sample. */
    @get:Synchronized
    val offsetUs: Long?
        get() = samples.minByOrNull { it.rttUs }?.offsetUs

    @get:Synchronized
    val minRttUs: Long?
        get() = samples.minOfOrNull { it.rttUs }

    /** Converts a peer timestamp to the local clock, or null when not synchronized yet. */
    fun peerToLocalUs(peerUs: Long): Long? = offsetUs?.let { peerUs - it }

    @Synchronized
    fun reset() {
        samples.clear()
        lastRttUs = null
        smoothedRttUs = null
    }
}
