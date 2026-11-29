package com.driveos.core.vehicle.voice

import com.driveos.core.model.AiAssistantConfig
import com.driveos.core.model.DayNightMode
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DockDestination
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.VoiceCommand
import com.driveos.core.model.VoiceMapAction
import com.driveos.core.model.VolumeAction
import com.driveos.core.vehicle.VehicleServiceSettings
import com.driveos.core.vehicle.util.SimpleHttp
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Live vehicle & session snapshot injected into the AI copilot prompt for situational awareness. */
data class CopilotContext(
    val speedKph: Int? = null,
    val speedLimitKph: Int? = null,
    val activeRouteSummary: String? = null,
    val nowPlaying: String? = null,
    val outsideTempC: Int? = null,
    val currentTimeText: String? = null,
)

/** Structured output from [AiAssistantEngine]: a spoken answer plus an optional executable DriveOS action. */
data class AiDecision(
    val reply: String,
    val action: VoiceCommand? = null,
    val succeeded: Boolean = true,
)

/**
 * Hybrid AI assistant brain for DriveOS:
 * - When an OpenAI-compatible LLM endpoint is configured (Gemini, Groq, OpenAI, OpenRouter, Ollama),
 *   runs multi-turn conversational completions with structured JSON tool-calling that maps directly
 *   onto DriveOS's real car actions.
 * - When no remote API key is configured, handles conversational greetings/help offline and answers
 *   general knowledge questions via the free Turkish/English Wikipedia REST summary API.
 * - Also provides live Open-Meteo weather forecasts using the car's GPS position or requested city.
 */
