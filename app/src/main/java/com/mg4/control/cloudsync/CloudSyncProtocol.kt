package com.mg4.control.cloudsync

import com.mg4.control.model.ChargeCurrent
import com.mg4.control.model.ChargeLimit
import com.mg4.control.model.ChargeSession
import com.mg4.control.model.StatsSettings
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Callback contract between the flavor-specific [CloudSyncWsClient] and [CloudSyncManager].
 */
interface CloudSyncWsListener {
    fun onOpen(connectionId: Long)
    fun onTextMessage(connectionId: Long, text: String)
    fun onClosed(connectionId: Long, code: Int, reason: String)
    fun onFailure(connectionId: Long, httpCode: Int?, error: String)
}

/**
 * Canonical 1 Hz live telemetry frame sent over WebSocket (`live_frame.data` and
 * `command_result.liveState`). Pure `org.json` serialization keeps release R8 builds safe.
 */
data class LiveFrame(
    val ts: Long,
    // Motion / GPS
    val lat: Double? = null,
    val lon: Double? = null,
    val heading: Float? = null,
    val altitudeM: Double? = null,
    val speedKmh: Float? = null,
    // Energy / Drive
    val powerKw: Float? = null,
    val soc: Float? = null,
    val rangeKm: Int? = null,
    val odometerKm: Int? = null,
    val voltageV: Float? = null,
    val currentA: Float? = null,
    val battTempC: Float? = null,
    val extTempC: Float? = null,
    val intTempC: Float? = null,
    val sohPct: Float? = null,
    val consumedKwh: Float? = null,
    val regenKwh: Float? = null,
    val ready: Int? = null,
    val readySessionId: String? = null,
    val driveMode: String? = null,
    val regenLevel: String? = null,
    val gear: Int? = null,
    val inPark: Int? = null,
    val onePedal: Int? = null,
    // Climate
    val climateOn: Int? = null,
    val hvacSetpointC: Float? = null,
    val hvacFanLevel: Int? = null,
    val hvacAcOn: Int? = null,
    val hvacAutoOn: Int? = null,
    val hvacEcoOn: Int? = null,
    val hvacLoopMode: Int? = null,
    val hvacDefrostFront: Int? = null,
    val hvacDefrostRear: Int? = null,
    val hvacAirFlow: Int? = null,
    // Heating
    val seatHeatLeft: Int? = null,
    val seatHeatRight: Int? = null,
    val steeringHeat: Int? = null,
    val batteryHeat: Int? = null,
    // Charging
    val charging: Int? = null,
    val isDc: Int? = null,
    val chargeCode: Int? = null,
    val gunConnected: Int? = null,
    val targetSoc: Int? = null,
    val chargeCurrentLimitA: Int? = null,
    val acCurrentCode: Int? = null,
    val chargeCurrentLimitLabel: String? = null,
    val chargePortLocked: Int? = null,
    val chargingPowerKw: Float? = null,
    val chargingVoltageV: Float? = null,
    val chargingCurrentA: Float? = null,
    // Body
    val locked: Int? = null,
    val doorsOpen: Int? = null,
    // Tyres
    val tyreFlBar: Float? = null,
    val tyreFrBar: Float? = null,
    val tyreRlBar: Float? = null,
    val tyreRrBar: Float? = null,
    val tyreFlTempC: Float? = null,
    val tyreFrTempC: Float? = null,
    val tyreRlTempC: Float? = null,
    val tyreRrTempC: Float? = null,
) {
    fun toJsonObject(): JSONObject {
        val obj = JSONObject()
        obj.put("ts", ts)
        // Motion / GPS
        putFiniteDouble(obj, "lat", lat)
        putFiniteDouble(obj, "lon", lon)
        putFiniteFloat(obj, "heading", heading)
        putFiniteDouble(obj, "altitudeM", altitudeM)
        putFiniteFloat(obj, "speedKmh", speedKmh)
        // Energy / Drive
        putFiniteFloat(obj, "powerKw", powerKw)
        putFiniteFloat(obj, "soc", soc)
        rangeKm?.let { obj.put("rangeKm", it) }
        odometerKm?.let { obj.put("odometerKm", it) }
        putFiniteFloat(obj, "voltageV", voltageV)
        putFiniteFloat(obj, "currentA", currentA)
        putFiniteFloat(obj, "battTempC", battTempC)
        putFiniteFloat(obj, "extTempC", extTempC)
        putFiniteFloat(obj, "intTempC", intTempC)
        putFiniteFloat(obj, "sohPct", sohPct)
        putFiniteFloat(obj, "consumedKwh", consumedKwh)
        putFiniteFloat(obj, "regenKwh", regenKwh)
        ready?.let { obj.put("ready", it) }
        readySessionId?.takeIf { it.isNotBlank() }?.let { obj.put("readySessionId", it) }
        driveMode?.takeIf { it.isNotBlank() }?.let { obj.put("driveMode", it) }
        regenLevel?.takeIf { it.isNotBlank() }?.let { obj.put("regenLevel", it) }
        gear?.let { obj.put("gear", it) }
        inPark?.let { obj.put("inPark", it) }
        onePedal?.let { obj.put("onePedal", it) }
        // Climate
        climateOn?.let { obj.put("climateOn", it) }
        putFiniteFloat(obj, "hvacSetpointC", hvacSetpointC)
        hvacFanLevel?.let { obj.put("hvacFanLevel", it) }
        hvacAcOn?.let { obj.put("hvacAcOn", it) }
        hvacAutoOn?.let { obj.put("hvacAutoOn", it) }
        hvacEcoOn?.let { obj.put("hvacEcoOn", it) }
        hvacLoopMode?.let { obj.put("hvacLoopMode", it) }
        hvacDefrostFront?.let { obj.put("hvacDefrostFront", it) }
        hvacDefrostRear?.let { obj.put("hvacDefrostRear", it) }
        hvacAirFlow?.let { obj.put("hvacAirFlow", it) }
        // Heating
        seatHeatLeft?.let { obj.put("seatHeatLeft", it) }
        seatHeatRight?.let { obj.put("seatHeatRight", it) }
        steeringHeat?.let { obj.put("steeringHeat", it) }
        batteryHeat?.let { obj.put("batteryHeat", it) }
        // Charging
        charging?.let { obj.put("charging", it) }
        isDc?.let { obj.put("isDc", it) }
        chargeCode?.let { obj.put("chargeCode", it) }
        gunConnected?.let { obj.put("gunConnected", it) }
        targetSoc?.let { obj.put("targetSoc", it) }
        chargeCurrentLimitA?.let { obj.put("chargeCurrentLimitA", it) }
        acCurrentCode?.let { obj.put("acCurrentCode", it) }
        chargeCurrentLimitLabel?.takeIf { it.isNotBlank() }?.let { obj.put("chargeCurrentLimitLabel", it) }
        chargePortLocked?.let { obj.put("chargePortLocked", it) }
        putFiniteFloat(obj, "chargingPowerKw", chargingPowerKw)
        putFiniteFloat(obj, "chargingVoltageV", chargingVoltageV)
        putFiniteFloat(obj, "chargingCurrentA", chargingCurrentA)
        // Body
        locked?.let { obj.put("locked", it) }
        doorsOpen?.let { obj.put("doorsOpen", it) }
        // Tyres
        putFiniteFloat(obj, "tyreFlBar", tyreFlBar)
        putFiniteFloat(obj, "tyreFrBar", tyreFrBar)
        putFiniteFloat(obj, "tyreRlBar", tyreRlBar)
        putFiniteFloat(obj, "tyreRrBar", tyreRrBar)
        putFiniteFloat(obj, "tyreFlTempC", tyreFlTempC)
        putFiniteFloat(obj, "tyreFrTempC", tyreFrTempC)
        putFiniteFloat(obj, "tyreRlTempC", tyreRlTempC)
        putFiniteFloat(obj, "tyreRrTempC", tyreRrTempC)
        return obj
    }

    fun toJson(): String = toJsonObject().toString()
}

