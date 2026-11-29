package com.driveos.core.vehicle.voice

import com.driveos.core.model.DayNightMode
import com.driveos.core.model.DockDestination
import com.driveos.core.model.VoiceCommand
import com.driveos.core.model.VoiceMapAction
import com.driveos.core.model.VolumeAction
import java.text.Normalizer
import java.util.Locale

/** Language detected from a voice transcript for localized TTS responses. */
enum class VoiceLanguage(val tag: String) {
    EN("en"),
    TR("tr"),
}

/** Parsed [VoiceCommand] paired with the detected [VoiceLanguage]. */
data class ParsedVoiceCommand(
    val command: VoiceCommand,
    val language: VoiceLanguage,
)

/**
 * Pure-Kotlin natural-language voice command parser supporting conversational Turkish & English with
 * locale-safe diacritic and case folding (`İ/I/ı`, `ş/Ş`, `ğ/Ğ`, `ü/Ü`, `ö/Ö`, `ç/Ç`).
 */
object VoiceCommandParser {

    private val WHITESPACE = Regex("\\s+")
    private val EDGE_PUNCTUATION = Regex("^[\\p{Punct}\\s]+|[\\p{Punct}\\s]+$")
    private val TURKISH_DIACRITICS = setOf('ğ', 'Ğ', 'ş', 'Ş', 'ı', 'İ', 'ö', 'Ö', 'ü', 'Ü', 'ç', 'Ç')
    private val TURKISH_HINT_WORDS = setOf(
        "ve", "bir", "bu", "ne", "kac", "nasil", "nerede", "kim", "kimdir", "nedir",
        "saat", "hava", "sesi", "ac", "kapat", "git", "gotur", "cal", "ara", "oku",
        "yakin", "benzin", "hastane", "eczane", "harita", "gece", "gunduz", "muzik", "sarki",
    )

    private val WAKE_PREFIXES = listOf(
        "hey driveos ", "hey drive os ", "driveos ", "drive os ",
        "hey asistan ", "merhaba asistan ", "selam asistan ", "asistan ",
        "hey google ", "ok google ",
        "lutfen ", "please ", "acaba ", "bana ", "beni ", "hemen ", "simdi ",
    )

    private val POLITE_VERB_REPLACEMENTS_TR = listOf(
        " goturur musun" to " gotur",
        " goturur musunuz" to " gotur",
        " acar misin" to " ac",
        " acar misiniz" to " ac",
        " calar misin" to " cal",
        " calar misiniz" to " cal",
        " arar misin" to " ara",
        " arar misiniz" to " ara",
        " okur musun" to " oku",
        " okur musunuz" to " oku",
        " kapatir misin" to " kapat",
        " kapatir misiniz" to " kapat",
        " kisar misin" to " kis",
        " kisar misiniz" to " kis",
        " yukseltir misin" to " yukselt",
        " yukseltir misiniz" to " yukselt",
        " durdurur musun" to " durdur",
        " degistirir misin" to " degistir",
        " baslatir misin" to " baslat",
        " bulur musun" to " bul",
    )
    private val POLITE_SUFFIXES_TR = listOf(
        " edebilir misin", " eder misin", " yapar misin", " gosterir misin",
        " soyler misin", " bakar misin", " misin", " misiniz", " musun", " musunuz", " lutfen",
    )
    private val POLITE_SUFFIXES_EN = listOf(" please", " right now", " for me")

    private val NAVIGATE_HOME_EN = setOf(
        "navigate home", "go home", "take me home", "drive home",
        "navigate to home", "go to home", "directions home", "route home",
    )
    private val NAVIGATE_HOME_TR = setOf(
        "eve git", "eve sur", "ev", "eve gotur", "evime git", "evime gotur",
        "eve rota ciz", "eve rota olustur", "eve yol tarifi", "ev adresine git",
    )

    private val NAVIGATE_WORK_EN = setOf(
        "navigate work", "go to work", "drive to work", "navigate to work",
        "take me to work", "go work", "go to office", "drive to office",
    )
    private val NAVIGATE_WORK_TR = setOf(
        "ise git", "is", "isyerine git", "is yerine git", "ise gotur",
        "ofise git", "ofise gotur", "isyerine gotur", "is yerine gotur",
        "ise rota ciz", "ise yol tarifi",
    )

    private val CANCEL_NAV_EN = setOf(
        "cancel navigation", "stop navigation", "end route", "cancel route",
        "stop route", "stop directions", "cancel directions", "exit navigation",
    )
    private val CANCEL_NAV_TR = setOf(
        "navigasyonu iptal et", "rotayi iptal et", "navigasyonu durdur", "rotayi durdur",
        "navigasyonu kapat", "rotayi kapat", "yol tarifini durdur", "yol tarifini iptal et",
        "yol tarifini kapat", "rehberligi durdur", "rotadan cik",
    )

    private val MEDIA_PLAY_EN = setOf("play", "resume", "play music", "resume music", "continue music", "unpause")
    private val MEDIA_PLAY_TR = setOf(
        "oynat", "devam et", "muzigi oynat", "muzigi ac", "muzigi baslat",
        "sarkiyi oynat", "sarkiyi baslat", "sarkiya devam et", "cal",
    )

