package com.driveos.core.projection.transport

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import com.driveos.core.model.ProjectionTransport
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Android Open Accessory 1.0/2.0 constants and pure helpers.
 * Head unit = USB host that switches the phone into accessory mode; phone = accessory-mode USB device.
 */
object Aoa {
    const val GOOGLE_VID: Int = 0x18D1
    const val PID_ACCESSORY: Int = 0x2D00
    const val PID_ACCESSORY_ADB: Int = 0x2D01
    const val PID_AUDIO: Int = 0x2D02
    const val PID_AUDIO_ADB: Int = 0x2D03
    const val PID_ACCESSORY_AUDIO: Int = 0x2D04
    const val PID_ACCESSORY_AUDIO_ADB: Int = 0x2D05

    /** Vendor control requests. */
    const val ACCESSORY_GET_PROTOCOL: Int = 51
    const val ACCESSORY_SEND_STRING: Int = 52
    const val ACCESSORY_START: Int = 53

    const val STRING_MANUFACTURER = 0
    const val STRING_MODEL = 1
    const val STRING_DESCRIPTION = 2
    const val STRING_VERSION = 3
    const val STRING_URI = 4
    const val STRING_SERIAL = 5

    /** bmRequestType: USB_DIR_IN (0x80) | USB_TYPE_VENDOR (0x40). */
    const val REQUEST_TYPE_IN: Int = 0xC0

    /** bmRequestType: USB_DIR_OUT (0x00) | USB_TYPE_VENDOR (0x40). */
    const val REQUEST_TYPE_OUT: Int = 0x40

    /** Max bytes per bulk transfer on pre-P devices (and the f_accessory read buffer size). */
    const val BULK_CHUNK: Int = 16_384

    /** True if VID/PID denote a device already in accessory mode with the accessory interface present. */
    fun isAccessoryMode(vendorId: Int, productId: Int): Boolean =
        vendorId == GOOGLE_VID && productId in setOf(PID_ACCESSORY, PID_ACCESSORY_ADB, PID_ACCESSORY_AUDIO, PID_ACCESSORY_AUDIO_ADB)

    /** GET_PROTOCOL returns a little-endian u16; 0 = AOA unsupported, 1 = AOA 1.0, 2 = AOA 2.0. */
    fun parseProtocolVersion(response: ByteArray, length: Int): Int =
        if (length < 2) 0 else (response[0].toInt() and 0xFF) or ((response[1].toInt() and 0xFF) shl 8)

    /** Identification strings; the phone's `accessory_filter.xml` matches manufacturer + model. */
    data class Identity(
        val manufacturer: String = "DriveOS",
        val model: String = "DriveOS Projection",
        val description: String = "DriveOS head-unit projection receiver",
        val version: String = "1",
        val uri: String = "https://github.com/berkeexrd/Driveos",
        val serial: String = "DRIVEOS-0001",
    ) {
        fun strings(): List<Pair<Int, String>> = listOf(
            STRING_MANUFACTURER to manufacturer,
            STRING_MODEL to model,
            STRING_DESCRIPTION to description,
            STRING_VERSION to version,
            STRING_URI to uri,
            STRING_SERIAL to serial,
        )

        fun matches(accessoryManufacturer: String?, accessoryModel: String?): Boolean =
            accessoryManufacturer == manufacturer && accessoryModel == model
    }

    /** SEND_STRING payload: UTF-8 bytes + NUL terminator. */
    fun stringPayload(value: String): ByteArray = value.toByteArray(StandardCharsets.UTF_8) + 0
}

/** Suspends until the user answers the USB permission dialog for a device or accessory. */
internal object UsbPermission {
    private const val ACTION = "com.driveos.core.projection.USB_PERMISSION"

    suspend fun request(context: Context, manager: UsbManager, device: UsbDevice): Boolean {
        if (manager.hasPermission(device)) return true
        return awaitGrant(context) { pi -> manager.requestPermission(device, pi) }
    }

