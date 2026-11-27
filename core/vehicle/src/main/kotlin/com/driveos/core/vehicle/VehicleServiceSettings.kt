package com.driveos.core.vehicle

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-configurable endpoints/devices for :core:vehicle network & OBD features (switchable without an app
 * update, COMPLIANCE §3). Persisted in a private SharedPreferences file (this module must not depend on
 * :core:data's DataStore).
 */
data class VehicleServiceConfig(
    /** Overpass API interpreter endpoint used for OSM `maxspeed` lookups. */
    val overpassUrl: String = DEFAULT_OVERPASS_URL,
    /** Open-Meteo forecast endpoint (current temperature fallback, A-018). */
    val openMeteoUrl: String = DEFAULT_OPEN_METEO_URL,
    /** Speed-limit lookups enabled (network egress opt-out). */
    val speedLimitLookupEnabled: Boolean = true,
    /** Weather fallback enabled (network egress opt-out). */
    val weatherLookupEnabled: Boolean = true,
    /** Default Wi-Fi ELM327 address. */
    val obdWifiHost: String = DEFAULT_OBD_WIFI_HOST,
    val obdWifiPort: Int = DEFAULT_OBD_WIFI_PORT,
) {
    companion object {
        const val DEFAULT_OVERPASS_URL = "https://overpass-api.de/api/interpreter"
        const val DEFAULT_OPEN_METEO_URL = "https://api.open-meteo.com/v1/forecast"
        const val DEFAULT_OBD_WIFI_HOST = "192.168.0.10"
        const val DEFAULT_OBD_WIFI_PORT = 35000
    }
}

@Singleton
class VehicleServiceSettings @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences("driveos_vehicle_services", Context.MODE_PRIVATE)
    }

    private val _config = MutableStateFlow(read())
    val config: StateFlow<VehicleServiceConfig> = _config.asStateFlow()

    /** Identifying User-Agent required by OSM-ecosystem services (never a stock library UA). */
    val userAgent: String by lazy {
        val version = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "dev"
        "DriveOS/$version (Android ${Build.VERSION.RELEASE}; +https://github.com/berkeexrd/Driveos)"
    }

    fun update(transform: (VehicleServiceConfig) -> VehicleServiceConfig) {
        val next = transform(_config.value)
        prefs.edit()
            .putString(KEY_OVERPASS, next.overpassUrl)
            .putString(KEY_OPEN_METEO, next.openMeteoUrl)
            .putBoolean(KEY_SPEED_LIMIT, next.speedLimitLookupEnabled)
            .putBoolean(KEY_WEATHER, next.weatherLookupEnabled)
            .putString(KEY_OBD_HOST, next.obdWifiHost)
            .putInt(KEY_OBD_PORT, next.obdWifiPort)
            .apply()
        _config.value = next
    }

    private fun read(): VehicleServiceConfig {
        val p = runCatching { prefs }.getOrNull() ?: return VehicleServiceConfig()
        val d = VehicleServiceConfig()
        return VehicleServiceConfig(
            overpassUrl = p.getString(KEY_OVERPASS, null) ?: d.overpassUrl,
            openMeteoUrl = p.getString(KEY_OPEN_METEO, null) ?: d.openMeteoUrl,
            speedLimitLookupEnabled = p.getBoolean(KEY_SPEED_LIMIT, d.speedLimitLookupEnabled),
            weatherLookupEnabled = p.getBoolean(KEY_WEATHER, d.weatherLookupEnabled),
            obdWifiHost = p.getString(KEY_OBD_HOST, null) ?: d.obdWifiHost,
            obdWifiPort = p.getInt(KEY_OBD_PORT, d.obdWifiPort),
        )
    }

    internal fun hasPermission(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val KEY_OVERPASS = "overpass_url"
        const val KEY_OPEN_METEO = "open_meteo_url"
        const val KEY_SPEED_LIMIT = "speed_limit_lookup"
        const val KEY_WEATHER = "weather_lookup"
        const val KEY_OBD_HOST = "obd_wifi_host"
        const val KEY_OBD_PORT = "obd_wifi_port"
    }
}
