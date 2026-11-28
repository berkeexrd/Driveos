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

/** Turn-by-turn audio guidance mode. */
enum class VoiceGuidanceMode {
    /** Studio-mastered Neural AI voice pack (plus optional Cloud AI TTS API when configured). */
    AI_NEURAL,

    /** Highest-quality on-device Neural TTS announcing full street names. */
    NATURAL_TTS,

    /** Warm harmonic automotive chimes only (no speech). */
    CHIMES_ONLY,

    /** Completely silent. */
    MUTED,
}

/** Studio-mastered built-in Turkish Neural AI speaker voices. */
enum class NavVoiceProfile(val assetFolder: String) {
    /** Nisa (Supertonic 3 F2): calm, soft studio female voice (default). */
    NISA("nisa"),

    /** Defne (Pocket-TTS TR female_1): bright, energetic natural Turkish female voice. */
    DEFNE("defne"),

    /** Mert (Supertonic 3 M1): balanced, modern studio male voice. */
    MERT("mert"),
}

/**
 * Network endpoints and navigation presentation preferences used by :core:map.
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
    val voiceMode: VoiceGuidanceMode = VoiceGuidanceMode.AI_NEURAL,
    val voiceProfile: NavVoiceProfile = NavVoiceProfile.NISA,
    val customTtsUrl: String = "",
    val customTtsApiKey: String = "",
    val customTtsModel: String = DEFAULT_CUSTOM_TTS_MODEL,
    val customTtsVoice: String = DEFAULT_CUSTOM_TTS_VOICE,
) {
    /** Copy with trailing slashes removed and blank fields replaced by defaults. */
    fun normalized(): MapEndpoints = copy(
        tileJsonUrl = tileJsonUrl.cleanUrl(DEFAULT_TILEJSON_URL),
        nominatimUrl = nominatimUrl.cleanUrl(DEFAULT_NOMINATIM_URL),
        osrmUrl = osrmUrl.cleanUrl(OSRM_FOSSGIS_URL),
        valhallaUrl = valhallaUrl.cleanUrl(VALHALLA_FOSSGIS_URL),
        userAgent = userAgent.ifBlank { userAgentFor("dev") },
        customTtsUrl = customTtsUrl.trim().trimEnd('/'),
        customTtsApiKey = customTtsApiKey.trim(),
        customTtsModel = customTtsModel.trim().ifBlank { DEFAULT_CUSTOM_TTS_MODEL },
        customTtsVoice = customTtsVoice.trim().ifBlank { DEFAULT_CUSTOM_TTS_VOICE },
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
        const val DEFAULT_CUSTOM_TTS_MODEL = "gpt-4o-mini-tts"
        const val DEFAULT_CUSTOM_TTS_VOICE = "nova"

        fun userAgentFor(version: String): String = "DriveOS/$version (+$CONTACT_URL)"

        private fun String.cleanUrl(default: String): String {
            val t = trim().trimEnd('/')
            return if (t.startsWith("https://") || t.startsWith("http://")) t else default
        }
    }
}

/** Switchable endpoints for tiles, geocoding, routing, map style and AI voice guidance. */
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
            .putString(KEY_VOICE_MODE, e.voiceMode.name)
            .putString(KEY_VOICE_PROFILE, e.voiceProfile.name)
            .putString(KEY_CUSTOM_TTS_URL, e.customTtsUrl)
            .putString(KEY_CUSTOM_TTS_KEY, e.customTtsApiKey)
            .putString(KEY_CUSTOM_TTS_MODEL, e.customTtsModel)
            .putString(KEY_CUSTOM_TTS_VOICE, e.customTtsVoice)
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
        voiceMode = prefs.getString(KEY_VOICE_MODE, null)
            ?.let { name -> VoiceGuidanceMode.entries.firstOrNull { it.name == name } }
            ?: defaults.voiceMode,
        voiceProfile = prefs.getString(KEY_VOICE_PROFILE, null)
            ?.let { name -> NavVoiceProfile.entries.firstOrNull { it.name == name } }
            ?: defaults.voiceProfile,
        customTtsUrl = prefs.getString(KEY_CUSTOM_TTS_URL, null) ?: defaults.customTtsUrl,
        customTtsApiKey = prefs.getString(KEY_CUSTOM_TTS_KEY, null) ?: defaults.customTtsApiKey,
        customTtsModel = prefs.getString(KEY_CUSTOM_TTS_MODEL, null) ?: defaults.customTtsModel,
        customTtsVoice = prefs.getString(KEY_CUSTOM_TTS_VOICE, null) ?: defaults.customTtsVoice,
    ).normalized()

    companion object {
        const val PREFS_NAME = "driveos_map_services"
        private const val KEY_TILEJSON = "tilejson_url"
        private const val KEY_NOMINATIM = "nominatim_url"
        private const val KEY_ROUTING_PROVIDER = "routing_provider"
        private const val KEY_OSRM = "osrm_url"
        private const val KEY_VALHALLA = "valhalla_url"
        private const val KEY_MAP_STYLE = "map_style_preset"
        private const val KEY_VOICE_MODE = "voice_guidance_mode"
        private const val KEY_VOICE_PROFILE = "nav_voice_profile"
        private const val KEY_CUSTOM_TTS_URL = "custom_tts_url"
        private const val KEY_CUSTOM_TTS_KEY = "custom_tts_key"
        private const val KEY_CUSTOM_TTS_MODEL = "custom_tts_model"
        private const val KEY_CUSTOM_TTS_VOICE = "custom_tts_voice"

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
