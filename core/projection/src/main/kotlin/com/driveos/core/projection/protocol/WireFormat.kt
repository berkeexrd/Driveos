package com.driveos.core.projection.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * DriveOS projection wire protocol v1.
 *
 * Every message is one frame: a fixed 24-byte big-endian header followed by `payloadLength` bytes.
 *
 * | Offset | Size | Field |
 * |---|---|---|
 * | 0 | 2 | magic `0x44 0x4F` ("DO") |
 * | 2 | 1 | protocol version (`1`) |
 * | 3 | 1 | [MessageType] code |
 * | 4 | 1 | flags ([FrameFlags]) |
 * | 5 | 3 | reserved, must be 0 in v1 (non-zero = corruption) |
 * | 8 | 4 | sequence number (u32, per type, wraps) |
 * | 12 | 8 | timestamp µs (sender monotonic clock) |
 * | 20 | 4 | payload length (u32, ≤ [WireFormat.MAX_PAYLOAD_BYTES]) |
 */
object WireFormat {
    const val MAGIC_0: Byte = 0x44
    const val MAGIC_1: Byte = 0x4F
    const val VERSION: Int = 1
    const val HEADER_SIZE: Int = 24

    /** 4 MiB guard: one 1080p IDR at 20 Mbit/s is ~300 KiB; anything near 4 MiB is corruption or abuse. */
    const val MAX_PAYLOAD_BYTES: Int = 4 * 1024 * 1024
}

/** Message type codes (header byte 3). Unknown codes with a valid header are skipped (forward compatible). */
enum class MessageType(val code: Int) {
    CODEC_CONFIG(0x01),
    VIDEO_FRAME(0x02),
    TOUCH(0x10),
    KEY(0x11),
    ROTARY(0x12),
    CONTROL(0x20),
    PING(0x21),
    PONG(0x22),
    DISPLAY_CONFIG(0x30),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun fromCode(code: Int): MessageType? = byCode[code]
    }
}

/** Header flag bits (header byte 4). */
object FrameFlags {
    const val KEYFRAME: Int = 0x01
    const val CODEC_CONFIG: Int = 0x02
    const val END_OF_STREAM: Int = 0x04
    const val DISCONTINUITY: Int = 0x08
    const val KNOWN_MASK: Int = KEYFRAME or CODEC_CONFIG or END_OF_STREAM or DISCONTINUITY
}

/** Raised for any malformed input. The connection must be closed: framing cannot be resynchronized. */
class ProtocolException(message: String) : IOException(message)

/** Decoded header. [typeCode] is kept raw so unknown types can be skipped. */
data class FrameHeader(
    val version: Int,
    val typeCode: Int,
    val flags: Int,
    val sequence: Long,
    val timestampUs: Long,
    val payloadLength: Int,
) {
    val type: MessageType? get() = MessageType.fromCode(typeCode)
}

/** One wire frame. [payload] is owned by the frame (never mutated after construction). */
class Frame(
    val type: MessageType,
    val flags: Int,
    val sequence: Long,
    val timestampUs: Long,
    val payload: ByteArray,
) {
    init {
        require(payload.size <= WireFormat.MAX_PAYLOAD_BYTES) { "payload too large: ${payload.size}" }
        require(sequence in 0..0xFFFF_FFFFL) { "sequence must be u32: $sequence" }
        require(flags in 0..0xFF) { "flags must be u8: $flags" }
    }

    val isKeyframe: Boolean get() = flags and FrameFlags.KEYFRAME != 0

    override fun equals(other: Any?): Boolean =
        other is Frame && type == other.type && flags == other.flags && sequence == other.sequence &&
            timestampUs == other.timestampUs && payload.contentEquals(other.payload)

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + flags
        result = 31 * result + sequence.hashCode()
        result = 31 * result + timestampUs.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    override fun toString(): String =
        "Frame(type=$type, flags=0x${flags.toString(16)}, seq=$sequence, ts=$timestampUs, len=${payload.size})"
}

/** Stateless frame encoder/decoder helpers. */
object FrameCodec {

    fun encodeHeader(frame: Frame, into: ByteArray = ByteArray(WireFormat.HEADER_SIZE)): ByteArray {
        val buf = ByteBuffer.wrap(into).order(ByteOrder.BIG_ENDIAN)
        buf.put(WireFormat.MAGIC_0)
        buf.put(WireFormat.MAGIC_1)
        buf.put(WireFormat.VERSION.toByte())
        buf.put(frame.type.code.toByte())
        buf.put(frame.flags.toByte())
        buf.put(0); buf.put(0); buf.put(0)
        buf.putInt(frame.sequence.toInt())
        buf.putLong(frame.timestampUs)
        buf.putInt(frame.payload.size)
        return into
    }

    /** Header + payload as one array (used by tests and small control messages). */
    fun encode(frame: Frame): ByteArray {
        val out = ByteArray(WireFormat.HEADER_SIZE + frame.payload.size)
        encodeHeader(frame, out)
        System.arraycopy(frame.payload, 0, out, WireFormat.HEADER_SIZE, frame.payload.size)
        return out
    }

    /** Writes the frame (header then payload) without an intermediate copy of the payload. Caller flushes. */
    fun write(frame: Frame, out: OutputStream, headerScratch: ByteArray = ByteArray(WireFormat.HEADER_SIZE)) {
        out.write(encodeHeader(frame, headerScratch))
        if (frame.payload.isNotEmpty()) out.write(frame.payload)
    }

