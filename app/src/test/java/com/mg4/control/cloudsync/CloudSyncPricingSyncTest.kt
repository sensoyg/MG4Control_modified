package com.mg4.control.cloudsync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mg4.control.model.ChargeSession
import com.mg4.control.model.ChargeType
import com.mg4.control.model.StatsHistory
import com.mg4.control.model.StatsSettings
import com.mg4.control.stats.StatsStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CloudSyncPricingSyncTest {

    private lateinit var context: Context
    private lateinit var store: StatsStore

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("mg4_stats", Context.MODE_PRIVATE).edit().clear().commit()
        store = StatsStore(context)
        store.clear()
    }

    @Test
    fun buildPricingSyncRequestEmitsZeroTimestampForUneditedDefaultsAndSetClearOverrides() {
        val now = System.currentTimeMillis()
        val c1 = ChargeSession(
            startMs = now - 3_600_000L,
            endMs = now - 1_800_000L,
            type = ChargeType.AC,
            socStart = 40f,
            socEnd = 70f,
            energyKwh = 18.0f,
            measuredPowerKw = 7.0f,
            outsideTempC = 15f,
            tariffOverride = 8.25f,
        )
        val c2 = ChargeSession(
            startMs = now - 7_200_000L,
            endMs = now - 5_400_000L,
            type = ChargeType.DC,
            socStart = 20f,
            socEnd = 80f,
            energyKwh = 35.0f,
            measuredPowerKw = 50.0f,
            outsideTempC = 14f,
            tariffOverride = null,
        )
        val raw = CloudSyncProtocol.buildPricingSyncRequestJson(
            vin = "lsjtest0001",
            settings = StatsSettings(priceAc = 0.187f, priceDc = 0.45f),
            priceUpdatedAtMs = 0L,
            charges = listOf(c1, c2),
            overrideMeta = mapOf(c1.startMs to 1_760_000_000_000L, c2.startMs to 1_760_000_100_000L),
        )
        val obj = JSONObject(raw)
        assertEquals("LSJTEST0001", obj.getString("vin"))
        assertEquals(0L, obj.getJSONObject("tariffs").getLong("updatedAt"))
        val arr = obj.getJSONArray("chargeOverrides")
        assertEquals(2, arr.length())
        // Sorted descending by updatedAt -> c2 (clear=true) first, c1 (8.25) second
        val first = arr.getJSONObject(0)
        assertTrue(first.getBoolean("clear"))
        assertEquals(c2.displayStartMs, first.getLong("startTs"))
        val second = arr.getJSONObject(1)
        assertEquals(8.25, second.getDouble("unitPriceTry"), 1e-3)
        assertFalse(second.optBoolean("clear", false))
    }

    @Test
    fun parsePricingSyncResponseAndIncomingWsMessage() {
        val respJson = """
            {
              "ok": true,
              "tariffs": {"acPriceTry": 3.75, "dcPriceTry": 11.40, "updatedAt": 1760000500000},
              "chargeOverrides": [
                {"startTs": 1760000000000, "unitPriceTry": 9.10, "costOverride": true, "updatedAt": 1760000600000},
                {"startTs": 1760000100000, "costOverride": false, "updatedAt": 1760000700000}
              ]
            }
        """.trimIndent()
        val parsed = CloudSyncProtocol.parsePricingSyncResponse(respJson)
        assertNotNull(parsed)
        assertEquals(3.75f, parsed!!.tariffs!!.acPriceTry!!, 1e-3f)
        assertEquals(11.40f, parsed.tariffs!!.dcPriceTry!!, 1e-3f)
        assertEquals(1_760_000_500_000L, parsed.tariffs!!.updatedAt)
        assertEquals(2, parsed.chargeOverrides.size)
        assertTrue(parsed.chargeOverrides[0].costOverride)
        assertEquals(9.10f, parsed.chargeOverrides[0].unitPriceTry!!, 1e-3f)
        assertFalse(parsed.chargeOverrides[1].costOverride)
        assertNull(parsed.chargeOverrides[1].unitPriceTry)

        val wsJson = """
            {
              "type": "pricing_sync",
              "vin": "lsjtest0001",
              "tariffs": {"acPriceTry": 4.10, "dcPriceTry": 12.20, "updatedAt": 1760000800000},
              "chargeOverride": {"startTs": 1760000000000, "unitPriceTry": 7.50, "costOverride": true, "updatedAt": 1760000900000}
            }
        """.trimIndent()
        val msg = CloudSyncProtocol.parseIncoming(wsJson)
        assertTrue(msg is IncomingWsMessage.PricingSync)
        val ps = msg as IncomingWsMessage.PricingSync
        assertEquals("LSJTEST0001", ps.vin)
        assertEquals(4.10f, ps.tariffs!!.acPriceTry!!, 1e-3f)
        assertEquals(7.50f, ps.chargeOverride!!.unitPriceTry!!, 1e-3f)
    }

    @Test
    fun statsStoreLwwProtectsDefaultsAndMatchesOverridesWithinTwoMinutes() {
        assertEquals(0L, store.priceUpdatedAtMs())
        // Saving non-price setting keeps timestamp 0
        store.saveSettings(store.settings().copy(skipShortTrips = true))
        assertEquals(0L, store.priceUpdatedAtMs())

        // Remote tariffs apply and switch default € -> ₺
        val t1 = 1_760_000_000_000L
        assertTrue(store.applyRemoteTariffs(3.50f, 10.90f, t1))
        assertEquals(3.50f, store.settings().priceAc, 1e-3f)
        assertEquals(10.90f, store.settings().priceDc, 1e-3f)
        assertEquals("₺", store.settings().currency)
        assertEquals(t1, store.priceUpdatedAtMs())

        // Stale remote update is rejected
        assertFalse(store.applyRemoteTariffs(1.00f, 2.00f, t1 - 10_000L))
        assertEquals(3.50f, store.settings().priceAc, 1e-3f)

        // Local price edit advances timestamp
        store.saveSettings(store.settings().copy(priceAc = 4.00f))
        assertTrue(store.priceUpdatedAtMs() > t1)

        // Per-charge override LWW within ±2 min
        val now = System.currentTimeMillis()
        val c = ChargeSession(
            startMs = now - 3_600_000L,
            endMs = now - 1_800_000L,
            type = ChargeType.AC,
            socStart = 30f,
            socEnd = 80f,
            energyKwh = 30.0f,
            measuredPowerKw = 7.0f,
            outsideTempC = 16f,
        )
        store.addCharge(c)
        val tSet = now - 10_000L
        val changedSet = store.applyRemoteChargeOverrides(
            listOf(RemoteChargeOverride(startTs = c.startMs + 90_000L, unitPriceTry = 8.80f, costOverride = true, updatedAt = tSet))
        )
        assertEquals(1, changedSet)
        assertEquals(8.80f, store.history().charges.first().tariffOverride!!, 1e-3f)

        // Older clear is ignored
        val changedStale = store.applyRemoteChargeOverrides(
            listOf(RemoteChargeOverride(startTs = c.startMs, unitPriceTry = null, costOverride = false, updatedAt = tSet - 1_000L))
        )
        assertEquals(0, changedStale)
        assertEquals(8.80f, store.history().charges.first().tariffOverride!!, 1e-3f)

        // Newer clear removes override
        val changedClear = store.applyRemoteChargeOverrides(
            listOf(RemoteChargeOverride(startTs = c.startMs - 90_000L, unitPriceTry = null, costOverride = false, updatedAt = tSet + 5_000L))
        )
        assertEquals(1, changedClear)
        assertNull(store.history().charges.first().tariffOverride)
    }

    @Test
    fun buildHistoryJsonIncludesCostUpdatedAtAndOverrideWithoutTotalCost() {
        val now = System.currentTimeMillis()
        val c = ChargeSession(
            startMs = now - 3_600_000L,
            endMs = now - 1_800_000L,
            type = ChargeType.AC,
            socStart = 30f,
            socEnd = 80f,
            energyKwh = null,
            measuredPowerKw = null,
            outsideTempC = 16f,
            tariffOverride = 6.75f,
        )
        val json = JSONObject(
            CloudSyncPayload.buildHistoryJson(
                vin = "LSJTEST0001",
                history = StatsHistory(trips = emptyList(), charges = listOf(c)),
                settings = StatsSettings(currency = "₺"),
                overrideMeta = mapOf(c.startMs to 1_760_000_123_000L),
            )
        )
        val obj = json.getJSONArray("charges").getJSONObject(0)
        assertEquals(6.75, obj.getDouble("unitPriceTry"), 1e-3)
        assertEquals(1_760_000_123_000L, obj.getLong("costUpdatedAt"))
    }
}