    private val MEDIA_PAUSE_EN = setOf("pause", "stop music", "pause music", "stop playing")
    private val MEDIA_PAUSE_TR = setOf(
        "duraklat", "muzigi durdur", "muzigi kapat", "muzigi duraklat",
        "sarkiyi durdur", "sarkiyi duraklat", "durdur",
    )

    private val MEDIA_NEXT_EN = setOf("next", "next track", "skip", "next song", "skip song", "skip track")
    private val MEDIA_NEXT_TR = setOf(
        "sonraki", "ileri", "sonraki sarki", "sonraki parca", "siradaki sarki",
        "sarkiyi degistir", "sarkiyi gec", "bunu gec", "gec", "atla", "diger sarki",
    )

    private val MEDIA_PREVIOUS_EN = setOf("previous", "previous track", "previous song", "go back", "last song")
    private val MEDIA_PREVIOUS_TR = setOf(
        "onceki", "geri", "onceki sarki", "onceki parca", "bir onceki sarki", "basa sar",
    )

    private val READ_MESSAGE_EN = setOf("read last message", "read message", "read messages", "any new messages", "check messages")
    private val READ_MESSAGE_TR = setOf(
        "son mesaji oku", "mesaji oku", "mesajlari oku", "yeni mesaj var mi",
        "mesaj var mi", "gelen mesaji oku", "son mesaj ne",
    )

    private val NOW_PLAYING_EN = setOf("what song is this", "what is playing", "whats playing", "which song is this", "current song")
    private val NOW_PLAYING_TR = setOf(
        "ne caliyor", "hangi sarki caliyor", "bu sarki ne", "bu hangi sarki",
        "su an ne caliyor", "sarkinin adi ne", "calan sarki ne",
    )

    private val ROUTE_STATUS_EN = setOf(
        "how long left", "how far left", "whats my eta", "what is my eta",
        "when will we arrive", "arrival time", "time remaining", "distance remaining",
    )
    private val ROUTE_STATUS_TR = setOf(
        "ne kadar yol kaldi", "ne kadar kaldi", "kac dakika kaldi", "kac kilometre kaldi",
        "kac km kaldi", "saat kacta varacagiz", "saat kacta variriz", "ne zaman variriz",
        "varis saati", "varis suresi", "kalan yol", "kalan sure",
    )

    private val TIME_EN = setOf("what time is it", "whats the time", "tell me the time", "current time", "time")
    private val TIME_TR = setOf("saat kac", "su an saat kac", "saat kacta", "saati soyle")

    private val DATE_EN = setOf("what day is it", "whats the date", "what is the date", "todays date", "what day is today")
    private val DATE_TR = setOf("bugun gunlerden ne", "bugun hangi gun", "tarih ne", "bugunun tarihi", "ayin kaci")

    private val VEHICLE_STATUS_EN = setOf(
        "whats my speed", "what is my speed", "how fast am i going",
        "whats the speed limit", "what is the speed limit", "car status", "engine temperature", "battery voltage",
    )
    private val VEHICLE_STATUS_TR = setOf(
        "hizim kac", "kacla gidiyorum", "hiz siniri kac", "hiz limiti kac",
        "arac durumu", "motor sicakligi", "motor sicakligi kac", "aku voltaji",
        "aku kac volt", "disarisi kac derece", "dis sicaklik kac",
    )

    private val NAVIGATE_TO_PREFIXES_EN = listOf(
        "navigate to ", "take me to ", "directions to ", "drive to ", "route to ", "go to ",
    )
    private val NAVIGATE_TO_SUFFIXES_TR = listOf(
        " konumuna git", " konumuna gotur", " adresine git", " adresine gotur",
        " yol tarifi al", " yol tarifi ver", " yol tarifi", " rota olustur", " rota ciz",
        " nasil giderim", " gotur", " git",
    )

    private val CALL_PREFIXES_EN = listOf("call ", "dial ", "phone ")
    private val CALL_SUFFIXES_TR = listOf(" kisisini ara", " numarasini ara", " telefon et", " ara")

    private val NEARBY_CATEGORIES: List<Triple<List<String>, String, Pair<String, String>>> = listOf(
        Triple(
            listOf("benzin", "akaryakit", "petrol", "opet", "shell", "bp", "petrol ofisi", "fuel", "gas station", "petrol station"),
            "fuel",
            "Akaryakıt istasyonu" to "Gas station",
        ),
        Triple(
            listOf("sarj", "elektrikli sarj", "zes", "esarj", "trugo", "ev charger", "charging station", "charge"),
            "charging station",
            "Şarj istasyonu" to "Charging station",
        ),
        Triple(
            listOf("hastane", "acil", "hospital", "emergency"),
            "hospital",
            "Hastane" to "Hospital",
        ),
        Triple(
            listOf("eczane", "nobetci eczane", "pharmacy"),
            "pharmacy",
            "Eczane" to "Pharmacy",
        ),
        Triple(
            listOf("otopark", "park yeri", "parking"),
            "parking",
            "Otopark" to "Parking",
        ),
        Triple(
            listOf("kafe", "kahve", "starbucks", "cafe", "coffee"),
            "cafe",
            "Kafe" to "Cafe",
        ),
        Triple(
            listOf("restoran", "lokanta", "yemek", "restaurant", "food"),
            "restaurant",
            "Restoran" to "Restaurant",
        ),
        Triple(
            listOf("market", "supermarket", "migros", "bim", "a101", "grocery", "supermarket"),
            "supermarket",
            "Market" to "Supermarket",
        ),
        Triple(
            listOf("atm", "bankamatik", "banka", "bank"),
            "atm",
            "ATM" to "ATM",
        ),
        Triple(
            listOf("cami", "mescit", "mosque"),
            "mosque",
            "Cami" to "Mosque",
        ),
        Triple(
            listOf("otel", "hotel"),
            "hotel",
            "Otel" to "Hotel",
        ),
    )

