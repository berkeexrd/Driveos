package com.driveos.core.vehicle.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.net.Network
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** Byte link to an ELM327 adapter. Implementations are used from a single IO coroutine. */
interface ObdLink {
    suspend fun open()

    /** Sends [command] terminated by CR. */
    suspend fun send(command: String)

    /** Reads until the ELM `>` prompt or throws on [timeoutMs]. Returns the text before the prompt. */
    suspend fun readUntilPrompt(timeoutMs: Long): String

    fun close()
}

/** Shared prompt-reading loop over a stream that supports [InputStream.available] polling (cancellable). */
internal abstract class StreamObdLink : ObdLink {
    protected abstract val input: InputStream
    protected abstract val output: OutputStream

    override suspend fun send(command: String) {
        // Drop stale bytes (late answers from a previous timed-out command).
        while (input.available() > 0) input.read(ByteArray(input.available()))
        output.write((command + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    override suspend fun readUntilPrompt(timeoutMs: Long): String = withTimeout(timeoutMs) {
        val sb = StringBuilder()
        val buf = ByteArray(256)
        while (true) {
            currentCoroutineContext().ensureActive()
            val available = input.available()
            if (available > 0) {
                val n = input.read(buf, 0, minOf(available, buf.size))
                if (n < 0) throw IOException("Adapter closed the connection")
                for (i in 0 until n) {
                    val c = (buf[i].toInt() and 0xFF).toChar()
                    if (c == Elm327Protocol.PROMPT) return@withTimeout sb.toString()
                    if (c != '\u0000') sb.append(c)
                }
                if (sb.length > MAX_RESPONSE) throw IOException("Response too long")
            } else {
                delay(POLL_MS)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        sb.toString()
    }

    private companion object {
        const val POLL_MS = 8L
        const val MAX_RESPONSE = 4096
    }
}

/** Bluetooth Classic SPP (RFCOMM, UUID 00001101-0000-1000-8000-00805F9B34FB). Requires BLUETOOTH_CONNECT (API 31+). */
internal class BluetoothSppLink(private val device: BluetoothDevice) : StreamObdLink() {
    private var socket: BluetoothSocket? = null
    override val input: InputStream get() = socket?.inputStream ?: throw IOException("Not connected")
    override val output: OutputStream get() = socket?.outputStream ?: throw IOException("Not connected")

    @SuppressLint("MissingPermission")
    override suspend fun open() {
        val s = try {
            device.createRfcommSocketToServiceRecord(SPP_UUID)
        } catch (e: IOException) {
            // Some clones only answer on the insecure channel.
            device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
        }
        socket = s
        s.connect() // blocking; caller runs on IO and closes the socket on cancellation
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}

/**
 * Wi-Fi ELM327 over TCP (default 192.168.0.10:35000). When [network] is given (the adapter's Wi-Fi network,
 * which has no internet), the socket is bound to it so Android does not route through mobile data.
 */
internal class TcpObdLink(
    private val host: String,
    private val port: Int,
    private val network: Network?,
) : StreamObdLink() {
    private var socket: Socket? = null
    override val input: InputStream get() = socket?.getInputStream() ?: throw IOException("Not connected")
    override val output: OutputStream get() = socket?.getOutputStream() ?: throw IOException("Not connected")

    override suspend fun open() {
        val s = network?.socketFactory?.createSocket() ?: Socket()
        socket = s
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
    }
}
