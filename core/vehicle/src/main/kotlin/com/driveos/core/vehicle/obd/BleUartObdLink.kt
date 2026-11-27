package com.driveos.core.vehicle.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout

/** Pure-Kotlin GATT characteristic capability descriptor (unit-testable without Android BLE hardware). */
data class BleCharacteristicSpec(
    val uuid: UUID,
    val canNotify: Boolean = false,
    val canIndicate: Boolean = false,
    val canWrite: Boolean = false,
    val canWriteNoResponse: Boolean = false,
) {
    val supportsInbound: Boolean get() = canNotify || canIndicate
    val supportsOutbound: Boolean get() = canWrite || canWriteNoResponse
}

/** Pure-Kotlin GATT service descriptor for profile matching. */
data class BleServiceSpec(
    val uuid: UUID,
    val characteristics: List<BleCharacteristicSpec>,
)

/** Standard ELM327 BLE UART adapter GATT profile. */
data class BleGattProfile(
    val name: String,
    val serviceUuid: UUID,
    val notifyUuid: UUID,
    val writeUuid: UUID,
)

/** Resolved GATT service/characteristic pair ready for ELM327 serial framing. */
data class BleResolvedEndpoint(
    val profileName: String,
    val serviceUuid: UUID,
    val notifyUuid: UUID,
    val writeUuid: UUID,
    val preferWriteNoResponse: Boolean,
    val useIndication: Boolean,
)

/**
 * Pure-Kotlin selector matching discovered BLE GATT services against known ELM327 UART profiles
 * (HM-10/FFF0, Nordic UART Service, Microchip/ISSC Transparent UART, FFE0), with a generic fallback
 * for unlisted BLE serial adapters.
 */
object BleGattProfileSelector {

    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    val PROFILE_FFF0 = BleGattProfile(
        name = "HM-10 / FFF0",
        serviceUuid = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb"),
        notifyUuid = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb"),
        writeUuid = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb"),
    )

    val PROFILE_NUS = BleGattProfile(
        name = "Nordic UART (NUS)",
        serviceUuid = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"),
        notifyUuid = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"),
        writeUuid = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
    )

    val PROFILE_ISSC = BleGattProfile(
        name = "Microchip / ISSC Transparent UART",
        serviceUuid = UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455"),
        notifyUuid = UUID.fromString("49535343-1e4d-4bd9-ba61-23c647249616"),
        writeUuid = UUID.fromString("49535343-8841-43f4-a8d4-ecbe34729bb3"),
    )

    val PROFILE_FFE0 = BleGattProfile(
        name = "HM-10 / FFE0",
        serviceUuid = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb"),
        notifyUuid = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb"),
        writeUuid = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb"),
    )

    val KNOWN_PROFILES: List<BleGattProfile> = listOf(
        PROFILE_FFF0,
        PROFILE_NUS,
        PROFILE_ISSC,
        PROFILE_FFE0,
    )

    /** Standard Bluetooth SIG non-UART services excluded from generic fallback matching. */
    private val STANDARD_NON_UART_SERVICES: Set<UUID> = setOf(
        UUID.fromString("00001800-0000-1000-8000-00805f9b34fb"), // Generic Access
        UUID.fromString("00001801-0000-1000-8000-00805f9b34fb"), // Generic Attribute
        UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"), // Device Information
        UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb"), // Battery Service
    )

    fun select(services: List<BleServiceSpec>): BleResolvedEndpoint? {
        for (profile in KNOWN_PROFILES) {
            val svc = services.firstOrNull { it.uuid == profile.serviceUuid } ?: continue
            val notifyChar = svc.characteristics.firstOrNull { it.uuid == profile.notifyUuid } ?: continue
            val writeChar = svc.characteristics.firstOrNull { it.uuid == profile.writeUuid } ?: continue
            return BleResolvedEndpoint(
                profileName = profile.name,
                serviceUuid = svc.uuid,
                notifyUuid = notifyChar.uuid,
                writeUuid = writeChar.uuid,
                preferWriteNoResponse = !writeChar.canWrite && writeChar.canWriteNoResponse,
                useIndication = !notifyChar.canNotify && notifyChar.canIndicate,
            )
        }

        // Generic fallback: find any non-standard service exposing notify/indicate + write/write-no-response.
        for (svc in services) {
            if (svc.uuid in STANDARD_NON_UART_SERVICES) continue
            val inbound = svc.characteristics.filter { it.supportsInbound }
            val outbound = svc.characteristics.filter { it.supportsOutbound }
            if (inbound.isEmpty() || outbound.isEmpty()) continue

            // Prefer distinct notify and write characteristics when available, else allow a shared characteristic.
            val notifyChar = inbound.firstOrNull { c -> outbound.any { it.uuid != c.uuid } } ?: inbound.first()
            val writeChar = outbound.firstOrNull { it.uuid != notifyChar.uuid } ?: outbound.first()
            return BleResolvedEndpoint(
                profileName = "Generic BLE UART",
                serviceUuid = svc.uuid,
                notifyUuid = notifyChar.uuid,
                writeUuid = writeChar.uuid,
                preferWriteNoResponse = !writeChar.canWrite && writeChar.canWriteNoResponse,
                useIndication = !notifyChar.canNotify && notifyChar.canIndicate,
            )
        }
        return null
    }
}

