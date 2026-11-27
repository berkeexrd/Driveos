package com.driveos.core.projection.session

import com.driveos.core.model.ProjectionInputEvent
import com.driveos.core.model.ProjectionRole
import com.driveos.core.model.VideoCodec
import com.driveos.core.projection.protocol.ByeReason
import com.driveos.core.projection.protocol.Capabilities
import com.driveos.core.projection.protocol.ClockSync
import com.driveos.core.projection.protocol.Feedback
import com.driveos.core.projection.protocol.Frame
import com.driveos.core.projection.protocol.FrameCodec
import com.driveos.core.projection.protocol.IdrReason
import com.driveos.core.projection.protocol.MessageCodec
import com.driveos.core.projection.protocol.MessageType
import com.driveos.core.projection.protocol.ProjectionMessage
import com.driveos.core.projection.protocol.ProtocolException
import com.driveos.core.projection.protocol.SourceStats
import com.driveos.core.projection.protocol.StreamConfig
import com.driveos.core.projection.protocol.StreamFrameReader
import com.driveos.core.projection.protocol.WireFormat
import com.driveos.core.projection.transport.ProjectionLink
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Monotonic microsecond clock used for every wire timestamp. */
fun interface MicrosClock {
    fun nowUs(): Long

    companion object {
        val System = MicrosClock { java.lang.System.nanoTime() / 1_000 }
    }
}

/**
 * Framed, thread-safe message I/O over a [ProjectionLink]: per-type u32 sequence numbers, whole-frame writes
 * under one lock (video and control interleave only at frame boundaries), byte counters.
 */
class ProtocolConnection(
    val link: ProjectionLink,
    private val clock: MicrosClock = MicrosClock.System,
) : Closeable {
    private val reader = StreamFrameReader(BufferedInputStream(link.input, 64 * 1024))
    private val out = BufferedOutputStream(link.output, 64 * 1024)
    private val writeLock = Any()
    private val headerScratch = ByteArray(WireFormat.HEADER_SIZE)
    private val sequences = LongArray(256)

    val bytesSent = AtomicLong()
    val bytesReceived = AtomicLong()

    fun nowUs(): Long = clock.nowUs()

    /** Encodes and writes one message, then flushes (low latency: no batching). */
    fun send(message: ProjectionMessage) {
        val draft = MessageCodec.toFrame(message, 0, clock.nowUs())
        synchronized(writeLock) {
            val code = draft.type.code
            val seq = sequences[code]
            sequences[code] = (seq + 1) and 0xFFFF_FFFFL
            val frame = Frame(draft.type, draft.flags, seq, draft.timestampUs, draft.payload)
            FrameCodec.write(frame, out, headerScratch)
            out.flush()
            bytesSent.addAndGet((WireFormat.HEADER_SIZE + frame.payload.size).toLong())
        }
    }

    /** Blocking read of the next frame; returns null for messages this version ignores. */
    fun receive(): Received {
        val frame = reader.read()
        val arrival = clock.nowUs()
        bytesReceived.addAndGet((WireFormat.HEADER_SIZE + frame.payload.size).toLong())
        return Received(MessageCodec.fromFrame(frame), frame.type, frame.sequence, arrival)
    }

    override fun close() = link.close()

    class Received(val message: ProjectionMessage?, val type: MessageType, val sequence: Long, val arrivalUs: Long)
}

/** Thrown by [ProjectionEndpoint.handshake] when the peer is not a compatible DriveOS endpoint. */
class HandshakeException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Shared endpoint logic for both roles: reader thread, HELLO exchange with timeout, PING/PONG answering and
 * clock sync, BYE handling. Subclasses handle role-specific messages.
 */
