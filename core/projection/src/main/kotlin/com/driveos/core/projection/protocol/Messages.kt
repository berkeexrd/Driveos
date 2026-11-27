package com.driveos.core.projection.protocol

import com.driveos.core.model.KeyAction
import com.driveos.core.model.ProjectionInputEvent
import com.driveos.core.model.ProjectionRole
import com.driveos.core.model.TouchAction
import com.driveos.core.model.VideoCodec
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/** Input kinds a sink can produce / a source can consume (HELLO bitmask). */
enum class InputKind(val bit: Int) { TOUCH(0x01), KEY(0x02), ROTARY(0x04) }

/**
 * Capabilities exchanged in HELLO by both peers.
 *
 * @property codecs codecs with a usable *hardware* encoder (source) / decoder (sink).
 * @property maxWidth/maxHeight largest supported coded size (encoder or decoder caps).
 * @property displayWidthPx/displayHeightPx/densityDpi the sink's projection surface; the source sizes its private
 *   virtual display from these so the adaptive layout engine sees the head unit's dp geometry (ADR-005 T5).
 *   A source sends its own screen metrics here (informational).
 * @property lowLatency decoder (sink) / encoder (source) advertises `FEATURE_LowLatency`.
 */
data class Capabilities(
    val role: ProjectionRole,
    val maxProtocolVersion: Int = WireFormat.VERSION,
    val codecs: Set<VideoCodec>,
    val inputKinds: Set<InputKind>,
    val lowLatency: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val displayWidthPx: Int,
    val displayHeightPx: Int,
    val densityDpi: Int,
    val maxFps: Int,
    val deviceName: String,
) {
    init {
        require(maxWidth in 0..0xFFFF && maxHeight in 0..0xFFFF) { "max size must be u16" }
        require(displayWidthPx in 0..0xFFFF && displayHeightPx in 0..0xFFFF) { "display size must be u16" }
        require(densityDpi in 0..0xFFFF) { "densityDpi must be u16" }
        require(maxFps in 0..0xFF) { "maxFps must be u8" }
    }
}

/** Negotiated stream parameters (CONTROL/STREAM_CONFIG), sent by the source; may change mid-session (ABR). */
data class StreamConfig(
    val codec: VideoCodec,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateBps: Int,
    val densityDpi: Int,
    val iFrameIntervalSec: Int,
)

/** Receiver feedback, sent every ~500 ms (drives ABR on the source). */
data class Feedback(
    val windowMs: Int,
    val framesReceived: Long,
    val framesRendered: Long,
    val framesDropped: Long,
    val bytesReceived: Long,
    val meanDecodeLatencyUs: Long,
    val decoderQueueDepth: Int,
)

/** Source-side telemetry, sent every ~1 s (receiver overlay + latency model). */
data class SourceStats(
    val encodeLatencyUs: Long,
    val sendQueueDelayUs: Long,
    val bitrateBps: Int,
    val fps: Int,
    val rungIndex: Int,
)

/** Reasons for [ProjectionMessage.RequestIdr]. */
enum class IdrReason(val code: Int) {
    DECODER_START(1), FRAME_DROPPED(2), SURFACE_CHANGED(3), CORRUPTION(4), OTHER(0);

    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: OTHER
    }
}

/** Reasons for [ProjectionMessage.Bye]. */
enum class ByeReason(val code: Int) {
    USER_STOPPED(1), PROTOCOL_ERROR(2), INCOMPATIBLE(3), TIMEOUT(4), SHUTDOWN(5), OTHER(0);

    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: OTHER
    }
}

/** Typed protocol messages. [MessageCodec] maps them to/from [Frame]s. */
sealed interface ProjectionMessage {
    data class Hello(val capabilities: Capabilities) : ProjectionMessage
    data class StreamConfigMsg(val config: StreamConfig) : ProjectionMessage
    data class FeedbackMsg(val feedback: Feedback) : ProjectionMessage
    data class SourceStatsMsg(val stats: SourceStats) : ProjectionMessage
    data class RequestIdr(val reason: IdrReason) : ProjectionMessage
    data class Bye(val reason: ByeReason, val detail: String = "") : ProjectionMessage

    /** SPS/PPS (+VPS for HEVC) in Annex-B form. */
    class CodecConfig(val codec: VideoCodec, val data: ByteArray) : ProjectionMessage {
        override fun equals(other: Any?) = other is CodecConfig && codec == other.codec && data.contentEquals(other.data)
        override fun hashCode() = 31 * codec.hashCode() + data.contentHashCode()
    }