data class FilteredTyres(
    val flBar: Float? = null,
    val frBar: Float? = null,
    val rlBar: Float? = null,
    val rrBar: Float? = null,
    val flTempC: Float? = null,
    val frTempC: Float? = null,
    val rlTempC: Float? = null,
    val rrTempC: Float? = null,
)

data class RemoteTariffs(
    val acPriceTry: Float? = null,
    val dcPriceTry: Float? = null,
    val updatedAt: Long = 0L,
)

data class RemoteChargeOverride(
    val startTs: Long,
    val unitPriceTry: Float? = null,
    val costOverride: Boolean = false,
    val updatedAt: Long = 0L,
)

data class PricingSyncPayload(
    val tariffs: RemoteTariffs? = null,
    val chargeOverrides: List<RemoteChargeOverride> = emptyList(),
)

sealed class IncomingWsMessage {
    data class Stream(val enabled: Boolean, val hz: Int) : IncomingWsMessage()
    data class Command(
        val requestId: String,
        val vin: String?,
        val command: String,
        val params: JSONObject,
    ) : IncomingWsMessage()
    data class Destination(val id: String, val vin: String, val url: String) : IncomingWsMessage()
    data class PricingSync(
        val vin: String?,
        val tariffs: RemoteTariffs? = null,
        val chargeOverride: RemoteChargeOverride? = null,
        val chargeOverrides: List<RemoteChargeOverride> = emptyList(),
    ) : IncomingWsMessage()
    data class Ping(val ts: Long) : IncomingWsMessage()
    data class Pong(val ts: Long) : IncomingWsMessage()
    data class Unknown(val type: String?) : IncomingWsMessage()
}

