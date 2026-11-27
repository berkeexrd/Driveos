package com.driveos.core.map.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** Plain HTTP request (no third-party HTTP client; see ADR-009/010 "no heavy HTTP libs"). */
internal data class HttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 15_000,
)

/** @property headers lower-cased header names. [body] is already gzip-decoded. */
internal class HttpResponse(
    val code: Int,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    val isSuccessful: Boolean get() = code in 200..299

    fun bodyString(): String = String(body, Charsets.UTF_8)
}

/**
 * Blocking HTTP transport. Callers run it on the IO dispatcher. Throws [IOException] on connectivity
 * failures (offline, DNS, timeouts); HTTP error statuses are returned as responses.
 */
internal fun interface HttpTransport {
    @Throws(IOException::class)
    fun execute(request: HttpRequest): HttpResponse
}

/** [HttpURLConnection]-based transport with explicit gzip handling and a response size guard. */
internal class UrlConnectionTransport(
    private val maxBodyBytes: Int = 16 * 1024 * 1024,
) : HttpTransport {
    override fun execute(request: HttpRequest): HttpResponse {
        val conn = URL(request.url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = request.method
            conn.connectTimeout = request.connectTimeoutMs
            conn.readTimeout = request.readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            // Setting Accept-Encoding ourselves disables HttpURLConnection's transparent gzip, so we decode below.
            conn.setRequestProperty("Accept-Encoding", "gzip")
            request.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (request.body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(request.body.size)
                conn.outputStream.use { it.write(request.body) }
            }
            val code = conn.responseCode
            val headers = conn.headerFields
                .filterKeys { it != null }
                .mapKeys { it.key.lowercase() }
                .mapValues { it.value.joinToString(",") }
            val raw: InputStream? = if (code >= 400) conn.errorStream else conn.inputStream
            val bytes = raw?.use { readBounded(it) } ?: ByteArray(0)
            val decoded = if (headers["content-encoding"]?.contains("gzip", ignoreCase = true) == true || isGzip(bytes)) {
                gunzip(bytes)
            } else {
                bytes
            }
            return HttpResponse(code, headers, decoded)
        } finally {
            conn.disconnect()
        }
    }

    private fun readBounded(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > maxBodyBytes) throw IOException("response exceeds $maxBodyBytes bytes")
        }
        return out.toByteArray()
    }

    private fun gunzip(bytes: ByteArray): ByteArray =
        if (bytes.isEmpty()) bytes else GZIPInputStream(bytes.inputStream()).use { readBounded(it) }

    companion object {
        fun isGzip(bytes: ByteArray): Boolean =
            bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
    }
}