    suspend fun request(context: Context, manager: UsbManager, accessory: UsbAccessory): Boolean {
        if (manager.hasPermission(accessory)) return true
        return awaitGrant(context) { pi -> manager.requestPermission(accessory, pi) }
    }

    private suspend fun awaitGrant(context: Context, request: (PendingIntent) -> Unit): Boolean =
        suspendCancellableCoroutine { cont ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    runCatching { context.unregisterReceiver(this) }
                    if (cont.isActive) cont.resume(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                }
            }
            ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
            cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
            // The USB service fills in extras, so the PendingIntent must be mutable; explicit package (API 34 rule).
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION).setPackage(context.packageName), flags)
            request(pi)
        }
}

/**
 * Phone side (SOURCE) of AOA: waits for the DriveOS head unit to put this phone in accessory mode, then opens the
 * accessory's bulk endpoints via `UsbManager.openAccessory` (a `ParcelFileDescriptor`).
 */
class AoaAccessoryTransport(
    private val context: Context,
    private val identity: Aoa.Identity = Aoa.Identity(),
) {
    private val usb: UsbManager? = context.getSystemService(Context.USB_SERVICE) as UsbManager?

    fun availability(): TransportAvailability = when {
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_ACCESSORY) ->
            TransportAvailability.Unavailable("This device does not support USB accessory mode")
        usb == null -> TransportAvailability.Unavailable("USB service not available")
        else -> TransportAvailability.Available
    }

    /** The attached DriveOS accessory, if the head unit already switched us into accessory mode. */
    fun attachedAccessory(): UsbAccessory? =
        usb?.accessoryList?.firstOrNull { identity.matches(it.manufacturer, it.model) }

    /** Waits (polling; `USB_ACCESSORY_ATTACHED` is only delivered to activities) then opens the accessory. */
    suspend fun connect(waitTimeoutMs: Long = Long.MAX_VALUE): ProjectionLink {
        val manager = usb ?: throw IOException("USB service not available")
        val accessory = withTimeoutOrNull(waitTimeoutMs) {
            var found = attachedAccessory()
            while (found == null) {
                delay(500)
                found = attachedAccessory()
            }
            found
        } ?: throw IOException("No DriveOS head unit attached over USB")
        if (!UsbPermission.request(context, manager, accessory)) throw IOException("USB accessory permission denied")
        val pfd: ParcelFileDescriptor = manager.openAccessory(accessory)
            ?: throw IOException("openAccessory failed (accessory busy or detached)")
        val fd = pfd.fileDescriptor
        return StreamProjectionLink(
            transport = ProjectionTransport.USB_AOA,
            input = ChunkedReadInputStream(FileInputStream(fd), Aoa.BULK_CHUNK),
            output = FileOutputStream(fd),
            peerName = "${accessory.manufacturer} ${accessory.model}",
            onClose = { runCatching { pfd.close() } },
        )
    }
}

/**
 * Head-unit side (SINK) of AOA: USB host that switches an attached Android phone into accessory mode using the
 * AOA control requests (GET_PROTOCOL 51 → SEND_STRING 52 ×6 → START 53), waits for re-enumeration as
 * `18D1:2D00/2D01`, claims the accessory interface and streams over its bulk endpoints.
 */