@Singleton
class AiAssistantEngine @Inject constructor(
    private val settings: VehicleServiceSettings,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val historyLock = Any()
    private val conversationHistory = ArrayDeque<Pair<String, String>>() // role -> content

    fun clearHistory() {
        synchronized(historyLock) { conversationHistory.clear() }
    }

    /**
     * Resolves an open-ended user utterance via remote LLM (if configured) or built-in assistant &
     * Wikipedia knowledge fallback. Returns null if the utterance is unrecognized nonsense with no answer.
     */
    suspend fun ask(
        userPrompt: String,
        language: VoiceLanguage,
        context: CopilotContext,
    ): AiDecision? {
        val aiCfg = settings.config.value.aiAssistant
        if (aiCfg.hasRemoteLlm) {
            val remote = askRemoteLlm(aiCfg, userPrompt, language, context)
            if (remote != null) return remote
        }

        // Offline conversational greetings / capabilities / gratitude
        handleLocalConversation(userPrompt, language)?.let { return it }

        // Free zero-key Wikipedia factual summary fallback for genuine questions
        if (aiCfg.enabled && looksLikeKnowledgeQuestion(userPrompt)) {
            val wiki = queryWikipediaSummary(userPrompt, language)
            if (wiki != null) return AiDecision(reply = wiki, action = null, succeeded = true)
        }
        return null
    }

    /** Fetches live current weather & daily high/low from Open-Meteo for [point]. */
    suspend fun fetchWeatherReport(
        point: GeoPoint,
        placeName: String?,
        language: VoiceLanguage,
    ): String? = withContext(ioDispatcher) {
        val cfg = settings.config.value
        if (!cfg.weatherLookupEnabled) return@withContext null
        val url = "${cfg.openMeteoUrl.trimEnd('/')}?latitude=${String.format(Locale.US, "%.4f", point.lat)}" +
            "&longitude=${String.format(Locale.US, "%.4f", point.lon)}" +
            "&current=temperature_2m,weather_code,wind_speed_10m" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&forecast_days=1&timezone=auto"
        runCatching {
            val raw = SimpleHttp.request(
                url = url,
                userAgent = settings.userAgent,
                connectTimeoutMs = 5_000,
                readTimeoutMs = 6_000,
                maxBytes = 128_000,
            )
            formatOpenMeteoReport(raw, placeName, language)
        }.getOrNull()
    }

    private suspend fun askRemoteLlm(
        cfg: AiAssistantConfig,
        userPrompt: String,
        language: VoiceLanguage,
        context: CopilotContext,
    ): AiDecision? = withContext(ioDispatcher) {
        val historySnapshot = synchronized(historyLock) { conversationHistory.toList() }
        val systemPrompt = buildSystemPrompt(language, context)
        val payload = buildJsonObject {
            put("model", cfg.model.ifBlank { AiAssistantConfig.DEFAULT_MODEL })
            put("temperature", 0.35)
            put("max_tokens", 280)
            put(
                "messages",
                buildJsonArray {
                    add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
                    for ((role, content) in historySnapshot) {
                        add(buildJsonObject { put("role", role); put("content", content) })
                    }
                    add(buildJsonObject { put("role", "user"); put("content", userPrompt) })
                },
            )
        }.toString()

        val headers = buildMap {
            if (cfg.apiKey.isNotBlank()) {
                put("Authorization", "Bearer ${cfg.apiKey}")
            }
        }

        val rawBody = runCatching {
            SimpleHttp.request(
                url = cfg.apiUrl,
                userAgent = settings.userAgent,
                method = "POST",
                body = payload,
                contentType = "application/json",
                connectTimeoutMs = 7_000,
                readTimeoutMs = 14_000,
                maxBytes = 512_000,
                headers = headers,
            )
        }.getOrNull() ?: return@withContext null

        val assistantText = extractChatCompletionText(rawBody) ?: return@withContext null
        val parsed = parseStructuredDecision(assistantText, language)

        synchronized(historyLock) {
            conversationHistory.addLast("user" to userPrompt)
            conversationHistory.addLast("assistant" to parsed.reply)
            while (conversationHistory.size > MAX_HISTORY_MESSAGES) {
                conversationHistory.removeFirst()
            }
        }
        parsed
    }

    internal fun parseStructuredDecision(rawText: String, language: VoiceLanguage): AiDecision {
        val trimmed = rawText.trim()
        val jsonCandidate = extractJsonObjectString(trimmed)
        if (jsonCandidate != null) {
            val obj = runCatching { json.parseToJsonElement(jsonCandidate).jsonObject }.getOrNull()
            if (obj != null) {
                val reply = obj["reply"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val actionName = obj["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
                val arg = obj["arg"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val cmd = mapToolActionToCommand(actionName, arg, language)
                if (reply.isNotEmpty() || cmd != null) {
                    val safeReply = reply.ifEmpty {
                        if (language == VoiceLanguage.TR) "Tamam, hemen yapıyorum." else "Done."
                    }
                    return AiDecision(reply = safeReply, action = cmd, succeeded = true)
                }
            }
        }
        // Fallback: model replied in plain conversational prose
        val cleanProse = trimmed.replace(Regex("[*#`]+"), "").replace(Regex("\\s+"), " ").trim()
        return AiDecision(reply = cleanProse.take(360), action = null, succeeded = cleanProse.isNotEmpty())
    }

    internal fun mapToolActionToCommand(action: String?, arg: String, language: VoiceLanguage): VoiceCommand? {
        if (action.isNullOrBlank() || action == "none" || action == "null") return null
        return when (action) {
            "navigate_home" -> VoiceCommand.NavigateHome
            "navigate_work" -> VoiceCommand.NavigateWork
            "navigate_to" -> arg.takeIf { it.isNotEmpty() }?.let { VoiceCommand.NavigateTo(it) }
            "search_nearby" -> arg.takeIf { it.isNotEmpty() }?.let { VoiceCommand.SearchNearby(it, it) }
            "cancel_navigation" -> VoiceCommand.CancelNavigation
            "route_status" -> VoiceCommand.QueryRouteStatus
            "play_music" -> if (arg.isNotEmpty()) VoiceCommand.PlayMusic(arg) else VoiceCommand.MediaPlay
            "media_play" -> VoiceCommand.MediaPlay
            "media_pause" -> VoiceCommand.MediaPause
            "media_next" -> VoiceCommand.MediaNext
            "media_previous" -> VoiceCommand.MediaPrevious
            "now_playing" -> VoiceCommand.QueryNowPlaying
            "volume_up" -> VoiceCommand.AdjustVolume(VolumeAction.UP)
            "volume_down" -> VoiceCommand.AdjustVolume(VolumeAction.DOWN)
            "volume_mute" -> VoiceCommand.AdjustVolume(VolumeAction.MUTE)
            "volume_unmute" -> VoiceCommand.AdjustVolume(VolumeAction.UNMUTE)
            "volume_set" -> arg.filter { it.isDigit() }.toIntOrNull()?.let {
                VoiceCommand.AdjustVolume(VolumeAction.SET, it.coerceIn(0, 100))
            }
            "call_contact" -> arg.takeIf { it.isNotEmpty() }?.let { VoiceCommand.CallContact(it) }
            "dial_number" -> arg.filter { it.isDigit() || it == '+' }.takeIf { it.length >= 3 }?.let { VoiceCommand.DialNumber(it) }
            "open_app" -> arg.takeIf { it.isNotEmpty() }?.let { VoiceCommand.OpenApp(it) }
            "open_panel" -> when (arg.lowercase(Locale.ROOT)) {
                "camera", "kamera" -> VoiceCommand.OpenPanel(DockDestination.CAMERA)
                "settings", "ayarlar" -> VoiceCommand.OpenPanel(DockDestination.SETTINGS)
                "phone", "telefon" -> VoiceCommand.OpenPanel(DockDestination.PHONE)
                "media", "medya" -> VoiceCommand.OpenPanel(DockDestination.MEDIA)
                "apps", "uygulamalar" -> VoiceCommand.OpenPanel(DockDestination.APPS)
                "vehicle", "arac" -> VoiceCommand.OpenPanel(DockDestination.VEHICLE)
                "map", "home", "harita" -> VoiceCommand.OpenPanel(null)
                else -> null
            }
            "set_theme" -> when (arg.lowercase(Locale.ROOT)) {
                "night", "dark", "gece" -> VoiceCommand.SetThemeMode(DayNightMode.NIGHT)
                "day", "light", "gunduz" -> VoiceCommand.SetThemeMode(DayNightMode.DAY)
                "auto", "otomatik" -> VoiceCommand.SetThemeMode(DayNightMode.AUTO)
                else -> null
            }
            "set_map_style" -> when (arg.lowercase(Locale.ROOT)) {
                "satellite", "uydu" -> VoiceCommand.SetMapStyle("SATELLITE")
                "dark", "gece" -> VoiceCommand.SetMapStyle("DARK")
                "bright", "day", "gunduz" -> VoiceCommand.SetMapStyle("BRIGHT")
                else -> VoiceCommand.SetMapStyle("AUTO")
            }
            "map_control" -> when (arg.lowercase(Locale.ROOT)) {
                "zoom_in" -> VoiceCommand.MapControl(VoiceMapAction.ZOOM_IN)
                "zoom_out" -> VoiceCommand.MapControl(VoiceMapAction.ZOOM_OUT)
                "recenter" -> VoiceCommand.MapControl(VoiceMapAction.RECENTER)
                "overview" -> VoiceCommand.MapControl(VoiceMapAction.OVERVIEW)
                "toggle_3d" -> VoiceCommand.MapControl(VoiceMapAction.TOGGLE_3D)
                "show_buildings" -> VoiceCommand.MapControl(VoiceMapAction.SHOW_BUILDINGS)
                "hide_buildings" -> VoiceCommand.MapControl(VoiceMapAction.HIDE_BUILDINGS)
                else -> null
            }
            "nav_voice_mute" -> VoiceCommand.SetNavVoiceMuted(true)
            "nav_voice_unmute" -> VoiceCommand.SetNavVoiceMuted(false)
            "read_messages" -> VoiceCommand.ReadLastMessage
            "weather" -> VoiceCommand.QueryWeather(arg.takeIf { it.isNotEmpty() })
            else -> null
        }
    }

    private fun handleLocalConversation(prompt: String, language: VoiceLanguage): AiDecision? {
        val f = VoiceCommandParser.normalizeForMatch(prompt)
        return when {
            f in setOf("merhaba", "selam", "selamlar", "gunaydin", "iyi aksamlar", "iyi geceler", "hey", "hello", "hi") -> {
                val reply = if (language == VoiceLanguage.TR) {
                    "Merhaba! DriveOS asistanı hazırım. Yol tarifi, müzik, arama, hava durumu veya araç kontrolü için söylemen yeterli."
                } else {
                    "Hello! DriveOS assistant is ready. Ask for directions, music, calls, weather, or car controls."
                }
                AiDecision(reply)
            }
            f in setOf("nasilsin", "naber", "ne haber", "how are you") -> {
                val reply = if (language == VoiceLanguage.TR) {
                    "İyiyim, yolun açık olsun! Nereye gidelim ya da ne açayım?"
                } else {
                    "Doing great! Safe travels. Where shall we head or what can I play?"
                }
                AiDecision(reply)
            }
            f in setOf("tesekkurler", "tesekkur ederim", "sag ol", "sagol", "eyvallah", "thanks", "thank you") -> {
                val reply = if (language == VoiceLanguage.TR) "Rica ederim, iyi sürüşler!" else "You're welcome, drive safe!"
                AiDecision(reply)
            }
            "neler yapabilirsin" in f || "ne yapabilirsin" in f || "yardim" == f || "what can you do" in f || "help" == f -> {
                val reply = if (language == VoiceLanguage.TR) {
                    "İstediğin yere rota çizebilir, en yakın benzinlik veya eczaneyi bulabilir, Spotify veya YouTube'da şarkı çalabilir, rehberden arama yapabilir, ses seviyesini, temayı, kamerayı ve haritayı kontrol edebilir, hava durumunu ve genel sorularını yanıtlayabilirim."
                } else {
                    "I can navigate anywhere, find nearby fuel or pharmacies, play artists or songs, call contacts, adjust volume, switch themes or map views, open apps, check weather, and answer questions."
                }
                AiDecision(reply)
            }
            else -> null
        }
    }

    private fun looksLikeKnowledgeQuestion(raw: String): Boolean {
        val f = VoiceCommandParser.normalizeForMatch(raw)
        if (f.length < 4 || f in setOf("do a barrel roll")) return false
        val cues = listOf(
            "kimdir", "nedir", "nerede", "nerededir", "ne zaman", "nasil", "neden", "nicin",
            "kac ", "kactir", "hakkinda", "bilgi ver", "anlat",
            "who is", "what is", "where is", "when was", "how many", "tell me about", "define ",
        )
        return raw.trimEnd().endsWith("?") || cues.any { it in f }
    }

    private suspend fun queryWikipediaSummary(prompt: String, language: VoiceLanguage): String? =
        withContext(ioDispatcher) {
            val wikiLang = if (language == VoiceLanguage.TR) "tr" else "en"
            val cleanTopic = extractWikiTopic(prompt)
            if (cleanTopic.length < 2) return@withContext null

            runCatching {
                val encoded = URLEncoder.encode(cleanTopic, "UTF-8")
                val searchUrl = "https://$wikiLang.wikipedia.org/w/api.php?action=opensearch&search=$encoded&limit=1&namespace=0&format=json"
                val searchJson = SimpleHttp.request(
                    url = searchUrl,
                    userAgent = settings.userAgent,
                    connectTimeoutMs = 4_000,
                    readTimeoutMs = 5_000,
                    maxBytes = 64_000,
                )
                val arr = json.parseToJsonElement(searchJson).jsonArray
                val title = arr.getOrNull(1)?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
                    ?: return@runCatching null

                val summaryUrl = "https://$wikiLang.wikipedia.org/api/rest_v1/page/summary/${
                    URLEncoder.encode(title.replace(' ', '_'), "UTF-8").replace("+", "%20")
                }"
                val summaryJson = SimpleHttp.request(
                    url = summaryUrl,
                    userAgent = settings.userAgent,
                    connectTimeoutMs = 4_000,
                    readTimeoutMs = 5_000,
                    maxBytes = 128_000,
                )
                val obj = json.parseToJsonElement(summaryJson).jsonObject
                val extract = obj["extract"]?.jsonPrimitive?.contentOrNull?.trim() ?: return@runCatching null
                shortenToSpokenSentences(extract, maxChars = 240)
            }.getOrNull()
        }

    internal fun formatOpenMeteoReport(rawJson: String, placeName: String?, language: VoiceLanguage): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val current = root["current"]?.jsonObject ?: return null
        val temp = current["temperature_2m"]?.jsonPrimitive?.doubleOrNull?.roundToInt() ?: return null
        val wmoCode = current["weather_code"]?.jsonPrimitive?.intOrNull ?: 0
        val daily = root["daily"]?.jsonObject
        val maxT = daily?.get("temperature_2m_max")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val minT = daily?.get("temperature_2m_min")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val rainPct = daily?.get("precipitation_probability_max")?.jsonArray?.firstOrNull()?.jsonPrimitive?.intOrNull

        val desc = describeWmoCode(wmoCode, language)
        return if (language == VoiceLanguage.TR) {
            val prefix = if (!placeName.isNullOrBlank()) "$placeName için hava " else "Hava şu an "
            val range = if (minT != null && maxT != null) " Gün içinde en düşük $minT, en yüksek $maxT derece." else ""
            val rain = if (rainPct != null && rainPct >= 30) " Yağış ihtimali yüzde $rainPct." else ""
            "$prefix$desc ve $temp derece.$range$rain"
        } else {
            val prefix = if (!placeName.isNullOrBlank()) "Weather in $placeName is " else "Currently it's "
            val range = if (minT != null && maxT != null) " Today's low is $minT and high is $maxT degrees." else ""
            val rain = if (rainPct != null && rainPct >= 30) " Chance of rain is $rainPct percent." else ""
            "$prefix$desc and $temp degrees.$range$rain"
        }
    }

    private fun describeWmoCode(code: Int, language: VoiceLanguage): String = when (code) {
        0 -> if (language == VoiceLanguage.TR) "açık" else "clear"
        1, 2 -> if (language == VoiceLanguage.TR) "parçalı bulutlu" else "partly cloudy"
        3 -> if (language == VoiceLanguage.TR) "kapalı bulutlu" else "overcast"
        45, 48 -> if (language == VoiceLanguage.TR) "sisli" else "foggy"
        51, 53, 55, 56, 57 -> if (language == VoiceLanguage.TR) "hafif çiseleyen yağmurlu" else "drizzling"
        61, 63, 65, 66, 67 -> if (language == VoiceLanguage.TR) "yağmurlu" else "rainy"
        71, 73, 75, 77, 85, 86 -> if (language == VoiceLanguage.TR) "kar yağışlı" else "snowy"
        80, 81, 82 -> if (language == VoiceLanguage.TR) "sağanak yağışlı" else "rain showers"
        95, 96, 99 -> if (language == VoiceLanguage.TR) "gök gürültülü fırtınalı" else "thunderstorms"
        else -> if (language == VoiceLanguage.TR) "bulutlu" else "cloudy"
    }

    private fun buildSystemPrompt(language: VoiceLanguage, ctx: CopilotContext): String {
        val langRule = if (language == VoiceLanguage.TR) {
            "Respond naturally and concisely in Turkish (1-2 short spoken sentences suitable for driving)."
        } else {
            "Respond naturally and concisely in English (1-2 short spoken sentences suitable for driving)."
        }
        val liveCtx = buildList {
            ctx.currentTimeText?.let { add("Time: $it") }
            ctx.speedKph?.let { add("Speed: $it km/h") }
            ctx.speedLimitKph?.let { add("SpeedLimit: $it km/h") }
            ctx.activeRouteSummary?.let { add("Route: $it") }
            ctx.nowPlaying?.let { add("Playing: $it") }
            ctx.outsideTempC?.let { add("OutsideTemp: ${it}C") }
        }.joinToString(" | ")

        return """
            You are DriveOS, an intelligent in-car AI copilot (like Google Assistant). $langRule
            Live car context: ${liveCtx.ifEmpty { "None" }}.
            ALWAYS return a single strict JSON object with keys "reply", "action", "arg" (no extra text outside JSON):
            {"reply":"short spoken answer","action":"<action_name>","arg":"<argument or empty string>"}
            Available actions:
            - "none" (general Q&A / conversation, no car action needed)
            - "navigate_home", "navigate_work", "navigate_to" (arg: place/address), "search_nearby" (arg: category like fuel/hospital/pharmacy/cafe/restaurant/parking/charging station), "cancel_navigation", "route_status"
            - "play_music" (arg: artist/song/genre), "media_play", "media_pause", "media_next", "media_previous", "now_playing"
            - "volume_up", "volume_down", "volume_mute", "volume_unmute", "volume_set" (arg: 0-100)
            - "call_contact" (arg: contact name), "dial_number" (arg: phone digits), "read_messages"
            - "open_app" (arg: app name like Spotify/YouTube/WhatsApp), "open_panel" (arg: camera/settings/phone/media/apps/vehicle/map)
            - "set_theme" (arg: night/day/auto), "set_map_style" (arg: satellite/dark/bright/auto), "map_control" (arg: zoom_in/zoom_out/recenter/overview/toggle_3d/show_buildings/hide_buildings)
            - "nav_voice_mute", "nav_voice_unmute", "weather" (arg: optional city)
        """.trimIndent()
    }

    private fun extractChatCompletionText(rawBody: String): String? {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull() ?: return null
        val choices = root["choices"] as? JsonArray ?: return null
        val first = choices.firstOrNull()?.jsonObject ?: return null
        val msg = first["message"]?.jsonObject
        val content = msg?.get("content")
        return when (content) {
            is JsonPrimitive -> content.contentOrNull?.trim()
            is JsonArray -> content.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.joinToString(" ").trim()
            else -> first["text"]?.jsonPrimitive?.contentOrNull?.trim()
        }?.takeIf { it.isNotEmpty() }
    }

    private fun extractJsonObjectString(text: String): String? {
        val unfenced = text
            .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            .removeSuffix("```").trim()
        val start = unfenced.indexOf('{')
        val end = unfenced.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return unfenced.substring(start, end + 1)
    }

    private fun extractWikiTopic(raw: String): String {
        var s = raw.trim().trimEnd('?', '!', '.')
        val stripPatterns = listOf(
            Regex("^(who is|what is|where is|when was|tell me about|define)\\s+", RegexOption.IGNORE_CASE),
            Regex("\\s+(kimdir|nedir|nerede|nerededir|ne zaman dogdu|ne zaman|hakkinda bilgi ver|hakkinda|anlat|kactir)$", RegexOption.IGNORE_CASE),
        )
        for (rx in stripPatterns) {
            s = rx.replace(s, "").trim()
        }
        return s.take(80)
    }

    private fun shortenToSpokenSentences(text: String, maxChars: Int): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val sentences = clean.split(Regex("(?<=[.!?])\\s+"))
        val sb = StringBuilder()
        for (sent in sentences) {
            if (sb.isNotEmpty() && sb.length + sent.length + 1 > maxChars) break
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(sent)
            if (sb.length >= maxChars * 0.65) break
        }
        return sb.toString().ifBlank { clean.take(maxChars) }
    }

    private companion object {
        const val MAX_HISTORY_MESSAGES = 12 // 6 user + 6 assistant turns
    }
}
