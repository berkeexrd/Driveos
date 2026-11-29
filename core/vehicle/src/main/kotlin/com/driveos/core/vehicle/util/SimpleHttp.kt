package com.driveos.core.vehicle.util

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** Thrown for non-2xx HTTP responses (so callers can back off on 429/5xx). */
internal class HttpStatusException(val code: Int, message: String) : IOException(message)

/**
 * Minimal blocking HTTP client on [HttpURLConnection] (no third-party HTTP stack, A-002/A-029).
 * Call only from an IO dispatcher. Sends an identifying User-Agent as required by OSM/Overpass/Open-Meteo policies.
 */
internal object SimpleHttp {
    fun request(
        url: String,
        userAgent: String,
        method: String = "GET",
        body: String? = null,
        contentType: String? = null,
        connectTimeoutMs: Int = 8_000,
        readTimeoutMs: Int = 15_000,
        maxBytes: Int = 4 * 1024 * 1024,
        headers: Map<String, String> = emptyMap(),
    ): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Accept-Encoding", "gzip")
            for ((k, v) in headers) {
                conn.setRequestProperty(k, v)
            }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType ?: "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.errorStream?.close()
                throw HttpStatusException(code, "HTTP $code for ${URL(url).host}")
            }
            val raw: InputStream = conn.inputStream
            val stream = if ("gzip".equals(conn.contentEncoding, ignoreCase = true)) GZIPInputStream(raw) else raw
            return stream.use { readLimited(it, maxBytes) }
        } finally {
            conn.disconnect()
        }
    }

    private fun readLimited(input: InputStream, maxBytes: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Response exceeds $maxBytes bytes")
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
