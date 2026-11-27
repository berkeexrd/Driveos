package com.driveos.core.camera

import java.net.URI
import java.net.URISyntaxException

/**
 * Pure-Kotlin validator and credential sanitizer for IP/Wi-Fi camera RTSP streams.
 *
 * Accepts only `rtsp://` and `rtsps://` schemes with a valid non-blank host and optional port (`1..65535`).
 * Rejects blank inputs, whitespace/control chars, and non-RTSP schemes (`javascript:`, `file:`, `http:`, etc.).
 */
object RtspUrlValidator {

    private val ALLOWED_SCHEMES = setOf("rtsp", "rtsps")
    private val CREDENTIAL_REGEX = Regex("^(rtsps?://)([^/@]+)@", RegexOption.IGNORE_CASE)

    sealed interface ValidationResult {
        data class Valid(
            val normalizedUrl: String,
            val maskedUrl: String,
        ) : ValidationResult

        data class Invalid(val reason: String) : ValidationResult
    }

    fun validate(rawUrl: String): ValidationResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult.Invalid("RTSP URL cannot be empty")
        }
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) {
            return ValidationResult.Invalid("RTSP URL must not contain whitespace or control characters")
        }

        val uri = try {
            URI(trimmed)
        } catch (e: URISyntaxException) {
            return ValidationResult.Invalid("Malformed RTSP URL: ${e.reason ?: "invalid syntax"}")
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme == null || scheme !in ALLOWED_SCHEMES) {
            return ValidationResult.Invalid(
                "Unsupported scheme '${scheme ?: "none"}'; URL must start with rtsp:// or rtsps://",
            )
        }

        val rawAuthority = uri.rawAuthority
        if (rawAuthority.isNullOrBlank()) {
            return ValidationResult.Invalid("RTSP URL must include a host address")
        }

        // Validate host (supports IPv4, domain names, and bracketed IPv6 literals).
        val host = uri.host
        if (host.isNullOrBlank()) {
            return ValidationResult.Invalid("Invalid or missing host in RTSP URL")
        }

        // Validate optional explicit port (URI returns -1 when omitted; reject port 0 or > 65535).
        val hostPortPart = rawAuthority.substringAfterLast('@')
        val explicitPortText = extractExplicitPort(hostPortPart)
        if (explicitPortText != null) {
            val parsedPort = explicitPortText.toIntOrNull()
            if (parsedPort == null || parsedPort !in 1..65535) {
                return ValidationResult.Invalid("Port must be between 1 and 65535")
            }
        } else if (uri.port != -1 && uri.port !in 1..65535) {
            return ValidationResult.Invalid("Port must be between 1 and 65535")
        }

        val normalized = normalizeScheme(trimmed, scheme)
        return ValidationResult.Valid(
            normalizedUrl = normalized,
            maskedUrl = maskCredentials(normalized),
        )
    }

    /**
     * Masks embedded `user:pass@` or `user@` credentials for safe UI/log display.
     * Example: `rtsp://admin:s3cr3t@192.168.1.50:554/live` becomes `rtsp://[redacted]@192.168.1.50:554/live`
     * (using `***@` as the masked placeholder).
     */
    fun maskCredentials(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return trimmed
        return try {
            val uri = URI(trimmed)
            val userInfo = uri.rawUserInfo ?: return trimmed
            val authority = uri.rawAuthority ?: return trimmed
            val maskedAuthority = authority.replaceFirst("$userInfo@", "***@")
            trimmed.replaceFirst(authority, maskedAuthority)
        } catch (_: URISyntaxException) {
            CREDENTIAL_REGEX.replace(trimmed, "$1***@")
        }
    }

    private fun extractExplicitPort(hostPort: String): String? {
        if (hostPort.startsWith("[")) {
            val closing = hostPort.indexOf(']')
            if (closing < 0) return null
            val after = hostPort.substring(closing + 1)
            return if (after.startsWith(":")) after.substring(1) else null
        }
        val colon = hostPort.lastIndexOf(':')
        return if (colon >= 0) hostPort.substring(colon + 1) else null
    }

    private fun normalizeScheme(url: String, lowercaseScheme: String): String {
        val idx = url.indexOf("://")
        return if (idx > 0) lowercaseScheme + url.substring(idx) else url
    }
}
