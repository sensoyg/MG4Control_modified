package com.mg4.control.cloudsync

import java.net.HttpURLConnection
import java.net.URL

data class TransportResult(
    val code: Int,
    val body: String,
    val error: String? = null,
) {
    val isSuccess: Boolean get() = code in 200..299
    val isAuthError: Boolean get() = code == 401 || code == 403
    val isRetryable: Boolean get() = code < 0 || code == 429 || code >= 500
}

/**
 * Minimal HttpURLConnection transport using write-only `X-Device-Key` auth and gzip compression.
 * Never embeds or returns the device key in error strings.
 */
object CloudSyncTransport {
    const val HEADER_DEVICE_KEY = "X-Device-Key"
    const val PATH_PING = "/api/ingest/mg4control/ping"
    const val PATH_BATCH = "/api/ingest/mg4control/batch"
    const val PATH_HISTORY = "/api/ingest/mg4control/history"
    const val PATH_PRICING_SYNC = "/api/ingest/mg4control/pricing-sync"

    fun ping(serverUrl: String, deviceKey: String, timeoutMs: Int = 10_000): TransportResult {
        val base = CloudSyncSettings.normalizeUrl(serverUrl)
        if (base.isEmpty() || deviceKey.isBlank()) {
            return TransportResult(-1, "", "Missing server URL or device key")
        }
        return runCatching {
            val conn = (URL("$base$PATH_PING").openConnection() as HttpURLConnection)
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.setRequestProperty(HEADER_DEVICE_KEY, deviceKey.trim())
                conn.setRequestProperty("Accept", "application/json")
                val code = conn.responseCode
                val body = readBody(conn, code)
                TransportResult(code, body, if (code in 200..299) null else extractError(body, code))
            } finally {
                conn.disconnect()
            }
        }.getOrElse { exc ->
            TransportResult(-1, "", sanitize(exc))
        }
    }

    fun postGzip(
        serverUrl: String,
        path: String,
        deviceKey: String,
        jsonBody: String,
        timeoutMs: Int = 15_000,
        maxResponseChars: Int = 2048,
    ): TransportResult {
        val base = CloudSyncSettings.normalizeUrl(serverUrl)
        if (base.isEmpty() || deviceKey.isBlank()) {
            return TransportResult(-1, "", "Missing server URL or device key")
        }
        val gz = CloudSyncPayload.gzipBytes(jsonBody)
        return runCatching {
            val conn = (URL("$base$path").openConnection() as HttpURLConnection)
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("Content-Encoding", "gzip")
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty(HEADER_DEVICE_KEY, deviceKey.trim())
                conn.setFixedLengthStreamingMode(gz.size)
                conn.outputStream.use { out -> out.write(gz) }
                val code = conn.responseCode
                val body = readBody(conn, code, maxResponseChars)
                TransportResult(code, body, if (code in 200..299) null else extractError(body, code))
            } finally {
                conn.disconnect()
            }
        }.getOrElse { exc ->
            TransportResult(-1, "", sanitize(exc))
        }
    }

    private fun readBody(conn: HttpURLConnection, code: Int, maxChars: Int = 2048): String = runCatching {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(maxChars) }.orEmpty()
    }.getOrDefault("")

    private fun extractError(body: String, code: Int): String {
        val match = Regex("\"(error|detail|message)\"\\s*:\\s*\"([^\"]{1,160})\"").find(body)
        return (match?.groupValues?.get(2) ?: "HTTP $code").replace(Regex("\\p{Cntrl}"), " ").trim()
    }

    private fun sanitize(exc: Throwable): String =
        ((exc.javaClass.simpleName) + (exc.message?.let { ": ${it.take(120)}" } ?: "")).trim()
}
