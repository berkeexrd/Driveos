package com.driveos.core.projection.codec

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import com.driveos.core.projection.protocol.StreamConfig
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Pure builder for low-latency sink decoder [MediaFormat]s (API 30+ `KEY_LOW_LATENCY`). */
object VideoDecoderFormatFactory {
    fun create(
        config: StreamConfig,
        candidate: CodecCandidate?,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): MediaFormat = MediaFormat.createVideoFormat(config.codec.mimeType, config.width, config.height).apply {
        setInteger(MediaFormat.KEY_PRIORITY, 0)
        setInteger(MediaFormat.KEY_OPERATING_RATE, maxOf(config.fps, 60))
        if (sdkInt >= 30 && candidate?.supportsLowLatency != false) {
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
    }
}

/** Snapshot of decoder health for receiver stats and source ABR feedback. */
data class DecoderMetrics(
    val framesRendered: Long,
    val framesDropped: Long,
    val meanDecodeLatencyUs: Long,
    val queueDepth: Int,
)

/**
 * Hardware-first `MediaCodec` surface decoder for Mode B sink (ADR-013).
 *
 * - Renders directly into the supplied [Surface] (`SurfaceView`) with `KEY_LOW_LATENCY` on API 30+.
 * - Drops late frames: if multiple decoded output buffers are ready simultaneously or a frame lags behind
 *   the newest submitted frame beyond [lateDropThresholdUs], older frames are released with `render = false`.
 * - Drops P-frames until the first keyframe after start/reset so the display never renders macroblock artifacts.
 */
class VideoDecoder(
    val config: StreamConfig,
    private val surface: Surface,
    private val onNeedIdr: () -> Unit = {},
    private val onError: (Throwable) -> Unit = {},
    private val candidatesProvider: () -> List<CodecCandidate> = CodecSelector::deviceCandidates,
    private val clockUs: () -> Long = { System.nanoTime() / 1_000L },
    private val lateDropThresholdUs: Long = 45_000L,
) : Closeable {

    private var codec: MediaCodec? = null
    private var drainThread: Thread? = null
    private val released = AtomicBoolean(false)
    private val inputLock = Any()

    @Volatile
    private var awaitingKeyframe = true

    @Volatile
    private var requestedInitialIdr = false

    private val enqueueTimesUs = ConcurrentHashMap<Long, Long>()
    private val inFlightCount = AtomicInteger(0)
    private val renderedCount = AtomicLong(0L)
    private val droppedCount = AtomicLong(0L)
    private val decodeLatencySumUs = AtomicLong(0L)
    private val decodeLatencySamples = AtomicLong(0L)

    @Volatile
    var selectedCandidate: CodecCandidate? = null
        private set

    fun start(initialCodecConfig: ByteArray? = null) {
        val candidate = CodecSelector.select(
            candidates = candidatesProvider(),
            mime = config.codec.mimeType,
            encoder = false,
            width = config.width,
            height = config.height,
        )
        selectedCandidate = candidate
        val mediaCodec = if (candidate != null) {
            MediaCodec.createByCodecName(candidate.name)
        } else {
            MediaCodec.createDecoderByType(config.codec.mimeType)
        }
        val format = VideoDecoderFormatFactory.create(config, candidate)
        try {
            mediaCodec.configure(format, surface, null, 0)
        } catch (firstFailure: Exception) {
            Log.w(TAG, "Primary decoder configure failed (${firstFailure.message}); retrying baseline format")
            val fallback = MediaFormat.createVideoFormat(config.codec.mimeType, config.width, config.height)
            mediaCodec.reset()
            mediaCodec.configure(fallback, surface, null, 0)
        }
        mediaCodec.start()
        codec = mediaCodec
        initialCodecConfig?.takeIf { it.isNotEmpty() }?.let { submitCodecConfig(it) }
        drainThread = thread(name = "driveos-proj-dec", isDaemon = true, priority = Thread.MAX_PRIORITY) {
            drainLoop(mediaCodec)
        }
    }

    /** Queues Annex-B SPS/PPS (+VPS) codec configuration data. */
    fun submitCodecConfig(data: ByteArray) {
        if (released.get() || data.isEmpty()) return
        synchronized(inputLock) {
            val c = codec ?: return
            val idx = runCatching { c.dequeueInputBuffer(INPUT_TIMEOUT_US) }.getOrElse { -1 }
            if (idx < 0) return
            val buf = c.getInputBuffer(idx) ?: return
            buf.clear()
            if (buf.remaining() < data.size) {
                Log.w(TAG, "Codec config (${data.size} B) exceeds input buffer (${buf.remaining()} B)")
                return
            }
            buf.put(data)
            c.queueInputBuffer(idx, 0, data.size, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
        }
    }

    /** Queues one Annex-B encoded video frame. Non-keyframes are dropped until the first IDR arrives. */
    fun submitFrame(data: ByteArray, ptsUs: Long, isKeyframe: Boolean) {
        if (released.get() || data.isEmpty()) return
        if (awaitingKeyframe) {
            if (!isKeyframe) {
                droppedCount.incrementAndGet()
                if (!requestedInitialIdr) {
                    requestedInitialIdr = true
                    onNeedIdr()
                }
                return
            }
            awaitingKeyframe = false
            requestedInitialIdr = false
        }
        synchronized(inputLock) {
            val c = codec ?: return
            if (released.get()) return
            val idx = try {
                c.dequeueInputBuffer(INPUT_TIMEOUT_US)
            } catch (e: Exception) {
                if (!released.get()) onError(e)
                return
            }
            if (idx < 0) {
                droppedCount.incrementAndGet()
                if (!isKeyframe) {
                    awaitingKeyframe = true
                    onNeedIdr()
                }
                return
            }
            val buf = c.getInputBuffer(idx) ?: return
            buf.clear()
            if (buf.remaining() < data.size) {
                droppedCount.incrementAndGet()
                awaitingKeyframe = true
                onNeedIdr()
                return
            }
            buf.put(data)
            val nowUs = clockUs()
            enqueueTimesUs[ptsUs] = nowUs
            inFlightCount.incrementAndGet()
            val flags = if (isKeyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            try {
                c.queueInputBuffer(idx, 0, data.size, ptsUs, flags)
            } catch (e: Exception) {
                enqueueTimesUs.remove(ptsUs)
                inFlightCount.decrementAndGet()
                if (!released.get()) onError(e)
            }
        }
    }

    fun metrics(): DecoderMetrics {
        val samples = decodeLatencySamples.get()
        val meanUs = if (samples > 0L) decodeLatencySumUs.get() / samples else 0L
        return DecoderMetrics(
            framesRendered = renderedCount.get(),
            framesDropped = droppedCount.get(),
            meanDecodeLatencyUs = meanUs,
            queueDepth = inFlightCount.get().coerceAtLeast(0),
        )
    }

    private fun drainLoop(mediaCodec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (!released.get()) {
                var idx = mediaCodec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)
                if (idx < 0) continue

                // Coalesce any already-ready decoded frames: drop older ones, render only the newest frame.
                var pendingIdx = idx
                var pendingPts = info.presentationTimeUs
                while (!released.get()) {
                    val nextInfo = MediaCodec.BufferInfo()
                    val nextIdx = mediaCodec.dequeueOutputBuffer(nextInfo, 0L)
                    if (nextIdx >= 0) {
                        mediaCodec.releaseOutputBuffer(pendingIdx, false)
                        recordOutputFinished(pendingPts, rendered = false)
                        pendingIdx = nextIdx
                        pendingPts = nextInfo.presentationTimeUs
                    } else {
                        break
                    }
                }

                val enqueuedAt = enqueueTimesUs[pendingPts]
                val nowUs = clockUs()
                val decodeAgeUs = if (enqueuedAt != null) (nowUs - enqueuedAt).coerceAtLeast(0L) else 0L
                val tooLate = inFlightCount.get() > 2 && decodeAgeUs > lateDropThresholdUs
                mediaCodec.releaseOutputBuffer(pendingIdx, !tooLate)
                recordOutputFinished(pendingPts, rendered = !tooLate)
            }
        } catch (t: Throwable) {
            if (!released.get()) {
                Log.e(TAG, "Decoder drain error", t)
                onError(t)
            }
        }
    }

    private fun recordOutputFinished(ptsUs: Long, rendered: Boolean) {
        val nowUs = clockUs()
        val enqueuedAt = enqueueTimesUs.remove(ptsUs)
        inFlightCount.updateAndGet { (it - 1).coerceAtLeast(0) }
        if (enqueuedAt != null) {
            val lat = (nowUs - enqueuedAt).coerceIn(0L, 500_000L)
            decodeLatencySumUs.addAndGet(lat)
            decodeLatencySamples.incrementAndGet()
        }
        if (rendered) renderedCount.incrementAndGet() else droppedCount.incrementAndGet()
    }

    override fun close() {
        if (!released.compareAndSet(false, true)) return
        runCatching { drainThread?.join(500) }
        synchronized(inputLock) {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            codec = null
            enqueueTimesUs.clear()
            inFlightCount.set(0)
        }
    }

    companion object {
        private const val TAG = "DriveOsVideoDecoder"
        private const val INPUT_TIMEOUT_US = 10_000L
        private const val OUTPUT_TIMEOUT_US = 15_000L
    }
}
