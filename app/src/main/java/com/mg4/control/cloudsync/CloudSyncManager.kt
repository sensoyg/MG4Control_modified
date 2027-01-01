package com.mg4.control.cloudsync

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.mg4.control.BuildConfig
import com.mg4.control.debug.AppLogger
import com.mg4.control.hardware.EnergyReader
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.hardware.ReadyWatcher
import com.mg4.control.hardware.TyreProbe
import com.mg4.control.model.ChargeType
import com.mg4.control.model.TyrePressure
import com.mg4.control.stats.StatsStore
import com.mg4.control.util.GarageMode
import com.mg4.control.util.UserStorage

/**
 * Adaptive 1 Hz telemetry collector + gzipped batch uploader for self-hosted MG Takip server.
 *
 * - Driving (`READY`) or charging: 1 Hz sampling into crash-safe SQLite WAL queue.
 * - Parked & not charging: GPS off, 1 sample every 60 s.
 * - Flush interval: configurable (default 30 s), plus immediate flush on trip/charge end.
 * - Offline safe: keeps queued rows on failure with exponential backoff up to 5 min.
 * - Never sends vehicle commands or logs the device key.
 */
object CloudSyncManager {
    const val TAG = "MG4_CLOUDSYNC"

    private const val DRIVE_OR_CHARGE_TICK_MS = 1_000L
    private const val PARKED_TICK_MS = 60_000L
    private const val SLOW_CACHE_EVERY_TICKS = 5
    private const val MAX_BATCHES_PER_FLUSH = 10
    private const val AUTH_PAUSE_MS = 5 * 60_000L
    private const val MAX_BACKOFF_MS = 5 * 60_000L
    private const val MIN_BACKOFF_MS = 30_000L
    private const val MAX_LOC_AGE_MS = 15_000L

    data class Status(
        val running: Boolean = false,
        val pendingCount: Int = 0,
        val sentBatches: Int = 0,
        val sentPoints: Int = 0,
        val failedBatches: Int = 0,
        val lastSuccessAtMs: Long? = null,
        val lastCode: Int? = null,
        val lastError: String? = null,
        val lastSampleAtMs: Long? = null,
    )

    @Volatile var status: Status = Status()
        private set

    @Volatile var onChange: (() -> Unit)? = null

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val worker by lazy { Handler(HandlerThread("mg4-cloudsync").also { it.start() }.looper) }
    // Only the uploader touches backoff state. Slow HTTP must never block READY or sampling.
    private val uploader by lazy { Handler(HandlerThread("mg4-upload").also { it.start() }.looper) }
    @Volatile private var uploadGeneration = 0L

    @Volatile private var appContext: Context? = null
    @Volatile private var running = false
    @Volatile private var lastLocation: Pair<Long, Location>? = null
    private var gpsActive = false
    @Volatile private var queue: CloudSyncQueue? = null
    private var lastCharging: Boolean? = null
    private var lastReady: Boolean? = null
    private var currentReadySessionId: String? = null
    private var tickCount = 0
    private var lastSampleTsMs = 0L
    private var nextAllowedFlushElapsedMs = 0L
    private var currentBackoffMs = MIN_BACKOFF_MS

    // Cached slow-changing vehicle metrics refreshed every 5 ticks
    private var cachedTyres: TyreProbe.Pneus? = null
    private var cachedDriveMode: String? = null
    private var cachedRegenLevel: String? = null
    private var cachedHvacSetpointC: Float? = null
    private var cachedSohPct: Float? = null

    private val readyListener = ReadyWatcher.Listener { ready, _ ->
        worker.post {
            if (!running) return@post
            val prev = lastReady
            lastReady = ready
            updateGps(ready)
            if (ready && currentReadySessionId == null) {
                currentReadySessionId = "rdy_${System.currentTimeMillis()}"
            } else if (prev == true && !ready) {
                // Trip just ended — grab final point under the ending READY session,
                // then emit an explicit ready=0 boundary marker, and flush immediately.
                sampleOnce(forceSlowRefresh = true, overrideReady = true)
                currentReadySessionId = null
                sampleOnce(forceSlowRefresh = false, overrideReady = false)
                flushNow()
            } else if (!ready) {
                currentReadySessionId = null
            }
            worker.removeCallbacks(sampleTask)
            worker.post(sampleTask)
        }
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            if (!(loc.latitude == 0.0 && loc.longitude == 0.0)) {
                lastLocation = SystemClock.elapsedRealtime() to loc
            }
        }

