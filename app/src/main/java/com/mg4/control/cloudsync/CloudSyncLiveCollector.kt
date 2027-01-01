package com.mg4.control.cloudsync

import android.content.Context
import android.location.Location
import android.os.SystemClock
import com.mg4.control.debug.AppLogger
import com.mg4.control.hardware.EnergyReader
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.hardware.TyreProbe
import com.mg4.control.hardware.VehicleWriteGate
import com.mg4.control.model.ChargeControl
import com.mg4.control.model.ChargeCurrent
import com.mg4.control.model.ChargeDisplay
import com.mg4.control.model.ChargeLimit
import com.mg4.control.model.ChargePortLock
import com.mg4.control.model.ChargeType
import com.mg4.control.model.PowerIntegrator
import com.mg4.control.stats.StatsStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Collects fresh VHAL snapshots for 1 Hz WebSocket streaming and executes safe remote commands
 * on the dedicated `mg4-cloudcmd` thread (never on `main`, `ReadyWatcher`, `worker`, `uploader`,
 * or OkHttp callbacks).
 */
object CloudSyncLiveCollector {
    private const val SOH_CACHE_MS = 30_000L
    private const val CLIMATE_SETTLE_MS = 350L
    private const val CHARGE_SETTING_SETTLE_MS = 450L
    private const val CHARGE_TOGGLE_SETTLE_MS = 500L
    private const val SEAT_HEAT_JOIN_TIMEOUT_MS = 8_500L

    private val WHEEL_ORDER = listOf(
        TyreProbe.Roue.AVANT_GAUCHE,
        TyreProbe.Roue.AVANT_DROITE,
        TyreProbe.Roue.ARRIERE_GAUCHE,
        TyreProbe.Roue.ARRIERE_DROITE,
    )

    @Volatile private var cachedSohPct: Float? = null
    @Volatile private var cachedSohAtElapsedMs: Long = 0L

