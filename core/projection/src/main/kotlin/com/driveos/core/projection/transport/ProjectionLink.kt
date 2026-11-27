package com.driveos.core.projection.transport

import com.driveos.core.model.ProjectionTransport
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/**
 * A connected, bidirectional byte stream between source and sink — the concrete transport behind the
 * [ProjectionTransport] enum (TCP, ADB socket, USB AOA, Wi-Fi Direct). Closing it must unblock pending reads.
 */
interface ProjectionLink : Closeable {
    val transport: ProjectionTransport
    val input: InputStream
    val output: OutputStream

    /** Human readable peer (IP:port, USB device name...). */
    val peerName: String
}

/** Whether a transport can be used on this device right now. */
sealed interface TransportAvailability {
    data object Available : TransportAvailability
    data class Unavailable(val reason: String) : TransportAvailability
}

/** Simple [ProjectionLink] over a pair of streams (sockets, file descriptors, test pipes). */
open class StreamProjectionLink(
    override val transport: ProjectionTransport,
    override val input: InputStream,
    override val output: OutputStream,
    override val peerName: String,
    private val onClose: () -> Unit = {},
) : ProjectionLink {
    @Volatile
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        runCatching { onClose() }
        runCatching { input.close() }
        runCatching { output.close() }
    }
}
