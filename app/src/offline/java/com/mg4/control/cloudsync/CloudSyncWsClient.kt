package com.mg4.control.cloudsync

/**
 * Flavor `offline`: OkHttp is not bundled — WebSocket live stream is a complete no-op.
 * Public constructor and method signatures mirror the `online` implementation identically.
 */
@Suppress("unused", "UNUSED_PARAMETER", "SameReturnValue")
class CloudSyncWsClient(
    private val minBackoffMs: Long = DEFAULT_MIN_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    private val authPauseMs: Long = DEFAULT_AUTH_PAUSE_MS,
    private val pingIntervalSec: Long = DEFAULT_PING_INTERVAL_SEC,
) {
    fun connect(wsUrl: String, deviceKey: String, listener: CloudSyncWsListener) = Unit

    fun sendText(text: String): Boolean = false

    fun isConnected(): Boolean = false

    fun disconnect() = Unit

    fun shutdown() = Unit

    companion object {
        const val DEFAULT_MIN_BACKOFF_MS = 2_000L
        const val DEFAULT_MAX_BACKOFF_MS = 60_000L
        const val DEFAULT_AUTH_PAUSE_MS = 5 * 60_000L
        const val DEFAULT_PING_INTERVAL_SEC = 20L
    }
}
