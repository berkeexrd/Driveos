package com.driveos.core.projection.transport

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.driveos.core.model.ProjectionTransport
import java.io.IOException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Wi-Fi Direct (P2P) transport: the sink creates a P2P group and advertises a DNS-SD service
 * (`_driveos._tcp`, TXT `port`), the source discovers it, joins the group and connects over TCP to the group
 * owner. Requires `NEARBY_WIFI_DEVICES` (API 33+) or `ACCESS_FINE_LOCATION` (API ≤ 32) at runtime.
 */
@SuppressLint("MissingPermission") // every entry point checks permissions via availability()
class WifiDirectTransport(private val context: Context) {
    private val manager: WifiP2pManager? = context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager?

    fun availability(): TransportAvailability {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) || manager == null) {
            return TransportAvailability.Unavailable("This device does not support Wi-Fi Direct")
        }
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
            return TransportAvailability.Unavailable("Wi-Fi Direct needs the ${permission.substringAfterLast('.')} permission")
        }
        return TransportAvailability.Available
    }

    private fun channel(): WifiP2pManager.Channel =
        manager?.initialize(context, Looper.getMainLooper(), null) ?: throw IOException("Wi-Fi Direct unavailable")

    /** SINK: creates the group + DNS-SD advertisement. Close the handle to tear both down. */
    suspend fun advertiseAsSink(serviceName: String, port: Int): AutoCloseable {
        val m = manager ?: throw IOException("Wi-Fi Direct unavailable")
        val ch = channel()
        // A stale group from a previous session makes createGroup fail with BUSY; remove it first (best effort).
        runCatching { action { m.removeGroup(ch, it) } }
        action { m.createGroup(ch, it) }
        val service = WifiP2pDnsSdServiceInfo.newInstance(serviceName, SERVICE_TYPE, mapOf("port" to port.toString(), "v" to "1"))
        action { m.addLocalService(ch, service, it) }
        return AutoCloseable {
            m.removeLocalService(ch, service, null)
            m.removeGroup(ch, null)
            if (Build.VERSION.SDK_INT >= 27) ch.close()
        }
    }

    /** SOURCE: discovers DriveOS receivers via DNS-SD; emits a growing list until cancelled. */
    fun discover(): Flow<List<ProjectionPeer>> = callbackFlow {
        val m = manager ?: run { trySend(emptyList()); close(); return@callbackFlow }
        val ch = channel()
        val ports = HashMap<String, Int>()
        val peers = LinkedHashMap<String, ProjectionPeer>()
        m.setDnsSdResponseListeners(
            ch,
            { instanceName, registrationType, device: WifiP2pDevice ->
                if (registrationType.startsWith(SERVICE_TYPE)) {
                    val port = ports[device.deviceAddress] ?: ProjectionPorts.TCP_SINK
                    peers[device.deviceAddress] = ProjectionPeer(instanceName, device.deviceAddress, port, ProjectionTransport.WIFI_DIRECT)
                    trySend(peers.values.toList())
                }
            },
            { _, txt, device ->
                txt["port"]?.toIntOrNull()?.let { ports[device.deviceAddress] = it }
            },
        )
        val request = WifiP2pDnsSdServiceRequest.newInstance()
        try {
            action { m.addServiceRequest(ch, request, it) }
            action { m.discoverServices(ch, it) }
        } catch (e: IOException) {
            close(e)
            return@callbackFlow
        }
        trySend(emptyList())
        awaitClose {
            m.removeServiceRequest(ch, request, null)
            if (Build.VERSION.SDK_INT >= 27) ch.close()
        }
    }

    /**
     * SOURCE: joins the receiver's group ([peer.host] = P2P MAC address) and connects TCP to the group owner.
     * The P2P group stays up while the returned link is open.
     */
    suspend fun connect(peer: ProjectionPeer, timeoutMs: Long = 30_000): ProjectionLink {
        val m = manager ?: throw IOException("Wi-Fi Direct unavailable")
        val ch = channel()
        val config = WifiP2pConfig().apply {
            deviceAddress = peer.host
            groupOwnerIntent = 0 // we want the head unit to stay group owner
            @Suppress("DEPRECATION")
            wps.setup = WpsInfo.PBC
        }
        val info = withTimeout(timeoutMs) {
            action { m.connect(ch, config, it) }
            connectionInfo(m, ch).filter { it.groupFormed && it.groupOwnerAddress != null }.first()
        }
        val link = connectTcp(info.groupOwnerAddress, peer.port, ProjectionTransport.WIFI_DIRECT)
        return StreamProjectionLink(ProjectionTransport.WIFI_DIRECT, link.input, link.output, "${peer.name} (P2P)") {
            link.close()
            m.removeGroup(ch, null)
            if (Build.VERSION.SDK_INT >= 27) ch.close()
        }
    }

    private fun connectionInfo(m: WifiP2pManager, ch: WifiP2pManager.Channel): Flow<WifiP2pInfo> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                m.requestConnectionInfo(ch) { info -> if (info != null) trySend(info) }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        m.requestConnectionInfo(ch) { info -> if (info != null) trySend(info) }
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }

    private suspend fun action(block: (WifiP2pManager.ActionListener) -> Unit) = suspendCancellableCoroutine { cont ->
        block(object : WifiP2pManager.ActionListener {
            override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
            override fun onFailure(reason: Int) {
                val text = when (reason) {
                    WifiP2pManager.P2P_UNSUPPORTED -> "P2P unsupported"
                    WifiP2pManager.BUSY -> "Wi-Fi Direct busy"
                    WifiP2pManager.NO_SERVICE_REQUESTS -> "no service requests"
                    else -> "Wi-Fi Direct error $reason"
                }
                if (cont.isActive) cont.resumeWithException(IOException(text))
            }
        })
    }

    companion object {
        /** DNS-SD registration type (WifiP2pDnsSdServiceInfo appends the transport/domain). */
        const val SERVICE_TYPE = "_driveos._tcp"
    }
}
