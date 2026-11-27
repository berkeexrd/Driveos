package com.driveos.core.projection.transport

import com.driveos.core.model.ProjectionTransport
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Well-known DriveOS projection ports. */
object ProjectionPorts {
    /** Sink listens here for Wi-Fi / Wi-Fi Direct connections (advertised via NSD `_driveos._tcp`). */
    const val TCP_SINK: Int = 27184

    /** Source listens here on loopback for `adb forward tcp:27183 tcp:27183` (debug transport). */
    const val ADB: Int = 27183
}

/** Low-latency socket options: no Nagle (every frame leaves immediately), large buffers, keep-alive. */
internal fun Socket.tuneForProjection() {
    tcpNoDelay = true
    keepAlive = true
    runCatching { sendBufferSize = 512 * 1024 }
    runCatching { receiveBufferSize = 512 * 1024 }
    // IPTOS_LOWDELAY; ignored by many stacks, harmless.
    runCatching { trafficClass = 0x10 }
}

internal fun Socket.toLink(transport: ProjectionTransport): ProjectionLink {
    tuneForProjection()
    val peer = (remoteSocketAddress as? InetSocketAddress)?.let { "${it.address.hostAddress}:${it.port}" } ?: "peer"
    return StreamProjectionLink(transport, getInputStream(), getOutputStream(), peer, onClose = { close() })
}

/**
 * Accepts exactly one connection on [port]. Cancelling the calling coroutine closes the server socket, which
 * unblocks `accept()`.
 *
 * @param bindAddress null = all interfaces (Wi-Fi), loopback for the ADB transport (never exposed on the LAN).
 */
class TcpServer(
    private val port: Int,
    private val bindAddress: InetAddress? = null,
) {
    @Volatile
    private var server: ServerSocket? = null

    /** Actual bound port (useful when [port] is 0 in tests); valid after [bind]. */
    val localPort: Int get() = server?.localPort ?: -1

    fun bind(): TcpServer {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(bindAddress, port), 1)
        server = s
        return this
    }

    suspend fun acceptOne(transport: ProjectionTransport): ProjectionLink {
        val s = server ?: bind().server!!
        return withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { runCatching { s.close() } }
                try {
                    val socket = s.accept()
                    cont.resume(socket.toLink(transport))
                } catch (e: SocketException) {
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                } catch (e: IOException) {
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                } finally {
                    runCatching { s.close() } // one peer per session
                }
            }
        }
    }

    fun close() {
        runCatching { server?.close() }
    }
}

/** Connects to [host]:[port] with a timeout. */
suspend fun connectTcp(host: String, port: Int, transport: ProjectionTransport, timeoutMs: Int = 5_000): ProjectionLink =
    withContext(Dispatchers.IO) {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.toLink(transport)
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
    }

suspend fun connectTcp(address: InetAddress, port: Int, transport: ProjectionTransport, timeoutMs: Int = 5_000): ProjectionLink =
    connectTcp(address.hostAddress ?: throw IOException("unresolved address"), port, transport, timeoutMs)