    private val VOLUME_PERCENT_REGEX = Regex("(?:yuzde|%)\\s*(\\d{1,3})|(\\d{1,3})\\s*%")
    private val DIGITS_ONLY_PHONE_REGEX = Regex("^[+]?[\\d\\s\\-()]{3,16}$")

    /** Parses [rawTranscript] into a structured [VoiceCommand] without network access. */
    fun parse(rawTranscript: String): VoiceCommand = parseWithLanguage(rawTranscript).command

    /** Parses [rawTranscript] and identifies whether the utterance used English or Turkish grammar. */
    fun parseWithLanguage(
        rawTranscript: String,
        fallbackLanguage: VoiceLanguage = defaultLanguage(),
    ): ParsedVoiceCommand {
        val rawCleaned = cleanOriginal(rawTranscript)
        if (rawCleaned.isEmpty()) {
            return ParsedVoiceCommand(VoiceCommand.Unknown(rawTranscript), fallbackLanguage)
        }
        val (cleaned, folded) = stripConversationalWrappers(rawCleaned)
        if (cleaned.isEmpty()) {
            return ParsedVoiceCommand(VoiceCommand.Unknown(rawTranscript), fallbackLanguage)
        }
        val detectedLang = inferLanguage(rawCleaned, folded, fallbackLanguage)

        // 1. Exact matches (checked before parameterized rules)
        if (folded in NAVIGATE_HOME_EN) return ParsedVoiceCommand(VoiceCommand.NavigateHome, VoiceLanguage.EN)
        if (folded in NAVIGATE_HOME_TR) return ParsedVoiceCommand(VoiceCommand.NavigateHome, VoiceLanguage.TR)

        if (folded in NAVIGATE_WORK_EN) return ParsedVoiceCommand(VoiceCommand.NavigateWork, VoiceLanguage.EN)
        if (folded in NAVIGATE_WORK_TR) return ParsedVoiceCommand(VoiceCommand.NavigateWork, VoiceLanguage.TR)

        if (folded in CANCEL_NAV_EN) return ParsedVoiceCommand(VoiceCommand.CancelNavigation, VoiceLanguage.EN)
        if (folded in CANCEL_NAV_TR) return ParsedVoiceCommand(VoiceCommand.CancelNavigation, VoiceLanguage.TR)

        if (folded in MEDIA_PLAY_EN) return ParsedVoiceCommand(VoiceCommand.MediaPlay, VoiceLanguage.EN)
        if (folded in MEDIA_PLAY_TR) return ParsedVoiceCommand(VoiceCommand.MediaPlay, VoiceLanguage.TR)

        if (folded in MEDIA_PAUSE_EN) return ParsedVoiceCommand(VoiceCommand.MediaPause, VoiceLanguage.EN)
        if (folded in MEDIA_PAUSE_TR) return ParsedVoiceCommand(VoiceCommand.MediaPause, VoiceLanguage.TR)

        if (folded in MEDIA_NEXT_EN) return ParsedVoiceCommand(VoiceCommand.MediaNext, VoiceLanguage.EN)
        if (folded in MEDIA_NEXT_TR) return ParsedVoiceCommand(VoiceCommand.MediaNext, VoiceLanguage.TR)

        if (folded in MEDIA_PREVIOUS_EN) return ParsedVoiceCommand(VoiceCommand.MediaPrevious, VoiceLanguage.EN)
        if (folded in MEDIA_PREVIOUS_TR) return ParsedVoiceCommand(VoiceCommand.MediaPrevious, VoiceLanguage.TR)

        if (folded in READ_MESSAGE_EN) return ParsedVoiceCommand(VoiceCommand.ReadLastMessage, VoiceLanguage.EN)
        if (folded in READ_MESSAGE_TR) return ParsedVoiceCommand(VoiceCommand.ReadLastMessage, VoiceLanguage.TR)

        if (folded in NOW_PLAYING_EN) return ParsedVoiceCommand(VoiceCommand.QueryNowPlaying, VoiceLanguage.EN)
        if (folded in NOW_PLAYING_TR) return ParsedVoiceCommand(VoiceCommand.QueryNowPlaying, VoiceLanguage.TR)

        if (folded in ROUTE_STATUS_EN) return ParsedVoiceCommand(VoiceCommand.QueryRouteStatus, VoiceLanguage.EN)
        if (folded in ROUTE_STATUS_TR) return ParsedVoiceCommand(VoiceCommand.QueryRouteStatus, VoiceLanguage.TR)

        if (folded in TIME_EN) return ParsedVoiceCommand(VoiceCommand.QueryTime, VoiceLanguage.EN)
        if (folded in TIME_TR) return ParsedVoiceCommand(VoiceCommand.QueryTime, VoiceLanguage.TR)

        if (folded in DATE_EN) return ParsedVoiceCommand(VoiceCommand.QueryDate, VoiceLanguage.EN)
        if (folded in DATE_TR) return ParsedVoiceCommand(VoiceCommand.QueryDate, VoiceLanguage.TR)

        if (folded in VEHICLE_STATUS_EN) return ParsedVoiceCommand(VoiceCommand.QueryVehicleStatus, VoiceLanguage.EN)
        if (folded in VEHICLE_STATUS_TR) return ParsedVoiceCommand(VoiceCommand.QueryVehicleStatus, VoiceLanguage.TR)

        // 2. Volume control (exact + percentage)
        parseVolume(folded)?.let { (cmd, lang) -> return ParsedVoiceCommand(cmd, lang) }

        // 3. Theme, map style, map camera, nav voice, and cockpit panel controls
        parseCockpitControl(folded)?.let { (cmd, lang) -> return ParsedVoiceCommand(cmd, lang) }

        // 4. Weather queries (without grabbing non-Earth trivia like "weather on mars")
        parseWeather(cleaned, folded)?.let { (cmd, lang) -> return ParsedVoiceCommand(cmd, lang) }

        // 5. Nearby POI search ("en yakın benzinlik", "yakındaki hastane", "nearest gas station")
        parseNearbyPoi(folded, detectedLang)?.let { return it }

        // 6. Quick math / unit conversion ("25 çarpı 4", "100 mil kaç kilometre")
        parseMath(folded)?.let { return ParsedVoiceCommand(VoiceCommand.Calculate(it), detectedLang) }

        // 7. Play specific artist/song/genre ("Tarkan çal", "Spotify'da pop aç", "play Drake")
        parsePlayMusic(cleaned, folded)?.let { return it }

        // 8. Parameterized Navigate To <query>
        for (prefix in NAVIGATE_TO_PREFIXES_EN) {
            if (folded.startsWith(prefix)) {
                val query = cleaned.substring(prefix.length).trim()
                if (query.isNotEmpty()) {
                    return ParsedVoiceCommand(VoiceCommand.NavigateTo(query), VoiceLanguage.EN)
                }
            }
        }
        for (suffix in NAVIGATE_TO_SUFFIXES_TR) {
            if (folded.endsWith(suffix)) {
                val rawQuery = cleaned.substring(0, cleaned.length - suffix.length).trim()
                val query = stripTurkishDativeSuffix(rawQuery)
                if (query.isNotEmpty()) {
                    return ParsedVoiceCommand(VoiceCommand.NavigateTo(query), VoiceLanguage.TR)
                }
            }
        }

        // 9. Parameterized Call <name or number>
        for (prefix in CALL_PREFIXES_EN) {
            if (folded.startsWith(prefix)) {
                val target = cleaned.substring(prefix.length).trim()
                if (target.isNotEmpty()) {
                    return ParsedVoiceCommand(buildCallCommand(target), VoiceLanguage.EN)
                }
            }
        }
        for (suffix in CALL_SUFFIXES_TR) {
            if (folded.endsWith(suffix)) {
                val target = cleaned.substring(0, cleaned.length - suffix.length).trim()
                if (target.isNotEmpty()) {
                    return ParsedVoiceCommand(buildCallCommand(target), VoiceLanguage.TR)
                }
            }
        }

        // 10. Open installed app ("Spotify aç", "YouTube'u aç", "open Spotify")
        parseOpenApp(cleaned, folded)?.let { return it }

        return ParsedVoiceCommand(VoiceCommand.Unknown(rawTranscript), detectedLang)
    }

