package com.driveos.core.projection.transport

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** A DriveOS receiver found on the network (or entered manually). */
data class ProjectionPeer(
    val name: String,
    val host: String,
    val port: Int,
    val transport: com.driveos.core.model.ProjectionTransport,
)

/**
 * NSD / mDNS (`_driveos._tcp`) advertisement (sink) and discovery (source) for the Wi-Fi transport.
 * Works on any LAN or phone hotspot where multicast is not filtered; manual IP entry is the fallback.
 */
class NsdProjectionDiscovery(context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager?
    private val resolveExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "driveos-nsd-resolve").apply { isDaemon = true } }
    private val resolvePermit = Semaphore(1)

    val isSupported: Boolean get() = nsd != null

    /** Registers the sink service while the returned handle is open. */
    fun advertise(serviceName: String, port: Int): AutoCloseable {
        val manager = nsd ?: return AutoCloseable { }
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            serviceType = SERVICE_TYPE
            this.port = port
            setAttribute("v", "1")
            setAttribute("role", "sink")
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "NSD registered ${info.serviceName}") }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) { Log.w(TAG, "NSD register failed $errorCode") }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return AutoCloseable { runCatching { manager.unregisterService(listener) } }
    }

    /** Emits the current set of resolved receivers until the collector is cancelled. */
    fun discover(): Flow<List<ProjectionPeer>> = callbackFlow {
        val manager = nsd
        if (manager == null) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val peers = ConcurrentHashMap<String, ProjectionPeer>()
        fun publish() { trySend(peers.values.sortedBy { it.name }) }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = publish()
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "NSD discovery failed $errorCode")
                publish()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                resolve(manager, info) { resolved ->
                    val host = resolved.hostAddressCompat() ?: return@resolve
                    peers[resolved.serviceName] = ProjectionPeer(
                        resolved.serviceName,
                        host,
                        resolved.port,
                        com.driveos.core.model.ProjectionTransport.TCP_WIFI,
                    )
                    publish()
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                if (peers.remove(info.serviceName) != null) publish()
            }
        }
        manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { manager.stopServiceDiscovery(listener) } }
    }

    @Suppress("DEPRECATION")
    private fun resolve(manager: NsdManager, info: NsdServiceInfo, onResolved: (NsdServiceInfo) -> Unit) {
        if (Build.VERSION.SDK_INT >= 34) {
            manager.resolveService(info, resolveExecutor, resolveListener(onResolved) {})
        } else {
            // Pre-34 NsdManager allows only one in-flight resolve (FAILURE_ALREADY_ACTIVE otherwise):
            // serialize on our single thread, holding a permit until the callback fires.
            resolveExecutor.execute {
                if (!resolvePermit.tryAcquire(5, TimeUnit.SECONDS)) return@execute
                manager.resolveService(info, resolveListener(onResolved) { resolvePermit.release() })
            }
        }
    }

    private fun resolveListener(onResolved: (NsdServiceInfo) -> Unit, done: () -> Unit) =
        object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD resolve failed ${serviceInfo.serviceName}: $errorCode")
                done()
            }
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                done()
                onResolved(serviceInfo)
            }
        }

    @Suppress("DEPRECATION")
    private fun NsdServiceInfo.hostAddressCompat(): String? {
        val addr: InetAddress? = if (Build.VERSION.SDK_INT >= 34) hostAddresses.firstOrNull() else host
        return addr?.hostAddress
    }

    companion object {
        const val SERVICE_TYPE = "_driveos._tcp."
        private const val TAG = "DriveOsNsd"
    }
}