abstract class ProjectionEndpoint(
    protected val connection: ProtocolConnection,
    val localCapabilities: Capabilities,
) : Closeable {
    private val peerHello = CompletableFuture<Capabilities>()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private var readerThread: Thread? = null

    val clockSync = ClockSync()

    @Volatile
    var peerCapabilities: Capabilities? = null
        private set

    val isOpen: Boolean get() = !closed.get()

    protected abstract val expectedPeerRole: ProjectionRole

    /** Role-specific message handling on the reader thread. */
    protected abstract fun onMessage(message: ProjectionMessage, received: ProtocolConnection.Received)

    protected abstract fun onRtt(rttUs: Long)

    protected abstract fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?)

    /**
     * Starts the reader, sends HELLO and blocks until the peer's HELLO (or [timeoutMs]).
     * @throws HandshakeException on timeout, wrong role, unsupported version or I/O error (link is closed).
     */
    fun handshake(timeoutMs: Long): Capabilities {
        startReader()
        try {
            connection.send(ProjectionMessage.Hello(localCapabilities))
            val caps = peerHello.get(timeoutMs, TimeUnit.MILLISECONDS)
            if (caps.role != expectedPeerRole) {
                throw HandshakeException("peer role ${caps.role}, expected $expectedPeerRole")
            }
            if (caps.maxProtocolVersion < WireFormat.VERSION) {
                throw HandshakeException("peer protocol v${caps.maxProtocolVersion} < v${WireFormat.VERSION}")
            }
            return caps
        } catch (e: TimeoutException) {
            close(ByeReason.TIMEOUT, "handshake timeout")
            throw HandshakeException("no HELLO from peer within $timeoutMs ms", e)
        } catch (e: ExecutionException) {
            close(ByeReason.PROTOCOL_ERROR, "handshake failed")
            throw HandshakeException("handshake failed: ${e.cause?.message}", e.cause)
        } catch (e: HandshakeException) {
            close(ByeReason.INCOMPATIBLE, e.message ?: "incompatible")
            throw e
        } catch (e: IOException) {
            close(null, null)
            throw HandshakeException("handshake I/O error: ${e.message}", e)
        }
    }

    /** Sends a clock-sync probe. */
    fun ping() = safeSend(ProjectionMessage.Ping(connection.nowUs()))

    /** Sends BYE (best effort) and closes the link. Idempotent. */
    fun close(reason: ByeReason?, detail: String?) {
        if (!closed.compareAndSet(false, true)) return
        if (reason != null) runCatching { connection.send(ProjectionMessage.Bye(reason, detail.orEmpty())) }
        runCatching { connection.close() }
        onClosed(reason, detail, null)
    }

    override fun close() = close(ByeReason.USER_STOPPED, "closed")

    /** Sends, converting I/O failures into a closed endpoint. Returns false if not sent. */
    protected fun safeSend(message: ProjectionMessage): Boolean {
        if (closed.get()) return false
        return try {
            connection.send(message)
            true
        } catch (e: IOException) {
            fail(e)
            false
        }
    }

    private fun startReader() {
        if (!started.compareAndSet(false, true)) return
        readerThread = thread(name = "driveos-proj-reader", isDaemon = true) { readLoop() }
    }

    private fun readLoop() {
        try {
            while (!closed.get()) {
                val r = connection.receive()
                val msg = r.message ?: continue
                when (msg) {
                    is ProjectionMessage.Hello -> {
                        peerCapabilities = msg.capabilities
                        peerHello.complete(msg.capabilities)
                    }
                    is ProjectionMessage.Ping -> {
                        safeSend(ProjectionMessage.Pong(msg.t0, r.arrivalUs, connection.nowUs()))
                    }
                    is ProjectionMessage.Pong -> {
                        clockSync.onPong(msg.t0, msg.t1, msg.t2, r.arrivalUs)
                        clockSync.lastRttUs?.let(::onRtt)
                    }
                    is ProjectionMessage.Bye -> {
                        if (closed.compareAndSet(false, true)) {
                            runCatching { connection.close() }
                            peerHello.completeExceptionally(HandshakeException("peer said BYE: ${msg.reason}"))
                            onClosed(msg.reason, msg.detail, null)
                        }
                        return
                    }
                    else -> {
                        if (!peerHello.isDone) throw ProtocolException("${r.type} before HELLO")
                        onMessage(msg, r)
                    }
                }
            }
        } catch (e: Throwable) {
            peerHello.completeExceptionally(e)
            fail(e)
        }
    }

    private fun fail(e: Throwable) {
        if (!closed.compareAndSet(false, true)) return
        if (e is ProtocolException) runCatching { connection.send(ProjectionMessage.Bye(ByeReason.PROTOCOL_ERROR, e.message.orEmpty())) }
        runCatching { connection.close() }
        onClosed(null, e.message, e)
    }
}

