package com.mg4.control.cloudsync

import com.mg4.control.model.ChargeSession
import com.mg4.control.model.ChargeType
import com.mg4.control.model.StatsHistory
import com.mg4.control.model.StatsSettings
import com.mg4.control.model.Trip
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/**
 * Pure org.json serializer (no Gson reflection -> R8-safe in release APKs).
 *
 * Sign convention matches `EnergyReader.dischargeKw()` and `server/app/telemetry.py`:
 *   - `powerKw` positive = discharging / consuming
 *   - `powerKw` negative = regen / charging
 */
data class TelemetryPoint(
    val ts: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    val heading: Float? = null,
    val altitudeM: Double? = null,
    val speedKmh: Float? = null,
    val powerKw: Float? = null,
    val soc: Float? = null,
    val rangeKm: Int? = null,
    val odometerKm: Int? = null,
    val voltageV: Float? = null,
    val currentA: Float? = null,
    val battTempC: Float? = null,
    val outsideTempC: Float? = null,
    val insideTempC: Float? = null,
    val consumedKwh: Float? = null,
    val regenKwh: Float? = null,
    val sohPct: Float? = null,
    val tyreFlBar: Float? = null,
    val tyreFrBar: Float? = null,
    val tyreRlBar: Float? = null,
    val tyreRrBar: Float? = null,
    val tyreFlTempC: Float? = null,
    val tyreFrTempC: Float? = null,
    val tyreRlTempC: Float? = null,
    val tyreRrTempC: Float? = null,
    val charging: Int? = null,
    val isDc: Int? = null,
    val driveMode: String? = null,
    val regenLevel: String? = null,
    val hvacSetpointC: Float? = null,
    val ready: Int? = null,
    val readySessionId: String? = null,
) {
    val hasUsefulData: Boolean
        get() = soc != null || speedKmh != null || powerKw != null || (lat != null && lon != null) || ready != null

    fun toJson(): String {
        val obj = JSONObject()
        obj.put("ts", ts)
        putDouble(obj, "lat", lat)
        putDouble(obj, "lon", lon)
        putFloat(obj, "heading", heading)
        putDouble(obj, "altitudeM", altitudeM)
        putFloat(obj, "speedKmh", speedKmh)
        putFloat(obj, "powerKw", powerKw)
        putFloat(obj, "soc", soc)
        rangeKm?.let { obj.put("rangeKm", it) }
        odometerKm?.let { obj.put("odometerKm", it) }
        putFloat(obj, "voltageV", voltageV)
        putFloat(obj, "currentA", currentA)
        putFloat(obj, "battTempC", battTempC)
        putFloat(obj, "outsideTempC", outsideTempC)
        putFloat(obj, "insideTempC", insideTempC)
        putFloat(obj, "consumedKwh", consumedKwh)
        putFloat(obj, "regenKwh", regenKwh)
        putFloat(obj, "sohPct", sohPct)
        putFloat(obj, "tyreFlBar", tyreFlBar)
        putFloat(obj, "tyreFrBar", tyreFrBar)
        putFloat(obj, "tyreRlBar", tyreRlBar)
        putFloat(obj, "tyreRrBar", tyreRrBar)
        putFloat(obj, "tyreFlTempC", tyreFlTempC)
        putFloat(obj, "tyreFrTempC", tyreFrTempC)
        putFloat(obj, "tyreRlTempC", tyreRlTempC)
        putFloat(obj, "tyreRrTempC", tyreRrTempC)
        charging?.let { obj.put("charging", it) }
        isDc?.let { obj.put("isDc", it) }
        driveMode?.takeIf { it.isNotBlank() }?.let { obj.put("driveMode", it) }
        regenLevel?.takeIf { it.isNotBlank() }?.let { obj.put("regenLevel", it) }
        putFloat(obj, "hvacSetpointC", hvacSetpointC)
        ready?.let { obj.put("ready", it) }
        readySessionId?.takeIf { it.isNotBlank() }?.let { obj.put("readySessionId", it) }
        return obj.toString()
    }
}

object CloudSyncPayload {

    private const val VHAL_PLACEHOLDER_KPA = 220
    private const val VHAL_PLACEHOLDER_TEMP_C = 30
    private const val PLACEHOLDER_MAX_SPEED_KMH = 2.0f

    fun validTyreBar(kpa: Int?): Float? = kpa?.takeIf { it in 50..600 }?.let { it / 100f }

    fun validTyreTempC(tempC: Int?): Float? = tempC?.takeIf { it in -40..120 }?.toFloat()