    fun collectLiveFrame(
        ctx: Context,
        location: Location?,
        ready: Boolean?,
        readySessionId: String?,
        lastTsMs: Long = 0L,
    ): LiveFrame {
        val rawNowMs = System.currentTimeMillis()
        val nowMs = if (rawNowMs <= lastTsMs) lastTsMs + 1L else rawNowMs

        val speedKmh = runCatching { MG4Hardware.getVehicleSpeedKmh()?.takeIf { it in 0f..300f } }.getOrNull()

        // Single pure read of charge properties (avoids ChargeProbe.observer side effect).
        val rawCharge = runCatching { EnergyReader.chargeRaw() }.getOrNull()
        val chargeCode = rawCharge?.statut?.takeIf { it >= 0 }
        val charging = ChargeDisplay.enCharge(chargeCode)
        val gunConnected = if (rawCharge == null || (rawCharge.ac == null && rawCharge.dc == null)) {
            null
        } else {
            ChargeDisplay.priseSignalee(rawCharge.ac, rawCharge.dc)
        }
        val plugType = rawCharge?.let { ChargeDisplay.type(it.ac, it.dc) }
        val isDc = if (charging == true || gunConnected == true) {
            when (plugType) {
                ChargeType.DC -> 1
                ChargeType.AC -> 0
                null -> null
            }
        } else {
            null
        }
        val targetSoc = ChargeLimit.pct(rawCharge?.cible)
        val acCurrentCode = runCatching { EnergyReader.acCurrentCode() }.getOrNull()
        val chargeCurrentLimitA = ChargeCurrent.amperes(acCurrentCode)
        val chargeCurrentLimitLabel = ChargeCurrent.texte(acCurrentCode)
        val chargePortLocked = when (runCatching { EnergyReader.portLock() }.getOrNull()) {
            ChargePortLock.LOCK -> 1
            ChargePortLock.UNLOCK -> 0
            else -> null
        }

        val voltageV = runCatching { EnergyReader.packVoltageV() }.getOrNull()
        val currentA = runCatching { EnergyReader.packCurrentA() }.getOrNull()
        val powerKw = runCatching { PowerIntegrator.batteryPowerKw(voltageV, currentA) }.getOrNull()
        val chargingPowerKw = if (charging == true && powerKw != null) {
            if (powerKw < 0f) -powerKw else 0f
        } else {
            null
        }
        val chargingVoltageV = if (charging == true) voltageV else null
        val chargingCurrentA = if (charging == true && currentA != null) {
            if (currentA < 0f) -currentA else 0f
        } else {
            null
        }

        val soc = runCatching { EnergyReader.soc() }.getOrNull()
        val rangeKm = runCatching { EnergyReader.rangeKm() }.getOrNull()
        val odometerKm = runCatching { EnergyReader.odometerKm() }.getOrNull()
        val battTempC = runCatching { EnergyReader.batteryTempC() }.getOrNull()
        val extTempC = runCatching {
            MG4Hardware.getOutsideTempCelsius()?.takeIf { it > -50f && it < 80f && it != 0f }
        }.getOrNull()

        // Fresh climate snapshot every tick (always emits hvacSetpointC even when climate is off).
        val climate = runCatching {
            if (MG4Hardware.hasClimateControl()) MG4Hardware.getClimateState() else null
        }.getOrNull()

        val seatHeatLeft = runCatching { MG4Hardware.getSeatHeatLeftOrNull() }.getOrNull()
        val seatHeatRight = runCatching { MG4Hardware.getSeatHeatRightOrNull() }.getOrNull()
        val steeringHeat = runCatching { MG4Hardware.getSteeringHeatOrNull() }.getOrNull()
        val batteryHeat = runCatching { MG4Hardware.isBatteryHeatingOn() }.getOrNull()

        // Use readGearRaw() directly — NEVER call isVehicleInPark() at 1 Hz (it logs every call).
        val locked = runCatching { MG4Hardware.readCentralLock() }.getOrNull()
        val doorsOpen = runCatching { MG4Hardware.isFrontDoorOpen() }.getOrNull()
        val gear = runCatching { MG4Hardware.readGearRaw() }.getOrNull()
        val inPark = gear?.let { if (it == 1) 1 else 0 }
        val onePedal = runCatching { MG4Hardware.isOnePedalOn() }.getOrNull()
        val driveMode = runCatching { MG4Hardware.getDriveMode()?.name }.getOrNull()
        val regenLevel = runCatching { MG4Hardware.getRegenLevel()?.name }.getOrNull()

        // TyreProbe internally caches TPMS reads for 2 s; keep placeholder filter active.
        val tyresRaw = runCatching { TyreProbe.pneusRecents()?.roues }.getOrNull()
        val tyres = CloudSyncProtocol.filterTyres(
            kpa = WHEEL_ORDER.map { tyresRaw?.get(it)?.pression },
            tempsC = WHEEL_ORDER.map { tyresRaw?.get(it)?.temperature },
            speedKmh = speedKmh,
        )

        val sohPct = readCachedSoh(ctx)

        return LiveFrame(
            ts = nowMs,
            lat = location?.latitude,
            lon = location?.longitude,
            heading = location?.takeIf { it.hasBearing() }?.bearing,
            altitudeM = location?.takeIf { it.hasAltitude() }?.altitude,
            speedKmh = speedKmh,
            powerKw = powerKw,
            soc = soc,
            rangeKm = rangeKm,
            odometerKm = odometerKm,
            voltageV = voltageV,
            currentA = currentA,
            battTempC = battTempC,
            extTempC = extTempC,
            sohPct = sohPct,
            ready = CloudSyncProtocol.boolToFlag(ready),
            readySessionId = if (ready == true) readySessionId else null,
            driveMode = driveMode,
            regenLevel = regenLevel,
            gear = gear,
            inPark = inPark,
            onePedal = CloudSyncProtocol.boolToFlag(onePedal),
            climateOn = CloudSyncProtocol.boolToFlag(climate?.powerOn),
            hvacSetpointC = climate?.tempC?.toFloat(),
            hvacFanLevel = climate?.fanLevel,
            hvacAcOn = CloudSyncProtocol.boolToFlag(climate?.acOn),
            hvacAutoOn = CloudSyncProtocol.boolToFlag(climate?.autoOn),
            hvacEcoOn = CloudSyncProtocol.boolToFlag(climate?.ecoOn),
            hvacLoopMode = climate?.loopMode,
            hvacDefrostFront = CloudSyncProtocol.boolToFlag(climate?.defrostFront),
            hvacDefrostRear = CloudSyncProtocol.boolToFlag(climate?.defrostRear),
            hvacAirFlow = climate?.airFlow,
            seatHeatLeft = seatHeatLeft,
            seatHeatRight = seatHeatRight,
            steeringHeat = CloudSyncProtocol.boolToFlag(steeringHeat),
            batteryHeat = CloudSyncProtocol.boolToFlag(batteryHeat),
            charging = CloudSyncProtocol.boolToFlag(charging),
            isDc = isDc,
            chargeCode = chargeCode,
            gunConnected = CloudSyncProtocol.boolToFlag(gunConnected),
            targetSoc = targetSoc,
            chargeCurrentLimitA = chargeCurrentLimitA,
            acCurrentCode = acCurrentCode,
            chargeCurrentLimitLabel = chargeCurrentLimitLabel,
            chargePortLocked = chargePortLocked,
            chargingPowerKw = chargingPowerKw,
            chargingVoltageV = chargingVoltageV,
            chargingCurrentA = chargingCurrentA,
            locked = CloudSyncProtocol.boolToFlag(locked),
            doorsOpen = CloudSyncProtocol.boolToFlag(doorsOpen),
            tyreFlBar = tyres.flBar,
            tyreFrBar = tyres.frBar,
            tyreRlBar = tyres.rlBar,
            tyreRrBar = tyres.rrBar,
            tyreFlTempC = tyres.flTempC,
            tyreFrTempC = tyres.frTempC,
            tyreRlTempC = tyres.rlTempC,
            tyreRrTempC = tyres.rrTempC,
        )
    }