    /** One access unit (Annex-B NAL units). [ptsUs] = capture time on the source's monotonic clock. */
    class VideoFrame(val ptsUs: Long, val keyframe: Boolean, val data: ByteArray) : ProjectionMessage {
        override fun equals(other: Any?) =
            other is VideoFrame && ptsUs == other.ptsUs && keyframe == other.keyframe && data.contentEquals(other.data)
        override fun hashCode() = (ptsUs.hashCode() * 31 + keyframe.hashCode()) * 31 + data.contentHashCode()
    }

    data class Input(val event: ProjectionInputEvent) : ProjectionMessage

    /** NTP-style probe: [t0] = sender's send time (µs, sender clock). */
    data class Ping(val t0: Long) : ProjectionMessage

    /** [t1] = responder receive time, [t2] = responder send time (responder clock, µs). */
    data class Pong(val t0: Long, val t1: Long, val t2: Long) : ProjectionMessage

    /** Sink surface geometry changed at runtime (resize/rotation of the receiver view). */
    data class DisplayConfig(val widthPx: Int, val heightPx: Int, val densityDpi: Int) : ProjectionMessage
}

/** CONTROL payload sub-types (first payload byte of a CONTROL frame). */
internal object ControlKind {
    const val HELLO = 0x01
    const val STREAM_CONFIG = 0x02
    const val FEEDBACK = 0x03
    const val REQUEST_IDR = 0x04
    const val BYE = 0x05
    const val SOURCE_STATS = 0x06
}

/**
 * Message <-> frame codec using big-endian binary payload layouts.
 * Touch coordinates travel as u16 `0..65535` of the video rect (ADR-015) and map to the model's `0..1` floats.
 */
object MessageCodec {
    private const val MAX_NAME_BYTES = 64
    private const val COORD_MAX = 65535f

    /** Wraps [message] in a frame; [sequence] and [timestampUs] are supplied by the connection. */
    fun toFrame(message: ProjectionMessage, sequence: Long, timestampUs: Long): Frame = when (message) {
        is ProjectionMessage.Hello -> control(ControlKind.HELLO, sequence, timestampUs) { putHello(message.capabilities) }
        is ProjectionMessage.StreamConfigMsg -> control(ControlKind.STREAM_CONFIG, sequence, timestampUs) {
            val c = message.config
            put(codecCode(c.codec).toByte())
            putU16(c.width); putU16(c.height)
            put(c.fps.coerceIn(0, 255).toByte())
            putInt(c.bitrateBps)
            putU16(c.densityDpi)
            put(c.iFrameIntervalSec.coerceIn(0, 255).toByte())
        }
        is ProjectionMessage.FeedbackMsg -> control(ControlKind.FEEDBACK, sequence, timestampUs) {
            val f = message.feedback
            putU16(f.windowMs.coerceIn(0, 0xFFFF))
            putU32(f.framesReceived); putU32(f.framesRendered); putU32(f.framesDropped)
            putU32(f.bytesReceived); putU32(f.meanDecodeLatencyUs)
            putU16(f.decoderQueueDepth.coerceIn(0, 0xFFFF))
        }
        is ProjectionMessage.RequestIdr -> control(ControlKind.REQUEST_IDR, sequence, timestampUs) {
            put(message.reason.code.toByte())
        }
        is ProjectionMessage.SourceStatsMsg -> control(ControlKind.SOURCE_STATS, sequence, timestampUs) {
            val s = message.stats
            putU32(s.encodeLatencyUs); putU32(s.sendQueueDelayUs)
            putInt(s.bitrateBps)
            put(s.fps.coerceIn(0, 255).toByte())
            put(s.rungIndex.coerceIn(0, 255).toByte())
        }
        is ProjectionMessage.Bye -> control(ControlKind.BYE, sequence, timestampUs) {
            put(message.reason.code.toByte())
            putString(message.detail, 200)
        }
        is ProjectionMessage.CodecConfig -> {
            val p = ByteArray(1 + message.data.size)
            p[0] = codecCode(message.codec).toByte()
            System.arraycopy(message.data, 0, p, 1, message.data.size)
            Frame(MessageType.CODEC_CONFIG, FrameFlags.CODEC_CONFIG, sequence, timestampUs, p)
        }
        is ProjectionMessage.VideoFrame -> Frame(
            MessageType.VIDEO_FRAME,
            if (message.keyframe) FrameFlags.KEYFRAME else 0,
            sequence,
            message.ptsUs,
            message.data,
        )
        is ProjectionMessage.Input -> inputFrame(message.event, sequence, timestampUs)
        is ProjectionMessage.Ping -> payload(MessageType.PING, sequence, timestampUs, 8) { putLong(message.t0) }
        is ProjectionMessage.Pong -> payload(MessageType.PONG, sequence, timestampUs, 24) {
            putLong(message.t0); putLong(message.t1); putLong(message.t2)
        }
        is ProjectionMessage.DisplayConfig -> payload(MessageType.DISPLAY_CONFIG, sequence, timestampUs, 6) {
            putU16(message.widthPx); putU16(message.heightPx); putU16(message.densityDpi)
        }
    }