        @Deprecated("API 28")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val sampleTask = object : Runnable {
        override fun run() {
            if (!running) return
            val ctx = appContext ?: return
            if (GarageMode.isOn(ctx)) {
                stop()
                return
            }
            val cfg = CloudSyncStore.read(ctx)
            if (!cfg.enabled || !cfg.isConfigured) {
                stop()
                return
            }
            val isCharging = runCatching { sampleOnce(forceSlowRefresh = false) }.getOrNull()
            val fast = ReadyWatcher.ready == true || isCharging == true
            val nextMs = if (fast) DRIVE_OR_CHARGE_TICK_MS else PARKED_TICK_MS
            worker.postDelayed(this, nextMs)
        }
    }

    private fun scheduleUploads(intervalSec: Int) {
        val generation = ++uploadGeneration
        uploader.removeCallbacksAndMessages(null)
        uploader.post {
            nextAllowedFlushElapsedMs = 0L
            currentBackoffMs = MIN_BACKOFF_MS
        }
        val task = object : Runnable {
            override fun run() {
                if (!running || generation != uploadGeneration) return
                runCatching { drainQueue(force = false, generation = generation) }
                    .onFailure { AppLogger.w(TAG, "flush error: ${it.javaClass.simpleName}") }
                if (running && generation == uploadGeneration) {
                    uploader.postDelayed(this, intervalSec * 1_000L)
                }
            }
        }
        uploader.postDelayed(task, intervalSec * 1_000L)
    }


    fun startIfEnabled(context: Context) {
        if (BuildConfig.OFFLINE) return
        val app = context.applicationContext
        if (!UserStorage.isReadable(app)) return
        if (GarageMode.isOn(app)) return
        val cfg = CloudSyncStore.read(app)
        if (!cfg.enabled || !cfg.isConfigured) return

        appContext = app
        worker.post {
            if (queue == null) {
                queue = CloudSyncQueue(app)
            }
            if (running) {
                scheduleUploads(cfg.flushIntervalSec.toInt())
                updateStatus { it.copy(pendingCount = queue?.count() ?: 0, lastError = null) }
                return@post
            }
            running = true
            lastReady = ReadyWatcher.ready
            currentReadySessionId = if (ReadyWatcher.ready == true) "rdy_${System.currentTimeMillis()}" else null
            lastCharging = null
            tickCount = 0
            ReadyWatcher.add(readyListener)
            updateGps(ReadyWatcher.ready == true)
            updateStatus {
                it.copy(running = true, pendingCount = queue?.count() ?: 0, lastError = null)
            }
            worker.removeCallbacks(sampleTask)
            worker.post(sampleTask)
            scheduleUploads(cfg.flushIntervalSec.toInt())
            AppLogger.i(TAG, "cloud sync started (interval=${cfg.flushIntervalSec}s)")
        }
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        if (BuildConfig.OFFLINE || !UserStorage.isReadable(app) || GarageMode.isOn(app)) {
            stop()
            return
        }
        val cfg = CloudSyncStore.read(app)
        if (!cfg.enabled || !cfg.isConfigured) {
            stop()
        } else {
            startIfEnabled(app)
        }
    }

    fun stop() {
        worker.post {
            if (!running) {
                currentReadySessionId = null
                updateStatus { it.copy(running = false) }
                return@post
            }
            running = false
            currentReadySessionId = null
            worker.removeCallbacks(sampleTask)
            uploadGeneration++
            uploader.removeCallbacksAndMessages(null)
            ReadyWatcher.remove(readyListener)
            updateGps(false)
            updateStatus { it.copy(running = false, pendingCount = queue?.count() ?: it.pendingCount) }
            AppLogger.i(TAG, "cloud sync stopped")
        }
    }

    fun flushNow() {
        val generation = uploadGeneration
        uploader.post {
            if (running && generation == uploadGeneration) {
                runCatching { drainQueue(force = true, generation = generation) }
                    .onFailure { AppLogger.w(TAG, "flush error: ${it.javaClass.simpleName}") }
            }
        }
    }

    fun pendingCount(context: Context): Int {
        if (!UserStorage.isReadable(context)) return 0
        return runCatching {
            val q = queue ?: CloudSyncQueue(context.applicationContext).also { queue = it }
            q.count()
        }.getOrDefault(0)
    }

