package com.mg4.control.cloudsync

import com.mg4.control.debug.AppLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * OkHttp WebSocket client compiled strictly into the `online` flavor.
 *
 * - Sends `X-Device-Key` header on handshake; never logs the key or query credentials.
 * - Transport ping every 20 s (`pingInterval`).
 * - Exponential backoff reconnect (`2 s -> 60 s` + jitter).
 * - Pauses reconnect for 5 min on HTTP 401/403 or WS close codes 4401/4403.
 * - Generation & connection ID guards prevent stale callbacks from clobbering new sessions.
 */
class CloudSyncWsClient(
    private val minBackoffMs: Long = DEFAULT_MIN_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    private val authPauseMs: Long = DEFAULT_AUTH_PAUSE_MS,
    private val pingIntervalSec: Long = DEFAULT_PING_INTERVAL_SEC,
) {
    private data class WsTarget(val wsUrl: String, val deviceKey: String)

    private val lock = Any()
    private var clientInstance: OkHttpClient? = null
    private val scheduler: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "mg4-cloudws-sched").apply { isDaemon = true }
        }
    }

    private fun buildOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .pingInterval(pingIntervalSec, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

    private var desiredTarget: WsTarget? = null
    private var activeListener: CloudSyncWsListener? = null
    private var activeSocket: WebSocket? = null
    private var generation: Long = 0L
    private var activeConnId: Long = 0L
    private var lastTerminatedConnId: Long = 0L
    private var connected: Boolean = false
    private var currentBackoffMs: Long = minBackoffMs
    private var reconnectFuture: ScheduledFuture<*>? = null
    private var schedulerStarted: Boolean = false

    fun connect(wsUrl: String, deviceKey: String, listener: CloudSyncWsListener) {
        val cleanKey = deviceKey.trim()
        if (wsUrl.isBlank() || cleanKey.isEmpty()) return
        val newTarget = WsTarget(wsUrl, cleanKey)
        val socketToCancel: WebSocket?
        val expectedGen: Long
        synchronized(lock) {
            if (desiredTarget == newTarget && (connected || activeSocket != null)) {
                activeListener = listener
                return
            }
            generation++
            expectedGen = generation
            desiredTarget = newTarget
            activeListener = listener
            reconnectFuture?.cancel(false)
            reconnectFuture = null
            socketToCancel = activeSocket
            activeSocket = null
            connected = false
            currentBackoffMs = minBackoffMs
        }
        runCatching { socketToCancel?.close(1000, "reconfigure") }
        openSocket(expectedGen)
    }

    fun sendText(text: String): Boolean {
        val ws = synchronized(lock) {
            if (connected) activeSocket else null
        } ?: return false
        return runCatching { ws.send(text) }.getOrDefault(false)
    }

    fun isConnected(): Boolean = synchronized(lock) { connected }

    fun disconnect() {
        val socketToClose: WebSocket?
        synchronized(lock) {
            generation++
            desiredTarget = null
            activeListener = null
            reconnectFuture?.cancel(false)
            reconnectFuture = null
            socketToClose = activeSocket
            activeSocket = null
            connected = false
            currentBackoffMs = minBackoffMs
        }
        runCatching { socketToClose?.close(1000, "client_stop") }
    }

    fun shutdown() {
        disconnect()
        val shouldShutdown: Boolean
        val clientToShutdown: OkHttpClient?
        synchronized(lock) {
            shouldShutdown = schedulerStarted
            schedulerStarted = false
            clientToShutdown = clientInstance
            clientInstance = null
        }
        if (shouldShutdown) {
            runCatching { scheduler.shutdownNow() }
        }
        clientToShutdown?.let { c ->
            runCatching {
                c.dispatcher.executorService.shutdown()
                c.connectionPool.evictAll()
            }
        }
    }

    private fun openSocket(expectedGen: Long) {
        val target: WsTarget
        val connId: Long
        var okClient: OkHttpClient? = null
        var buildFailure: Pair<CloudSyncWsListener?, Pair<Long, String>>? = null
        val req: Request? = synchronized(lock) {
            if (expectedGen != generation) return
            target = desiredTarget ?: return
            reconnectFuture = null
            activeConnId++
            connId = activeConnId
            try {
                val built = Request.Builder()
                    .url(target.wsUrl)
                    .header(CloudSyncProtocol.HEADER_DEVICE_KEY, target.deviceKey)
                    .build()
                okClient = clientInstance ?: buildOkHttpClient().also { clientInstance = it }
                built
            } catch (exc: Exception) {
                // Never include exc.message: OkHttp Headers.checkValue() can echo X-Device-Key verbatim.
                val msg = "${exc.javaClass.simpleName}: invalid WebSocket URL or header"
                val cb = activeListener
                scheduleReconnectLocked(expectedGen, delayMs = nextBackoffWithJitterLocked())
                buildFailure = cb to (connId to msg)
                null
            }
        }
        val clientToUse = okClient
        if (req == null || clientToUse == null) {
            buildFailure?.let { (cb, payload) ->
                cb?.onFailure(payload.first, null, payload.second)
            }
            return
        }

        AppLogger.i(CloudSyncManager.TAG, "ws connecting to ${CloudSyncProtocol.sanitizeUrlForLog(target.wsUrl)}")
        val socket = clientToUse.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    var stale = false
                    val cb = synchronized(lock) {
                        if (expectedGen != generation || connId != activeConnId) {
                            stale = true
                            null
                        } else {
                            activeSocket = webSocket
                            connected = true
                            currentBackoffMs = minBackoffMs
                            activeListener
                        }
                    }
                    if (stale) {
                        runCatching { webSocket.close(1000, "stale") }
                        return
                    }
                    cb?.onOpen(connId)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val cb = synchronized(lock) {
                        if (expectedGen != generation || connId != activeConnId) return
                        activeListener
                    }
                    cb?.onTextMessage(connId, text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(code, reason) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    val safeReason = reason.take(120)
                    val cb = synchronized(lock) {
                        if (expectedGen != generation || connId != activeConnId) return
                        lastTerminatedConnId = connId
                        activeSocket = null
                        connected = false
                        val delay = if (code == WS_CLOSE_UNAUTHORIZED || code == WS_CLOSE_FORBIDDEN) {
                            AppLogger.w(CloudSyncManager.TAG, "ws auth closed (code=$code) — pausing reconnect")
                            authPauseMs
                        } else {
                            nextBackoffWithJitterLocked()
                        }
                        scheduleReconnectLocked(expectedGen, delay)
                        activeListener
                    }
                    cb?.onClosed(connId, code, safeReason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val httpCode = response?.code
                    val safeMsg = sanitizeError(t, httpCode, target.deviceKey)
                    val cb = synchronized(lock) {
                        if (expectedGen != generation || connId != activeConnId) return
                        lastTerminatedConnId = connId
                        activeSocket = null
                        connected = false
                        val delay = if (httpCode == 401 || httpCode == 403) {
                            AppLogger.w(CloudSyncManager.TAG, "ws auth rejected (HTTP $httpCode) — pausing reconnect")
                            authPauseMs
                        } else {
                            nextBackoffWithJitterLocked()
                        }
                        scheduleReconnectLocked(expectedGen, delay)
                        activeListener
                    }
                    cb?.onFailure(connId, httpCode, safeMsg)
                }
            },
        )
        var shouldCancel = false
        synchronized(lock) {
            if (expectedGen != generation || connId != activeConnId) {
                shouldCancel = true
            } else if (connId != lastTerminatedConnId) {
                activeSocket = socket
            }
        }
        if (shouldCancel) {
            runCatching { socket.cancel() }
        }
    }

    private fun nextBackoffWithJitterLocked(): Long {
        val base = currentBackoffMs.coerceIn(minBackoffMs, maxBackoffMs)
        currentBackoffMs = (base * 2).coerceAtMost(maxBackoffMs)
        val maxJitter = (base / 5L).coerceAtLeast(0L)
        val jitter = if (maxJitter > 0L) Random.nextLong(0L, maxJitter + 1L) else 0L
        return base + jitter
    }

    private fun scheduleReconnectLocked(expectedGen: Long, delayMs: Long) {
        if (expectedGen != generation || desiredTarget == null) return
        reconnectFuture?.cancel(false)
        schedulerStarted = true
        val safeDelay = delayMs.coerceAtLeast(0L)
        reconnectFuture = runCatching {
            scheduler.schedule(
                { openSocket(expectedGen) },
                safeDelay,
                TimeUnit.MILLISECONDS,
            )
        }.getOrNull()
    }

    private fun sanitizeError(t: Throwable, httpCode: Int?, deviceKey: String? = null): String {
        var rawMessage = t.message?.replace(Regex("\\p{Cntrl}"), " ")
        if (rawMessage != null && !deviceKey.isNullOrEmpty()) {
            val normalizedKey = deviceKey.replace(Regex("\\p{Cntrl}"), " ")
            rawMessage = rawMessage.replace(deviceKey, "[redacted]")
            if (normalizedKey.isNotEmpty() && normalizedKey != deviceKey) {
                rawMessage = rawMessage.replace(normalizedKey, "[redacted]")
            }
        }
        val base = t.javaClass.simpleName + (rawMessage?.take(100)?.let { ": $it" } ?: "")
        val clean = base.trim()
        return if (httpCode != null) "HTTP $httpCode · $clean" else clean
    }

    companion object {
        const val DEFAULT_MIN_BACKOFF_MS = 2_000L
        const val DEFAULT_MAX_BACKOFF_MS = 60_000L
        const val DEFAULT_AUTH_PAUSE_MS = 5 * 60_000L
        const val DEFAULT_PING_INTERVAL_SEC = 20L
        private const val WS_CLOSE_UNAUTHORIZED = 4401
        private const val WS_CLOSE_FORBIDDEN = 4403
    }
}