    /**
     * Parses a frame. Unknown CONTROL kinds return null (forward compatible: ignore).
     * @throws ProtocolException on truncated/invalid payloads.
     */
    fun fromFrame(frame: Frame): ProjectionMessage? = try {
        val b = ByteBuffer.wrap(frame.payload).order(ByteOrder.BIG_ENDIAN)
        when (frame.type) {
            MessageType.CODEC_CONFIG -> {
                val codec = codecFromCode(b.get().toInt() and 0xFF)
                ProjectionMessage.CodecConfig(codec, frame.payload.copyOfRange(1, frame.payload.size))
            }
            MessageType.VIDEO_FRAME -> ProjectionMessage.VideoFrame(frame.timestampUs, frame.isKeyframe, frame.payload)
            MessageType.TOUCH -> {
                val action = TouchAction.entries.getOrNull(b.get().toInt() and 0xFF)
                    ?: throw ProtocolException("bad touch action")
                val pointerId = b.get().toInt() and 0xFF
                val x = b.u16() / COORD_MAX
                val y = b.u16() / COORD_MAX
                ProjectionMessage.Input(
                    ProjectionInputEvent.Touch(action, pointerId, x, y, frame.timestampUs / 1000),
                )
            }
            MessageType.KEY -> {
                val keyCode = b.u16()
                val action = KeyAction.entries.getOrNull(b.get().toInt() and 0xFF)
                    ?: throw ProtocolException("bad key action")
                val meta = b.int
                ProjectionMessage.Input(ProjectionInputEvent.Key(keyCode, action, meta, frame.timestampUs / 1000))
            }
            MessageType.ROTARY -> ProjectionMessage.Input(
                ProjectionInputEvent.Rotary(b.short.toInt(), frame.timestampUs / 1000),
            )
            MessageType.PING -> ProjectionMessage.Ping(b.long)
            MessageType.PONG -> ProjectionMessage.Pong(b.long, b.long, b.long)
            MessageType.DISPLAY_CONFIG -> ProjectionMessage.DisplayConfig(b.u16(), b.u16(), b.u16())
            MessageType.CONTROL -> parseControl(b)
        }
    } catch (e: BufferUnderflowException) {
        throw ProtocolException("truncated ${frame.type} payload (${frame.payload.size} bytes)")
    }

    private fun parseControl(b: ByteBuffer): ProjectionMessage? {
        return when (b.get().toInt() and 0xFF) {
            ControlKind.HELLO -> ProjectionMessage.Hello(b.getHello())
            ControlKind.STREAM_CONFIG -> ProjectionMessage.StreamConfigMsg(
                StreamConfig(
                    codec = codecFromCode(b.get().toInt() and 0xFF),
                    width = b.u16(),
                    height = b.u16(),
                    fps = b.get().toInt() and 0xFF,
                    bitrateBps = b.int,
                    densityDpi = b.u16(),
                    iFrameIntervalSec = b.get().toInt() and 0xFF,
                ),
            )
            ControlKind.FEEDBACK -> ProjectionMessage.FeedbackMsg(
                Feedback(
                    windowMs = b.u16(),
                    framesReceived = b.u32(),
                    framesRendered = b.u32(),
                    framesDropped = b.u32(),
                    bytesReceived = b.u32(),
                    meanDecodeLatencyUs = b.u32(),
                    decoderQueueDepth = b.u16(),
                ),
            )
            ControlKind.REQUEST_IDR -> ProjectionMessage.RequestIdr(IdrReason.fromCode(b.get().toInt() and 0xFF))
            ControlKind.SOURCE_STATS -> ProjectionMessage.SourceStatsMsg(
                SourceStats(
                    encodeLatencyUs = b.u32(),
                    sendQueueDelayUs = b.u32(),
                    bitrateBps = b.int,
                    fps = b.get().toInt() and 0xFF,
                    rungIndex = b.get().toInt() and 0xFF,
                ),
            )
            ControlKind.BYE -> ProjectionMessage.Bye(ByeReason.fromCode(b.get().toInt() and 0xFF), b.getString(200))
            else -> null
        }
    }

