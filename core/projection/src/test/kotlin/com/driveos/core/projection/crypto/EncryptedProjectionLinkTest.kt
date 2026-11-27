package com.driveos.core.projection.crypto

import com.driveos.core.model.ProjectionTransport
import com.driveos.core.projection.protocol.Frame
import com.driveos.core.projection.protocol.FrameCodec
import com.driveos.core.projection.protocol.FrameFlags
import com.driveos.core.projection.protocol.MessageType
import com.driveos.core.projection.protocol.StreamFrameReader
import com.driveos.core.projection.transport.StreamProjectionLink
import com.google.common.truth.Truth.assertThat
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test

class EncryptedProjectionLinkTest {

    @Test
    fun generatePinProducesValidSixDigitPinsAndHkdfEnforcesKeySeparation() {
        val pin = PairingPinCrypto.generatePin(SecureRandom())
        assertThat(pin).hasLength(6)
        assertThat(PairingPinCrypto.isValidPin(pin)).isTrue()
        assertThat(PairingPinCrypto.isValidPin("12345")).isFalse()
        assertThat(PairingPinCrypto.isValidPin("12a456")).isFalse()

        val salt = ByteArray(32) { (it * 7 + 3).toByte() }
        val initKeys = PairingPinCrypto.deriveSessionKeys(pin, salt, isInitiator = true)
        val respKeys = PairingPinCrypto.deriveSessionKeys(pin, salt, isInitiator = false)

        assertThat(initKeys.txKey).hasLength(32)
        assertThat(initKeys.rxKey).hasLength(32)
        assertThat(initKeys.txNonceSalt).hasLength(4)
        assertThat(initKeys.rxNonceSalt).hasLength(4)

        // Directional separation: TX != RX
        assertThat(initKeys.txKey).isNotEqualTo(initKeys.rxKey)
        assertThat(initKeys.txNonceSalt).isNotEqualTo(initKeys.rxNonceSalt)

        // Symmetry: Initiator TX == Responder RX, and Initiator RX == Responder TX
        assertThat(initKeys.txKey).isEqualTo(respKeys.rxKey)
        assertThat(initKeys.rxKey).isEqualTo(respKeys.txKey)
        assertThat(initKeys.txNonceSalt).isEqualTo(respKeys.rxNonceSalt)
        assertThat(initKeys.rxNonceSalt).isEqualTo(respKeys.txNonceSalt)

        // Different PIN derives completely different keys
        val otherKeys = PairingPinCrypto.deriveSessionKeys("000001".takeIf { it != pin } ?: "000002", salt, true)
        assertThat(otherKeys.txKey).isNotEqualTo(initKeys.txKey)
    }

    @Test
    fun roundTripEncryptedWireFormatFramesOverPipedStreams() = runBlocking {
        val (rawInit, rawResp) = createPipedLinks()
        val pin = "482913"
        val initLink = EncryptedProjectionLink(rawInit, pin = pin, isInitiator = true)
        val respLink = EncryptedProjectionLink(rawResp, pin = pin, isInitiator = false)

        try {
            val h1 = async(Dispatchers.IO) { initLink.performHandshake() }
            val h2 = async(Dispatchers.IO) { respLink.performHandshake() }
            h1.await()
            h2.await()

            val videoPayload = ByteArray(100_000) { ((it * 31) and 0xFF).toByte() } // spans multiple 64 KiB GCM chunks
            val frame1 = Frame(MessageType.VIDEO_FRAME, FrameFlags.KEYFRAME, 1L, 123_456L, videoPayload)
            val frame2 = Frame(MessageType.CONTROL, 0, 2L, 200_000L, "hello-driveos".toByteArray())
            val replyFrame = Frame(MessageType.TOUCH, 0, 7L, 300_000L, byteArrayOf(1, 2, 3, 4, 5))

            val writer = async(Dispatchers.IO) {
                FrameCodec.write(frame1, initLink.output)
                FrameCodec.write(frame2, initLink.output)
                initLink.output.flush()
            }
            val reader = async(Dispatchers.IO) {
                val frameReader = StreamFrameReader(respLink.input)
                val r1 = frameReader.read()
                val r2 = frameReader.read()
                r1 to r2
            }
            writer.await()
            val (r1, r2) = reader.await()
            assertThat(r1).isEqualTo(frame1)
            assertThat(r2).isEqualTo(frame2)

            // Reverse direction (responder -> initiator)
            val replyWrite = async(Dispatchers.IO) {
                FrameCodec.write(replyFrame, respLink.output)
                respLink.output.flush()
            }
            val replyRead = async(Dispatchers.IO) {
                StreamFrameReader(initLink.input).read()
            }
            replyWrite.await()
            assertThat(replyRead.await()).isEqualTo(replyFrame)
        } finally {
            initLink.close()
            respLink.close()
        }
    }

    @Test
    fun wrongPinRejectedImmediatelyDuringHandshake() = runBlocking {
        val (rawInit, rawResp) = createPipedLinks()
        val initLink = EncryptedProjectionLink(rawInit, pin = "482913", isInitiator = true)
        val respLink = EncryptedProjectionLink(rawResp, pin = "999999", isInitiator = false)

        try {
            val r1 = async(Dispatchers.IO) { runCatching { initLink.performHandshake() } }
            val r2 = async(Dispatchers.IO) { runCatching { respLink.performHandshake() } }
            val err1 = r1.await().exceptionOrNull()
            val err2 = r2.await().exceptionOrNull()

            assertThat(err1).isInstanceOf(SecurityException::class.java)
            assertThat(err1?.message).contains("Pairing PIN mismatch")
            assertThat(err2).isInstanceOf(SecurityException::class.java)
            assertThat(err2?.message).contains("Pairing PIN mismatch")
        } finally {
            initLink.close()
            respLink.close()
        }
    }

