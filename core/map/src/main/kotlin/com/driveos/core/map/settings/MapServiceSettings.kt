package com.driveos.core.map.settings

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.Immutable
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Routing backend. Both speak to FOSSGIS public instances by default. */
enum class RoutingProvider { OSRM, VALHALLA }

/** User-selectable in-app map visual style. */
enum class MapStylePreset {
    /** Automatically switches between DriveOS Bright (day) and DriveOS Dark 3D (night). */
    AUTO,

    /** Google/Yandex-style bright daytime 3D vector cartography with colorful highways & POI icons. */
    BRIGHT,

    /** High-contrast dark 3D automotive cockpit map. */
    DARK,

    /** Real satellite imagery overlaid with translucent roads, shields, and Turkish labels. */
    SATELLITE,
}

/**
 * Network endpoints used by :core:map. Stored in settings so every public service can be switched **without an
 * app update** (Nominatim usage policy, A-012/A-013).
 *
 * @property tileJsonUrl OpenMapTiles-schema TileJSON (vector tiles for both renderers).
 * @property nominatimUrl base URL; `/search` and `/reverse` are appended.
 * @property osrmUrl base URL including the profile prefix used by the server (FOSSGIS: `.../routed-car`);
 *   `/route/v1/driving/...` is appended.
 * @property valhallaUrl base URL; `/route` is appended.
 * @property userAgent identifying User-Agent sent with every request (stock library UAs are not acceptable).
 * @property mapStyle selected visual style preset for the embedded DriveOS map.
 */
@Immutable
data class MapEndpoints(
    val tileJsonUrl: String = DEFAULT_TILEJSON_URL,
    val nominatimUrl: String = DEFAULT_NOMINATIM_URL,
    val routingProvider: RoutingProvider = RoutingProvider.OSRM,
    val osrmUrl: String = OSRM_FOSSGIS_URL,
    val valhallaUrl: String = VALHALLA_FOSSGIS_URL,
    val userAgent: String = userAgentFor("dev"),
    val mapStyle: MapStylePreset = MapStylePreset.AUTO,
) {
    /** Copy with trailing slashes removed and blank fields replaced by defaults. */
    fun normalized(): MapEndpoints = copy(
        tileJsonUrl = tileJsonUrl.cleanUrl(DEFAULT_TILEJSON_URL),
        nominatimUrl = nominatimUrl.cleanUrl(DEFAULT_NOMINATIM_URL),
        osrmUrl = osrmUrl.cleanUrl(OSRM_FOSSGIS_URL),
        valhallaUrl = valhallaUrl.cleanUrl(VALHALLA_FOSSGIS_URL),
        userAgent = userAgent.ifBlank { userAgentFor("dev") },
    )

    companion object {
        const val DEFAULT_TILEJSON_URL = "https://tiles.openfreemap.org/planet"
        const val DEFAULT_NOMINATIM_URL = "https://nominatim.openstreetmap.org"

        /** Default (FOSSGIS, car profile) per COMPLIANCE §3. */
        const val OSRM_FOSSGIS_URL = "https://routing.openstreetmap.de/routed-car"

        /** Project-OSRM demo server: development only, never a default. */
        const val OSRM_PROJECT_DEMO_URL = "https://router.project-osrm.org"
        const val VALHALLA_FOSSGIS_URL = "https://valhalla1.openstreetmap.de"
        const val CONTACT_URL = "https://github.com/berkeexrd/Driveos"

        fun userAgentFor(version: String): String = "DriveOS/$version (+$CONTACT_URL)"

        private fun String.cleanUrl(default: String): String {
            val t = trim().trimEnd('/')
            return if (t.startsWith("https://") || t.startsWith("http://")) t else default
        }
    }
}

/** Switchable endpoints for tiles, geocoding and routing. Bind [SharedPrefsMapServiceSettings] in the app. */
interface MapServiceSettings {
    val endpoints: StateFlow<MapEndpoints>

    /** Atomically updates and persists the endpoints (values are [MapEndpoints.normalized]). */
    fun update(transform: (MapEndpoints) -> MapEndpoints)

    fun resetToDefaults()
}

/**
 * [SharedPreferences]-backed settings (synchronous read at construction keeps the very first request on the
 * configured endpoint). Several instances in one process stay coherent through the change listener.
 */
@Singleton
class SharedPrefsMapServiceSettings @Inject constructor(
    @ApplicationContext context: Context,
) : MapServiceSettings {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val defaults = MapEndpoints(userAgent = MapEndpoints.userAgentFor(appVersion(context)))
    private val state = MutableStateFlow(read())

    // Strong reference: SharedPreferences only keeps listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> state.value = read() }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    override val endpoints: StateFlow<MapEndpoints> = state.asStateFlow()

    override fun update(transform: (MapEndpoints) -> MapEndpoints) {
        var next: MapEndpoints? = null
        state.update { current -> transform(current).normalized().copy(userAgent = defaults.userAgent).also { next = it } }
        val e = next ?: return
        prefs.edit()
            .putString(KEY_TILEJSON, e.tileJsonUrl)
            .putString(KEY_NOMINATIM, e.nominatimUrl)
            .putString(KEY_ROUTING_PROVIDER, e.routingProvider.name)
            .putString(KEY_OSRM, e.osrmUrl)
            .putString(KEY_VALHALLA, e.valhallaUrl)
            .putString(KEY_MAP_STYLE, e.mapStyle.name)
            .apply()
    }

    override fun resetToDefaults() {
        prefs.edit().clear().apply()
        state.value = defaults
    }

    private fun read(): MapEndpoints = MapEndpoints(
        tileJsonUrl = prefs.getString(KEY_TILEJSON, null) ?: defaults.tileJsonUrl,
        nominatimUrl = prefs.getString(KEY_NOMINATIM, null) ?: defaults.nominatimUrl,
        routingProvider = prefs.getString(KEY_ROUTING_PROVIDER, null)
            ?.let { name -> RoutingProvider.entries.firstOrNull { it.name == name } }
            ?: defaults.routingProvider,
        osrmUrl = prefs.getString(KEY_OSRM, null) ?: defaults.osrmUrl,
        valhallaUrl = prefs.getString(KEY_VALHALLA, null) ?: defaults.valhallaUrl,
        userAgent = defaults.userAgent,
        mapStyle = prefs.getString(KEY_MAP_STYLE, null)
            ?.let { name -> MapStylePreset.entries.firstOrNull { it.name == name } }
            ?: defaults.mapStyle,
    ).normalized()

    companion object {
        const val PREFS_NAME = "driveos_map_services"
        private const val KEY_TILEJSON = "tilejson_url"
        private const val KEY_NOMINATIM = "nominatim_url"
        private const val KEY_ROUTING_PROVIDER = "routing_provider"
        private const val KEY_OSRM = "osrm_url"
        private const val KEY_VALHALLA = "valhalla_url"
        private const val KEY_MAP_STYLE = "map_style_preset"

        internal fun appVersion(context: Context): String = try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            info.versionName?.takeIf { it.isNotBlank() } ?: "dev"
        } catch (_: Exception) {
            "dev"
        }
    }
}

/** Non-persistent implementation for tests and previews. */
class InMemoryMapServiceSettings(initial: MapEndpoints = MapEndpoints()) : MapServiceSettings {
    private val state = MutableStateFlow(initial.normalized())
    override val endpoints: StateFlow<MapEndpoints> = state.asStateFlow()

    override fun update(transform: (MapEndpoints) -> MapEndpoints) {
        state.update { transform(it).normalized() }
    }

    override fun resetToDefaults() {
        state.value = MapEndpoints()
    }
}