    private fun buildCallCommand(target: String): VoiceCommand {
        val digitsOnly = target.filter { it.isDigit() || it == '+' }
        return if (DIGITS_ONLY_PHONE_REGEX.matches(target) && digitsOnly.count { it.isDigit() } >= 3) {
            VoiceCommand.DialNumber(digitsOnly)
        } else {
            VoiceCommand.CallContact(target)
        }
    }

    private fun parseVolume(folded: String): Pair<VoiceCommand, VoiceLanguage>? {
        val isVolTr = "sesi " in folded || "ses " in folded || folded in setOf("sessize al", "sesi kapat", "sesi ac", "sesi kis", "sesi yukselt", "sesi azalt")
        val isVolEn = "volume" in folded || folded in setOf("mute", "unmute", "louder", "quieter")
        if (!isVolTr && !isVolEn) return null
        if ("navigasyon" in folded || "navigation" in folded) return null

        val lang = if (isVolTr) VoiceLanguage.TR else VoiceLanguage.EN
        val pctMatch = VOLUME_PERCENT_REGEX.find(folded)
        if (pctMatch != null) {
            val pct = (pctMatch.groupValues[1].ifEmpty { pctMatch.groupValues[2] }).toIntOrNull()?.coerceIn(0, 100)
            if (pct != null) return VoiceCommand.AdjustVolume(VolumeAction.SET, pct) to lang
        }
        return when {
            folded in setOf("sessize al", "sesi kapat", "sesi kes", "mute", "mute volume", "volume mute") ->
                VoiceCommand.AdjustVolume(VolumeAction.MUTE) to lang
            folded in setOf("sesi geri ac", "sessizden cik", "unmute", "unmute volume") ->
                VoiceCommand.AdjustVolume(VolumeAction.UNMUTE) to lang
            "yukselt" in folded || "artir" in folded || "arttir" in folded || "sesi ac" in folded ||
                "volume up" in folded || "turn up" in folded || "increase volume" in folded || folded == "louder" ->
                VoiceCommand.AdjustVolume(VolumeAction.UP) to lang
            "kis" in folded || "azalt" in folded || "dusur" in folded || "alcalt" in folded ||
                "volume down" in folded || "turn down" in folded || "decrease volume" in folded || folded == "quieter" ->
                VoiceCommand.AdjustVolume(VolumeAction.DOWN) to lang
            else -> null
        }
    }

