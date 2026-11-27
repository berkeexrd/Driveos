package com.driveos.core.projection

import com.driveos.core.model.KeyAction
import com.driveos.core.model.ProjectionInputEvent
import com.driveos.core.model.ProjectionRole
import com.driveos.core.model.TouchAction
import com.driveos.core.model.VideoCodec
import com.driveos.core.projection.protocol.ByeReason
import com.driveos.core.projection.protocol.Capabilities
import com.driveos.core.projection.protocol.Feedback
import com.driveos.core.projection.protocol.Frame
import com.driveos.core.projection.protocol.FrameCodec
import com.driveos.core.projection.protocol.FrameFlags
import com.driveos.core.projection.protocol.FrameReader
import com.driveos.core.projection.protocol.IdrReason
import com.driveos.core.projection.protocol.InputKind
import com.driveos.core.projection.protocol.MessageCodec
import com.driveos.core.projection.protocol.MessageType
import com.driveos.core.projection.protocol.ProjectionMessage
import com.driveos.core.projection.protocol.ProtocolException
import com.driveos.core.projection.protocol.SourceStats
import com.driveos.core.projection.protocol.StreamConfig
import com.driveos.core.projection.protocol.StreamFrameReader
import com.driveos.core.projection.protocol.WireFormat
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import org.junit.Assert.assertThrows
import org.junit.Test

class WireFormatTest {

