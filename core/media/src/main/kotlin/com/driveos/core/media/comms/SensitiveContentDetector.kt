package com.driveos.core.media.comms

import java.text.Normalizer
import java.util.Locale

/**
 * Detects one-time codes / verification secrets in notification text (multi-language, incl. Turkish).
 * A text is sensitive when it contains a code-like keyword **and** a 4–8 digit run (optionally split once by a
 * space or dash, e.g. "123 456"). Fails safe: false positives only hide a preview.
 */
object SensitiveContentDetector {

    /** Accent-folded, lower-case keyword stems (matched at a word start; suffixes allowed: "kodunuz", "şifreniz"). */
    private val KEYWORDS = listOf(
        // English
        "code", "otp", "verification", "verify", "passcode", "password", "pin", "one-time", "one time",
        "security code", "auth", "2fa", "token",
        // Turkish (folded: doğrulama→dogrulama, şifre→sifre, güvenlik→guvenlik, kullanımlık→kullanimlik)
        "kod", "dogrulama", "sifre", "parola", "onay kodu", "guvenlik", "tek kullanimlik", "tek seferlik",
        // German / Spanish / Portuguese / French / Italian / Dutch
        "bestatigungscode", "sicherheitscode", "codigo", "verificacion", "verificacao", "senha", "contrasena",
        "clave", "mot de passe", "codice", "wachtwoord",
        // Russian / Ukrainian / Arabic
        "код", "пароль", "رمز", "كود",
    )

    private val KEYWORD_REGEX = Regex(
        KEYWORDS.joinToString(separator = "|", prefix = "(?<![\\p{L}\\p{N}])(?:", postfix = ")") { Regex.escape(it) },
    )

    /** 4–8 digits not embedded in a longer digit run, or two 3–4 digit groups split by one space/dash. */
    private val CODE_REGEX = Regex("(?<![\\d])(?:\\d{4,8}|\\d{3,4}[ \\-]\\d{3,4})(?![\\d])")

    private val DIGIT_RUN = Regex("\\d{4,}")

    fun isSensitive(vararg texts: String?): Boolean {
        val joined = texts.filterNotNull().joinToString(separator = "\n")
        if (joined.isBlank()) return false
        if (!CODE_REGEX.containsMatchIn(joined)) return false
        return KEYWORD_REGEX.containsMatchIn(fold(joined))
    }

    /** Replaces every run of 4+ digits with bullets (used for sender names of sensitive notifications). */
    fun maskDigits(text: String): String = DIGIT_RUN.replace(text) { "•".repeat(it.value.length.coerceAtMost(4)) }

    /** Lower-case + strip diacritics + Turkish dotless/dotted i folding. */
    internal fun fold(text: String): String {
        val lower = text.replace('İ', 'i').replace('I', 'i').replace('ı', 'i').lowercase(Locale.ROOT)
        return Normalizer.normalize(lower, Normalizer.Form.NFD).replace(COMBINING_MARKS, "")
    }

    private val COMBINING_MARKS = Regex("\\p{Mn}+")
}
