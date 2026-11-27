package com.driveos.core.vehicle.voice

import com.driveos.core.model.VoiceCommand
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
 * Pure-Kotlin offline voice command grammar supporting English and Turkish with locale-safe
 * diacritic and case folding (handling Turkish `İ/I/ı`, `ş/Ş`, `ğ/Ğ`, `ü/Ü`, `ö/Ö`, `ç/Ç`).
 */
object VoiceCommandParser {

    private val WHITESPACE = Regex("\\s+")
    private val EDGE_PUNCTUATION = Regex("^[\\p{Punct}\\s]+|[\\p{Punct}\\s]+$")
    private val TURKISH_DIACRITICS = setOf('ğ', 'Ğ', 'ş', 'Ş', 'ı', 'İ', 'ö', 'Ö', 'ü', 'Ü', 'ç', 'Ç')

    private val NAVIGATE_HOME_EN = setOf(
        "navigate home",
        "go home",
        "take me home",
        "drive home",
        "navigate to home",
        "go to home",
    )
    private val NAVIGATE_HOME_TR = setOf(
        "eve git",
        "eve sur",
        "ev",
        "eve gotur",
    )

    private val NAVIGATE_WORK_EN = setOf(
        "navigate work",
        "go to work",
        "drive to work",
        "navigate to work",
        "take me to work",
        "go work",
    )
    private val NAVIGATE_WORK_TR = setOf(
        "ise git",
        "is",
        "isyerine git",
        "is yerine git",
    )

    private val CANCEL_NAV_EN = setOf(
        "cancel navigation",
        "stop navigation",
        "end route",
        "cancel route",
        "stop route",
    )
    private val CANCEL_NAV_TR = setOf(
        "navigasyonu iptal et",
        "rotayi iptal et",
        "navigasyonu durdur",
        "rotayi durdur",
    )

    private val MEDIA_PLAY_EN = setOf("play", "resume", "play music")
    private val MEDIA_PLAY_TR = setOf("oynat", "devam et", "muzigi oynat")

    private val MEDIA_PAUSE_EN = setOf("pause", "stop music")
    private val MEDIA_PAUSE_TR = setOf("duraklat", "muzigi durdur")

    private val MEDIA_NEXT_EN = setOf("next", "next track", "skip")
    private val MEDIA_NEXT_TR = setOf("sonraki", "ileri", "sonraki sarki")

    private val MEDIA_PREVIOUS_EN = setOf("previous", "previous track")
    private val MEDIA_PREVIOUS_TR = setOf("onceki", "geri", "onceki sarki")

    private val READ_MESSAGE_EN = setOf("read last message", "read message", "read messages")
    private val READ_MESSAGE_TR = setOf("son mesaji oku", "mesaji oku", "mesajlari oku")

    private val NAVIGATE_TO_PREFIXES_EN = listOf(
        "navigate to ",
        "take me to ",
        "directions to ",
    )
    private val NAVIGATE_TO_SUFFIXES_TR = listOf(
        " konumuna git",
        " yol tarifi",
        " git",
    )

    private val CALL_PREFIXES_EN = listOf(
        "call ",
        "dial ",
        "phone ",
    )
    private val CALL_SUFFIXES_TR = listOf(
        " kisisini ara",
        " ara",
    )

    /** Parses [rawTranscript] into a structured [VoiceCommand] without network access. */
    fun parse(rawTranscript: String): VoiceCommand = parseWithLanguage(rawTranscript).command

    /** Parses [rawTranscript] and identifies whether the utterance used English or Turkish grammar. */
    fun parseWithLanguage(
        rawTranscript: String,
        fallbackLanguage: VoiceLanguage = defaultLanguage(),
    ): ParsedVoiceCommand {
        val cleaned = cleanOriginal(rawTranscript)
        if (cleaned.isEmpty()) {
            return ParsedVoiceCommand(VoiceCommand.Unknown(rawTranscript), fallbackLanguage)
        }
        val folded = foldAscii(cleaned)

        // 1. Exact matches (checked before parameterized prefixes/suffixes so "eve git" -> NavigateHome, etc.)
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

        // 2. Parameterized Navigate To <query>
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
                val query = cleaned.substring(0, cleaned.length - suffix.length).trim()
                if (query.isNotEmpty()) {
                    return ParsedVoiceCommand(VoiceCommand.NavigateTo(query), VoiceLanguage.TR)
                }
            }
        }

        // 3. Parameterized Call <name>
        for (prefix in CALL_PREFIXES_EN) {
            if (folded.startsWith(prefix)) {
                val name = cleaned.substring(prefix.length).trim()
                if (name.isNotEmpty()) {
                    return ParsedVoiceCommand(VoiceCommand.CallContact(name), VoiceLanguage.EN)
                }
            }
        }
        for (suffix in CALL_SUFFIXES_TR) {
            if (folded.endsWith(suffix)) {
                val name = cleaned.substring(0, cleaned.length - suffix.length).trim()
                if (name.isNotEmpty()) {
                    return ParsedVoiceCommand(VoiceCommand.CallContact(name), VoiceLanguage.TR)
                }
            }
        }

        val inferredLang = if (cleaned.any { it in TURKISH_DIACRITICS }) VoiceLanguage.TR else fallbackLanguage
        return ParsedVoiceCommand(VoiceCommand.Unknown(rawTranscript), inferredLang)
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
