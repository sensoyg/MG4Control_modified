package com.mg4.control.cloudsync

import com.mg4.control.hardware.EnergyReader
import com.mg4.control.model.ChargeSession
import com.mg4.control.model.ChargeType
import com.mg4.control.model.StatsHistory
import com.mg4.control.model.StatsSettings
import com.mg4.control.model.Trip
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CloudSyncPayloadTest {

    @Test
    fun telemetryPointSerializesExpectedKeysAndOmitsNullsAndNaN() {
        val pt = TelemetryPoint(
            ts = 1_760_000_000_123L,
            lat = 41.0082,
            lon = 28.9784,
            speedKmh = 72.5f,
            powerKw = -18.4f, // regen / charging sign preserved
            soc = 64.5f,
            rangeKm = 280,
            odometerKm = 12_345,
            voltageV = 398.2f,
            currentA = -46.2f,
            battTempC = 24.5f,
            outsideTempC = 17.0f,
            insideTempC = Float.NaN,
            tyreFlBar = 2.52f,
            tyreFrTempC = 29f,
            charging = 1,
            isDc = 0,
            driveMode = "NORMAL",
        )
        val json = JSONObject(pt.toJson())
        assertEquals(1_760_000_000_123L, json.getLong("ts"))
        assertEquals(41.0082, json.getDouble("lat"), 1e-6)
        assertEquals(-18.4, json.getDouble("powerKw"), 1e-3)
        assertEquals(64.5, json.getDouble("soc"), 1e-3)
        assertEquals(24.5, json.getDouble("battTempC"), 1e-3)
        assertEquals(2.52, json.getDouble("tyreFlBar"), 1e-3)
        assertEquals(1, json.getInt("charging"))
        assertEquals(0, json.getInt("isDc"))
        assertEquals("NORMAL", json.getString("driveMode"))
        assertFalse(json.has("insideTempC"))
        assertFalse(json.has("hvacSetpointC"))
        assertFalse(json.has("tyreRrBar"))
    }

    @Test
    fun batchJsonAndGzipRoundTripWorkWithAndWithoutVin() {
        val p1 = TelemetryPoint(ts = 1000L, soc = 50f).toJson()
        val withVin = JSONObject(CloudSyncPayload.buildBatchJson("lsjwh409", listOf(p1)))
        assertEquals("LSJWH409", withVin.getString("vin"))
        assertEquals(1, withVin.getJSONArray("points").length())

        val withoutVin = CloudSyncPayload.buildBatchJson("", listOf(p1))
        val gz = CloudSyncPayload.gzipBytes(withoutVin)
        val restored = GZIPInputStream(ByteArrayInputStream(gz)).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val parsed = JSONObject(restored)
        assertFalse(parsed.has("vin"))
        assertEquals(50.0, parsed.getJSONArray("points").getJSONObject(0).getDouble("soc"), 1e-3)
    }

    @Test
    fun historyJsonOnlyIncludesCostTryForTryCurrency() {
        val trip = Trip(
            startMs = 10_000L,
            endMs = 610_000L,
            distanceKm = 12,
            energyKwh = 2.4f,
            climateKwh = null,
            accessoriesKwh = null,
            regenKwh = 0.4f,
            socStart = 80f,
            socEnd = 76f,
            outsideTempC = 18f,
            integratedKm = 12.2f,
        )
        val charge = ChargeSession(
            startMs = 20_000L,
            endMs = 3_620_000L,
            type = ChargeType.DC,
            socStart = 20f,
            socEnd = 80f,
            energyKwh = 37.0f,
            measuredPowerKw = 37.0f,
            outsideTempC = 16f,
            tariffOverride = 9.5f,
        )
        val history = StatsHistory(trips = listOf(trip), charges = listOf(charge))

        val eurJson = JSONObject(CloudSyncPayload.buildHistoryJson("LSJ123", history, StatsSettings(currency = "€", priceAc = 0.2f)))
        assertFalse(eurJson.getJSONArray("trips").getJSONObject(0).has("costTry"))
        assertFalse(eurJson.getJSONArray("charges").getJSONObject(0).has("costTry"))

        val tryJson = JSONObject(
            CloudSyncPayload.buildHistoryJson("LSJ123", history, StatsSettings(currency = "₺", priceAc = 2.6f, priceDc = 10.5f, stateOfHealthPercent = 96.5f)),
        )
        val tObj = tryJson.getJSONArray("trips").getJSONObject(0)
        val cObj = tryJson.getJSONArray("charges").getJSONObject(0)
        assertEquals(2.0, tObj.getDouble("netKwh"), 1e-2)
        assertFalse(tObj.has("costTry"))
        assertEquals(96.5, tObj.getDouble("sohPct"), 1e-2)
        assertEquals(1, cObj.getInt("isDc"))
        assertEquals(351.5, cObj.getDouble("costTry"), 1e-1)
        assertEquals(9.5, cObj.getDouble("unitPriceTry"), 1e-2)
    }

    @Test
    fun configFileParserHandlesBomCommentsAndQuotes() {
        val text = "\uFEFF# header\n" +
            "; ignored\n" +
            "server_url = \"https://mg4.duckdns.org/\"\n" +
            "device_key = 'demo-key-placeholder'\n" +
            "vin = lsjwh409x\n" +
            "flush_interval_sec = 45\n"
        val parsed = CloudSyncConfigFile.parse(text)
        assertEquals("https://mg4.duckdns.org", parsed.serverUrl)
        assertEquals("demo-key-placeholder", parsed.deviceKey)
        assertEquals("LSJWH409X", parsed.vin)
        assertEquals(45, parsed.flushIntervalSec)
        assertTrue(parsed.hasAnyValue)

        val empty = CloudSyncConfigFile.parse("# only comment\n")
        assertFalse(empty.hasAnyValue)
        assertNull(empty.serverUrl)
    }

    @Test
    fun telemetryPointSerializesReadyAndBoundaryMarker() {
        val active = TelemetryPoint(ts = 2000L, ready = 1, readySessionId = "rdy_123")
        assertTrue(active.hasUsefulData)
        val activeJson = JSONObject(active.toJson())
        assertEquals(1, activeJson.getInt("ready"))
        assertEquals("rdy_123", activeJson.getString("readySessionId"))

        val boundary = TelemetryPoint(ts = 3000L, ready = 0, readySessionId = "   ")
        assertTrue(boundary.hasUsefulData)
        val boundaryJson = JSONObject(boundary.toJson())
        assertEquals(0, boundaryJson.getInt("ready"))
        assertFalse(boundaryJson.has("readySessionId"))
    }

    @Test
    fun vhalBootPlaceholderTyresDetectedOnlyWhenAllFourMatchStationary() {
        assertTrue(
            CloudSyncPayload.isVhalBootPlaceholderTyres(
                kpa = listOf(220, 220, 220, 220),
                tempsC = listOf(30, 30, 30, 30),
                speedKmh = 0f,
            ),
        )
        assertTrue(
            CloudSyncPayload.isVhalBootPlaceholderTyres(
                kpa = listOf(220, 220, 220, 220),
                tempsC = listOf(30, 30, 30, 30),
                speedKmh = null,
            ),
        )
        assertTrue(
            CloudSyncPayload.isVhalBootPlaceholderTyres(
                kpa = listOf(null, 220, 220, 220),
                tempsC = listOf(30, 30, 30, 30),
                speedKmh = 0f,
            ),
        )
        assertTrue(
            CloudSyncPayload.isVhalBootPlaceholderTyres(
                kpa = listOf(0, 220, 220, 220),
                tempsC = listOf(30, 30, 30, 30),
                speedKmh = 0f,
            ),
        )
        // Moving car with 220 kPa / 30°C in summer must NOT be treated as placeholder
        assertFalse(
            CloudSyncPayload.isVhalBootPlaceholderTyres(
                kpa = listOf(220, 220, 220, 220),
                tempsC = listOf(30, 30, 30, 30),
                speedKmh = 40f,
            ),
        )
        // Genuine parked reading
        assertFalse(
            CloudSyncPayload.isVhalBootPlaceholderTyres(
                kpa = listOf(256, 256, 256, 256),
                tempsC = listOf(18, 16, 18, 18),
                speedKmh = 0f,
            ),
        )
        // Real hot parked tyres with non-default pressure
        assertFalse(
            CloudSyncPayload.isVhalBootPlaceholderTyres(
                kpa = listOf(250, 250, 250, 250),
                tempsC = listOf(30, 30, 30, 30),
                speedKmh = 0f,
            ),
        )
        assertEquals(2.56f, CloudSyncPayload.validTyreBar(256)!!, 1e-4f)
        assertNull(CloudSyncPayload.validTyreBar(0))
        assertNull(CloudSyncPayload.validTyreBar(650))
        assertEquals(18f, CloudSyncPayload.validTyreTempC(18)!!, 1e-4f)
        assertNull(CloudSyncPayload.validTyreTempC(-50))
        assertNull(CloudSyncPayload.validTyreTempC(150))
    }

    @Test
    fun batteryTempCReturnsNullAndIsOmittedFromJson() {
        assertNull(EnergyReader.batteryTempC())
        val json = JSONObject(TelemetryPoint(ts = 5000L, soc = 60f, battTempC = null).toJson())
        assertFalse(json.has("battTempC"))
    }
}
