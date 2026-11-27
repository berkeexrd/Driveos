package com.driveos.core.projection.codec

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface
import com.driveos.core.projection.protocol.StreamConfig
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Pure builder for low-latency surface-input encoder [MediaFormat]s (ADR-013 / ADR-014).
 * Kept separate so format keys and API guards can be verified in unit tests.
 */
object VideoEncoderFormatFactory {
    /** 100 ms static-frame repeat cap (microseconds) so idle screens emit near-zero frames. */
    const val STATIC_REPEAT_US: Long = 100_000L

    fun create(
        config: StreamConfig,
        candidate: CodecCandidate?,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): MediaFormat = MediaFormat.createVideoFormat(config.codec.mimeType, config.width, config.height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateBps)
        setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, config.iFrameIntervalSec.coerceAtLeast(1))
        setInteger(
            MediaFormat.KEY_BITRATE_MODE,
            if (candidate?.supportsCbr == true) {
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
            } else {
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            },
        )
        // Realtime priority (0) & operating rate hint so encoder clocks stay up.
        setInteger(MediaFormat.KEY_PRIORITY, 0)
        setInteger(MediaFormat.KEY_OPERATING_RATE, config.fps)
        // Single-frame latency hint (API 26+).
        setInteger(MediaFormat.KEY_LATENCY, 1)
        // Static-screen frame skip: only repeat after 100 ms if UI stops drawing.
        setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, STATIC_REPEAT_US)

        if (sdkInt >= 29) {
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, config.fps.toFloat())
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        if (sdkInt >= 30 && candidate?.supportsLowLatency != false) {
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
    }
}

/**
 * Hardware-first `MediaCodec` surface encoder for Mode B projection (H.264 / HEVC Annex-B output).
 *
 * Call [start] to obtain the input [Surface] to attach to a `VirtualDisplay`; encoded codec config
 * (SPS/PPS/VPS) and access units are delivered on the dedicated drain thread via [Listener].
 */
