package com.driveos.core.projection.crypto

import com.driveos.core.model.ProjectionTransport
import com.driveos.core.projection.transport.ProjectionLink
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Java/Android cryptographic primitives for Mode B authenticated link encryption (AES-256-GCM + 6-digit PIN).
 *
 * Uses only JCA primitives present on every Android API 26–35 and standard JVM (`HmacSHA256`, `AES/GCM/NoPadding`,
 * `SecureRandom`, `MessageDigest.isEqual`) — zero external crypto dependencies.
 */
object PairingPinCrypto {
    private const val HMAC_ALG = "HmacSHA256"
    private const val HASH_LEN = 32
    internal const val AES_KEY_LEN = 32
    internal const val NONCE_SALT_LEN = 4
    internal const val NONCE_LEN = 12
    internal const val GCM_TAG_BITS = 128
    internal const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
    internal const val HANDSHAKE_SALT_LEN = 16
    internal val HANDSHAKE_DOMAIN = "DriveOS-PSK-v1".toByteArray(Charsets.UTF_8)

    private val INFO_C2S_KEY = "DriveOS-c2s-key-v1".toByteArray(Charsets.UTF_8)
    private val INFO_S2C_KEY = "DriveOS-s2c-key-v1".toByteArray(Charsets.UTF_8)
    private val INFO_C2S_SALT = "DriveOS-c2s-nonce-salt-v1".toByteArray(Charsets.UTF_8)
    private val INFO_S2C_SALT = "DriveOS-s2c-nonce-salt-v1".toByteArray(Charsets.UTF_8)

    /** Generates a cryptographically random 6-digit pairing PIN (`"000000"`..`"999999"`). */
    fun generatePin(random: SecureRandom = SecureRandom()): String =
        "%06d".format(random.nextInt(1_000_000))

    /** Returns true when [pin] is a well-formed 6-digit numeric pairing PIN. */
    fun isValidPin(pin: String): Boolean = pin.length == 6 && pin.all { it in '0'..'9' }

    /** RFC 5869 HKDF-Extract using HMAC-SHA256. */
    fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(HASH_LEN) else salt
        return hmacSha256(key = effectiveSalt, data = ikm)
    }

    /** RFC 5869 HKDF-Expand using HMAC-SHA256. */
    fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(255 * HASH_LEN)) { "Invalid HKDF length: $length" }
        val blocks = (length + HASH_LEN - 1) / HASH_LEN
        val okm = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        for (counter in 1..blocks) {
            val mac = Mac.getInstance(HMAC_ALG)
            mac.init(SecretKeySpec(prk, HMAC_ALG))
            if (t.isNotEmpty()) mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val copyLen = minOf(HASH_LEN, length - offset)
            System.arraycopy(t, 0, okm, offset, copyLen)
            offset += copyLen
        }
        return okm
    }

    /**
     * Derives distinct directional AES-256 keys (`txKey` != `rxKey`) and 32-bit GCM nonce salts
     * from `(pin, salt)` such that initiator TX matches responder RX and vice versa.
     */
    fun deriveSessionKeys(pin: String, salt: ByteArray, isInitiator: Boolean): SessionKeys {
        require(pin.isNotEmpty()) { "Pairing PIN must not be empty" }
        require(salt.size >= HANDSHAKE_SALT_LEN) { "Salt must be at least $HANDSHAKE_SALT_LEN bytes" }

        val ikm = ("DriveOS-PSK-v1:$pin").toByteArray(Charsets.UTF_8)
        val prk = hkdfExtract(salt = salt, ikm = ikm)
        val c2sKey = hkdfExpand(prk, INFO_C2S_KEY, AES_KEY_LEN)
        val s2cKey = hkdfExpand(prk, INFO_S2C_KEY, AES_KEY_LEN)
        val c2sSalt = hkdfExpand(prk, INFO_C2S_SALT, NONCE_SALT_LEN)
        val s2cSalt = hkdfExpand(prk, INFO_S2C_SALT, NONCE_SALT_LEN)

        return if (isInitiator) {
            SessionKeys(txKey = c2sKey, rxKey = s2cKey, txNonceSalt = c2sSalt, rxNonceSalt = s2cSalt)
        } else {
            SessionKeys(txKey = s2cKey, rxKey = c2sKey, txNonceSalt = s2cSalt, rxNonceSalt = c2sSalt)
        }
    }

    /** Computes the handshake authentication tag: `HMAC-SHA256(key = pin, msg = "DriveOS-PSK-v1" || salt || role)`. */
    fun computeHandshakeTag(pin: String, salt: ByteArray, roleByte: Byte): ByteArray {
        val mac = Mac.getInstance(HMAC_ALG)
        mac.init(SecretKeySpec(pin.toByteArray(Charsets.UTF_8), HMAC_ALG))
        mac.update(HANDSHAKE_DOMAIN)
        mac.update(salt)
        mac.update(roleByte)
        return mac.doFinal()
    }

    internal fun buildGcmNonce(nonceSalt4: ByteArray, counter64: Long): ByteArray {
        require(nonceSalt4.size == NONCE_SALT_LEN) { "Nonce salt must be $NONCE_SALT_LEN bytes" }
        val nonce = ByteArray(NONCE_LEN)
        System.arraycopy(nonceSalt4, 0, nonce, 0, NONCE_SALT_LEN)
        ByteBuffer.wrap(nonce, NONCE_SALT_LEN, 8).order(ByteOrder.BIG_ENDIAN).putLong(counter64)
        return nonce
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_ALG)
        mac.init(SecretKeySpec(key, HMAC_ALG))
        return mac.doFinal(data)
    }

    /** Directional AES-256-GCM session key material. */
    class SessionKeys(
        val txKey: ByteArray,
        val rxKey: ByteArray,
        val txNonceSalt: ByteArray,
        val rxNonceSalt: ByteArray,
    )
}

