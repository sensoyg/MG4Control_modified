package com.mg4.control.cloudsync

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Locale
import java.util.zip.GZIPInputStream

class CloudSyncTransportTest {
    private lateinit var serverSocket: ServerSocket
    private lateinit var serverThread: Thread
    private lateinit var baseUrl: String

    @Volatile private var running = false
    @Volatile private var capturedKey: String? = null
    @Volatile private var capturedEncoding: String? = null
    @Volatile private var capturedBody: String? = null

    @Before
    fun setUp() {
        serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        running = true
        baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        serverThread = Thread {
            while (running) {
                val sock = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                }
                sock.use { s ->
                    val input = BufferedInputStream(s.getInputStream())
                    val headerBuf = ByteArrayOutputStream()
                    var prev3 = 0
                    var prev2 = 0
                    var prev1 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBuf.write(b)
                        if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                        prev3 = prev2
                        prev2 = prev1
                        prev1 = b
                    }
                    val headerLines = headerBuf.toString(Charsets.UTF_8.name()).split("\r\n")
                    val reqParts = headerLines.firstOrNull().orEmpty().split(" ")
                    val path = reqParts.getOrNull(1).orEmpty()
                    val headers = HashMap<String, String>()
                    for (line in headerLines.drop(1)) {
                        val idx = line.indexOf(':')
                        if (idx > 0) {
                            headers[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
                        }
                    }
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    val bodyBytes = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(bodyBytes, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }

                    val (status, reason, respJson) = when (path) {
                        CloudSyncTransport.PATH_PING -> {
                            capturedKey = headers[CloudSyncTransport.HEADER_DEVICE_KEY.lowercase(Locale.US)]
                            Triple(200, "OK", """{"ok":true}""")
                        }
                        CloudSyncTransport.PATH_BATCH -> {
                            capturedKey = headers[CloudSyncTransport.HEADER_DEVICE_KEY.lowercase(Locale.US)]
                            capturedEncoding = headers["content-encoding"]
                            capturedBody = if (capturedEncoding == "gzip") {
                                GZIPInputStream(ByteArrayInputStream(bodyBytes, 0, read)).bufferedReader(Charsets.UTF_8).use { it.readText() }
                            } else {
                                String(bodyBytes, 0, read, Charsets.UTF_8)
                            }
                            Triple(200, "OK", """{"ok":true,"ingestedPoints":1}""")
                        }
                        "/unauthorized" -> Triple(401, "Unauthorized", """{"ok":false,"detail":"Invalid key"}""")
                        "/forbidden" -> Triple(403, "Forbidden", """{"ok":false,"detail":"VIN mismatch"}""")
                        "/unavailable" -> Triple(503, "Service Unavailable", """{"ok":false,"detail":"Busy"}""")
                        else -> Triple(404, "Not Found", """{"ok":false,"detail":"Not found"}""")
                    }

                    val respBytes = respJson.toByteArray(Charsets.UTF_8)
                    val respHeader = "HTTP/1.1 $status $reason\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${respBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    val out = s.getOutputStream()
                    out.write(respHeader.toByteArray(Charsets.UTF_8))
                    out.write(respBytes)
                    out.flush()
                }
            }
        }.apply {
            name = "cloud-sync-test-http"
            isDaemon = true
            start()
        }
    }

    @After
    fun tearDown() {
        running = false
        runCatching { serverSocket.close() }
        serverThread.join(2_000)
    }

    @Test
    fun pingAndGzipPostSendDeviceKeyAndCompressedJson() {
        val demoKey = "demo-key-123"
        val pingRes = CloudSyncTransport.ping(baseUrl, demoKey)
        assertTrue(pingRes.isSuccess)
        assertEquals(demoKey, capturedKey)

        val payload = """{"points":[{"ts":1000,"soc":80}]}"""
        val postRes = CloudSyncTransport.postGzip(baseUrl, CloudSyncTransport.PATH_BATCH, demoKey, payload)
        assertTrue(postRes.isSuccess)
        assertEquals(demoKey, capturedKey)
        assertEquals("gzip", capturedEncoding)
        assertEquals(payload, capturedBody)
    }

    @Test
    fun errorCodesClassifyAuthAndRetryable() {
        val unauth = CloudSyncTransport.postGzip(baseUrl, "/unauthorized", "demo-key-123", "{}")
        assertEquals(401, unauth.code)
        assertFalse(unauth.isSuccess)
        assertTrue(unauth.isAuthError)
        assertFalse(unauth.isRetryable)
        assertTrue(!unauth.error.isNullOrBlank())

        val forbidden = CloudSyncTransport.postGzip(baseUrl, "/forbidden", "demo-key-123", "{}")
        assertEquals(403, forbidden.code)
        assertTrue(forbidden.isAuthError)
        assertFalse(forbidden.isRetryable)
        assertEquals("VIN mismatch", forbidden.error)

        val busy = CloudSyncTransport.postGzip(baseUrl, "/unavailable", "demo-key-123", "{}")
        assertEquals(503, busy.code)
        assertFalse(busy.isAuthError)
        assertTrue(busy.isRetryable)
        assertEquals("Busy", busy.error)
    }
}