    @Test
    fun tamperedCiphertextThrowsAeadBadTagException() = runBlocking {
        val pin = "654321"
        val mitmError = runWithWireMutation(pin, listOf("frame-A".toByteArray())) { wire ->
            val mutated = wire.copyOf()
            val idx = EncryptedProjectionLink.RECORD_HEADER_LEN + 1
            mutated[idx] = (mutated[idx].toInt() xor 0x80).toByte()
            mutated
        }
        assertThat(mitmError).isInstanceOf(AEADBadTagException::class.java)
    }

    @Test
    fun replayedOrReorderedRecordsAreRejected() = runBlocking {
        val pin = "112233"

        // Case 1: Replay record 0 a second time (counter 0, then counter 0 again)
        val replayErr = runWithWireMutation(pin, listOf("first".toByteArray(), "second".toByteArray())) { wire ->
            val buf = ByteBuffer.wrap(wire).order(ByteOrder.BIG_ENDIAN)
            val firstCipherLen = buf.int
            val firstRecordTotal = EncryptedProjectionLink.RECORD_HEADER_LEN + firstCipherLen
            val firstRecord = wire.copyOfRange(0, firstRecordTotal)
            firstRecord + firstRecord
        }
        assertThat(replayErr).isInstanceOf(SecurityException::class.java)
        assertThat(replayErr?.message).contains("Replay or out-of-order")

        // Case 2: Swap record 0 and record 1 (counter 1 arrives before counter 0)
        val reorderErr = runWithWireMutation(pin, listOf("first".toByteArray(), "second".toByteArray())) { wire ->
            val buf = ByteBuffer.wrap(wire).order(ByteOrder.BIG_ENDIAN)
            val firstCipherLen = buf.int
            val firstRecordTotal = EncryptedProjectionLink.RECORD_HEADER_LEN + firstCipherLen
            val firstRecord = wire.copyOfRange(0, firstRecordTotal)
            val secondRecord = wire.copyOfRange(firstRecordTotal, wire.size)
            secondRecord + firstRecord
        }
        assertThat(reorderErr).isInstanceOf(SecurityException::class.java)
        assertThat(reorderErr?.message).contains("Replay or out-of-order")
    }

    /** Runs a genuine handshake, captures initiator ciphertext records, applies [mutate], and feeds to responder. */
    private suspend fun runWithWireMutation(
        pin: String,
        messages: List<ByteArray>,
        mutate: (ByteArray) -> ByteArray,
    ): Throwable? {
        val initToMitmOut = PipedOutputStream()
        val mitmFromInitIn = PipedInputStream(initToMitmOut, 256 * 1024)
        val mitmToRespOut = PipedOutputStream()
        val respFromMitmIn = PipedInputStream(mitmToRespOut, 256 * 1024)

        val respToInitOut = PipedOutputStream()
        val initFromRespIn = PipedInputStream(respToInitOut, 256 * 1024)

        val initLink = EncryptedProjectionLink(
            StreamProjectionLink(ProjectionTransport.TCP_WIFI, initFromRespIn, initToMitmOut, "init"),
            pin = pin,
            isInitiator = true,
        )
        val respLink = EncryptedProjectionLink(
            StreamProjectionLink(ProjectionTransport.TCP_WIFI, respFromMitmIn, respToInitOut, "resp"),
            pin = pin,
            isInitiator = false,
        )

        return try {
            // Forward the 54-byte initiator handshake verbatim so both sides share real session keys.
            val forwardHandshake = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async {
                val hs = ByteArray(EncryptedProjectionLink.HANDSHAKE_FRAME_LEN)
                var read = 0
                while (read < hs.size) {
                    val n = mitmFromInitIn.read(hs, read, hs.size - read)
                    if (n < 0) break
                    read += n
                }
                mitmToRespOut.write(hs)
                mitmToRespOut.flush()
            }

            val h1 = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { initLink.performHandshake() }
            val h2 = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { respLink.performHandshake() }
            forwardHandshake.await()
            h1.await()
            h2.await()

            // Write encrypted records from initiator, capture raw wire bytes, mutate, and forward to responder.
            for (m in messages) {
                initLink.output.write(m)
            }
            initLink.output.flush()
            initToMitmOut.close()

            val captured = mitmFromInitIn.readBytes()
            val mutated = mutate(captured)
            mitmToRespOut.write(mutated)
            mitmToRespOut.flush()
            mitmToRespOut.close()

            runCatching {
                val buf = ByteArray(4096)
                while (respLink.input.read(buf) >= 0) {
                    // drain until tampered/replayed record triggers exception
                }
            }.exceptionOrNull()
        } finally {
            initLink.close()
            respLink.close()
        }
    }

    private fun createPipedLinks(): Pair<StreamProjectionLink, StreamProjectionLink> {
        val aToBOut = PipedOutputStream()
        val aToBIn = PipedInputStream(aToBOut, 256 * 1024)
        val bToAOut = PipedOutputStream()
        val bToAIn = PipedInputStream(bToAOut, 256 * 1024)
        return Pair(
            StreamProjectionLink(ProjectionTransport.TCP_WIFI, bToAIn, aToBOut, "peer-responder"),
            StreamProjectionLink(ProjectionTransport.TCP_WIFI, aToBIn, bToAOut, "peer-initiator"),
        )
    }
}
