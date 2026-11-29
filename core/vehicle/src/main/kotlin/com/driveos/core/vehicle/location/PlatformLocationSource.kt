package com.driveos.core.vehicle.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import com.driveos.core.model.LocationAvailability
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow

/** Platform-independent location sample (keeps the fusion logic unit-testable). */
data class LocationFix(
    val lat: Double,
    val lon: Double,
    /** Ground speed reported by the provider (m/s) or null when the provider has no speed. */
    val speedMps: Float?,
    /** Course over ground (deg) or null. */
    val bearingDeg: Float?,
    val accuracyM: Float?,
    /** Wall clock epoch ms of the fix. */
    val timeMs: Long,
    /** Monotonic ms (elapsedRealtime) of the fix, used for deltas. */
    val elapsedMs: Long,
    val provider: String,
) {
    val isGps: Boolean get() = provider == LocationManager.GPS_PROVIDER
}

/**
 * Framework [LocationManager] source (no Play Services, A-002/A-003). Uses GPS plus the network and (API 31+)
 * fused platform providers when present; the repository prefers GPS fixes and only falls back to the others
 * when GPS is silent (tunnels, cold start).
 */
@Singleton
class PlatformLocationSource @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val locationManager: LocationManager? =
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private val _availability = MutableStateFlow(computeAvailability())
    val availability: StateFlow<LocationAvailability> = _availability.asStateFlow()

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun refreshAvailability(): LocationAvailability = computeAvailability().also { _availability.value = it }

    private fun computeAvailability(): LocationAvailability {
        val lm = locationManager ?: return LocationAvailability.UNAVAILABLE
        if (!hasPermission()) return LocationAvailability.PERMISSION_DENIED
        val providers = runCatching { lm.allProviders }.getOrDefault(emptyList())
        if (providers.isEmpty()) return LocationAvailability.UNAVAILABLE
        val anyEnabled = candidateProviders(lm).isNotEmpty()
        return if (anyEnabled) LocationAvailability.AVAILABLE else LocationAvailability.PROVIDER_DISABLED
    }

    private fun candidateProviders(lm: LocationManager): List<String> {
        val all = runCatching { lm.allProviders }.getOrDefault(emptyList())
        val wanted = buildList {
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        }
        return wanted.filter { it in all && runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
    }

    /**
     * Hot-while-collected stream of fixes at [intervalMs]. Completes immediately (no emissions) without permission;
     * availability is reported through [availability].
     */
    @SuppressLint("MissingPermission")
    fun fixes(intervalMs: Long): Flow<LocationFix> = callbackFlow {
        val lm = locationManager
        val status = refreshAvailability()
        if (lm == null || status == LocationAvailability.PERMISSION_DENIED || status == LocationAvailability.UNAVAILABLE) {
            close()
            awaitClose { }
            return@callbackFlow
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(location.toFix())
            }

            override fun onProviderEnabled(provider: String) {
                refreshAvailability()
            }

            override fun onProviderDisabled(provider: String) {
                refreshAvailability()
            }

            @Deprecated("Deprecated in API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        // Register on all known providers (enabled or not) so enabling one later starts delivering fixes.
        val all = runCatching { lm.allProviders }.getOrDefault(emptyList())
        val providers = buildList {
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        }.filter { it in all }
        // Seed with a recent last-known fix so the UI is not empty on cold start.
        providers.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .filter { SystemClock.elapsedRealtime() - it.elapsedRealtimeNanos / 1_000_000 < LAST_KNOWN_MAX_AGE_MS }
            .maxByOrNull { it.elapsedRealtimeNanos }
            ?.let { trySend(it.toFix()) }
        for (p in providers) {
            try {
                // Real 1 Hz GNSS chips tick around 990-1010 ms; requesting exactly 1000 ms on Android 10/11
                // head-unit HALs frequently drops epochs < 1000 ms and causes 2 s position jumps.
                val effectiveIntervalMs = if (p == LocationManager.GPS_PROVIDER && intervalMs <= 1_000L) {
                    minOf(intervalMs, GPS_NYQUIST_INTERVAL_MS)
                } else {
                    intervalMs
                }
                lm.requestLocationUpdates(p, effectiveIntervalMs, 0f, listener, Looper.getMainLooper())
            } catch (e: SecurityException) {
                refreshAvailability()
            } catch (e: IllegalArgumentException) {
                // Provider vanished between query and request; ignore.
            }
        }
        awaitClose { runCatching { lm.removeUpdates(listener) } }
    }

    private fun Location.toFix(): LocationFix = LocationFix(
        lat = latitude,
        lon = longitude,
        speedMps = if (hasSpeed()) speed else null,
        bearingDeg = if (hasBearing()) bearing else null,
        accuracyM = if (hasAccuracy()) accuracy else null,
        timeMs = time,
        elapsedMs = elapsedRealtimeNanos / 1_000_000,
        provider = provider ?: "unknown",
    )

    private companion object {
        const val LAST_KNOWN_MAX_AGE_MS = 2 * 60_000L
        const val GPS_NYQUIST_INTERVAL_MS = 500L
    }
}