data class CommandResult(
    val requestId: String,
    val vin: String?,
    val status: String,
    val verified: Boolean,
    val reason: String? = null,
    val message: String,
    val liveState: LiveFrame? = null,
) {
    companion object {
        const val STATUS_OK = "ok"
        const val STATUS_REJECTED = "rejected"
        const val STATUS_ERROR = "error"
    }
}

sealed class SafetyDecision {
    data object Allowed : SafetyDecision()
    data class Rejected(val reason: String, val message: String) : SafetyDecision()
}

/**
 * Pure Kotlin + org.json protocol helpers shared by both online and offline builds
 * (zero OkHttp imports so `offline` tests and APK stay completely network-free).
 */
object CloudSyncProtocol {
    const val HEADER_DEVICE_KEY = "X-Device-Key"
    const val WS_PATH = "/api/ingest/mg4control/ws"
    const val PROTOCOL_VERSION = "2.7.3.3"

    const val REASON_REMOTE_COMMANDS_DISABLED = "remote_commands_disabled"
    const val REASON_VEHICLE_MOVING = "vehicle_moving"
    const val REASON_PARK_STATE_UNKNOWN = "park_state_unknown"
    const val REASON_WRITE_GATE_BLOCKED = "write_gate_blocked"
    const val REASON_INVALID_PARAM = "invalid_param"
    const val REASON_UNSUPPORTED_COMMAND = "unsupported_command"

    const val MIN_CLIMATE_TEMP_C = 17
    const val MAX_CLIMATE_TEMP_C = 33
    private const val MAX_VALID_SPEED_KMH = 300f

    val SUPPORTED_COMMANDS: Set<String> = setOf(
        "climate_on",
        "climate_off",
        "defrost",
        "heated_seats",
        "steering_wheel_heat",
        "battery_heat_on",
        "battery_heat_off",
        "target_soc",
        "charge_current",
        "charge_start",
        "charge_stop",
    )

    private val CHARGE_TOGGLE_COMMANDS: Set<String> = setOf("charge_start", "charge_stop")