    private fun parseCockpitControl(folded: String): Pair<VoiceCommand, VoiceLanguage>? {
        // Navigation voice mute/unmute
        when {
            folded in setOf("navigasyon sesini kapat", "navigasyonu sessize al", "sesli yonlendirmeyi kapat") ->
                return VoiceCommand.SetNavVoiceMuted(true) to VoiceLanguage.TR
            folded in setOf("navigasyon sesini ac", "sesli yonlendirmeyi ac") ->
                return VoiceCommand.SetNavVoiceMuted(false) to VoiceLanguage.TR
            folded in setOf("mute navigation", "mute voice guidance", "turn off voice guidance") ->
                return VoiceCommand.SetNavVoiceMuted(true) to VoiceLanguage.EN
            folded in setOf("unmute navigation", "turn on voice guidance", "enable voice guidance") ->
                return VoiceCommand.SetNavVoiceMuted(false) to VoiceLanguage.EN
        }

        // Day/Night theme
        when {
            folded in setOf("gece moduna gec", "gece modu", "gece modunu ac", "karanlik tema", "karanlik mod", "koyu tema") ->
                return VoiceCommand.SetThemeMode(DayNightMode.NIGHT) to VoiceLanguage.TR
            folded in setOf("gunduz moduna gec", "gunduz modu", "gunduz modunu ac", "acik tema", "aydinlik mod") ->
                return VoiceCommand.SetThemeMode(DayNightMode.DAY) to VoiceLanguage.TR
            folded in setOf("otomatik tema", "otomatik mod", "otomatik gece gunduz") ->
                return VoiceCommand.SetThemeMode(DayNightMode.AUTO) to VoiceLanguage.TR
            folded in setOf("dark mode", "night mode", "switch to night mode", "switch to dark mode") ->
                return VoiceCommand.SetThemeMode(DayNightMode.NIGHT) to VoiceLanguage.EN
            folded in setOf("day mode", "light mode", "switch to day mode", "switch to light mode") ->
                return VoiceCommand.SetThemeMode(DayNightMode.DAY) to VoiceLanguage.EN
            folded in setOf("auto theme", "auto mode", "automatic theme") ->
                return VoiceCommand.SetThemeMode(DayNightMode.AUTO) to VoiceLanguage.EN
        }

        // Map styles
        when {
            folded in setOf("uydu haritasi", "uydu haritasini ac", "uydu haritasina gec", "uydu gorunumu", "uydu gorunumune gec", "uydu modu") ->
                return VoiceCommand.SetMapStyle("SATELLITE") to VoiceLanguage.TR
            folded in setOf("normal harita", "normal haritaya don", "standart harita", "otomatik harita") ->
                return VoiceCommand.SetMapStyle("AUTO") to VoiceLanguage.TR
            folded in setOf("satellite map", "satellite view", "switch to satellite") ->
                return VoiceCommand.SetMapStyle("SATELLITE") to VoiceLanguage.EN
            folded in setOf("standard map", "normal map", "default map") ->
                return VoiceCommand.SetMapStyle("AUTO") to VoiceLanguage.EN
        }

        // Map camera & 3D controls
        when {
            folded in setOf("haritayi yaklastir", "yaklastir", "yakinlastir") ->
                return VoiceCommand.MapControl(VoiceMapAction.ZOOM_IN) to VoiceLanguage.TR
            folded in setOf("haritayi uzaklastir", "uzaklastir") ->
                return VoiceCommand.MapControl(VoiceMapAction.ZOOM_OUT) to VoiceLanguage.TR
            folded in setOf("konumuma don", "haritayi ortala", "beni ortala", "merkeze don") ->
                return VoiceCommand.MapControl(VoiceMapAction.RECENTER) to VoiceLanguage.TR
            folded in setOf("rotayi goster", "rotayi genel gor", "genel bakis", "tum rotayi goster") ->
                return VoiceCommand.MapControl(VoiceMapAction.OVERVIEW) to VoiceLanguage.TR
            folded in setOf("3d gorunum", "2d gorunum", "harita acisini degistir") ->
                return VoiceCommand.MapControl(VoiceMapAction.TOGGLE_3D) to VoiceLanguage.TR
            folded in setOf("3d binalari kapat", "binalari kapat", "binalari gizle") ->
                return VoiceCommand.MapControl(VoiceMapAction.HIDE_BUILDINGS) to VoiceLanguage.TR
            folded in setOf("3d binalari ac", "binalari ac", "binalari goster") ->
                return VoiceCommand.MapControl(VoiceMapAction.SHOW_BUILDINGS) to VoiceLanguage.TR
            folded in setOf("zoom in", "zoom in map") ->
                return VoiceCommand.MapControl(VoiceMapAction.ZOOM_IN) to VoiceLanguage.EN
            folded in setOf("zoom out", "zoom out map") ->
                return VoiceCommand.MapControl(VoiceMapAction.ZOOM_OUT) to VoiceLanguage.EN
            folded in setOf("recenter", "recenter map", "center map") ->
                return VoiceCommand.MapControl(VoiceMapAction.RECENTER) to VoiceLanguage.EN
            folded in setOf("route overview", "show full route", "overview") ->
                return VoiceCommand.MapControl(VoiceMapAction.OVERVIEW) to VoiceLanguage.EN
        }

        // Built-in DriveOS cockpit panels
        when {
            folded in setOf("kamerayi ac", "kamera ac", "geri gorus kamerasi", "geri gorus kamerasini ac", "arka kamerayi ac") ->
                return VoiceCommand.OpenPanel(DockDestination.CAMERA) to VoiceLanguage.TR
            folded in setOf("ayarlari ac", "ayarlar", "ayarlara git") ->
                return VoiceCommand.OpenPanel(DockDestination.SETTINGS) to VoiceLanguage.TR
            folded in setOf("telefonu ac", "rehberi ac", "aramalari ac") ->
                return VoiceCommand.OpenPanel(DockDestination.PHONE) to VoiceLanguage.TR
            folded in setOf("medyayi ac", "muzik ekranini ac") ->
                return VoiceCommand.OpenPanel(DockDestination.MEDIA) to VoiceLanguage.TR
            folded in setOf("uygulamalari ac", "uygulamalar") ->
                return VoiceCommand.OpenPanel(DockDestination.APPS) to VoiceLanguage.TR
            folded in setOf("arac bilgilerini ac", "arac ekrani", "obd ac") ->
                return VoiceCommand.OpenPanel(DockDestination.VEHICLE) to VoiceLanguage.TR
            folded in setOf("haritaya don", "ana ekrana don", "ekrani kapat", "menuyu kapat") ->
                return VoiceCommand.OpenPanel(null) to VoiceLanguage.TR
            folded in setOf("open camera", "rear camera", "reverse camera") ->
                return VoiceCommand.OpenPanel(DockDestination.CAMERA) to VoiceLanguage.EN
            folded in setOf("open settings", "settings") ->
                return VoiceCommand.OpenPanel(DockDestination.SETTINGS) to VoiceLanguage.EN
            folded in setOf("open phone", "open contacts") ->
                return VoiceCommand.OpenPanel(DockDestination.PHONE) to VoiceLanguage.EN
            folded in setOf("open media", "open music player") ->
                return VoiceCommand.OpenPanel(DockDestination.MEDIA) to VoiceLanguage.EN
            folded in setOf("open apps", "app drawer") ->
                return VoiceCommand.OpenPanel(DockDestination.APPS) to VoiceLanguage.EN
            folded in setOf("go to map", "back to map", "home screen") ->
                return VoiceCommand.OpenPanel(null) to VoiceLanguage.EN
        }
        return null
    }