    fun executeRemoteCommand(
        ctx: Context,
        cmd: IncomingWsMessage.Command,
        vinFallback: String?,
        collectFrame: () -> LiveFrame,
    ): CommandResult {
        val targetVin = cmd.vin ?: vinFallback?.takeIf { it.isNotBlank() }?.let { CloudSyncSettings.normalizeVin(it) }
        fun reject(reason: String, message: String) = CommandResult(
            requestId = cmd.requestId,
            vin = targetVin,
            status = CommandResult.STATUS_REJECTED,
            verified = false,
            reason = reason,
            message = message,
            liveState = null,
        )

        fun error(message: String, liveState: LiveFrame? = null) = CommandResult(
            requestId = cmd.requestId,
            vin = targetVin,
            status = CommandResult.STATUS_ERROR,
            verified = false,
            reason = null,
            message = message,
            liveState = liveState,
        )

        fun ok(verified: Boolean, message: String, liveState: LiveFrame) = CommandResult(
            requestId = cmd.requestId,
            vin = targetVin,
            status = CommandResult.STATUS_OK,
            verified = verified,
            reason = null,
            message = message,
            liveState = liveState,
        )

        return try {
            val allowRemote = CloudSyncStore.read(ctx).allowRemoteCommands
            val speedKmh = runCatching { MG4Hardware.getVehicleSpeedKmh() }.getOrNull()
            val gear = runCatching { MG4Hardware.readGearRaw() }.getOrNull()
            val inPark = gear?.let { it == 1 }
            val charging = runCatching { EnergyReader.charging() }.getOrNull()

            when (val decision = CloudSyncProtocol.evaluateCommandSafety(cmd.command, allowRemote, speedKmh, inPark, charging)) {
                is SafetyDecision.Rejected -> return reject(decision.reason, decision.message)
                SafetyDecision.Allowed -> Unit
            }

            AppLogger.i(CloudSyncManager.TAG, "remote command accepted: ${cmd.command}")

            when (cmd.command) {
                "climate_on" -> {
                    val (tempValid, tempC) = CloudSyncProtocol.parseTemperatureC(cmd.params)
                    if (!tempValid) {
                        return reject(CloudSyncProtocol.REASON_INVALID_PARAM, "Geçersiz klima sıcaklığı (17–33 °C).")
                    }
                    val powerOk = MG4Hardware.setClimatePower(true)
                    val tempOk = if (powerOk) tempC?.let { MG4Hardware.setClimateTemp(it) } ?: true else false
                    if (!powerOk || !tempOk) {
                        return error("Klima komutu araç tarafından kabul edilmedi.")
                    }
                    sleepQuietly(CLIMATE_SETTLE_MS)
                    val frame = collectFrame()
                    val verified = frame.climateOn == 1 &&
                        (tempC == null || frame.hvacSetpointC?.roundToInt() == tempC)
                    ok(verified, if (tempC != null) "Klima açıldı ($tempC °C)." else "Klima açıldı.", frame)
                }

                "climate_off" -> {
                    if (!MG4Hardware.setClimatePower(false)) {
                        return error("Klima kapatma komutu araç tarafından kabul edilmedi.")
                    }
                    sleepQuietly(CLIMATE_SETTLE_MS)
                    val frame = collectFrame()
                    ok(frame.climateOn == 0, "Klima kapatıldı.", frame)
                }

                "defrost" -> {
                    val (onValid, onNullable) = CloudSyncProtocol.parseBooleanParam(cmd.params, "on", defaultValue = true)
                    val (rearValid, rearNullable) = CloudSyncProtocol.parseBooleanParam(cmd.params, "rear", defaultValue = false)
                    val (tempValid, tempC) = CloudSyncProtocol.parseTemperatureC(cmd.params)
                    if (!onValid || !rearValid || !tempValid) {
                        return reject(CloudSyncProtocol.REASON_INVALID_PARAM, "Geçersiz cam buz çözme parametresi.")
                    }
                    val targetOn = onNullable ?: true
                    val isRear = rearNullable ?: false
                    val tempOk = if (tempC != null && targetOn) MG4Hardware.setClimateTemp(tempC) else true
                    val defrostOk = if (isRear) {
                        MG4Hardware.setClimateDefrostRear(targetOn)
                    } else {
                        MG4Hardware.setClimateDefrostFront(targetOn)
                    }
                    if (!defrostOk || !tempOk) {
                        return error("Cam buz çözme komutu araç tarafından kabul edilmedi.")
                    }
                    sleepQuietly(CLIMATE_SETTLE_MS)
                    val frame = collectFrame()
                    val expected = if (targetOn) 1 else 0
                    val verified = if (isRear) frame.hvacDefrostRear == expected else frame.hvacDefrostFront == expected
                    val msg = when {
                        isRear && targetOn -> "Arka cam ısıtma açıldı."
                        isRear -> "Arka cam ısıtma kapatıldı."
                        targetOn -> "Ön cam buz çözme açıldı."
                        else -> "Ön cam buz çözme kapatıldı."
                    }
                    ok(verified, msg, frame)
                }

                "heated_seats" -> {
                    val (leftValid, leftLevel) = CloudSyncProtocol.parseSeatHeatLevel(cmd.params, "seatLeft")
                    val (rightValid, rightLevel) = CloudSyncProtocol.parseSeatHeatLevel(cmd.params, "seatRight")
                    if (!leftValid || !rightValid || (leftLevel == null && rightLevel == null)) {
                        return reject(CloudSyncProtocol.REASON_INVALID_PARAM, "Geçersiz koltuk ısıtma seviyesi (0–3).")
                    }
                    // Skip seats already at the target level; run dual writes concurrently
                    // (MG4Hardware holds separate hvacClickLock monitors per seat property).
                    val currentLeft = if (leftLevel != null) runCatching { MG4Hardware.getSeatHeatLeftOrNull() }.getOrNull() else null
                    val currentRight = if (rightLevel != null) runCatching { MG4Hardware.getSeatHeatRightOrNull() }.getOrNull() else null
                    val targetLeft = if (leftLevel != null && currentLeft != leftLevel) leftLevel else null
                    val targetRight = if (rightLevel != null && currentRight != rightLevel) rightLevel else null

                    val (leftOk, rightOk) = when {
                        targetLeft != null && targetRight != null -> {
                            val leftRes = AtomicBoolean(false)
                            val rightRes = AtomicBoolean(false)
                            val leftThread = Thread({
                                leftRes.set(runCatching { MG4Hardware.setSeatHeatLeft(targetLeft) }.getOrDefault(false))
                            }, "mg4-seatheat-l").apply { isDaemon = true }
                            val rightThread = Thread({
                                rightRes.set(runCatching { MG4Hardware.setSeatHeatRight(targetRight) }.getOrDefault(false))
                            }, "mg4-seatheat-r").apply { isDaemon = true }
                            leftThread.start()
                            rightThread.start()
                            val deadlineMs = SystemClock.elapsedRealtime() + SEAT_HEAT_JOIN_TIMEOUT_MS
                            fun joinBounded(t: Thread): Boolean {
                                val remaining = deadlineMs - SystemClock.elapsedRealtime()
                                if (remaining > 0L) {
                                    try {
                                        t.join(remaining)
                                    } catch (_: InterruptedException) {
                                        Thread.currentThread().interrupt()
                                    }
                                }
                                return !t.isAlive
                            }
                            val leftDone = joinBounded(leftThread)
                            val rightDone = joinBounded(rightThread)
                            (leftDone && leftRes.get()) to (rightDone && rightRes.get())
                        }
                        targetLeft != null -> MG4Hardware.setSeatHeatLeft(targetLeft) to true
                        targetRight != null -> true to MG4Hardware.setSeatHeatRight(targetRight)
                        else -> true to true
                    }
                    val frame = collectFrame()
                    val verified = (leftLevel == null || frame.seatHeatLeft == leftLevel) &&
                        (rightLevel == null || frame.seatHeatRight == rightLevel)
                    if (!leftOk || !rightOk) {
                        return error("Koltuk ısıtma komutu doğrulanamadı.", liveState = frame)
                    }
                    ok(verified, "Koltuk ısıtma ayarlandı.", frame)
                }

                "steering_wheel_heat" -> {
                    val hasPrimary = cmd.params.has("steeringHeat") && !cmd.params.isNull("steeringHeat")
                    val key = when {
                        hasPrimary -> "steeringHeat"
                        cmd.params.has("on") && !cmd.params.isNull("on") -> "on"
                        else -> null
                    } ?: return reject(CloudSyncProtocol.REASON_INVALID_PARAM, "steeringHeat parametresi gerekli (0/1).")
                    val (valid, targetNullable) = CloudSyncProtocol.parseBooleanParam(cmd.params, key)
                    if (!valid || targetNullable == null) {
                        return reject(CloudSyncProtocol.REASON_INVALID_PARAM, "Geçersiz direksiyon ısıtma parametresi (0/1).")
                    }
                    val writeOk = MG4Hardware.setSteeringHeat(targetNullable)
                    val frame = collectFrame()
                    if (!writeOk) {
                        return error("Direksiyon ısıtma komutu doğrulanamadı.", liveState = frame)
                    }
                    val expected = if (targetNullable) 1 else 0
                    ok(frame.steeringHeat == expected, if (targetNullable) "Direksiyon ısıtma açıldı." else "Direksiyon ısıtma kapatıldı.", frame)
                }

                "battery_heat_on" -> {
                    if (!MG4Hardware.setBatteryHeating(true)) {
                        return error("Batarya ısıtma açılamadı.")
                    }
                    val frame = collectFrame()
                    ok(frame.batteryHeat == 1, "Batarya ısıtma açıldı.", frame)
                }

                "battery_heat_off" -> {
                    if (!MG4Hardware.setBatteryHeating(false)) {
                        return error("Batarya ısıtma kapatılamadı.")
                    }
                    val frame = collectFrame()
                    ok(frame.batteryHeat == 0, "Batarya ısıtma kapatıldı.", frame)
                }

                "target_soc" -> {
                    val targetSoc = CloudSyncProtocol.parseTargetSoc(cmd.params)
                        ?: return reject(CloudSyncProtocol.REASON_INVALID_PARAM, "Geçersiz hedef şarj yüzdesi (40–100, 10’ar adım).")
                    if (!VehicleWriteGate.isAllowedNow()) {
                        return reject(CloudSyncProtocol.REASON_WRITE_GATE_BLOCKED, "MG4Control hız güvenlik kilidi yazmayı engelledi.")
                    }
                    if (!EnergyReader.setChargeLimitPercent(targetSoc)) {
                        return if (!VehicleWriteGate.isAllowedNow()) {
                            reject(CloudSyncProtocol.REASON_WRITE_GATE_BLOCKED, "MG4Control hız güvenlik kilidi yazmayı engelledi.")
                        } else {
                            error("Hedef şarj limiti araç tarafından kabul edilmedi.")
                        }
                    }
                    sleepQuietly(CHARGE_SETTING_SETTLE_MS)
                    val frame = collectFrame()
                    ok(frame.targetSoc == targetSoc, "Hedef şarj limiti %$targetSoc olarak ayarlandı.", frame)
                }

                "charge_current" -> {
                    val code = CloudSyncProtocol.parseAcCurrentCode(cmd.params)
                        ?: return reject(CloudSyncProtocol.REASON_INVALID_PARAM, "Geçersiz AC şarj akımı (6A/8A/16A/MAX veya kod 1–4).")
                    if (!VehicleWriteGate.isAllowedNow()) {
                        return reject(CloudSyncProtocol.REASON_WRITE_GATE_BLOCKED, "MG4Control hız güvenlik kilidi yazmayı engelledi.")
                    }
                    if (!EnergyReader.setAcCurrentCode(code)) {
                        return if (!VehicleWriteGate.isAllowedNow()) {
                            reject(CloudSyncProtocol.REASON_WRITE_GATE_BLOCKED, "MG4Control hız güvenlik kilidi yazmayı engelledi.")
                        } else {
                            error("AC şarj akımı araç tarafından kabul edilmedi.")
                        }
                    }
                    sleepQuietly(CHARGE_SETTING_SETTLE_MS)
                    val frame = collectFrame()
                    val label = ChargeCurrent.texte(code) ?: code.toString()
                    ok(frame.acCurrentCode == code, "AC şarj akımı $label olarak ayarlandı.", frame)
                }

                "charge_start" -> {
                    if (!VehicleWriteGate.isAllowedNow()) {
                        return reject(CloudSyncProtocol.REASON_WRITE_GATE_BLOCKED, "MG4Control hız güvenlik kilidi şarj başlatmayı engelledi.")
                    }
                    if (!EnergyReader.setChargeControl(ChargeControl.START)) {
                        return if (!VehicleWriteGate.isAllowedNow()) {
                            reject(CloudSyncProtocol.REASON_WRITE_GATE_BLOCKED, "MG4Control hız güvenlik kilidi şarj başlatmayı engelledi.")
                        } else {
                            error("Şarj başlatma komutu araç tarafından kabul edilmedi.")
                        }
                    }
                    sleepQuietly(CHARGE_TOGGLE_SETTLE_MS)
                    val frame = collectFrame()
                    val ctrl = runCatching { EnergyReader.chargeControl() }.getOrNull()
                    val verified = frame.charging == 1 || ChargeControl.pris(ChargeControl.START, ctrl)
                    ok(verified, "Şarj başlatma komutu gönderildi.", frame)
                }

                "charge_stop" -> {
                    if (!VehicleWriteGate.isAllowedNow()) {
                        return reject(CloudSyncProtocol.REASON_WRITE_GATE_BLOCKED, "MG4Control hız güvenlik kilidi şarj durdurmayı engelledi.")
                    }
                    if (!EnergyReader.setChargeControl(ChargeControl.STOP)) {
                        return if (!VehicleWriteGate.isAllowedNow()) {
                            reject(CloudSyncProtocol.REASON_WRITE_GATE_BLOCKED, "MG4Control hız güvenlik kilidi şarj durdurmayı engelledi.")
                        } else {
                            error("Şarj durdurma komutu araç tarafından kabul edilmedi.")
                        }
                    }
                    sleepQuietly(CHARGE_TOGGLE_SETTLE_MS)
                    val frame = collectFrame()
                    val ctrl = runCatching { EnergyReader.chargeControl() }.getOrNull()
                    val verified = frame.charging == 0 || ChargeControl.pris(ChargeControl.STOP, ctrl)
                    ok(verified, "Şarj durdurma komutu gönderildi.", frame)
                }

                else -> reject(CloudSyncProtocol.REASON_UNSUPPORTED_COMMAND, "Desteklenmeyen komut: ${cmd.command}")
            }
        } catch (exc: Throwable) {
            AppLogger.w(CloudSyncManager.TAG, "remote command ${cmd.command} failed: ${exc.javaClass.simpleName}")
            error("Komut hatası: ${exc.javaClass.simpleName}")
        }
    }

    private fun readCachedSoh(ctx: Context): Float? {
        val now = SystemClock.elapsedRealtime()
        if (cachedSohAtElapsedMs == 0L || now - cachedSohAtElapsedMs >= SOH_CACHE_MS) {
            cachedSohPct = runCatching { StatsStore(ctx).settings().stateOfHealthPercent }.getOrNull()
            cachedSohAtElapsedMs = now
        }
        return cachedSohPct
    }

    private fun sleepQuietly(ms: Long) {
        if (ms <= 0L) return
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