    fun buildWsUrl(serverUrl: String, vin: String? = null): String? {
        val base = CloudSyncSettings.normalizeUrl(serverUrl)
        if (base.isEmpty()) return null
        val wsBase = when {
            base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring("https://".length)
            base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring("http://".length)
            else -> return null
        }.trimEnd('/')
        val normalizedVin = vin?.let { CloudSyncSettings.normalizeVin(it) }?.takeIf { it.isNotEmpty() }
        return if (normalizedVin != null) {
            "$wsBase$WS_PATH?vin=${URLEncoder.encode(normalizedVin, "UTF-8")}"
        } else {
            "$wsBase$WS_PATH"
        }
    }

    /**
     * Strips userinfo, query parameters, and fragments so URLs are safe for logs.
     */
    fun sanitizeUrlForLog(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val schemeIdx = noQuery.indexOf("://")
        if (schemeIdx < 0) return noQuery
        val afterScheme = noQuery.substring(schemeIdx + 3)
        val slashIdx = afterScheme.indexOf('/')
        val authority = if (slashIdx >= 0) afterScheme.substring(0, slashIdx) else afterScheme
        val host = authority.substringAfterLast('@')
        val path = if (slashIdx >= 0) afterScheme.substring(slashIdx) else ""
        return noQuery.substring(0, schemeIdx + 3) + host + path
    }

    fun filterTyres(kpa: List<Int?>, tempsC: List<Int?>, speedKmh: Float?): FilteredTyres {
        if (kpa.size != 4 || tempsC.size != 4) return FilteredTyres()
        if (CloudSyncPayload.isVhalBootPlaceholderTyres(kpa, tempsC, speedKmh)) {
            return FilteredTyres()
        }
        return FilteredTyres(
            flBar = CloudSyncPayload.validTyreBar(kpa[0]),
            frBar = CloudSyncPayload.validTyreBar(kpa[1]),
            rlBar = CloudSyncPayload.validTyreBar(kpa[2]),
            rrBar = CloudSyncPayload.validTyreBar(kpa[3]),
            flTempC = CloudSyncPayload.validTyreTempC(tempsC[0]),
            frTempC = CloudSyncPayload.validTyreTempC(tempsC[1]),
            rlTempC = CloudSyncPayload.validTyreTempC(tempsC[2]),
            rrTempC = CloudSyncPayload.validTyreTempC(tempsC[3]),
        )
    }

    fun buildHelloJson(
        vin: String?,
        version: String = PROTOCOL_VERSION,
        allowRemoteCommands: Boolean,
    ): String {
        val obj = JSONObject()
        obj.put("type", "hello")
        vin?.let { CloudSyncSettings.normalizeVin(it) }?.takeIf { it.isNotEmpty() }?.let {
            obj.put("vin", it)
        }
        obj.put("version", version)
        obj.put("allowRemoteCommands", allowRemoteCommands)
        obj.put("acceptsDestination", true)
        return obj.toString()
    }

    fun buildLiveFrameJson(vin: String?, frame: LiveFrame): String {
        val obj = JSONObject()
        obj.put("type", "live_frame")
        vin?.let { CloudSyncSettings.normalizeVin(it) }?.takeIf { it.isNotEmpty() }?.let {
            obj.put("vin", it)
        }
        obj.put("ts", frame.ts)
        obj.put("data", frame.toJsonObject())
        return obj.toString()
    }

    fun buildCommandResultJson(result: CommandResult): String {
        val obj = JSONObject()
        obj.put("type", "command_result")
        obj.put("requestId", result.requestId)
        result.vin?.let { CloudSyncSettings.normalizeVin(it) }?.takeIf { it.isNotEmpty() }?.let {
            obj.put("vin", it)
        }
        obj.put("status", result.status)
        obj.put("verified", result.verified)
        obj.put("reason", result.reason ?: JSONObject.NULL)
        obj.put("message", result.message)
        obj.put("liveState", result.liveState?.toJsonObject() ?: JSONObject.NULL)
        return obj.toString()
    }

    fun buildPingJson(tsMs: Long): String =
        JSONObject().put("type", "ping").put("ts", tsMs).toString()

    fun buildPongJson(tsMs: Long): String =
        JSONObject().put("type", "pong").put("ts", tsMs).toString()

