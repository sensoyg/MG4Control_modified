package com.mg4.control.cloudsync

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPInputStream

class CloudSyncTransportTest {
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private var capturedKey: String? = null
    private var capturedEncoding: String? = null
    private var capturedBody: String? = null

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(CloudSyncTransport.PATH_PING) { ex ->
            capturedKey = ex.requestHeaders.getFirst(CloudSyncTransport.HEADER_DEVICE_KEY)
            val resp = """{"ok":true}""".toByteArray()
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext(CloudSyncTransport.PATH_BATCH) { ex ->
            capturedKey = ex.requestHeaders.getFirst(CloudSyncTransport.HEADER_DEVICE_KEY)
            capturedEncoding = ex.requestHeaders.getFirst("Content-Encoding")
            val raw = ex.requestBody.readBytes()
            capturedBody = if (capturedEncoding == "gzip") {
                GZIPInputStream(ByteArrayInputStream(raw)).bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                String(raw, Charsets.UTF_8)
            }
            val resp = """{"ok":true,"ingestedPoints":1}""".toByteArray()
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext("/unauthorized") { ex ->
            val resp = """{"ok":false,"detail":"Invalid key"}""".toByteArray()
            ex.sendResponseHeaders(401, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext("/unavailable") { ex ->
            val resp = """{"ok":false,"detail":"Busy"}""".toByteArray()
            ex.sendResponseHeaders(503, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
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
        assertFalse(unauth.isSuccess)
        assertTrue(unauth.isAuthError)
        assertFalse(unauth.isRetryable)
        assertEquals("Invalid key", unauth.error)

        val busy = CloudSyncTransport.postGzip(baseUrl, "/unavailable", "demo-key-123", "{}")
        assertFalse(busy.isSuccess)
        assertFalse(busy.isAuthError)
        assertTrue(busy.isRetryable)
    }
}