    private fun parseWeather(cleaned: String, folded: String): Pair<VoiceCommand, VoiceLanguage>? {
        if ("mars" in folded || "moon" in folded || "ayda" in folded || "jupiter" in folded) return null
        val exactTr = setOf(
            "hava nasil", "hava durumu", "bugun hava nasil", "bugun hava durumu",
            "yagmur yagacak mi", "disarida hava nasil", "hava kac derece", "hava durumu nasil",
        )
        if (folded in exactTr) return VoiceCommand.QueryWeather(null) to VoiceLanguage.TR

        val exactEn = setOf(
            "whats the weather", "what is the weather", "how is the weather",
            "weather", "weather today", "weather forecast", "is it going to rain",
        )
        if (folded in exactEn) return VoiceCommand.QueryWeather(null) to VoiceLanguage.EN

        // City weather: "İstanbul'da hava nasıl", "Ankara hava durumu"
        val trCitySuffixes = listOf(" hava nasil", " hava durumu", " hava kac derece")
        for (suffix in trCitySuffixes) {
            if (folded.endsWith(suffix)) {
                val rawCity = cleaned.substring(0, cleaned.length - suffix.length).trim()
                val city = stripTurkishLocativeSuffix(rawCity)
                if (city.isNotEmpty() && foldAscii(city) !in setOf("bugun", "su an", "burada", "disarida")) {
                    return VoiceCommand.QueryWeather(city) to VoiceLanguage.TR
                }
                return VoiceCommand.QueryWeather(null) to VoiceLanguage.TR
            }
        }
        val enCityPrefixes = listOf("weather in ", "whats the weather in ", "what is the weather in ")
        for (prefix in enCityPrefixes) {
            if (folded.startsWith(prefix)) {
                val city = cleaned.substring(prefix.length).trim()
                if (city.isNotEmpty()) return VoiceCommand.QueryWeather(city) to VoiceLanguage.EN
            }
        }
        return null
    }