/**
 * Authenticated AES-256-GCM wrapper over any [ProjectionLink].
 *
 * 1. Handshake: each peer sends `magic(4) || ver(1) || role(1) || salt(16) || hmacTag(32)` (54 bytes),
 *    authenticating the shared 6-digit PIN immediately and throwing `SecurityException("Pairing PIN mismatch")`
 *    before any projection traffic flows.
 * 2. Record framing: every stream write is encrypted into length-prefixed AES-256-GCM records:
 *    `[cipherLen:4][counter64:8][ciphertext || gcmTag(16)]` with deterministic 96-bit nonce `salt4 || counter64`
 *    and strictly monotonic sequence verification to block replay/reordering attacks.
 */
class EncryptedProjectionLink(
    private val delegate: ProjectionLink,
    private val pin: String,
    private val isInitiator: Boolean,
    private val random: SecureRandom = SecureRandom(),
) : ProjectionLink {

    private val handshakeLock = Any()
    private val writeLock = Any()
    private val readLock = Any()

    @Volatile
    private var sessionKeys: PairingPinCrypto.SessionKeys? = null

    @Volatile
    private var txKeySpec: SecretKeySpec? = null

    @Volatile
    private var rxKeySpec: SecretKeySpec? = null

    private var txCounter: Long = 0L
    private var rxExpectedCounter: Long = 0L

    override val transport: ProjectionTransport get() = delegate.transport
    override val peerName: String get() = delegate.peerName
    override val input: InputStream = EncryptedInputStream()
    override val output: OutputStream = EncryptedOutputStream()

    /**
     * Executes the symmetric PIN-authenticated handshake and derives directional AES-256-GCM keys.
     * Safe to invoke explicitly right after connecting (or lazily on first stream I/O).
     *
     * @throws SecurityException if the peer's PIN tag does not match or the handshake role is invalid.
     */
    fun performHandshake() {
        if (sessionKeys != null) return
        synchronized(handshakeLock) {
            if (sessionKeys != null) return

            val localRole = if (isInitiator) ROLE_INITIATOR else ROLE_RESPONDER
            val expectedPeerRole = if (isInitiator) ROLE_RESPONDER else ROLE_INITIATOR

            val localSalt = ByteArray(PairingPinCrypto.HANDSHAKE_SALT_LEN).also { random.nextBytes(it) }
            val localTag = PairingPinCrypto.computeHandshakeTag(pin, localSalt, localRole)

            // Write our 54-byte handshake first so symmetric piped/socket links never deadlock.
            val outFrame = ByteBuffer.allocate(HANDSHAKE_FRAME_LEN).order(ByteOrder.BIG_ENDIAN).apply {
                put(MAGIC)
                put(VERSION)
                put(localRole)
                put(localSalt)
                put(localTag)
            }.array()
            delegate.output.write(outFrame)
            delegate.output.flush()

            // Read peer's 54-byte handshake.
            val inFrame = ByteArray(HANDSHAKE_FRAME_LEN)
            readFullyOrEof(delegate.input, inFrame, inFrame.size, atBoundary = false)

            val buf = ByteBuffer.wrap(inFrame).order(ByteOrder.BIG_ENDIAN)
            val peerMagic = ByteArray(MAGIC.size).also { buf.get(it) }
            if (!peerMagic.contentEquals(MAGIC)) {
                close()
                throw SecurityException("Invalid encrypted link handshake header")
            }
            val peerVersion = buf.get()
            if (peerVersion != VERSION) {
                close()
                throw SecurityException("Unsupported encrypted link version: $peerVersion")
            }
            val peerRole = buf.get()
            if (peerRole != expectedPeerRole) {
                close()
                throw SecurityException("Unexpected handshake peer role: $peerRole")
            }
            val peerSalt = ByteArray(PairingPinCrypto.HANDSHAKE_SALT_LEN).also { buf.get(it) }
            val peerTag = ByteArray(HANDSHAKE_TAG_LEN).also { buf.get(it) }

            val expectedTag = PairingPinCrypto.computeHandshakeTag(pin, peerSalt, peerRole)
            if (!MessageDigest.isEqual(expectedTag, peerTag)) {
                close()
                throw SecurityException("Pairing PIN mismatch")
            }

            // Canonical order: initiator salt || responder salt.
            val combinedSalt = ByteArray(PairingPinCrypto.HANDSHAKE_SALT_LEN * 2)
            if (isInitiator) {
                System.arraycopy(localSalt, 0, combinedSalt, 0, localSalt.size)
                System.arraycopy(peerSalt, 0, combinedSalt, localSalt.size, peerSalt.size)
            } else {
                System.arraycopy(peerSalt, 0, combinedSalt, 0, peerSalt.size)
                System.arraycopy(localSalt, 0, combinedSalt, peerSalt.size, localSalt.size)
            }

            val keys = PairingPinCrypto.deriveSessionKeys(pin, combinedSalt, isInitiator)
            txKeySpec = SecretKeySpec(keys.txKey, "AES")
            rxKeySpec = SecretKeySpec(keys.rxKey, "AES")
            sessionKeys = keys
        }
    }

    override fun close() = delegate.close()

    private fun ensureKeys(): PairingPinCrypto.SessionKeys {
        sessionKeys?.let { return it }
        performHandshake()
        return requireNotNull(sessionKeys)
    }

    private inner class EncryptedOutputStream : OutputStream() {
        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (off < 0 || len < 0 || off + len > b.size) {
                throw IndexOutOfBoundsException("off=$off len=$len size=${b.size}")
            }
            if (len == 0) return
            val keys = ensureKeys()
            val keySpec = requireNotNull(txKeySpec)

            synchronized(writeLock) {
                var pos = off
                val end = off + len
                while (pos < end) {
                    val chunkLen = minOf(MAX_PLAINTEXT_CHUNK, end - pos)
                    if (txCounter == Long.MAX_VALUE) {
                        throw SecurityException("AES-GCM nonce counter exhausted; renegotiate session")
                    }
                    val counter = txCounter++
                    val nonce = PairingPinCrypto.buildGcmNonce(keys.txNonceSalt, counter)
                    val cipherLen = chunkLen + PairingPinCrypto.GCM_TAG_BYTES
                    val aad = buildRecordHeader(cipherLen, counter)

                    val cipher = Cipher.getInstance(CIPHER_TRANSFORM)
                    cipher.init(
                        Cipher.ENCRYPT_MODE,
                        keySpec,
                        GCMParameterSpec(PairingPinCrypto.GCM_TAG_BITS, nonce),
                    )
                    cipher.updateAAD(aad)
                    val ciphertext = cipher.doFinal(b, pos, chunkLen)

                    delegate.output.write(aad)
                    delegate.output.write(ciphertext)
                    pos += chunkLen
                }
            }
        }

        override fun flush() {
            ensureKeys()
            synchronized(writeLock) {
                delegate.output.flush()
            }
        }

        override fun close() {
            this@EncryptedProjectionLink.close()
        }
    }

    private inner class EncryptedInputStream : InputStream() {
        private var buffer = ByteArray(0)
        private var bufferPos = 0

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n < 0) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || off + len > b.size) {
                throw IndexOutOfBoundsException("off=$off len=$len size=${b.size}")
            }
            if (len == 0) return 0
            val keys = ensureKeys()
            val keySpec = requireNotNull(rxKeySpec)

            synchronized(readLock) {
                if (bufferPos >= buffer.size) {
                    val nextPlaintext = readNextRecord(keys, keySpec) ?: return -1
                    buffer = nextPlaintext
                    bufferPos = 0
                }
                val available = buffer.size - bufferPos
                val toCopy = minOf(len, available)
                System.arraycopy(buffer, bufferPos, b, off, toCopy)
                bufferPos += toCopy
                return toCopy
            }
        }

        override fun close() {
            this@EncryptedProjectionLink.close()
        }

        private fun readNextRecord(
            keys: PairingPinCrypto.SessionKeys,
            keySpec: SecretKeySpec,
        ): ByteArray? {
            val header = ByteArray(RECORD_HEADER_LEN)
            val gotHeader = readFullyOrEof(delegate.input, header, header.size, atBoundary = true)
            if (!gotHeader) return null

            val buf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
            val cipherLen = buf.int
            val wireCounter = buf.long

            if (cipherLen < PairingPinCrypto.GCM_TAG_BYTES || cipherLen > MAX_RECORD_CIPHERTEXT) {
                throw IOException("Invalid encrypted record length: $cipherLen")
            }
            if (wireCounter != rxExpectedCounter) {
                throw SecurityException(
                    "Replay or out-of-order encrypted record: expected $rxExpectedCounter, got $wireCounter",
                )
            }

            val ciphertext = ByteArray(cipherLen)
            readFullyOrEof(delegate.input, ciphertext, ciphertext.size, atBoundary = false)

            val nonce = PairingPinCrypto.buildGcmNonce(keys.rxNonceSalt, wireCounter)
            val cipher = Cipher.getInstance(CIPHER_TRANSFORM)
            cipher.init(
                Cipher.DECRYPT_MODE,
                keySpec,
                GCMParameterSpec(PairingPinCrypto.GCM_TAG_BITS, nonce),
            )
            cipher.updateAAD(header)
            // Throws AEADBadTagException on tampered ciphertext, tag, length, or counter.
            val plaintext = cipher.doFinal(ciphertext)
            rxExpectedCounter++
            return plaintext
        }
    }

    companion object {
        private const val CIPHER_TRANSFORM = "AES/GCM/NoPadding"
        private val MAGIC = byteArrayOf(0x44, 0x4F, 0x53, 0x50) // "DOSP" (DriveOS Secure Projection)
        private const val VERSION: Byte = 1
        internal const val ROLE_INITIATOR: Byte = 1
        internal const val ROLE_RESPONDER: Byte = 2
        private const val HANDSHAKE_TAG_LEN = 32
        internal const val HANDSHAKE_FRAME_LEN = 4 + 1 + 1 + PairingPinCrypto.HANDSHAKE_SALT_LEN + HANDSHAKE_TAG_LEN
        internal const val RECORD_HEADER_LEN = 4 + 8 // cipherLen(4) + counter64(8)
        internal const val MAX_PLAINTEXT_CHUNK = 64 * 1024
        private const val MAX_RECORD_CIPHERTEXT = MAX_PLAINTEXT_CHUNK + PairingPinCrypto.GCM_TAG_BYTES

        private fun buildRecordHeader(cipherLen: Int, counter64: Long): ByteArray =
            ByteBuffer.allocate(RECORD_HEADER_LEN)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(cipherLen)
                .putLong(counter64)
                .array()

        /**
         * Reads exactly [len] bytes into [dst]. Returns `false` on clean EOF at a boundary when [atBoundary] is true;
         * throws [EOFException] if EOF occurs mid-record.
         */
        private fun readFullyOrEof(
            input: InputStream,
            dst: ByteArray,
            len: Int,
            atBoundary: Boolean,
        ): Boolean {
            var done = 0
            while (done < len) {
                val n = input.read(dst, done, len - done)
                if (n < 0) {
                    if (done == 0 && atBoundary) return false
                    throw EOFException("Truncated encrypted projection stream ($done/$len bytes)")
                }
                done += n
            }
            return true
        }
    }
}
