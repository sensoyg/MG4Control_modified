package com.mg4.control.cloudsync

import android.content.Context
import androidx.core.content.edit
import com.mg4.control.util.UserStorage
import java.util.Locale

/**
 * Settings for syncing 1 Hz telemetry and trip/charge history to a self-hosted MG Takip server.
 */
data class CloudSyncSettings(
    val enabled: Boolean = false,
    val serverUrl: String = "",
    val deviceKey: String = "",
    val vin: String = "",
    val flushIntervalSec: Int = DEFAULT_FLUSH_INTERVAL_SEC,
    val allowRemoteCommands: Boolean = true,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && deviceKey.isNotBlank()

    companion object {
        const val DEFAULT_FLUSH_INTERVAL_SEC = 30
        const val MIN_FLUSH_INTERVAL_SEC = 10
        const val MAX_FLUSH_INTERVAL_SEC = 300
        val FLUSH_CHOICES = listOf(15, 30, 60)

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            return if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }

        fun normalizeVin(raw: String): String = raw.trim().uppercase(Locale.US)

        fun clampFlushInterval(sec: Int): Int = sec.coerceIn(MIN_FLUSH_INTERVAL_SEC, MAX_FLUSH_INTERVAL_SEC)
    }
}

/**
 * Masks secrets so full write-only device keys are never redisplayed in UI or logs.
 */
fun maskDeviceKey(raw: String): String =
    if (raw.length <= 4) "••••" else "••••" + raw.takeLast(4)

/**
 * Plain-text config file (`mg4control_mgtakip.txt`) for importing server credentials from USB or
 * Downloads without typing a long key on the head-unit keyboard.
 */
object CloudSyncConfigFile {
    const val FILE_NAME = "mg4control_mgtakip.txt"

    data class Parsed(
        val serverUrl: String? = null,
        val deviceKey: String? = null,
        val vin: String? = null,
        val flushIntervalSec: Int? = null,
        val allowRemoteCommands: Boolean? = null,
    ) {
        val hasAnyValue: Boolean
            get() = !serverUrl.isNullOrBlank() || !deviceKey.isNullOrBlank()
    }

    fun parse(text: String): Parsed {
        var url: String? = null
        var key: String? = null
        var vin: String? = null
        var interval: Int? = null
        var allowRemote: Boolean? = null

        for (rawLine in text.replace("\uFEFF", "").split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val name = line.substring(0, eq).trim().lowercase(Locale.US)
            val value = line.substring(eq + 1).trim().trim('"').trim('\'')
            if (value.isEmpty()) continue
            when (name) {
                "url", "server_url", "server" -> url = CloudSyncSettings.normalizeUrl(value)
                "device_key", "key", "x_device_key" -> key = value
                "vin" -> vin = CloudSyncSettings.normalizeVin(value)
                "flush_interval_sec", "flush_sec", "interval" ->
                    value.toIntOrNull()?.let { interval = CloudSyncSettings.clampFlushInterval(it) }
                "allow_remote_commands", "remote_commands" -> when (value.lowercase(Locale.US)) {
                    "true", "1", "yes", "on" -> allowRemote = true
                    "false", "0", "no", "off" -> allowRemote = false
                }
            }
        }
        return Parsed(
            serverUrl = url,
            deviceKey = key,
            vin = vin,
            flushIntervalSec = interval,
            allowRemoteCommands = allowRemote,
        )
    }

    fun template(comments: List<String>, existingUrl: String = "", existingVin: String = ""): String = buildString {
        comments.forEach { append("# ").append(it).append('\n') }
        append('\n')
        append("server_url = ").append(existingUrl).append('\n')
        append("device_key = \n")
        append("vin = ").append(existingVin).append('\n')
        append("flush_interval_sec = 30\n")
        append("allow_remote_commands = true\n")
    }
}

/**
 * Persistent store backed by private SharedPreferences, guarded for Direct Boot (`LOCKED_BOOT_COMPLETED`).
 */
object CloudSyncStore {
    private const val PREFS = "mg4_cloud_sync"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_DEVICE_KEY = "device_key"
    private const val KEY_VIN = "vin"
    private const val KEY_FLUSH_SEC = "flush_interval_sec"
    const val KEY_ALLOW_REMOTE_COMMANDS = "allow_remote_commands"

    fun read(context: Context): CloudSyncSettings {
        if (!UserStorage.isReadable(context)) return CloudSyncSettings()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return CloudSyncSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            serverUrl = CloudSyncSettings.normalizeUrl(prefs.getString(KEY_SERVER_URL, "") ?: ""),
            deviceKey = (prefs.getString(KEY_DEVICE_KEY, "") ?: "").trim(),
            vin = CloudSyncSettings.normalizeVin(prefs.getString(KEY_VIN, "") ?: ""),
            flushIntervalSec = CloudSyncSettings.clampFlushInterval(
                prefs.getInt(KEY_FLUSH_SEC, CloudSyncSettings.DEFAULT_FLUSH_INTERVAL_SEC),
            ),
            allowRemoteCommands = prefs.getBoolean(KEY_ALLOW_REMOTE_COMMANDS, true),
        )
    }

    fun save(context: Context, settings: CloudSyncSettings) {
        if (!UserStorage.isReadable(context)) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit {
            putBoolean(KEY_ENABLED, settings.enabled)
            putString(KEY_SERVER_URL, CloudSyncSettings.normalizeUrl(settings.serverUrl))
            putString(KEY_DEVICE_KEY, settings.deviceKey.trim())
            putString(KEY_VIN, CloudSyncSettings.normalizeVin(settings.vin))
            putInt(KEY_FLUSH_SEC, CloudSyncSettings.clampFlushInterval(settings.flushIntervalSec))
            putBoolean(KEY_ALLOW_REMOTE_COMMANDS, settings.allowRemoteCommands)
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        if (!UserStorage.isReadable(context)) return
        save(context, read(context).copy(enabled = enabled))
    }
}