    private fun sampleOnce(forceSlowRefresh: Boolean, overrideReady: Boolean? = null): Boolean? {
        val ctx = appContext ?: return null
        val q = queue ?: CloudSyncQueue(ctx).also { queue = it }
        val rawNowMs = System.currentTimeMillis()
        val nowMs = if (rawNowMs <= lastSampleTsMs) lastSampleTsMs + 1L else rawNowMs
        lastSampleTsMs = nowMs
        val charging = EnergyReader.charging()
        val prevCharging = lastCharging
        lastCharging = charging

        val effectiveReady = overrideReady ?: ReadyWatcher.ready
        if (effectiveReady == true && currentReadySessionId == null) {
            currentReadySessionId = "rdy_$nowMs"
        } else if (effectiveReady == false && overrideReady == null) {
            currentReadySessionId = null
        }

        if (forceSlowRefresh || tickCount % SLOW_CACHE_EVERY_TICKS == 0) {
            refreshSlowCache(ctx)
        }
        tickCount++

        val plugType = if (charging == true) EnergyReader.plugType() else null
        val isDcInt = when (plugType) {
            ChargeType.DC -> 1
            ChargeType.AC -> 0
            null -> null
        }

        val loc = lastLocation?.takeIf {
            SystemClock.elapsedRealtime() - it.first <= MAX_LOC_AGE_MS
        }?.second

        val speedKmh = MG4Hardware.getVehicleSpeedKmh()?.takeIf { it in 0f..300f }
        val wheelOrder = listOf(
            TyreProbe.Roue.AVANT_GAUCHE,
            TyreProbe.Roue.AVANT_DROITE,
            TyreProbe.Roue.ARRIERE_GAUCHE,
            TyreProbe.Roue.ARRIERE_DROITE,
        )
        val tyres = cachedTyres?.roues
        val placeholderTyres = CloudSyncPayload.isVhalBootPlaceholderTyres(
            kpa = wheelOrder.map { tyres?.get(it)?.pression },
            tempsC = wheelOrder.map { tyres?.get(it)?.temperature },
            speedKmh = speedKmh,
        )
        fun bar(roue: TyreProbe.Roue): Float? =
            if (placeholderTyres) null else CloudSyncPayload.validTyreBar(tyres?.get(roue)?.pression)

        fun tyreTemp(roue: TyreProbe.Roue): Float? =
            if (placeholderTyres) null else CloudSyncPayload.validTyreTempC(tyres?.get(roue)?.temperature)

        val point = TelemetryPoint(
            ts = nowMs,
            lat = loc?.latitude,
            lon = loc?.longitude,
            heading = loc?.takeIf { it.hasBearing() }?.bearing,
            altitudeM = loc?.takeIf { it.hasAltitude() }?.altitude,
            speedKmh = speedKmh,
            powerKw = EnergyReader.dischargeKw(),
            soc = EnergyReader.soc(),
            rangeKm = EnergyReader.rangeKm(),
            odometerKm = EnergyReader.odometerKm(),
            voltageV = EnergyReader.packVoltageV(),
            currentA = EnergyReader.packCurrentA(),
            battTempC = EnergyReader.batteryTempC(),
            outsideTempC = MG4Hardware.getOutsideTempCelsius()?.takeIf { it > -50f && it < 80f && it != 0f },
            sohPct = cachedSohPct,
            tyreFlBar = bar(TyreProbe.Roue.AVANT_GAUCHE),
            tyreFrBar = bar(TyreProbe.Roue.AVANT_DROITE),
            tyreRlBar = bar(TyreProbe.Roue.ARRIERE_GAUCHE),
            tyreRrBar = bar(TyreProbe.Roue.ARRIERE_DROITE),
            tyreFlTempC = tyreTemp(TyreProbe.Roue.AVANT_GAUCHE),
            tyreFrTempC = tyreTemp(TyreProbe.Roue.AVANT_DROITE),
            tyreRlTempC = tyreTemp(TyreProbe.Roue.ARRIERE_GAUCHE),
            tyreRrTempC = tyreTemp(TyreProbe.Roue.ARRIERE_DROITE),
            charging = charging?.let { if (it) 1 else 0 },
            isDc = isDcInt,
            driveMode = cachedDriveMode,
            regenLevel = cachedRegenLevel,
            hvacSetpointC = cachedHvacSetpointC,
            ready = effectiveReady?.let { if (it) 1 else 0 },
            readySessionId = if (effectiveReady == true) currentReadySessionId else null,
        )

        if (point.hasUsefulData) {
            q.enqueue(nowMs, point.toJson())
            updateStatus { it.copy(pendingCount = q.count(), lastSampleAtMs = nowMs) }
        }

        if (prevCharging == true && charging == false) {
            flushNow()
        }
        return charging
    }

    private fun refreshSlowCache(ctx: Context) {
        cachedTyres = runCatching { TyreProbe.pneusRecents() }.getOrNull()
        cachedDriveMode = runCatching { MG4Hardware.getDriveMode()?.name }.getOrNull()
        cachedRegenLevel = runCatching { MG4Hardware.getRegenLevel()?.name }.getOrNull()
        cachedHvacSetpointC = runCatching {
            if (MG4Hardware.hasClimateControl()) {
                MG4Hardware.getClimateState()?.takeIf { it.powerOn == true }?.tempC?.toFloat()
            } else {
                null
            }
        }.getOrNull()
        cachedSohPct = runCatching { StatsStore(ctx).settings().stateOfHealthPercent }.getOrNull()
    }