    fun parseIncoming(raw: String): IncomingWsMessage? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val type = optNonNullString(obj, "type").trim().lowercase(Locale.US)
        if (type.isEmpty()) return null
        return when (type) {
            "stream" -> {
                val enabledRaw = if (obj.has("enabled") && !obj.isNull("enabled")) obj.opt("enabled") else false
                val enabled = parseFlexibleBoolean(enabledRaw) ?: false
                val hzRaw = if (obj.has("hz") && !obj.isNull("hz")) parseExactInt(obj.opt("hz")) else 1
                val hz = (hzRaw ?: 1).coerceIn(1, 2)
                IncomingWsMessage.Stream(enabled = enabled, hz = hz)
            }
            "command" -> {
                val requestId = optNonNullString(obj, "requestId").trim()
                val command = optNonNullString(obj, "command").trim().lowercase(Locale.US)
                if (requestId.isEmpty() || command.isEmpty()) return null
                val vin = if (obj.has("vin") && !obj.isNull("vin")) {
                    CloudSyncSettings.normalizeVin(optNonNullString(obj, "vin")).takeIf { it.isNotEmpty() }
                } else {
                    null
                }
                val params = obj.optJSONObject("params") ?: JSONObject()
                IncomingWsMessage.Command(
                    requestId = requestId,
                    vin = vin,
                    command = command,
                    params = params,
                )
            }
            "ping" -> {
                val ts = if (obj.has("ts") && !obj.isNull("ts")) obj.optLong("ts", System.currentTimeMillis()) else System.currentTimeMillis()
                IncomingWsMessage.Ping(ts = ts)
            }
            "pong" -> {
                val ts = if (obj.has("ts") && !obj.isNull("ts")) obj.optLong("ts", 0L) else 0L
                IncomingWsMessage.Pong(ts = ts)
            }
            "destination" -> {
                val id = obj.optString("id")
                val vin = obj.optString("vin").trim().uppercase(Locale.US)
                val url = obj.optString("url")
                if (!id.matches(Regex("[a-f0-9]{32}")) || vin.isBlank() ||
                    url.length > 4096 || !url.startsWith("https://")) return null
                IncomingWsMessage.Destination(id, vin, url)
            }
            "pricing_sync" -> {
                val vin = if (obj.has("vin") && !obj.isNull("vin")) {
                    CloudSyncSettings.normalizeVin(optNonNullString(obj, "vin")).takeIf { it.isNotEmpty() }
                } else {
                    null
                }
                val tariffs = obj.optJSONObject("tariffs")?.let { parseRemoteTariffs(it) }
                val single = obj.optJSONObject("chargeOverride")?.let { parseRemoteChargeOverride(it) }
                val list = parseRemoteChargeOverrideArray(obj.optJSONArray("chargeOverrides"))
                IncomingWsMessage.PricingSync(
                    vin = vin,
                    tariffs = tariffs,
                    chargeOverride = single,
                    chargeOverrides = list,
                )
            }
            else -> IncomingWsMessage.Unknown(type)
        }
    }

    fun buildPricingSyncRequestJson(
        vin: String?,
        settings: StatsSettings,
        priceUpdatedAtMs: Long,
        charges: List<ChargeSession>,
        overrideMeta: Map<Long, Long>,
    ): String {
        val root = JSONObject()
        vin?.let { CloudSyncSettings.normalizeVin(it) }?.takeIf { it.isNotEmpty() }?.let {
            root.put("vin", it)
        }
        val tariffsObj = JSONObject()
        if (settings.priceAc.isFinite()) tariffsObj.put("acPriceTry", settings.priceAc.toDouble())
        if (settings.priceDc.isFinite()) tariffsObj.put("dcPriceTry", settings.priceDc.toDouble())
        tariffsObj.put("updatedAt", priceUpdatedAtMs.coerceAtLeast(0L))
        root.put("tariffs", tariffsObj)

        val chargesByStart = charges.associateBy { it.startMs }
        val sortedMeta = overrideMeta.entries
            .filter { it.value > 0L }
            .sortedByDescending { it.value }
            .take(200)
        val arr = JSONArray()
        for ((startMs, updatedAt) in sortedMeta) {
            val session = chargesByStart[startMs] ?: continue
            val item = JSONObject()
            item.put("startTs", session.displayStartMs)
            item.put("updatedAt", updatedAt)
            val overridePrice = session.tariffOverride
            if (overridePrice != null && overridePrice.isFinite()) {
                item.put("unitPriceTry", overridePrice.toDouble())
            } else {
                item.put("clear", true)
            }
            arr.put(item)
        }
        root.put("chargeOverrides", arr)
        return root.toString()
    }

    fun parsePricingSyncResponse(raw: String): PricingSyncPayload? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val tariffs = obj.optJSONObject("tariffs")?.let { parseRemoteTariffs(it) }
        val overrides = parseRemoteChargeOverrideArray(obj.optJSONArray("chargeOverrides"))
        return PricingSyncPayload(tariffs = tariffs, chargeOverrides = overrides)
    }

    private fun parseRemoteTariffs(obj: JSONObject): RemoteTariffs {
        val acRaw = when {
            obj.has("acPriceTry") && !obj.isNull("acPriceTry") -> obj.opt("acPriceTry")
            obj.has("acPrice") && !obj.isNull("acPrice") -> obj.opt("acPrice")
            else -> null
        }
        val dcRaw = when {
            obj.has("dcPriceTry") && !obj.isNull("dcPriceTry") -> obj.opt("dcPriceTry")
            obj.has("dcPrice") && !obj.isNull("dcPrice") -> obj.opt("dcPrice")
            else -> null
        }
        val ac = parseFiniteDouble(acRaw)?.takeIf { it in 0.0..500.0 }?.toFloat()
        val dc = parseFiniteDouble(dcRaw)?.takeIf { it in 0.0..500.0 }?.toFloat()
        val ts = parsePositiveTimestampMs(obj.opt("updatedAt")) ?: 0L
        return RemoteTariffs(acPriceTry = ac, dcPriceTry = dc, updatedAt = ts)
    }

    private fun parseRemoteChargeOverrideArray(arr: JSONArray?): List<RemoteChargeOverride> {
        if (arr == null) return emptyList()
        val out = ArrayList<RemoteChargeOverride>(arr.length().coerceAtMost(200))
        for (i in 0 until arr.length().coerceAtMost(200)) {
            val item = arr.optJSONObject(i) ?: continue
            parseRemoteChargeOverride(item)?.let { out.add(it) }
        }
        return out
    }

    private fun parseRemoteChargeOverride(obj: JSONObject): RemoteChargeOverride? {
        val startTs = parsePositiveTimestampMs(obj.opt("startTs")) ?: return null
        val updatedAt = parsePositiveTimestampMs(obj.opt("updatedAt")) ?: return null
        val unitRaw = when {
            obj.has("unitPriceTry") && !obj.isNull("unitPriceTry") -> obj.opt("unitPriceTry")
            obj.has("unitPrice") && !obj.isNull("unitPrice") -> obj.opt("unitPrice")
            else -> null
        }
        val unit = parseFiniteDouble(unitRaw)?.takeIf { it in 0.0..500.0 }?.toFloat()
        val hasClear = obj.has("clear") && !obj.isNull("clear") && (parseFlexibleBoolean(obj.opt("clear")) == true)
        val isOverride = if (hasClear) {
            false
        } else if (obj.has("costOverride") && !obj.isNull("costOverride")) {
            parseFlexibleBoolean(obj.opt("costOverride")) ?: (unit != null)
        } else {
            unit != null
        }
        return RemoteChargeOverride(
            startTs = startTs,
            unitPriceTry = if (isOverride) unit else null,
            costOverride = isOverride && unit != null,
            updatedAt = updatedAt,
        )
    }

    private fun parsePositiveTimestampMs(raw: Any?): Long? {
        val d = parseFiniteDouble(raw) ?: return null
        if (d <= 0.0) return null
        return if (d < 1e12) (d * 1000.0).toLong() else d.toLong()
    }

    /**
     * Mandatory on-vehicle safety gate executed before every remote command.
     *
     * - If `allowRemoteCommands == false` -> rejected (`remote_commands_disabled`).
     * - If command not in [SUPPORTED_COMMANDS] -> rejected (`unsupported_command`).
     * - Comfort commands (climate, defrost, seat/steering/battery heating) & charge settings
     *   are allowed both parked and driving (`target_soc`/`charge_current` also enforce
     *   `VehicleWriteGate` when enabled by the user).
     * - `charge_start`/`charge_stop`: rejected fail-closed (`park_state_unknown`) if raw
     *   `speedKmh` is non-finite, negative, or `> 300`; rejected (`vehicle_moving`) if
     *   `speedKmh >= 1`; allowed only when `inPark == true || charging == true || (speedKmh in 0..<1)`;
     *   otherwise fail-closed with `park_state_unknown`.
     */
    fun evaluateCommandSafety(
        command: String,
        allowRemoteCommands: Boolean,
        speedKmh: Float?,
        inPark: Boolean?,
        charging: Boolean?,
    ): SafetyDecision {
        if (!allowRemoteCommands) {
            return SafetyDecision.Rejected(
                reason = REASON_REMOTE_COMMANDS_DISABLED,
                message = "Araçta uzaktan komutlara izin verilmiyor.",
            )
        }
        val normalized = command.trim().lowercase(Locale.US)
        if (normalized !in SUPPORTED_COMMANDS) {
            return SafetyDecision.Rejected(
                reason = REASON_UNSUPPORTED_COMMAND,
                message = "Desteklenmeyen komut: $normalized",
            )
        }
        if (normalized in CHARGE_TOGGLE_COMMANDS) {
            if (speedKmh != null && (!speedKmh.isFinite() || speedKmh < 0f || speedKmh > MAX_VALID_SPEED_KMH)) {
                return SafetyDecision.Rejected(
                    reason = REASON_PARK_STATE_UNKNOWN,
                    message = "Araç hız bilgisi geçersiz; şarj başlatılamaz veya durdurulamaz.",
                )
            }
            if (speedKmh != null && speedKmh >= 1f) {
                return SafetyDecision.Rejected(
                    reason = REASON_VEHICLE_MOVING,
                    message = "Araç hareket halindeyken şarj başlatılamaz veya durdurulamaz.",
                )
            }
            val stationary = inPark == true ||
                charging == true ||
                (speedKmh != null && speedKmh >= 0f && speedKmh < 1f)
            if (!stationary) {
                return SafetyDecision.Rejected(
                    reason = REASON_PARK_STATE_UNKNOWN,
                    message = "Araç park veya şarj durumu doğrulanamadı.",
                )
            }
        }
        return SafetyDecision.Allowed
    }

    /**
     * Parses optional `temperatureC` (or `temperature`). Returns `(valid, valueOrNull)`.
     */
    fun parseTemperatureC(params: JSONObject): Pair<Boolean, Int?> {
        val raw = when {
            params.has("temperatureC") && !params.isNull("temperatureC") -> params.opt("temperatureC")
            params.has("temperature") && !params.isNull("temperature") -> params.opt("temperature")
            else -> return true to null
        }
        val d = parseFiniteDouble(raw) ?: return false to null
        if (d < MIN_CLIMATE_TEMP_C.toDouble() || d > MAX_CLIMATE_TEMP_C.toDouble()) return false to null
        return true to d.roundToInt().coerceIn(MIN_CLIMATE_TEMP_C, MAX_CLIMATE_TEMP_C)
    }

    /**
     * Parses optional boolean field accepting `Boolean`, `0`/`1`, or `"true"`/`"false"`/`"on"`/`"off"`.
     */
    fun parseBooleanParam(params: JSONObject, key: String, defaultValue: Boolean? = null): Pair<Boolean, Boolean?> {
        if (!params.has(key) || params.isNull(key)) return true to defaultValue
        val parsed = parseFlexibleBoolean(params.opt(key)) ?: return false to null
        return true to parsed
    }

    /**
     * Parses optional seat heating level (`0..3` or boolean where `true -> 3`, `false -> 0`).
     */
    fun parseSeatHeatLevel(params: JSONObject, key: String): Pair<Boolean, Int?> {
        if (!params.has(key) || params.isNull(key)) return true to null
        val raw = params.opt(key)
        if (raw is Boolean) return true to (if (raw) 3 else 0)
        val n = parseExactInt(raw) ?: return false to null
        return if (n in 0..3) true to n else false to null
    }

    /**
     * Parses required `targetSoc` (`40..100`, step `10`). Returns `null` if missing or invalid.
     */
    fun parseTargetSoc(params: JSONObject): Int? {
        if (!params.has("targetSoc") || params.isNull("targetSoc")) return null
        val pct = parseExactInt(params.opt("targetSoc")) ?: return null
        if (pct !in ChargeLimit.MIN_PCT..ChargeLimit.MAX_PCT) return null
        if ((pct - ChargeLimit.MIN_PCT) % ChargeLimit.PAS_PCT != 0) return null
        return pct
    }

    /**
     * Parses required AC current limit into vehicle code `1..4` (`1=6A, 2=8A, 3=16A, 4=MAX`).
     * Accepts `acCurrentCode` (`1..4`) or `currentLimitA` (`6`/`8`/`16`/`0` or `"6A"`/`"8A"`/`"16A"`/`"MAX"`).
     */
    fun parseAcCurrentCode(params: JSONObject): Int? {
        if (params.has("acCurrentCode") && !params.isNull("acCurrentCode")) {
            val code = parseExactInt(params.opt("acCurrentCode")) ?: return null
            return code.takeIf { ChargeCurrent.valide(it) }
        }
        if (params.has("currentLimitA") && !params.isNull("currentLimitA")) {
            val raw = params.opt("currentLimitA")
            if (raw is Boolean) return null
            if (raw is String) {
                val t = raw.trim().uppercase(Locale.US).replace(Regex("\\s+"), "")
                if (t == "MAX" || t == "0" || t == "0A") return ChargeCurrent.CODE_MAX
                if (t.contains("MAX")) return null
                return ChargeCurrent.code(t)
            }
            val amps = parseExactInt(raw) ?: return null
            return when (amps) {
                6 -> 1
                8 -> 2
                16 -> 3
                0 -> ChargeCurrent.CODE_MAX
                else -> null
            }
        }
        return null
    }

    fun boolToFlag(value: Boolean?): Int? = value?.let { if (it) 1 else 0 }

    private fun parseFlexibleBoolean(raw: Any?): Boolean? = when (raw) {
        is Boolean -> raw
        is Number -> when (raw.toDouble()) {
            1.0 -> true
            0.0 -> false
            else -> null
        }
        is String -> when (raw.trim().lowercase(Locale.US)) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> null
        }
        else -> null
    }

    private fun parseFiniteDouble(raw: Any?): Double? = when (raw) {
        is Boolean -> null
        is Number -> raw.toDouble().takeIf { it.isFinite() }
        is String -> raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    private fun optNonNullString(obj: JSONObject, key: String): String =
        if (obj.has(key) && !obj.isNull(key)) obj.optString(key, "") else ""

    private fun parseExactInt(raw: Any?): Int? {
        val d = parseFiniteDouble(raw) ?: return null
        if (d % 1.0 != 0.0 || d < Int.MIN_VALUE || d > Int.MAX_VALUE) return null
        return d.toInt()
    }
}

private fun putFiniteFloat(obj: JSONObject, key: String, value: Float?) {
    if (value != null && value.isFinite()) {
        obj.put(key, value.toDouble())
    }
}

private fun putFiniteDouble(obj: JSONObject, key: String, value: Double?) {
    if (value != null && value.isFinite()) {
        obj.put(key, value)
    }
}