/** Phone-side endpoint: sends stream config, codec config, frames and stats; receives input + feedback. */
class SourceEndpoint(
    connection: ProtocolConnection,
    localCapabilities: Capabilities,
    private val listener: Listener,
) : ProjectionEndpoint(connection, localCapabilities) {

    interface Listener {
        fun onInput(event: ProjectionInputEvent)
        fun onFeedback(feedback: Feedback)
        fun onIdrRequested(reason: IdrReason)
        fun onDisplayConfig(widthPx: Int, heightPx: Int, densityDpi: Int)
        fun onRtt(rttUs: Long)
        fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?)
    }

    override val expectedPeerRole = ProjectionRole.SINK

    fun sendStreamConfig(config: StreamConfig) = safeSend(ProjectionMessage.StreamConfigMsg(config))

    fun sendCodecConfig(codec: VideoCodec, data: ByteArray) = safeSend(ProjectionMessage.CodecConfig(codec, data))

    fun sendFrame(ptsUs: Long, keyframe: Boolean, data: ByteArray) =
        safeSend(ProjectionMessage.VideoFrame(ptsUs, keyframe, data))

    fun sendStats(stats: SourceStats) = safeSend(ProjectionMessage.SourceStatsMsg(stats))

    val bytesSent: Long get() = connection.bytesSent.get()

    override fun onMessage(message: ProjectionMessage, received: ProtocolConnection.Received) {
        when (message) {
            is ProjectionMessage.Input -> listener.onInput(message.event)
            is ProjectionMessage.FeedbackMsg -> listener.onFeedback(message.feedback)
            is ProjectionMessage.RequestIdr -> listener.onIdrRequested(message.reason)
            is ProjectionMessage.DisplayConfig ->
                listener.onDisplayConfig(message.widthPx, message.heightPx, message.densityDpi)
            else -> Unit // sink-bound messages are ignored if a confused peer sends them
        }
    }

    override fun onRtt(rttUs: Long) = listener.onRtt(rttUs)

    override fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?) =
        listener.onClosed(reason, detail, error)
}

/** Head-unit-side endpoint: receives config + frames + stats; sends input, feedback, IDR requests, display changes. */
class SinkEndpoint(
    connection: ProtocolConnection,
    localCapabilities: Capabilities,
    private val listener: Listener,
) : ProjectionEndpoint(connection, localCapabilities) {

    interface Listener {
        fun onStreamConfig(config: StreamConfig)
        fun onCodecConfig(codec: VideoCodec, data: ByteArray)
        fun onFrame(ptsUs: Long, keyframe: Boolean, data: ByteArray, arrivalUs: Long)
        fun onSourceStats(stats: SourceStats)
        fun onRtt(rttUs: Long)
        fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?)
    }

    override val expectedPeerRole = ProjectionRole.SOURCE

    fun sendInput(event: ProjectionInputEvent) = safeSend(ProjectionMessage.Input(event))

    fun sendFeedback(feedback: Feedback) = safeSend(ProjectionMessage.FeedbackMsg(feedback))

    fun requestIdr(reason: IdrReason) = safeSend(ProjectionMessage.RequestIdr(reason))

    fun sendDisplayConfig(widthPx: Int, heightPx: Int, densityDpi: Int) =
        safeSend(ProjectionMessage.DisplayConfig(widthPx, heightPx, densityDpi))

    val bytesReceived: Long get() = connection.bytesReceived.get()

    override fun onMessage(message: ProjectionMessage, received: ProtocolConnection.Received) {
        when (message) {
            is ProjectionMessage.StreamConfigMsg -> listener.onStreamConfig(message.config)
            is ProjectionMessage.CodecConfig -> listener.onCodecConfig(message.codec, message.data)
            is ProjectionMessage.VideoFrame ->
                listener.onFrame(message.ptsUs, message.keyframe, message.data, received.arrivalUs)
            is ProjectionMessage.SourceStatsMsg -> listener.onSourceStats(message.stats)
            else -> Unit
        }
    }

    override fun onRtt(rttUs: Long) = listener.onRtt(rttUs)

    override fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?) =
        listener.onClosed(reason, detail, error)
}