    /**
     * MG4 AAOS VHAL returns exact (220 kPa, 30 °C) on all 4 wheels simultaneously when waking
     * in parked / non-READY sleep before TPMS CAN frames arrive.
     */
    fun isVhalBootPlaceholderTyres(kpa: List<Int?>, tempsC: List<Int?>, speedKmh: Float?): Boolean {
        if (kpa.size != 4 || tempsC.size != 4) return false
        if (speedKmh != null && speedKmh >= PLACEHOLDER_MAX_SPEED_KMH) return false
        return tempsC.all { it == VHAL_PLACEHOLDER_TEMP_C } &&
            kpa.all { it == null || it !in 50..600 || it == VHAL_PLACEHOLDER_KPA }
    }

    fun isTryCurrency(currency: String?): Boolean {
        val c = currency?.trim()?.uppercase() ?: return false
        return c == "TRY" || c == "TL" || c == "₺"
    }

    fun buildBatchJson(vin: String?, pointsJson: List<String>, vehicleName: String? = null): String {
        val root = JSONObject()
        vin?.trim()?.takeIf { it.isNotEmpty() }?.let { root.put("vin", it.uppercase()) }
        vehicleName?.trim()?.takeIf { it.isNotEmpty() }?.let {
            root.put("vehicle", JSONObject().put("name", it))
        }
        val arr = JSONArray()
        for (raw in pointsJson) {
            runCatching { JSONObject(raw) }.getOrNull()?.let { arr.put(it) }
        }
        root.put("points", arr)
        return root.toString()
    }

    fun buildHistoryJson(
        vin: String?,
        history: StatsHistory,
        settings: StatsSettings,
        overrideMeta: Map<Long, Long> = emptyMap(),
    ): String {
        val root = JSONObject()
        vin?.trim()?.takeIf { it.isNotEmpty() }?.let { root.put("vin", it.uppercase()) }
        val sendTryCost = isTryCurrency(settings.currency)
        val soh = settings.stateOfHealthPercent

        val tripsArr = JSONArray()
        for (t: Trip in history.trips) {
            val o = JSONObject()
            o.put("startTs", t.startMs)
            o.put("endTs", t.endMs)
            putFloat(o, "distanceKm", t.distance)
            o.put("durationS", t.durationMs / 1000.0)
            putFloat(o, "startSoc", t.socStart)
            putFloat(o, "endSoc", t.socEnd)
            putFloat(o, "consumedKwh", t.energyKwh)
            putFloat(o, "regenKwh", t.regenKwh ?: 0f)
            putFloat(o, "netKwh", t.netEnergyKwh)
            putFloat(o, "avgKwhPer100km", t.consumptionPer100)
            putFloat(o, "avgSpeedKmh", t.averageSpeedKmh)
            putFloat(o, "outsideTempAvgC", t.outsideTempC)
            putFloat(o, "sohPct", soh)
            tripsArr.put(o)
        }
        root.put("trips", tripsArr)

        val chargesArr = JSONArray()
        for (c: ChargeSession in history.charges) {
            val o = JSONObject()
            o.put("startTs", c.displayStartMs)
            o.put("endTs", c.displayEndMs)
            o.put("isDc", if (c.type == ChargeType.DC) 1 else 0)
            putFloat(o, "startSoc", c.socStart)
            putFloat(o, "endSoc", c.socEnd)
            putFloat(o, "energyKwh", c.energyKwh)
            putFloat(o, "avgKw", c.powerKw)
            o.put("durationS", c.durationMs / 1000.0)
            putFloat(o, "outsideTempC", c.outsideTempC)
            putFloat(o, "sohPct", soh)
            if (sendTryCost) {
                val totalCost = c.cost(settings)
                val unit = c.tariffOverride ?: settings.priceFor(c.type)
                val hasExplicitOverride = c.tariffOverride != null && c.tariffOverride.isFinite()
                if (totalCost != null && totalCost.isFinite() && totalCost > 0f) {
                    o.put("costTry", totalCost.toDouble())
                    o.put("unitPriceTry", unit.toDouble())
                    o.put("currency", "TRY")
                } else if (hasExplicitOverride) {
                    o.put("unitPriceTry", unit.toDouble())
                    o.put("currency", "TRY")
                }
                val updatedAt = overrideMeta[c.startMs] ?: 0L
                if (updatedAt > 0L) {
                    o.put("costUpdatedAt", updatedAt)
                }
            }
            chargesArr.put(o)
        }
        root.put("charges", chargesArr)
        root.put("points", JSONArray())
        return root.toString()
    }

    fun gzipBytes(utf8: String): ByteArray {
        val raw = utf8.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(raw.size.coerceAtLeast(64))
        GZIPOutputStream(out).use { gz -> gz.write(raw) }
        return out.toByteArray()
    }
}

private fun putFloat(obj: JSONObject, key: String, value: Float?) {
    if (value != null && value.isFinite()) {
        obj.put(key, value.toDouble())
    }
}

private fun putDouble(obj: JSONObject, key: String, value: Double?) {
    if (value != null && value.isFinite()) {
        obj.put(key, value)
    }
}
