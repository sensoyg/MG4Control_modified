package com.mg4.control.cloudsync

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class CloudSyncWsClientTest {
    private lateinit var serverSocket: ServerSocket
    private lateinit var serverThread: Thread
    private lateinit var client: CloudSyncWsClient

    @Volatile private var running = false
    @Volatile private var rejectHttpStatus: Int? = null
    @Volatile private var capturedDeviceKey: String? = null
    @Volatile private var capturedPath: String? = null
    private val handshakeCount = AtomicInteger(0)
    private val receivedClientFrames = CopyOnWriteArrayList<String>()
    @Volatile private var serverOut: OutputStream? = null

    @Before
    fun setUp() {
        serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        running = true
        client = CloudSyncWsClient(
            minBackoffMs = 150L,
            maxBackoffMs = 600L,
            authPauseMs = 5_000L,
            pingIntervalSec = 20L,
        )
        serverThread = Thread {
            while (running) {
                val sock = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                }
                sock.use { s ->
                    val input = DataInputStream(BufferedInputStream(s.getInputStream()))
                    val out = s.getOutputStream()
                    val headerBuf = ByteArrayOutputStream()
                    var prev3 = 0
                    var prev2 = 0
                    var prev1 = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) return@use
                        headerBuf.write(b)
                        if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                        prev3 = prev2
                        prev2 = prev1
                        prev1 = b
                    }
                    val lines = headerBuf.toString(Charsets.UTF_8.name()).split("\r\n")
                    capturedPath = lines.firstOrNull()?.split(" ")?.getOrNull(1)
                    val headers = HashMap<String, String>()
                    for (line in lines.drop(1)) {
                        val idx = line.indexOf(':')
                        if (idx > 0) {
                            headers[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
                        }
                    }
                    capturedDeviceKey = headers[CloudSyncProtocol.HEADER_DEVICE_KEY.lowercase(Locale.US)]
                    handshakeCount.incrementAndGet()

                    val reject = rejectHttpStatus
                    if (reject != null) {
                        val resp = "HTTP/1.1 $reject Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        out.write(resp.toByteArray(Charsets.UTF_8))
                        out.flush()
                        return@use
                    }

                    val wsKey = headers["sec-websocket-key"] ?: return@use
                    val accept = Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-1")
                            .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.UTF_8)),
                    )
                    val resp = "HTTP/1.1 101 Switching Protocols\r\n" +
                        "Upgrade: websocket\r\n" +
                        "Connection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: $accept\r\n\r\n"
                    serverOut = out
                    try {
                        synchronized(out) {
                            out.write(resp.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }

                        while (running) {
                            val b0 = try { input.readUnsignedByte() } catch (_: Exception) { break }
                            val b1 = try { input.readUnsignedByte() } catch (_: Exception) { break }
                            val opcode = b0 and 0x0F
                            val masked = (b1 and 0x80) != 0
                            var len = (b1 and 0x7F).toLong()
                            if (len == 126L) len = input.readUnsignedShort().toLong()
                            else if (len == 127L) len = input.readLong()
                            val mask = if (masked) ByteArray(4).also { input.readFully(it) } else ByteArray(0)
                            val payload = ByteArray(len.toInt())
                            input.readFully(payload)
                            if (masked) {
                                for (i in payload.indices) {
                                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                                }
                            }
                            when (opcode) {
                                0x1 -> receivedClientFrames.add(String(payload, Charsets.UTF_8))
                                0x8 -> break
                                else -> Unit
                            }
                        }
                    } finally {
                        if (serverOut === out) serverOut = null
                    }
                }
            }
        }.apply {
            name = "ws-test-server"
            isDaemon = true
            start()
        }
    }

    @After
    fun tearDown() {
        running = false
        client.shutdown()
        runCatching { serverSocket.close() }
        serverThread.join(2_000)
    }

    private fun sendServerText(text: String): Boolean {
        val out = serverOut ?: return false
        val bytes = text.toByteArray(Charsets.UTF_8)
        val frame = ByteArrayOutputStream()
        frame.write(0x81)
        if (bytes.size <= 125) {
            frame.write(bytes.size)
        } else {
            frame.write(126)
            frame.write((bytes.size shr 8) and 0xFF)
            frame.write(bytes.size and 0xFF)
        }
        frame.write(bytes)
        synchronized(out) {
            out.write(frame.toByteArray())
            out.flush()
        }
        return true
    }

    @Test
    fun connectsWithDeviceKeyHeaderAndExchangesTextFrames() {
        val opened = CountDownLatch(1)
        val messageReceived = CountDownLatch(1)
        val receivedFromServer = CopyOnWriteArrayList<String>()
        val wsUrl = "ws://127.0.0.1:${serverSocket.localPort}${CloudSyncProtocol.WS_PATH}?vin=LSJTEST0001"
        val demoKey = "demo-ws-key-123"

        client.connect(
            wsUrl = wsUrl,
            deviceKey = demoKey,
            listener = object : CloudSyncWsListener {
                override fun onOpen(connectionId: Long) {
                    opened.countDown()
                }

                override fun onTextMessage(connectionId: Long, text: String) {
                    receivedFromServer.add(text)
                    messageReceived.countDown()
                }

                override fun onClosed(connectionId: Long, code: Int, reason: String) = Unit
                override fun onFailure(connectionId: Long, httpCode: Int?, error: String) = Unit
            },
        )

        assertTrue("WS should open", opened.await(5, TimeUnit.SECONDS))
        assertTrue(client.isConnected())
        assertEquals(demoKey, capturedDeviceKey)
        assertEquals("${CloudSyncProtocol.WS_PATH}?vin=LSJTEST0001", capturedPath)

        val hello = """{"type":"hello","vin":"LSJTEST0001","version":"2.7.3.0","allowRemoteCommands":true}"""
        assertTrue(client.sendText(hello))
        assertTrue("server output stream ready", sendServerText("""{"type":"stream","enabled":true,"hz":1}"""))
        assertTrue("Should receive stream frame", messageReceived.await(5, TimeUnit.SECONDS))
        assertEquals("""{"type":"stream","enabled":true,"hz":1}""", receivedFromServer.first())

        // Wait briefly for server reader thread to capture hello frame
        val deadline = System.currentTimeMillis() + 2_000L
        while (receivedClientFrames.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertTrue(receivedClientFrames.any { it.contains("\"type\":\"hello\"") })

        client.disconnect()
        assertFalse(client.isConnected())
    }

    @Test
    fun authRejectionTriggersFailureCallbackAndPausesReconnect() {
        rejectHttpStatus = 401
        val failed = CountDownLatch(1)
        val capturedHttp = java.util.concurrent.atomic.AtomicReference<Int?>(null)
        val capturedError = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val demoKey = "secret-demo-key-do-not-log"

        client.connect(
            wsUrl = "ws://127.0.0.1:${serverSocket.localPort}${CloudSyncProtocol.WS_PATH}",
            deviceKey = demoKey,
            listener = object : CloudSyncWsListener {
                override fun onOpen(connectionId: Long) = Unit
                override fun onTextMessage(connectionId: Long, text: String) = Unit
                override fun onClosed(connectionId: Long, code: Int, reason: String) = Unit
                override fun onFailure(connectionId: Long, httpCode: Int?, error: String) {
                    capturedHttp.set(httpCode)
                    capturedError.set(error)
                    failed.countDown()
                }
            },
        )

        assertTrue("Failure callback should fire on 401", failed.await(5, TimeUnit.SECONDS))
        assertEquals(401, capturedHttp.get())
        assertFalse(client.isConnected())
        assertFalse("Device key must never appear in error string", capturedError.get().orEmpty().contains(demoKey))
        Thread.sleep(600L)
        assertEquals("Should pause reconnect on 401 instead of rapid backoff", 1, handshakeCount.get())
    }

    @Test
    fun invalidHeaderCharInDeviceKeyNeverLeaksKey() {
        val failed = CountDownLatch(1)
        val capturedError = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val badKey = "demo-secret\u0007must-not-leak"

        client.connect(
            wsUrl = "ws://127.0.0.1:${serverSocket.localPort}${CloudSyncProtocol.WS_PATH}",
            deviceKey = badKey,
            listener = object : CloudSyncWsListener {
                override fun onOpen(connectionId: Long) = Unit
                override fun onTextMessage(connectionId: Long, text: String) = Unit
                override fun onClosed(connectionId: Long, code: Int, reason: String) = Unit
                override fun onFailure(connectionId: Long, httpCode: Int?, error: String) {
                    capturedError.set(error)
                    failed.countDown()
                }
            },
        )

        assertTrue("Failure callback should fire for invalid header", failed.await(2, TimeUnit.SECONDS))
        val err = capturedError.get().orEmpty()
        assertFalse("Key prefix must not leak", err.contains("demo-secret"))
        assertFalse("Key suffix must not leak", err.contains("must-not-leak"))
        assertEquals(0, handshakeCount.get())
    }
}