    @Test
    fun roundTripAllMessageTypes() {
        val messages = listOf<ProjectionMessage>(
            ProjectionMessage.Hello(
                Capabilities(
                    role = ProjectionRole.SOURCE,
                    codecs = setOf(VideoCodec.H264, VideoCodec.HEVC),
                    inputKinds = setOf(InputKind.TOUCH, InputKind.KEY, InputKind.ROTARY),
                    lowLatency = true,
                    maxWidth = 1920,
                    maxHeight = 1080,
                    displayWidthPx = 1280,
                    displayHeightPx = 720,
                    densityDpi = 160,
                    maxFps = 60,
                    deviceName = "DriveOS Phone Türkçe",
                ),
            ),
            ProjectionMessage.StreamConfigMsg(
                StreamConfig(VideoCodec.HEVC, 1280, 720, 60, 8_000_000, 160, 2),
            ),
            ProjectionMessage.FeedbackMsg(
                Feedback(500, 30, 29, 1, 250_000, 7_500, 1),
            ),
            ProjectionMessage.SourceStatsMsg(
                SourceStats(6_200, 1_800, 6_500_000, 60, 1),
            ),
            ProjectionMessage.RequestIdr(IdrReason.FRAME_DROPPED),
            ProjectionMessage.Bye(ByeReason.USER_STOPPED, "driver stopped"),
            ProjectionMessage.CodecConfig(VideoCodec.H264, byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1F)),
            ProjectionMessage.VideoFrame(123_456L, true, byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte())),
            ProjectionMessage.VideoFrame(140_122L, false, byteArrayOf(0, 0, 0, 1, 0x41, 0x9A.toByte())),
            ProjectionMessage.Input(ProjectionInputEvent.Touch(TouchAction.DOWN, 2, 0.5f, 0.25f, 42_000L)),
            ProjectionMessage.Input(ProjectionInputEvent.Key(85, KeyAction.UP, 0x10, 42_100L)),
            ProjectionMessage.Input(ProjectionInputEvent.Rotary(-3, 42_200L)),
            ProjectionMessage.Ping(999_001L),
            ProjectionMessage.Pong(999_001L, 1_000_050L, 1_000_070L),
            ProjectionMessage.DisplayConfig(1920, 720, 240),
        )

        messages.forEachIndexed { idx, msg ->
            val frame = MessageCodec.toFrame(msg, sequence = idx.toLong(), timestampUs = 10_000L + idx)
            val wire = FrameCodec.encode(frame)
            val reader = FrameReader()
            val decodedFrames = reader.feed(wire)
            assertThat(decodedFrames).hasSize(1)
            assertThat(reader.isIdle).isTrue()
            val decoded = MessageCodec.fromFrame(decodedFrames.first())
            if (msg is ProjectionMessage.Input && msg.event is ProjectionInputEvent.Touch) {
                val outTouch = (decoded as ProjectionMessage.Input).event as ProjectionInputEvent.Touch
                val inTouch = msg.event
                assertThat(outTouch.action).isEqualTo(inTouch.action)
                assertThat(outTouch.pointerId).isEqualTo(inTouch.pointerId)
                assertThat(outTouch.xNorm).isWithin(1f / 65535f).of(inTouch.xNorm)
                assertThat(outTouch.yNorm).isWithin(1f / 65535f).of(inTouch.yNorm)
                assertThat(outTouch.timestampMs).isEqualTo(inTouch.timestampMs)
            } else {
                assertThat(decoded).isEqualTo(msg)
            }
        }
    }

    @Test
    fun partialByteByByteReadsAndCoalescedChunks() {
        val f1 = Frame(MessageType.PING, 0, 1L, 100L, ByteArray(8) { it.toByte() })
        val f2 = Frame(MessageType.VIDEO_FRAME, FrameFlags.KEYFRAME, 2L, 200L, ByteArray(137) { (it * 3).toByte() })
        val f3 = Frame(MessageType.ROTARY, 0, 3L, 300L, byteArrayOf(0x00, 0x05))
        val stream = ByteArrayOutputStream().apply {
            FrameCodec.write(f1, this)
            FrameCodec.write(f2, this)
            FrameCodec.write(f3, this)
        }.toByteArray()

        // Feed 1 byte at a time
        val byteReader = FrameReader()
        val parsed = mutableListOf<Frame>()
        for (b in stream) {
            parsed += byteReader.feed(byteArrayOf(b))
        }
        assertThat(parsed).containsExactly(f1, f2, f3).inOrder()
        assertThat(byteReader.isIdle).isTrue()

        // Feed all coalesced in a single chunk
        val chunkReader = FrameReader()
        assertThat(chunkReader.feed(stream)).containsExactly(f1, f2, f3).inOrder()
    }

    @Test
    fun skipsUnknownMessageTypesForwardCompatibly() {
        val known = FrameCodec.encode(Frame(MessageType.PING, 0, 7L, 50L, ByteArray(8)))
        val unknown = known.copyOf().also { it[3] = 0x7F } // unknown message type code 0x7F
        val combined = unknown + known

        val reader = FrameReader()
        val frames = reader.feed(combined)
        assertThat(frames).hasSize(1)
        assertThat(frames.first().type).isEqualTo(MessageType.PING)
        assertThat(reader.skippedUnknown).isEqualTo(1L)
    }

    @Test
    fun rejectsCorruptHeadersAndOversizePayloadsAndPoisonsReader() {
        val valid = FrameCodec.encode(Frame(MessageType.PING, 0, 0L, 0L, ByteArray(8)))

        // Bad magic
        val badMagic = valid.copyOf().also { it[0] = 0x00 }
        assertThrows(ProtocolException::class.java) { FrameCodec.decodeHeader(badMagic) }

        // Unsupported version
        val badVersion = valid.copyOf().also { it[2] = 99 }
        assertThrows(ProtocolException::class.java) { FrameCodec.decodeHeader(badVersion) }

        // Unknown flags
        val badFlags = valid.copyOf().also { it[4] = 0x80.toByte() }
        assertThrows(ProtocolException::class.java) { FrameCodec.decodeHeader(badFlags) }

        // Non-zero reserved byte
        val badReserved = valid.copyOf().also { it[6] = 1 }
        assertThrows(ProtocolException::class.java) { FrameCodec.decodeHeader(badReserved) }

        // Oversize payload (> maxPayload)
        val oversize = valid.copyOf().also {
            it[20] = 0x01; it[21] = 0x00; it[22] = 0x00; it[23] = 0x00 // 16 MiB
        }
        val reader = FrameReader(maxPayload = WireFormat.MAX_PAYLOAD_BYTES)
        assertThrows(ProtocolException::class.java) { reader.feed(oversize) }
        // Poisoned: subsequent valid bytes must still throw
        assertThrows(ProtocolException::class.java) { reader.feed(valid) }
    }

    @Test
    fun streamFrameReaderHandlesEofAndTruncation() {
        val frame = Frame(MessageType.VIDEO_FRAME, FrameFlags.KEYFRAME, 10L, 5000L, ByteArray(32) { 7 })
        val encoded = FrameCodec.encode(frame)

        // Clean read followed by EOF at boundary
        val reader = StreamFrameReader(ByteArrayInputStream(encoded))
        assertThat(reader.read()).isEqualTo(frame)
        assertThrows(EOFException::class.java) { reader.read() }

        // Truncated payload mid-frame
        val truncated = encoded.copyOf(WireFormat.HEADER_SIZE + 10)
        val truncReader = StreamFrameReader(ByteArrayInputStream(truncated))
        val ex = assertThrows(EOFException::class.java) { truncReader.read() }
        assertThat(ex.message).contains("truncated")
    }
}