class AoaHostTransport(
    private val context: Context,
    private val identity: Aoa.Identity = Aoa.Identity(),
) {
    private val usb: UsbManager? = context.getSystemService(Context.USB_SERVICE) as UsbManager?

    fun availability(): TransportAvailability = when {
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST) ->
            TransportAvailability.Unavailable("This device has no USB host support")
        usb == null -> TransportAvailability.Unavailable("USB service not available")
        else -> TransportAvailability.Available
    }

    /** Waits for a phone, switches it to accessory mode if needed, and opens the bulk link. */
    suspend fun connect(onStatus: (String) -> Unit = {}): ProjectionLink = withContext(Dispatchers.IO) {
        val manager = usb ?: throw IOException("USB service not available")
        while (true) {
            val devices = manager.deviceList.values.toList()
            val accessoryDevice = devices.firstOrNull { Aoa.isAccessoryMode(it.vendorId, it.productId) }
            if (accessoryDevice != null) {
                onStatus("Opening ${accessoryDevice.productName ?: "phone"}")
                if (!UsbPermission.request(context, manager, accessoryDevice)) {
                    throw IOException("USB permission denied for ${accessoryDevice.deviceName}")
                }
                return@withContext openAccessoryDevice(manager, accessoryDevice)
            }
            val candidate = devices.firstOrNull(::isPhoneCandidate)
            if (candidate == null) {
                onStatus("Connect a phone running DriveOS via USB")
                delay(1_000)
                continue
            }
            onStatus("Requesting USB access to ${candidate.productName ?: candidate.deviceName}")
            if (!UsbPermission.request(context, manager, candidate)) {
                throw IOException("USB permission denied for ${candidate.deviceName}")
            }
            val version = switchToAccessoryMode(manager, candidate)
            if (version <= 0) {
                Log.i(TAG, "${candidate.deviceName} does not speak AOA; ignoring")
                ignored += candidate.deviceName
                continue
            }
            onStatus("Phone switching to accessory mode (AOA v$version)…")
            // Re-enumeration typically takes 0.5–3 s.
            withTimeoutOrNull(6_000) {
                while (manager.deviceList.values.none { Aoa.isAccessoryMode(it.vendorId, it.productId) }) delay(200)
            } ?: throw IOException("Phone did not re-enumerate in accessory mode")
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException()
    }

    private val ignored = mutableSetOf<String>()

    /** Excludes hubs, HID, mass storage, audio-only devices and devices that already refused AOA. */
    private fun isPhoneCandidate(d: UsbDevice): Boolean {
        if (d.deviceName in ignored) return false
        val excludedClasses = setOf(
            UsbConstants.USB_CLASS_HUB,
            UsbConstants.USB_CLASS_HID,
            UsbConstants.USB_CLASS_MASS_STORAGE,
            UsbConstants.USB_CLASS_AUDIO,
            UsbConstants.USB_CLASS_VIDEO,
            UsbConstants.USB_CLASS_PRINTER,
        )
        if (d.deviceClass in excludedClasses) return false
        if (d.interfaceCount == 0) return false
        return (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass !in excludedClasses }
    }

    /** Runs the AOA switch handshake. Returns the AOA protocol version (0 = unsupported / failed). */
    internal fun switchToAccessoryMode(manager: UsbManager, device: UsbDevice): Int {
        val conn = manager.openDevice(device) ?: return 0
        try {
            val buf = ByteArray(2)
            val n = conn.controlTransfer(Aoa.REQUEST_TYPE_IN, Aoa.ACCESSORY_GET_PROTOCOL, 0, 0, buf, 2, CONTROL_TIMEOUT_MS)
            val version = Aoa.parseProtocolVersion(buf, n)
            if (version < 1) return 0
            for ((index, value) in identity.strings()) {
                val payload = Aoa.stringPayload(value)
                val sent = conn.controlTransfer(Aoa.REQUEST_TYPE_OUT, Aoa.ACCESSORY_SEND_STRING, 0, index, payload, payload.size, CONTROL_TIMEOUT_MS)
                if (sent < 0) return 0
            }
            val started = conn.controlTransfer(Aoa.REQUEST_TYPE_OUT, Aoa.ACCESSORY_START, 0, 0, null, 0, CONTROL_TIMEOUT_MS)
            return if (started < 0) 0 else version
        } finally {
            conn.close()
        }
    }

    private fun openAccessoryDevice(manager: UsbManager, device: UsbDevice): ProjectionLink {
        val conn = manager.openDevice(device) ?: throw IOException("openDevice failed for ${device.deviceName}")
        val (intf, epIn, epOut) = findBulkInterface(device)
            ?: run { conn.close(); throw IOException("No AOA bulk interface on ${device.deviceName}") }
        if (!conn.claimInterface(intf, true)) {
            conn.close()
            throw IOException("claimInterface failed")
        }
        return StreamProjectionLink(
            transport = ProjectionTransport.USB_AOA,
            input = UsbBulkInputStream(conn, epIn),
            output = UsbBulkOutputStream(conn, epOut),
            peerName = device.productName ?: device.deviceName,
            onClose = {
                runCatching { conn.releaseInterface(intf) }
                runCatching { conn.close() }
            },
        )
    }

    private fun findBulkInterface(device: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
            }
            if (epIn != null && epOut != null) return Triple(intf, epIn, epOut)
        }
        return null
    }

    private companion object {
        const val TAG = "DriveOsAoaHost"
        const val CONTROL_TIMEOUT_MS = 1_000
    }
}