/**
 * Pure-Kotlin ELM327 BLE UART frame assembler.
 *
 * - Splits outgoing AT/PID commands (CR-terminated) into chunks of at most `mtu - 3` bytes (ATT payload).
 * - Reassembles MTU-fragmented BLE notification packets until the ELM327 `>` prompt delimiter.
 */
class BleFrameAssembler(
    private val maxResponseBytes: Int = MAX_RESPONSE,
) {
    private val lock = Any()
    private val partial = StringBuilder()
    private val frames = Channel<Result<String>>(Channel.UNLIMITED)

    /** Encodes [command] with trailing CR and splits it into ATT-payload-sized chunks (`mtu - 3`). */
    fun chunkCommand(command: String, mtu: Int = DEFAULT_MTU): List<ByteArray> {
        val terminated = if (command.endsWith('\r')) command else "$command\r"
        val bytes = terminated.toByteArray(Charsets.US_ASCII)
        val chunkSize = (mtu - ATT_HEADER_BYTES).coerceAtLeast(1)
        if (bytes.size <= chunkSize) return listOf(bytes)
        val out = ArrayList<ByteArray>((bytes.size + chunkSize - 1) / chunkSize)
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + chunkSize, bytes.size)
            out += bytes.copyOfRange(offset, end)
            offset = end
        }
        return out
    }

    /** Appends an incoming BLE notification chunk; emits a frame each time `>` is encountered. */
    fun onNotification(bytes: ByteArray) {
        synchronized(lock) {
            for (b in bytes) {
                val c = (b.toInt() and 0xFF).toChar()
                if (c == Elm327Protocol.PROMPT) {
                    val completed = partial.toString()
                    partial.setLength(0)
                    frames.trySend(Result.success(completed))
                } else if (c != '\u0000') {
                    partial.append(c)
                    if (partial.length > maxResponseBytes) {
                        partial.setLength(0)
                        frames.trySend(Result.failure(IOException("Response too long")))
                    }
                }
            }
        }
    }

    /** Drops buffered partial bytes and stale frames (e.g., late replies from a timed-out command). */
    fun clearPending() {
        synchronized(lock) {
            partial.setLength(0)
            while (frames.tryReceive().isSuccess) {
                // drain stale frames
            }
        }
    }

    /** Signals an unexpected GATT disconnect or transport error to any pending reader. */
    fun onDisconnected(cause: IOException) {
        synchronized(lock) {
            partial.setLength(0)
            frames.trySend(Result.failure(cause))
        }
    }

    /** Suspends until the next complete ELM327 response (before `>`) arrives or [timeoutMs] expires. */
    suspend fun awaitPrompt(timeoutMs: Long): String = withTimeout(timeoutMs) {
        val result = frames.receive()
        result.getOrThrow()
    }

    fun close() {
        synchronized(lock) {
            partial.setLength(0)
            frames.close()
        }
    }

    companion object {
        const val DEFAULT_MTU = 23
        const val ATT_HEADER_BYTES = 3
        const val MAX_RESPONSE = 4096
    }
}

/**
 * ELM327 Bluetooth LE GATT serial link (`ObdTransport.BLUETOOTH_LE`).
 *
 * Connects with `TRANSPORT_LE`, requests MTU up to 185, discovers services via [BleGattProfileSelector],
 * enables CCCD notifications, writes chunked commands (API 33+ `writeCharacteristic` with legacy fallback),
 * and reassembles notification fragments via [BleFrameAssembler].
 */