    private fun parseNearbyPoi(folded: String, lang: VoiceLanguage): ParsedVoiceCommand? {
        val hasNearbyCue = "en yakin" in folded || "yakindaki" in folded || "yakinda" in folded ||
            "nearest" in folded || "nearby" in folded || "closest" in folded ||
            folded.endsWith(" bul") || folded.startsWith("find ") || folded.endsWith(" istasyonu") ||
            folded.endsWith(" istasyonuna git")
        if (!hasNearbyCue) return null

        for ((keywords, osmQuery, labels) in NEARBY_CATEGORIES) {
            if (keywords.any { kw -> kw in folded }) {
                val display = if (lang == VoiceLanguage.TR) labels.first else labels.second
                return ParsedVoiceCommand(VoiceCommand.SearchNearby(osmQuery, display), lang)
            }
        }
        return null
    }

    private fun parsePlayMusic(cleaned: String, folded: String): ParsedVoiceCommand? {
        // Turkish: "Tarkan çal", "Spotify'da Tarkan çal", "Sezen Aksu şarkısı aç", "Duman dinlemek istiyorum"
        val trSuffixes = listOf(" sarkisini cal", " sarkisi cal", " sarkilarini cal", " muzigini cal", " dinlemek istiyorum", " cal")
        for (suffix in trSuffixes) {
            if (folded.endsWith(suffix)) {
                var query = cleaned.substring(0, cleaned.length - suffix.length).trim()
                query = stripMediaAppPrefix(query)
                if (query.isNotEmpty() && foldAscii(query) !in setOf("muzik", "sarki", "bir sey", "bir sarki")) {
                    return ParsedVoiceCommand(VoiceCommand.PlayMusic(query), VoiceLanguage.TR)
                }
            }
        }
        val enPrefixes = listOf("play song ", "play music ", "play ")
        for (prefix in enPrefixes) {
            if (folded.startsWith(prefix)) {
                var query = cleaned.substring(prefix.length).trim()
                query = stripMediaAppSuffix(query)
                if (query.isNotEmpty() && foldAscii(query) !in setOf("music", "media", "something")) {
                    return ParsedVoiceCommand(VoiceCommand.PlayMusic(query), VoiceLanguage.EN)
                }
            }
        }
        return null
    }

    private fun parseOpenApp(cleaned: String, folded: String): ParsedVoiceCommand? {
        val trSuffixes = listOf(" uygulamasini ac", " uygulamasini baslat", " ac", " baslat")
        for (suffix in trSuffixes) {
            if (folded.endsWith(suffix)) {
                val rawApp = cleaned.substring(0, cleaned.length - suffix.length).trim()
                val app = stripTurkishAccusativeSuffix(rawApp)
                if (app.isNotEmpty() && foldAscii(app) !in setOf("sesi", "ses", "muzik", "muzigi", "navigasyon sesini")) {
                    return ParsedVoiceCommand(VoiceCommand.OpenApp(app), VoiceLanguage.TR)
                }
            }
        }
        val enPrefixes = listOf("open app ", "launch ", "open ", "start app ")
        for (prefix in enPrefixes) {
            if (folded.startsWith(prefix)) {
                val app = cleaned.substring(prefix.length).trim()
                if (app.isNotEmpty()) {
                    return ParsedVoiceCommand(VoiceCommand.OpenApp(app), VoiceLanguage.EN)
                }
            }
        }
        return null
    }

    private fun parseMath(folded: String): String? {
        val expr = folded
            .replace(" kac eder", "")
            .replace(" kac yapar", "")
            .replace(" kactir", "")
            .replace(" esittir", "")
            .replace("what is ", "")
            .replace("whats ", "")
            .replace("calculate ", "")
            .trim()

        val mathRegex = Regex(
            "^(\\d+(?:[.,]\\d+)?)\\s*(?:\\+|arti|plus|-|eksi|minus|\\*|x|carpi|kere|times|/|bolu|divided by)\\s*(\\d+(?:[.,]\\d+)?)$",
        )
        if (mathRegex.matches(expr)) return expr

        val unitRegex = Regex("^(\\d+(?:[.,]\\d+)?)\\s*(mil|miles|km|kilometre|kilometers|kilometre|pound|libre|kg|kilogram)\\s*(?:kac|to|in)\\s*(km|kilometre|kilometers|mil|miles|kg|kilogram|pound|libre)$")
        if (unitRegex.matches(expr)) return expr
        return null
    }

    private fun stripConversationalWrappers(raw: String): Pair<String, String> {
        var c = raw
        var f = foldAscii(c)
        var changed = true
        while (changed) {
            changed = false
            for (prefix in WAKE_PREFIXES) {
                if (f.startsWith(prefix) && c.length > prefix.length) {
                    c = c.substring(prefix.length).trim()
                    f = foldAscii(c)
                    changed = true
                    break
                }
            }
        }
        var replacedVerb = false
        for ((polite, baseVerb) in POLITE_VERB_REPLACEMENTS_TR) {
            if (f.endsWith(polite) && c.length > polite.length + 1) {
                c = c.substring(0, c.length - polite.length).trim() + baseVerb
                f = foldAscii(c)
                replacedVerb = true
                break
            }
        }
        if (!replacedVerb) {
            for (suffix in POLITE_SUFFIXES_TR + POLITE_SUFFIXES_EN) {
                if (f.endsWith(suffix) && c.length > suffix.length + 1) {
                    c = c.substring(0, c.length - suffix.length).trim()
                    f = foldAscii(c)
                    break
                }
            }
        }
        return c to f
    }