    private fun drainQueue(force: Boolean, generation: Long) {
        val ctx = appContext ?: return
        if (!running || generation != uploadGeneration || GarageMode.isOn(ctx)) return
        val cfg = CloudSyncStore.read(ctx)
        if (!cfg.enabled || !cfg.isConfigured) return
        val q = queue ?: return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && nowElapsed < nextAllowedFlushElapsedMs) return

        var batches = 0
        while (running && generation == uploadGeneration && batches < MAX_BATCHES_PER_FLUSH) {
            val rows = q.peekBatch(CloudSyncQueue.DEFAULT_BATCH_LIMIT)
            if (rows.isEmpty()) {
                updateStatus { it.copy(pendingCount = 0) }
                return
            }
            val body = CloudSyncPayload.buildBatchJson(
                vin = cfg.vin.ifBlank { null },
                pointsJson = rows.map { it.payloadJson },
            )
            val res = CloudSyncTransport.postGzip(
                serverUrl = cfg.serverUrl,
                path = CloudSyncTransport.PATH_BATCH,
                deviceKey = cfg.deviceKey,
                jsonBody = body,
            )
            if (res.isSuccess) {
                q.deleteUpTo(rows.last().id)
                currentBackoffMs = MIN_BACKOFF_MS
                nextAllowedFlushElapsedMs = 0L
                val remaining = q.count()
                updateStatus {
                    it.copy(
                        pendingCount = remaining,
                        sentBatches = it.sentBatches + 1,
                        sentPoints = it.sentPoints + rows.size,
                        lastSuccessAtMs = System.currentTimeMillis(),
                        lastCode = res.code,
                        lastError = null,
                    )
                }
                batches++
            } else if (res.isAuthError) {
                nextAllowedFlushElapsedMs = nowElapsed + AUTH_PAUSE_MS
                AppLogger.w(TAG, "auth rejected (HTTP ${res.code}) — pausing uploads for 5 min")
                updateStatus {
                    it.copy(
                        pendingCount = q.count(),
                        failedBatches = it.failedBatches + 1,
                        lastCode = res.code,
                        lastError = res.error ?: "HTTP ${res.code}",
                    )
                }
                return
            } else {
                nextAllowedFlushElapsedMs = nowElapsed + currentBackoffMs
                currentBackoffMs = (currentBackoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                AppLogger.w(TAG, "batch upload failed (code=${res.code}): ${res.error ?: "unknown"}")
                updateStatus {
                    it.copy(
                        pendingCount = q.count(),
                        failedBatches = it.failedBatches + 1,
                        lastCode = res.code,
                        lastError = res.error ?: "HTTP ${res.code}",
                    )
                }
                return
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun updateGps(enable: Boolean) {
        if (enable == gpsActive) return
        val ctx = appContext ?: return
        gpsActive = enable
        mainHandler.post {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return@post
            if (!enable) {
                runCatching { lm.removeUpdates(locationListener) }
                lastLocation = null
                return@post
            }
            for (provider in listOf("fused", LocationManager.GPS_PROVIDER)) {
                runCatching { lm.requestLocationUpdates(provider, 1_000L, 0f, locationListener) }
                    .onFailure { AppLogger.w(TAG, "GPS provider $provider unavailable: ${it.message}") }
            }
        }
    }

    fun testConnection(serverUrl: String, deviceKey: String, onResult: (TransportResult) -> Unit) {
        Thread {
            val res = CloudSyncTransport.ping(serverUrl, deviceKey)
            AppLogger.i(TAG, "connection test: code=${res.code}")
            mainHandler.post { onResult(res) }
        }.apply { name = "$TAG-ping" }.start()
    }

    fun uploadHistory(context: Context, onResult: (TransportResult, Int, Int) -> Unit) {
        val app = context.applicationContext
        Thread {
            val cfg = CloudSyncStore.read(app)
            if (!cfg.isConfigured) {
                mainHandler.post { onResult(TransportResult(-1, "", "Not configured"), 0, 0) }
                return@Thread
            }
            val store = StatsStore(app)
            val history = store.history()
            val settings = store.settings()
            val payload = CloudSyncPayload.buildHistoryJson(cfg.vin.ifBlank { null }, history, settings)
            val res = CloudSyncTransport.postGzip(
                serverUrl = cfg.serverUrl,
                path = CloudSyncTransport.PATH_HISTORY,
                deviceKey = cfg.deviceKey,
                jsonBody = payload,
                timeoutMs = 25_000,
            )
            AppLogger.i(TAG, "history upload: code=${res.code}, trips=${history.trips.size}, charges=${history.charges.size}")
            mainHandler.post { onResult(res, history.trips.size, history.charges.size) }
        }.apply { name = "$TAG-history" }.start()
    }

    @Synchronized
    private fun updateStatus(transform: (Status) -> Status) {
        status = transform(status)
        mainHandler.post { onChange?.invoke() }
    }
}