class VideoEncoder(
    val config: StreamConfig,
    private val listener: Listener,
    private val candidatesProvider: () -> List<CodecCandidate> = CodecSelector::deviceCandidates,
    private val clockUs: () -> Long = { System.nanoTime() / 1_000L },
) : Closeable {

    interface Listener {
        /** Annex-B SPS/PPS (+VPS for HEVC) configuration NALs. */
        fun onCodecConfig(data: ByteArray)

        /** One encoded access unit in Annex-B byte-stream format. */
        fun onEncodedFrame(data: ByteArray, ptsUs: Long, isKeyframe: Boolean, encodeLatencyUs: Long)

        fun onError(error: Throwable)
    }

    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var drainThread: Thread? = null
    private val released = AtomicBoolean(false)
    private val commandLock = Any()

    /** Count of expected frame intervals where the producer remained idle (static screen). */
    val skippedStaticFrames = AtomicLong(0L)

    /** Latest hardware codec candidate actually selected (null before [start]). */
    @Volatile
    var selectedCandidate: CodecCandidate? = null
        private set

    /**
     * Configures and starts the encoder and returns its zero-copy input [Surface].
     * @throws IllegalStateException if codec creation/configuration fails.
     */
    fun start(): Surface {
        val candidate = CodecSelector.select(
            candidates = candidatesProvider(),
            mime = config.codec.mimeType,
            encoder = true,
            width = config.width,
            height = config.height,
        )
        selectedCandidate = candidate
        val mediaCodec = if (candidate != null) {
            MediaCodec.createByCodecName(candidate.name)
        } else {
            MediaCodec.createEncoderByType(config.codec.mimeType)
        }
        val format = VideoEncoderFormatFactory.create(config, candidate)
        try {
            mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (firstFailure: Exception) {
            // Some OEM encoders reject optional low-latency or CBR hints; retry with minimal baseline format.
            Log.w(TAG, "Primary encoder configure failed (${firstFailure.message}); retrying baseline format")
            val fallback = MediaFormat.createVideoFormat(config.codec.mimeType, config.width, config.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, config.iFrameIntervalSec.coerceAtLeast(1))
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, VideoEncoderFormatFactory.STATIC_REPEAT_US)
            }
            mediaCodec.reset()
            mediaCodec.configure(fallback, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        val surface = mediaCodec.createInputSurface()
        mediaCodec.start()
        codec = mediaCodec
        inputSurface = surface
        drainThread = thread(name = "driveos-proj-enc", isDaemon = true, priority = Thread.MAX_PRIORITY) {
            drainLoop(mediaCodec)
        }
        return surface
    }

    /** Dynamically updates encoder target bitrate without reconfiguring (`PARAMETER_KEY_VIDEO_BITRATE`). */
    fun updateBitrate(bitrateBps: Int) {
        synchronized(commandLock) {
            val c = codec ?: return
            if (released.get()) return
            runCatching {
                val params = Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrateBps.coerceAtLeast(100_000))
                }
                c.setParameters(params)
            }.onFailure { Log.w(TAG, "updateBitrate failed: ${it.message}") }
        }
    }

    /** Requests an immediate IDR keyframe (`PARAMETER_KEY_REQUEST_SYNC_FRAME`). */
    fun requestSyncFrame() {
        synchronized(commandLock) {
            val c = codec ?: return
            if (released.get()) return
            runCatching {
                val params = Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                }
                c.setParameters(params)
            }.onFailure { Log.w(TAG, "requestSyncFrame failed: ${it.message}") }
        }
    }

    private fun drainLoop(mediaCodec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val framePeriodUs = 1_000_000L / config.fps.coerceAtLeast(1)
        var lastFrameOutUs = clockUs()
        try {
            while (!released.get()) {
                val index = mediaCodec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        val now = clockUs()
                        if (now - lastFrameOutUs >= framePeriodUs * 2) {
                            // Producer drew nothing -> encoder stayed idle (static-frame skip).
                            skippedStaticFrames.incrementAndGet()
                            lastFrameOutUs = now
                        }
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // Extract csd-0/csd-1 if codec delivered them via output format rather than BUFFER_FLAG_CODEC_CONFIG.
                        val fmt = mediaCodec.outputFormat
                        extractCsdAnnexB(fmt)?.let { listener.onCodecConfig(it) }
                    }
                    index >= 0 -> {
                        val nowUs = clockUs()
                        val buf = mediaCodec.getOutputBuffer(index)
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val data = ByteArray(info.size)
                            buf.get(data)
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (isConfig) {
                                listener.onCodecConfig(data)
                            } else {
                                val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                                val ptsUs = if (info.presentationTimeUs > 0L) info.presentationTimeUs else nowUs
                                // Surface PTS on Android is System.nanoTime()/1000; clamp to a sane single-frame range.
                                val rawLatency = nowUs - ptsUs
                                val encodeLatencyUs = if (rawLatency in 0L..500_000L) rawLatency else DEFAULT_ENCODE_US
                                lastFrameOutUs = nowUs
                                listener.onEncodedFrame(data, ptsUs, isKey, encodeLatencyUs)
                            }
                        }
                        mediaCodec.releaseOutputBuffer(index, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        } catch (t: Throwable) {
            if (!released.get()) {
                Log.e(TAG, "Encoder drain error", t)
                listener.onError(t)
            }
        }
    }

    override fun close() {
        if (!released.compareAndSet(false, true)) return
        synchronized(commandLock) {
            runCatching { codec?.signalEndOfInputStream() }
        }
        runCatching { drainThread?.join(500) }
        synchronized(commandLock) {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { inputSurface?.release() }
            codec = null
            inputSurface = null
        }
    }

    companion object {
        private const val TAG = "DriveOsVideoEncoder"
        private const val DEQUEUE_TIMEOUT_US = 15_000L
        private const val DEFAULT_ENCODE_US = 8_000L

        /** Concatenates csd-0 / csd-1 / csd-2 buffers when present in outputFormat. */
        internal fun extractCsdAnnexB(format: MediaFormat): ByteArray? {
            val parts = listOf("csd-0", "csd-1", "csd-2").mapNotNull { key ->
                format.getByteBuffer(key)?.let { bb ->
                    val dup = bb.duplicate()
                    val arr = ByteArray(dup.remaining())
                    dup.get(arr)
                    arr
                }
            }
            if (parts.isEmpty()) return null
            val total = parts.sumOf { it.size }
            val out = ByteArray(total)
            var offset = 0
            for (part in parts) {
                System.arraycopy(part, 0, out, offset, part.size)
                offset += part.size
            }
            return out
        }
    }
}
