package com.mg4.control.cloudsync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CloudSyncProtocolTest {

    @Test
    fun destinationPreservesEncodedMapLinks() {
        val url = "https://maps.apple.com/?ll=40%2C30&name=A+B"
        val json = JSONObject().put("type", "destination").put("id", "a".repeat(32))
            .put("vin", "test").put("url", url)
        val msg = CloudSyncProtocol.parseIncoming(json.toString()) as IncomingWsMessage.Destination
        assertEquals("TEST", msg.vin)
        assertEquals(url, msg.url)
        assertNull(CloudSyncProtocol.parseIncoming(json.put("url", "file:///invalid").toString()))
        assertTrue(JSONObject(CloudSyncProtocol.buildHelloJson("test", "1", true)).getBoolean("acceptsDestination"))
    }

    @Test
    fun buildWsUrlConvertsSchemesAndSanitizesLogs() {
        assertEquals(
            "wss://example.com/api/ingest/mg4control/ws",
            CloudSyncProtocol.buildWsUrl("https://example.com/"),
        )
        assertEquals(
            "wss://example.com/api/ingest/mg4control/ws?vin=LSJTEST0001",
            CloudSyncProtocol.buildWsUrl("example.com", "lsjtest0001"),
        )
        assertEquals(
            "ws://127.0.0.1:8080/api/ingest/mg4control/ws?vin=LSJTEST0002",
            CloudSyncProtocol.buildWsUrl("http://127.0.0.1:8080/", "LSJTEST0002"),
        )
        assertNull(CloudSyncProtocol.buildWsUrl("   "))
        assertEquals(
            "wss://example.com/api/ingest/mg4control/ws",
            CloudSyncProtocol.sanitizeUrlForLog("wss://user:secret@example.com/api/ingest/mg4control/ws?vin=LSJTEST0001&token=abc"),
        )
    }

    @Test
    fun liveFrameSerializesAllCanonicalFieldsAndKeepsSetpointWhenClimateOff() {
        val frame = LiveFrame(
            ts = 1_760_000_000_000L,
            lat = 41.01,
            lon = 28.97,
            heading = 182.5f,
            altitudeM = 35.2,
            speedKmh = 64.0f,
            powerKw = 12.4f,
            soc = 71.5f,
            rangeKm = 305,
            odometerKm = 18_500,
            voltageV = 399.0f,
            currentA = 31.1f,
            battTempC = 22.0f,
            extTempC = 11.5f,
            intTempC = Float.NaN,
            sohPct = 97.5f,
            consumedKwh = 4.2f,
            regenKwh = 0.8f,
            ready = 1,
            readySessionId = "rdy_1",
            driveMode = "ECO",
            regenLevel = "HIGH",
            gear = 4,
            inPark = 0,
            onePedal = 0,
            climateOn = 0,
            hvacSetpointC = 22f,
            hvacFanLevel = 3,
            hvacAcOn = 0,
            hvacAutoOn = 1,
            hvacEcoOn = 1,
            hvacLoopMode = 0,
            hvacDefrostFront = 0,
            hvacDefrostRear = 1,
            hvacAirFlow = 2,
            seatHeatLeft = 3,
            seatHeatRight = 1,
            steeringHeat = 1,
            batteryHeat = 0,
            charging = 0,
            isDc = 0,
            chargeCode = 0,
            gunConnected = 0,
            targetSoc = 80,
            chargeCurrentLimitA = 16,
            acCurrentCode = 3,
            chargeCurrentLimitLabel = "16A",
            chargePortLocked = 1,
            chargingPowerKw = null,
            locked = 1,
            doorsOpen = 0,
            tyreFlBar = 2.55f,
            tyreFrBar = 2.52f,
            tyreRlBar = 2.60f,
            tyreRrBar = 2.58f,
            tyreFlTempC = 19f,
            tyreFrTempC = 18f,
            tyreRlTempC = 17f,
            tyreRrTempC = 18f,
        )
        val obj = JSONObject(CloudSyncProtocol.buildLiveFrameJson("lsjtest0001", frame))
        assertEquals("live_frame", obj.getString("type"))
        assertEquals("LSJTEST0001", obj.getString("vin"))
        assertEquals(1_760_000_000_000L, obj.getLong("ts"))

        val d = obj.getJSONObject("data")
        assertEquals(11.5, d.getDouble("extTempC"), 1e-3)
        assertFalse(d.has("intTempC"))
        assertEquals(0, d.getInt("climateOn"))
        assertEquals(22.0, d.getDouble("hvacSetpointC"), 1e-3)
        assertEquals(3, d.getInt("hvacFanLevel"))
        assertEquals(1, d.getInt("hvacAutoOn"))
        assertEquals(1, d.getInt("hvacEcoOn"))
        assertEquals(0, d.getInt("hvacLoopMode"))
        assertEquals(1, d.getInt("hvacDefrostRear"))
        assertEquals(2, d.getInt("hvacAirFlow"))
        assertEquals(3, d.getInt("seatHeatLeft"))
        assertEquals(1, d.getInt("seatHeatRight"))
        assertEquals(1, d.getInt("steeringHeat"))
        assertEquals(0, d.getInt("batteryHeat"))
        assertEquals(80, d.getInt("targetSoc"))
        assertEquals(16, d.getInt("chargeCurrentLimitA"))
        assertEquals(3, d.getInt("acCurrentCode"))
        assertEquals("16A", d.getString("chargeCurrentLimitLabel"))
        assertEquals(1, d.getInt("chargePortLocked"))
        assertFalse(d.has("chargingPowerKw"))
        assertEquals(1, d.getInt("locked"))
        assertEquals(0, d.getInt("doorsOpen"))
        assertEquals(4, d.getInt("gear"))
        assertEquals(0, d.getInt("inPark"))
        assertEquals(0, d.getInt("onePedal"))
        assertEquals("ECO", d.getString("driveMode"))
        assertEquals("HIGH", d.getString("regenLevel"))
        assertEquals(2.55, d.getDouble("tyreFlBar"), 1e-3)
    }

    @Test
    fun maxAcCurrentCodeOmitsAmpsAndEmitsMaxLabel() {
        val frame = LiveFrame(
            ts = 100L,
            chargeCurrentLimitA = null,
            acCurrentCode = 4,
            chargeCurrentLimitLabel = "MAX",
        )
        val d = frame.toJsonObject()
        assertFalse(d.has("chargeCurrentLimitA"))
        assertEquals(4, d.getInt("acCurrentCode"))
        assertEquals("MAX", d.getString("chargeCurrentLimitLabel"))
    }

    @Test
    fun filterTyresSuppressesStationary30CBootPlaceholdersOnly() {
        val placeholder = CloudSyncProtocol.filterTyres(
            kpa = listOf(220, null, 220, 220),
            tempsC = listOf(30, 30, 30, 30),
            speedKmh = 0f,
        )
        assertNull(placeholder.flBar)
        assertNull(placeholder.frTempC)
        assertNull(placeholder.rrBar)

        val moving = CloudSyncProtocol.filterTyres(
            kpa = listOf(220, 220, 220, 220),
            tempsC = listOf(30, 30, 30, 30),
            speedKmh = 45f,
        )
        assertEquals(2.20f, moving.flBar!!, 1e-4f)
        assertEquals(30f, moving.flTempC!!, 1e-4f)

        val realParked = CloudSyncProtocol.filterTyres(
            kpa = listOf(254, 252, 258, 256),
            tempsC = listOf(14, 14, 13, 13),
            speedKmh = 0f,
        )
        assertEquals(2.54f, realParked.flBar!!, 1e-4f)
        assertEquals(13f, realParked.rrTempC!!, 1e-4f)
    }

    @Test
    fun helloAndCommandResultEnvelopesMatchContract() {
        val hello = JSONObject(CloudSyncProtocol.buildHelloJson("lsjtest", "2.7.3.0", true))
        assertEquals("hello", hello.getString("type"))
        assertEquals("LSJTEST", hello.getString("vin"))
        assertEquals("2.7.3.0", hello.getString("version"))
        assertTrue(hello.getBoolean("allowRemoteCommands"))

        val rejected = JSONObject(
            CloudSyncProtocol.buildCommandResultJson(
                CommandResult(
                    requestId = "req-1",
                    vin = "lsjtest",
                    status = CommandResult.STATUS_REJECTED,
                    verified = false,
                    reason = CloudSyncProtocol.REASON_VEHICLE_MOVING,
                    message = "moving",
                    liveState = null,
                ),
            ),
        )
        assertEquals("command_result", rejected.getString("type"))
        assertEquals("req-1", rejected.getString("requestId"))
        assertEquals("LSJTEST", rejected.getString("vin"))
        assertEquals("rejected", rejected.getString("status"))
        assertFalse(rejected.getBoolean("verified"))
        assertEquals("vehicle_moving", rejected.getString("reason"))
        assertTrue(rejected.isNull("liveState"))

        val ok = JSONObject(
            CloudSyncProtocol.buildCommandResultJson(
                CommandResult(
                    requestId = "req-2",
                    vin = null,
                    status = CommandResult.STATUS_OK,
                    verified = true,
                    reason = null,
                    message = "done",
                    liveState = LiveFrame(ts = 42L, climateOn = 1, hvacSetpointC = 21f),
                ),
            ),
        )
        assertFalse(ok.has("vin"))
        assertTrue(ok.isNull("reason"))
        assertEquals(1, ok.getJSONObject("liveState").getInt("climateOn"))
        assertEquals(21.0, ok.getJSONObject("liveState").getDouble("hvacSetpointC"), 1e-3)
    }

    @Test
    fun parseIncomingHandlesStreamCommandPingPongAndInvalidInputs() {
        val s1 = CloudSyncProtocol.parseIncoming("""{"type":"stream","enabled":true,"hz":1}""")
        assertEquals(IncomingWsMessage.Stream(enabled = true, hz = 1), s1)

        val s2 = CloudSyncProtocol.parseIncoming("""{"type":"stream","enabled":0,"hz":9}""")
        assertEquals(IncomingWsMessage.Stream(enabled = false, hz = 2), s2)

        val cmd = CloudSyncProtocol.parseIncoming(
            """{"type":"command","requestId":"abc123","vin":"lsjtest","command":"CLIMATE_ON","params":{"temperatureC":22}}""",
        ) as IncomingWsMessage.Command
        assertEquals("abc123", cmd.requestId)
        assertEquals("LSJTEST", cmd.vin)
        assertEquals("climate_on", cmd.command)
        assertEquals(22, cmd.params.getInt("temperatureC"))

        val cmdNoParams = CloudSyncProtocol.parseIncoming(
            """{"type":"command","requestId":"r2","command":"charge_stop"}""",
        ) as IncomingWsMessage.Command
        assertNull(cmdNoParams.vin)
        assertEquals(0, cmdNoParams.params.length())

        assertNull(CloudSyncProtocol.parseIncoming("""{"type":"command","command":"climate_on"}"""))
        assertNull(CloudSyncProtocol.parseIncoming("""{"type":"command","requestId":"x"}"""))
        assertNull(CloudSyncProtocol.parseIncoming("""{"type":null}"""))
        assertNull(CloudSyncProtocol.parseIncoming("""{"type":"command","requestId":null,"command":"climate_on"}"""))
        assertNull(CloudSyncProtocol.parseIncoming("""{"type":"command","requestId":"x","command":null}"""))
        val cmdNullVin = CloudSyncProtocol.parseIncoming(
            """{"type":"command","requestId":"r3","vin":null,"command":"charge_stop"}""",
        ) as IncomingWsMessage.Command
        assertNull(cmdNullVin.vin)
        assertEquals(IncomingWsMessage.Ping(12345L), CloudSyncProtocol.parseIncoming("""{"type":"ping","ts":12345}"""))
        assertEquals(IncomingWsMessage.Pong(67890L), CloudSyncProtocol.parseIncoming("""{"type":"pong","ts":67890}"""))
        assertEquals(IncomingWsMessage.Unknown("notice"), CloudSyncProtocol.parseIncoming("""{"type":"notice"}"""))
        assertNull(CloudSyncProtocol.parseIncoming("not-json"))
        assertNull(CloudSyncProtocol.parseIncoming("  "))
    }

    @Test
    fun evaluateCommandSafetyCoversAllRules() {
        // Master toggle disabled -> reject everything
        val disabled = CloudSyncProtocol.evaluateCommandSafety("climate_on", false, 0f, true, false)
        assertTrue(disabled is SafetyDecision.Rejected)
        assertEquals(CloudSyncProtocol.REASON_REMOTE_COMMANDS_DISABLED, (disabled as SafetyDecision.Rejected).reason)

        // Unsupported / iSmart-only commands -> reject
        for (cmd in listOf("lock", "unlock", "tailgate", "find_car", "windows_open")) {
            val res = CloudSyncProtocol.evaluateCommandSafety(cmd, true, 0f, true, false)
            assertTrue("$cmd should be rejected", res is SafetyDecision.Rejected)
            assertEquals(CloudSyncProtocol.REASON_UNSUPPORTED_COMMAND, (res as SafetyDecision.Rejected).reason)
        }

        // Comfort + charge setting commands allowed while driving
        val drivingAllowed = listOf(
            "climate_on",
            "climate_off",
            "defrost",
            "heated_seats",
            "steering_wheel_heat",
            "battery_heat_on",
            "battery_heat_off",
            "target_soc",
            "charge_current",
        )
        for (cmd in drivingAllowed) {
            assertEquals(
                "$cmd should be allowed while driving",
                SafetyDecision.Allowed,
                CloudSyncProtocol.evaluateCommandSafety(cmd, true, 110f, false, false),
            )
        }

        // charge_start / charge_stop safety checks
        for (cmd in listOf("charge_start", "charge_stop")) {
            val moving = CloudSyncProtocol.evaluateCommandSafety(cmd, true, 1.0f, false, false)
            assertEquals(CloudSyncProtocol.REASON_VEHICLE_MOVING, (moving as SafetyDecision.Rejected).reason)

            val movingEvenIfParkFlag = CloudSyncProtocol.evaluateCommandSafety(cmd, true, 5.0f, true, false)
            assertEquals(CloudSyncProtocol.REASON_VEHICLE_MOVING, (movingEvenIfParkFlag as SafetyDecision.Rejected).reason)

            assertEquals(SafetyDecision.Allowed, CloudSyncProtocol.evaluateCommandSafety(cmd, true, 0.5f, false, false))
            assertEquals(SafetyDecision.Allowed, CloudSyncProtocol.evaluateCommandSafety(cmd, true, null, true, false))
            assertEquals(SafetyDecision.Allowed, CloudSyncProtocol.evaluateCommandSafety(cmd, true, null, false, true))

            val unknown = CloudSyncProtocol.evaluateCommandSafety(cmd, true, null, false, false)
            assertEquals(CloudSyncProtocol.REASON_PARK_STATE_UNKNOWN, (unknown as SafetyDecision.Rejected).reason)

            for (badSpeed in listOf(Float.NaN, -5f, 305f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
                val parkedRejected = CloudSyncProtocol.evaluateCommandSafety(cmd, true, badSpeed, true, false)
                assertTrue("$cmd with badSpeed=$badSpeed and inPark=true must reject", parkedRejected is SafetyDecision.Rejected)
                assertEquals(CloudSyncProtocol.REASON_PARK_STATE_UNKNOWN, (parkedRejected as SafetyDecision.Rejected).reason)

                val chargingRejected = CloudSyncProtocol.evaluateCommandSafety(cmd, true, badSpeed, false, true)
                assertTrue("$cmd with badSpeed=$badSpeed and charging=true must reject", chargingRejected is SafetyDecision.Rejected)
                assertEquals(CloudSyncProtocol.REASON_PARK_STATE_UNKNOWN, (chargingRejected as SafetyDecision.Rejected).reason)
            }
        }
    }

    @Test
    fun paramParsersValidateRangesAndAliases() {
        assertEquals(true to null, CloudSyncProtocol.parseTemperatureC(JSONObject()))
        assertEquals(true to 22, CloudSyncProtocol.parseTemperatureC(JSONObject("""{"temperatureC":22}""")))
        assertEquals(true to 24, CloudSyncProtocol.parseTemperatureC(JSONObject("""{"temperature":24}""")))
        assertEquals(true to 17, CloudSyncProtocol.parseTemperatureC(JSONObject("""{"temperatureC":17}""")))
        assertEquals(true to 33, CloudSyncProtocol.parseTemperatureC(JSONObject("""{"temperatureC":33}""")))
        assertFalse(CloudSyncProtocol.parseTemperatureC(JSONObject("""{"temperatureC":16}""")).first)
        assertFalse(CloudSyncProtocol.parseTemperatureC(JSONObject("""{"temperatureC":34}""")).first)
        assertFalse(CloudSyncProtocol.parseTemperatureC(JSONObject("""{"temperatureC":true}""")).first)
        assertFalse(CloudSyncProtocol.parseTemperatureC(JSONObject("""{"temperatureC":"hot"}""")).first)

        assertEquals(true to true, CloudSyncProtocol.parseBooleanParam(JSONObject("""{"on":1}"""), "on"))
        assertEquals(true to false, CloudSyncProtocol.parseBooleanParam(JSONObject("""{"on":"off"}"""), "on"))
        assertEquals(true to true, CloudSyncProtocol.parseBooleanParam(JSONObject(), "on", defaultValue = true))
        assertFalse(CloudSyncProtocol.parseBooleanParam(JSONObject("""{"on":2}"""), "on").first)

        assertEquals(true to 2, CloudSyncProtocol.parseSeatHeatLevel(JSONObject("""{"seatLeft":2}"""), "seatLeft"))
        assertEquals(true to 3, CloudSyncProtocol.parseSeatHeatLevel(JSONObject("""{"seatLeft":true}"""), "seatLeft"))
        assertEquals(true to 0, CloudSyncProtocol.parseSeatHeatLevel(JSONObject("""{"seatRight":false}"""), "seatRight"))
        assertEquals(true to null, CloudSyncProtocol.parseSeatHeatLevel(JSONObject(), "seatLeft"))
        assertFalse(CloudSyncProtocol.parseSeatHeatLevel(JSONObject("""{"seatLeft":4}"""), "seatLeft").first)
        assertFalse(CloudSyncProtocol.parseSeatHeatLevel(JSONObject("""{"seatLeft":-1}"""), "seatLeft").first)

        assertEquals(80, CloudSyncProtocol.parseTargetSoc(JSONObject("""{"targetSoc":80}""")))
        assertEquals(40, CloudSyncProtocol.parseTargetSoc(JSONObject("""{"targetSoc":40}""")))
        assertEquals(100, CloudSyncProtocol.parseTargetSoc(JSONObject("""{"targetSoc":100}""")))
        assertNull(CloudSyncProtocol.parseTargetSoc(JSONObject("""{"targetSoc":30}""")))
        assertNull(CloudSyncProtocol.parseTargetSoc(JSONObject("""{"targetSoc":75}""")))
        assertNull(CloudSyncProtocol.parseTargetSoc(JSONObject()))

        assertEquals(1, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":6}""")))
        assertEquals(2, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":8}""")))
        assertEquals(3, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":16}""")))
        assertEquals(4, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":0}""")))
        assertEquals(4, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":"MAX"}""")))
        assertEquals(4, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":"0A"}""")))
        assertEquals(4, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":"0 A"}""")))
        assertEquals(4, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":"0\tA"}""")))
        assertNull(CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":"MAXA"}""")))
        assertNull(CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":"MAX A"}""")))
        assertEquals(3, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":"16A"}""")))
        assertEquals(3, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":"16 A"}""")))
        assertEquals(2, CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"acCurrentCode":2}""")))
        assertNull(CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"acCurrentCode":5,"currentLimitA":16}""")))
        assertNull(CloudSyncProtocol.parseAcCurrentCode(JSONObject("""{"currentLimitA":10}""")))
        assertNull(CloudSyncProtocol.parseAcCurrentCode(JSONObject()))
    }

    @Test
    fun cloudSyncSettingsDefaultsAndStorePersistAllowRemoteCommands() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val defaults = CloudSyncSettings()
        assertTrue(defaults.allowRemoteCommands)

        // Fresh store defaults to true
        val initial = CloudSyncStore.read(ctx)
        assertTrue(initial.allowRemoteCommands)

        // Persist false and verify read-back
        CloudSyncStore.save(
            ctx,
            CloudSyncSettings(
                enabled = true,
                serverUrl = "https://example.com",
                deviceKey = "demo-key-123",
                vin = "LSJTEST0001",
                flushIntervalSec = 15,
                allowRemoteCommands = false,
            ),
        )
        val reloaded = CloudSyncStore.read(ctx)
        assertFalse(reloaded.allowRemoteCommands)
        assertEquals("https://example.com", reloaded.serverUrl)
        assertEquals(15, reloaded.flushIntervalSec)

        // Config file parser supports allow_remote_commands
        val parsedOff = CloudSyncConfigFile.parse("server_url=https://example.com\nallow_remote_commands=false\n")
        assertEquals(false, parsedOff.allowRemoteCommands)
        val parsedOn = CloudSyncConfigFile.parse("remote_commands = on\n")
        assertEquals(true, parsedOn.allowRemoteCommands)
        assertNotNull(CloudSyncConfigFile.template(listOf("comment")).takeIf { it.contains("allow_remote_commands = true") })
    }
}