/**
 * Always reads the underlying stream with a full [chunk]-sized buffer: the f_accessory gadget driver requires reads
 * of at least the transfer size, so small reads from a framing parser would lose data.
 */
internal class ChunkedReadInputStream(private val raw: InputStream, chunk: Int) : InputStream() {
    private val buf = ByteArray(chunk)
    private var pos = 0
    private var limit = 0

    override fun read(): Int {
        if (!fill()) return -1
        return buf[pos++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, limit - pos)
        System.arraycopy(buf, pos, b, off, n)
        pos += n
        return n
    }

    override fun available(): Int = limit - pos

    override fun close() = raw.close()

    private fun fill(): Boolean {
        while (pos >= limit) {
            val n = raw.read(buf, 0, buf.size)
            if (n < 0) return false
            pos = 0
            limit = n
        }
        return true
    }
}

/** Blocking bulk-IN reader (timeout 0 = wait forever; closing the connection fails the transfer). */
internal class UsbBulkInputStream(
    private val conn: UsbDeviceConnection,
    private val ep: UsbEndpoint,
) : InputStream() {
    private val buf = ByteArray(Aoa.BULK_CHUNK)
    private var pos = 0
    private var limit = 0

    @Volatile
    private var closed = false

    override fun read(): Int {
        if (!fill()) return -1
        return buf[pos++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, limit - pos)
        System.arraycopy(buf, pos, b, off, n)
        pos += n
        return n
    }

    override fun close() { closed = true }

    private fun fill(): Boolean {
        while (pos >= limit) {
            if (closed) return false
            val n = conn.bulkTransfer(ep, buf, buf.size, 0)
            if (n < 0) {
                if (closed) return false
                throw EOFException("USB bulk read failed (device detached?)")
            }
            pos = 0
            limit = n
        }
        return true
    }
}

/** Bulk-OUT writer: ≤16 KiB transfers, plus a zero-length packet when a write ends on a max-packet boundary. */
internal class UsbBulkOutputStream(
    private val conn: UsbDeviceConnection,
    private val ep: UsbEndpoint,
) : OutputStream() {
    private val scratch = ByteArray(Aoa.BULK_CHUNK)

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    @SuppressLint("NewApi")
    override fun write(b: ByteArray, off: Int, len: Int) {
        var done = 0
        while (done < len) {
            val n = minOf(Aoa.BULK_CHUNK, len - done)
            val sent = if (Build.VERSION.SDK_INT >= 28) {
                conn.bulkTransfer(ep, b, off + done, n, WRITE_TIMEOUT_MS)
            } else {
                System.arraycopy(b, off + done, scratch, 0, n)
                conn.bulkTransfer(ep, scratch, n, WRITE_TIMEOUT_MS)
            }
            if (sent < 0) throw IOException("USB bulk write failed")
            done += sent
        }
        if (len > 0 && len % ep.maxPacketSize == 0) {
            conn.bulkTransfer(ep, scratch, 0, WRITE_TIMEOUT_MS) // ZLP terminates the transfer on the gadget side
        }
    }

    private companion object {
        const val WRITE_TIMEOUT_MS = 2_000
    }
}