    /**
     * Parses and validates a 24-byte header.
     * @throws ProtocolException on bad magic, unsupported version, non-zero reserved bytes, unknown flag bits or
     *   oversize payload.
     */
    fun decodeHeader(bytes: ByteArray, offset: Int = 0, maxPayload: Int = WireFormat.MAX_PAYLOAD_BYTES): FrameHeader {
        require(bytes.size - offset >= WireFormat.HEADER_SIZE) { "need ${WireFormat.HEADER_SIZE} header bytes" }
        val buf = ByteBuffer.wrap(bytes, offset, WireFormat.HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        val m0 = buf.get()
        val m1 = buf.get()
        if (m0 != WireFormat.MAGIC_0 || m1 != WireFormat.MAGIC_1) {
            throw ProtocolException("bad magic 0x%02x%02x".format(m0, m1))
        }
        val version = buf.get().toInt() and 0xFF
        if (version != WireFormat.VERSION) throw ProtocolException("unsupported protocol version $version")
        val type = buf.get().toInt() and 0xFF
        val flags = buf.get().toInt() and 0xFF
        if (flags and FrameFlags.KNOWN_MASK.inv() != 0) {
            throw ProtocolException("unknown flag bits 0x${flags.toString(16)}")
        }
        val r0 = buf.get().toInt()
        val r1 = buf.get().toInt()
        val r2 = buf.get().toInt()
        if (r0 or r1 or r2 != 0) throw ProtocolException("reserved bytes must be zero")
        val seq = buf.int.toLong() and 0xFFFF_FFFFL
        val ts = buf.long
        val lenRaw = buf.int.toLong() and 0xFFFF_FFFFL
        if (lenRaw > maxPayload) throw ProtocolException("payload length $lenRaw exceeds limit $maxPayload")
        return FrameHeader(version, type, flags, seq, ts, lenRaw.toInt())
    }
}

/**
 * Incremental, push-style frame parser for transports that deliver arbitrary chunks (partial headers,
 * several frames per read, payloads split across reads).
 *
 * Frames with an unknown type code but a valid header are skipped (counted in [skippedUnknown]).
 * After a [ProtocolException] the reader is poisoned: framing is lost and the link must be closed.
 */
class FrameReader(private val maxPayload: Int = WireFormat.MAX_PAYLOAD_BYTES) {
    private val headerBuf = ByteArray(WireFormat.HEADER_SIZE)
    private var headerFill = 0
    private var header: FrameHeader? = null
    private var payload: ByteArray? = null
    private var payloadFill = 0
    private var poisoned: ProtocolException? = null

    var skippedUnknown: Long = 0
        private set

    /** True when no partial frame is buffered. */
    val isIdle: Boolean get() = headerFill == 0 && header == null

    /** Feeds bytes; returns all frames completed by this chunk, in order. */
    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): List<Frame> {
        poisoned?.let { throw it }
        val out = ArrayList<Frame>(2)
        var pos = offset
        val end = offset + length
        try {
            while (pos < end) {
                val h = header
                if (h == null) {
                    val n = minOf(WireFormat.HEADER_SIZE - headerFill, end - pos)
                    System.arraycopy(data, pos, headerBuf, headerFill, n)
                    headerFill += n
                    pos += n
                    if (headerFill == WireFormat.HEADER_SIZE) {
                        val parsed = FrameCodec.decodeHeader(headerBuf, 0, maxPayload)
                        header = parsed
                        payload = ByteArray(parsed.payloadLength)
                        payloadFill = 0
                        headerFill = 0
                        if (parsed.payloadLength == 0) complete(out)
                    }
                } else {
                    val p = payload!!
                    val n = minOf(p.size - payloadFill, end - pos)
                    System.arraycopy(data, pos, p, payloadFill, n)
                    payloadFill += n
                    pos += n
                    if (payloadFill == p.size) complete(out)
                }
            }
        } catch (e: ProtocolException) {
            poisoned = e
            throw e
        }
        return out
    }

    private fun complete(out: MutableList<Frame>) {
        val h = header!!
        val p = payload!!
        header = null
        payload = null
        payloadFill = 0
        val type = h.type
        if (type == null) {
            skippedUnknown++
            return
        }
        out += Frame(type, h.flags, h.sequence, h.timestampUs, p)
    }
}

/**
 * Blocking frame reader over an [InputStream] (sockets, AOA bulk streams). Unknown types are skipped.
 * @throws EOFException on a clean end of stream at a frame boundary or mid-frame (truncated).
 */
class StreamFrameReader(
    private val input: InputStream,
    private val maxPayload: Int = WireFormat.MAX_PAYLOAD_BYTES,
) {
    private val headerBuf = ByteArray(WireFormat.HEADER_SIZE)

    var skippedUnknown: Long = 0
        private set

    fun read(): Frame {
        while (true) {
            readFully(headerBuf, WireFormat.HEADER_SIZE, atBoundary = true)
            val h = FrameCodec.decodeHeader(headerBuf, 0, maxPayload)
            val payload = ByteArray(h.payloadLength)
            readFully(payload, payload.size, atBoundary = false)
            val type = h.type
            if (type == null) {
                skippedUnknown++
                continue
            }
            return Frame(type, h.flags, h.sequence, h.timestampUs, payload)
        }
    }

    private fun readFully(b: ByteArray, len: Int, atBoundary: Boolean) {
        var done = 0
        while (done < len) {
            val n = input.read(b, done, len - done)
            if (n < 0) throw EOFException(if (done == 0 && atBoundary) "end of stream" else "truncated frame")
            done += n
        }
    }
}