    private fun inputFrame(event: ProjectionInputEvent, sequence: Long, timestampUs: Long): Frame {
        val ts = if (event.timestampMs > 0) event.timestampMs * 1000 else timestampUs
        return when (event) {
            is ProjectionInputEvent.Touch -> payload(MessageType.TOUCH, sequence, ts, 6) {
                put(event.action.ordinal.toByte())
                put(event.pointerId.coerceIn(0, 255).toByte())
                putU16(normToU16(event.xNorm))
                putU16(normToU16(event.yNorm))
            }
            is ProjectionInputEvent.Key -> payload(MessageType.KEY, sequence, ts, 7) {
                putU16(event.keyCode.coerceIn(0, 0xFFFF))
                put(event.action.ordinal.toByte())
                putInt(event.metaState)
            }
            is ProjectionInputEvent.Rotary -> payload(MessageType.ROTARY, sequence, ts, 2) {
                putShort(event.delta.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
    }

    internal fun normToU16(v: Float): Int = (v.coerceIn(0f, 1f) * COORD_MAX + 0.5f).toInt().coerceIn(0, 65535)

    fun codecCode(codec: VideoCodec): Int = when (codec) {
        VideoCodec.H264 -> 1
        VideoCodec.HEVC -> 2
    }

    private fun codecFromCode(code: Int): VideoCodec = when (code) {
        1 -> VideoCodec.H264
        2 -> VideoCodec.HEVC
        else -> throw ProtocolException("unknown codec $code")
    }

    private fun codecMask(codecs: Set<VideoCodec>): Int =
        (if (VideoCodec.H264 in codecs) 0x01 else 0) or (if (VideoCodec.HEVC in codecs) 0x02 else 0)

    private fun codecsFromMask(mask: Int): Set<VideoCodec> = buildSet {
        if (mask and 0x01 != 0) add(VideoCodec.H264)
        if (mask and 0x02 != 0) add(VideoCodec.HEVC)
    }

    private fun ByteBuffer.putHello(c: Capabilities) {
        put(if (c.role == ProjectionRole.SOURCE) 1 else 2)
        put(c.maxProtocolVersion.toByte())
        put(codecMask(c.codecs).toByte())
        put(c.inputKinds.fold(0) { acc, k -> acc or k.bit }.toByte())
        put(if (c.lowLatency) 1 else 0)
        putU16(c.maxWidth); putU16(c.maxHeight)
        putU16(c.displayWidthPx); putU16(c.displayHeightPx)
        putU16(c.densityDpi)
        put(c.maxFps.toByte())
        putString(c.deviceName, MAX_NAME_BYTES)
    }

    private fun ByteBuffer.getHello(): Capabilities {
        val role = when (get().toInt()) {
            1 -> ProjectionRole.SOURCE
            2 -> ProjectionRole.SINK
            else -> throw ProtocolException("bad role")
        }
        val maxVersion = get().toInt() and 0xFF
        val codecs = codecsFromMask(get().toInt() and 0xFF)
        val inputMask = get().toInt() and 0xFF
        val lowLatency = get().toInt() and 0x01 != 0
        return Capabilities(
            role = role,
            maxProtocolVersion = maxVersion,
            codecs = codecs,
            inputKinds = InputKind.entries.filter { inputMask and it.bit != 0 }.toSet(),
            lowLatency = lowLatency,
            maxWidth = u16(), maxHeight = u16(),
            displayWidthPx = u16(), displayHeightPx = u16(),
            densityDpi = u16(),
            maxFps = get().toInt() and 0xFF,
            deviceName = getString(MAX_NAME_BYTES),
        )
    }

    private inline fun control(kind: Int, seq: Long, ts: Long, block: ByteBuffer.() -> Unit): Frame {
        val buf = ByteBuffer.allocate(512).order(ByteOrder.BIG_ENDIAN)
        buf.put(kind.toByte())
        buf.block()
        return Frame(MessageType.CONTROL, 0, seq, ts, buf.array().copyOf(buf.position()))
    }

    private inline fun payload(type: MessageType, seq: Long, ts: Long, size: Int, block: ByteBuffer.() -> Unit): Frame {
        val buf = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
        buf.block()
        return Frame(type, 0, seq, ts, buf.array())
    }

    private fun ByteBuffer.putU16(v: Int) { putShort((v and 0xFFFF).toShort()) }
    private fun ByteBuffer.putU32(v: Long) { putInt(v.coerceIn(0, 0xFFFF_FFFFL).toInt()) }
    private fun ByteBuffer.u16(): Int = short.toInt() and 0xFFFF
    private fun ByteBuffer.u32(): Long = int.toLong() and 0xFFFF_FFFFL

    private fun ByteBuffer.putString(s: String, maxBytes: Int) {
        var bytes = s.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > maxBytes) {
            // Truncate on a code-point boundary.
            var cut = maxBytes
            while (cut > 0 && (bytes[cut].toInt() and 0xC0) == 0x80) cut--
            bytes = bytes.copyOf(cut)
        }
        putU16(bytes.size)
        put(bytes)
    }

    private fun ByteBuffer.getString(maxBytes: Int): String {
        val len = u16()
        if (len > maxBytes) throw ProtocolException("string too long: $len")
        val bytes = ByteArray(len)
        get(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }
}