internal class BleUartObdLink(
    private val context: Context,
    private val device: BluetoothDevice,
) : ObdLink {

    private val assembler = BleFrameAssembler()
    private val pendingWrite = AtomicReference<CompletableDeferred<Unit>?>(null)

    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    @Volatile
    private var preferWriteNoResponse: Boolean = false

    @Volatile
    private var negotiatedMtu: Int = BleFrameAssembler.DEFAULT_MTU

    @Volatile
    private var openDeferred: CompletableDeferred<Unit>? = null

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                val err = IOException("BLE GATT connection error (status=$status)")
                openDeferred?.completeExceptionally(err)
                pendingWrite.getAndSet(null)?.completeExceptionally(err)
                assembler.onDisconnected(err)
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    val requested = runCatching { gatt.requestMtu(REQUESTED_MTU) }.getOrDefault(false)
                    if (!requested) {
                        if (!gatt.discoverServices()) {
                            openDeferred?.completeExceptionally(IOException("Failed to start BLE service discovery"))
                        }
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    val err = IOException("BLE adapter disconnected (status=$status)")
                    openDeferred?.completeExceptionally(err)
                    pendingWrite.getAndSet(null)?.completeExceptionally(err)
                    assembler.onDisconnected(err)
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu >= BleFrameAssembler.DEFAULT_MTU) {
                negotiatedMtu = mtu
            }
            if (!gatt.discoverServices()) {
                openDeferred?.completeExceptionally(IOException("Failed to start BLE service discovery"))
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                openDeferred?.completeExceptionally(IOException("BLE service discovery failed (status=$status)"))
                return
            }
            val specs = gatt.services.orEmpty().map { svc ->
                BleServiceSpec(
                    uuid = svc.uuid,
                    characteristics = svc.characteristics.orEmpty().map { ch ->
                        val props = ch.properties
                        BleCharacteristicSpec(
                            uuid = ch.uuid,
                            canNotify = props and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0,
                            canIndicate = props and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0,
                            canWrite = props and BluetoothGattCharacteristic.PROPERTY_WRITE != 0,
                            canWriteNoResponse = props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0,
                        )
                    },
                )
            }
            val endpoint = BleGattProfileSelector.select(specs)
            if (endpoint == null) {
                openDeferred?.completeExceptionally(IOException("No compatible ELM327 BLE UART GATT service found"))
                return
            }
            val service = gatt.getService(endpoint.serviceUuid)
            val notifyChar = service?.getCharacteristic(endpoint.notifyUuid)
            val writeChar = service?.getCharacteristic(endpoint.writeUuid)
            if (notifyChar == null || writeChar == null) {
                openDeferred?.completeExceptionally(IOException("Resolved BLE UART characteristics missing"))
                return
            }
            writeCharacteristic = writeChar
            preferWriteNoResponse = endpoint.preferWriteNoResponse

            if (!gatt.setCharacteristicNotification(notifyChar, true)) {
                openDeferred?.completeExceptionally(IOException("Failed to enable local BLE characteristic notifications"))
                return
            }
            val cccd = notifyChar.getDescriptor(BleGattProfileSelector.CCCD_UUID)
            if (cccd == null) {
                // Some clones stream notifications without exposing a CCCD descriptor.
                openDeferred?.complete(Unit)
                return
            }
            val enableBytes = if (endpoint.useIndication) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            val written = writeDescriptorCompat(gatt, cccd, enableBytes)
            if (!written) {
                openDeferred?.completeExceptionally(IOException("Failed to initiate BLE CCCD notification write"))
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == BleGattProfileSelector.CCCD_UUID) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    openDeferred?.complete(Unit)
                } else {
                    openDeferred?.completeExceptionally(IOException("BLE CCCD write failed (status=$status)"))
                }
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            assembler.onNotification(value)
        }

        @Deprecated("Deprecated in Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val value = characteristic.value ?: return
            assembler.onNotification(value)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            val deferred = pendingWrite.getAndSet(null) ?: return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                deferred.complete(Unit)
            } else {
                deferred.completeExceptionally(IOException("BLE write failed (status=$status)"))
            }
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun open() {
        val ready = CompletableDeferred<Unit>()
        openDeferred = ready
        negotiatedMtu = BleFrameAssembler.DEFAULT_MTU
        val connected = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("Unable to open BLE GATT connection")
        gatt = connected
        try {
            withTimeout(CONNECT_TIMEOUT_MS) { ready.await() }
        } catch (e: Exception) {
            close()
            throw e
        } finally {
            openDeferred = null
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun send(command: String) {
        val activeGatt = gatt ?: throw IOException("BLE GATT not connected")
        val targetChar = writeCharacteristic ?: throw IOException("BLE write characteristic unavailable")
        assembler.clearPending()
        val writeType = if (preferWriteNoResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val chunks = assembler.chunkCommand(command, negotiatedMtu)
        for (chunk in chunks) {
            val writeAck = CompletableDeferred<Unit>()
            pendingWrite.set(writeAck)
            val initiated = writeCharacteristicCompat(activeGatt, targetChar, chunk, writeType)
            if (!initiated) {
                pendingWrite.set(null)
                throw IOException("Failed to start BLE characteristic write")
            }
            try {
                withTimeout(WRITE_TIMEOUT_MS) { writeAck.await() }
            } catch (e: Exception) {
                pendingWrite.compareAndSet(writeAck, null)
                throw e
            }
        }
    }

    override suspend fun readUntilPrompt(timeoutMs: Long): String = assembler.awaitPrompt(timeoutMs)

    @SuppressLint("MissingPermission")
    override fun close() {
        openDeferred?.cancel()
        openDeferred = null
        pendingWrite.getAndSet(null)?.cancel()
        val active = gatt
        gatt = null
        writeCharacteristic = null
        if (active != null) {
            runCatching { active.disconnect() }
            runCatching { active.close() }
        }
        assembler.close()
    }

    @SuppressLint("MissingPermission")
    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
    } else {
        @Suppress("DEPRECATION")
        descriptor.value = value
        @Suppress("DEPRECATION")
        gatt.writeDescriptor(descriptor)
    }

    @SuppressLint("MissingPermission")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        gatt.writeCharacteristic(characteristic, value, writeType) == BluetoothStatusCodes.SUCCESS
    } else {
        characteristic.writeType = writeType
        @Suppress("DEPRECATION")
        characteristic.value = value
        @Suppress("DEPRECATION")
        gatt.writeCharacteristic(characteristic)
    }

    private companion object {
        const val REQUESTED_MTU = 185
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val WRITE_TIMEOUT_MS = 3_000L
    }
}