    private fun stripMediaAppPrefix(query: String): String {
        val prefixes = listOf(
            "spotify'da ", "spotifyda ", "spotify ", "youtube'da ", "youtubeda ",
            "youtube music'te ", "youtube musicte ",
        )
        val f = foldAscii(query)
        for (p in prefixes) {
            if (f.startsWith(p)) return query.substring(p.length).trim()
        }
        return query
    }

    private fun stripMediaAppSuffix(query: String): String {
        val suffixes = listOf(" on spotify", " on youtube music", " on youtube")
        val f = foldAscii(query)
        for (s in suffixes) {
            if (f.endsWith(s)) return query.substring(0, query.length - s.length).trim()
        }
        return query
    }

    /** Strips Turkish apostrophe/dative endings (`Kadıköy'e` -> `Kadıköy`, `Havalimanı'na` -> `Havalimanı`). */
    internal fun stripTurkishDativeSuffix(raw: String): String {
        val apostropheIdx = raw.lastIndexOf('\'')
        if (apostropheIdx > 1) {
            val tail = foldAscii(raw.substring(apostropheIdx + 1))
            if (tail in setOf("a", "e", "ya", "ye", "na", "ne")) {
                return raw.substring(0, apostropheIdx).trim()
            }
        }
        val words = raw.split(' ')
        if (words.isEmpty()) return raw
        val last = words.last()
        val lastFold = foldAscii(last)
        val strippedLast = when {
            lastFold.length > 5 && (lastFold.endsWith("ina") || lastFold.endsWith("ine") || lastFold.endsWith("una") || lastFold.endsWith("une")) ->
                last.dropLast(2)
            lastFold.length > 4 && (lastFold.endsWith("ye") || lastFold.endsWith("ya")) ->
                last.dropLast(2)
            else -> last
        }
        return (words.dropLast(1) + strippedLast).joinToString(" ").trim()
    }

    internal fun stripTurkishLocativeSuffix(raw: String): String {
        val apostropheIdx = raw.lastIndexOf('\'')
        if (apostropheIdx > 1) {
            val tail = foldAscii(raw.substring(apostropheIdx + 1))
            if (tail in setOf("da", "de", "ta", "te", "nda", "nde")) {
                return raw.substring(0, apostropheIdx).trim()
            }
        }
        val f = foldAscii(raw)
        return if (f.length > 4 && (f.endsWith("da") || f.endsWith("de") || f.endsWith("ta") || f.endsWith("te"))) {
            raw.dropLast(2).trim()
        } else {
            raw
        }
    }

    internal fun stripTurkishAccusativeSuffix(raw: String): String {
        val apostropheIdx = raw.lastIndexOf('\'')
        if (apostropheIdx > 1) {
            val tail = foldAscii(raw.substring(apostropheIdx + 1))
            if (tail in setOf("i", "u", "yi", "yu", "ni", "nu")) {
                return raw.substring(0, apostropheIdx).trim()
            }
        }
        return raw
    }

    private fun inferLanguage(raw: String, folded: String, fallback: VoiceLanguage): VoiceLanguage {
        if (raw.any { it in TURKISH_DIACRITICS }) return VoiceLanguage.TR
        val tokens = folded.split(' ')
        if (tokens.any { it in TURKISH_HINT_WORDS }) return VoiceLanguage.TR
        return fallback
    }

    /** Locale-safe normalization and Turkish/Latin diacritic folding for matching names/queries. */
    fun normalizeForMatch(text: String): String = foldAscii(cleanOriginal(text))

    private fun cleanOriginal(raw: String): String {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val stripped = EDGE_PUNCTUATION.replace(nfc, "")
        return WHITESPACE.replace(stripped, " ").trim()
    }

    /**
     * 1-to-1 character folding so indices in the folded string align with indices in [cleaned].
     */
    private fun foldAscii(cleaned: String): String {
        val out = StringBuilder(cleaned.length)
        for (ch in cleaned) {
            out.append(foldChar(ch))
        }
        return out.toString()
    }

    private fun foldChar(ch: Char): Char = when (ch) {
        'İ', 'I', 'ı', 'i', 'î', 'Î', 'ï', 'Ï', 'í', 'Í', 'ì', 'Ì' -> 'i'
        'Ş', 'ş' -> 's'
        'Ğ', 'ğ' -> 'g'
        'Ü', 'ü', 'û', 'Û', 'ú', 'Ú', 'ù', 'Ù' -> 'u'
        'Ö', 'ö', 'ô', 'Ô', 'ó', 'Ó', 'ò', 'Ò' -> 'o'
        'Ç', 'ç' -> 'c'
        'Â', 'â', 'Á', 'á', 'À', 'à', 'Ä', 'ä', 'Ã', 'ã' -> 'a'
        'É', 'é', 'È', 'è', 'Ê', 'ê', 'Ë', 'ë' -> 'e'
        else -> if (ch in 'A'..'Z') (ch.code + 32).toChar() else ch.lowercaseChar()
    }

    private fun defaultLanguage(): VoiceLanguage =
        if (Locale.getDefault().language.equals("tr", ignoreCase = true)) VoiceLanguage.TR else VoiceLanguage.EN
}
