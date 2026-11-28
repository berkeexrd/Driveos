package com.driveos.core.vehicle.perf

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import androidx.core.content.ContextCompat
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.DeviceCapabilities
import com.driveos.core.model.DriveClock
import com.driveos.core.model.LiteModeOverride
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.SettingsRepository
import com.driveos.core.model.ThermalLevel
import com.driveos.core.model.ThermalSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

/** Static capability probe (computed once per process). */
internal object DeviceCapabilitiesProbe {
    fun probe(context: Context): DeviceCapabilities {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val gles = am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0
        val refresh = runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            dm.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate
        }.getOrNull() ?: 60f
        return DeviceCapabilities(
            isLowRam = am?.isLowRamDevice ?: false,
            totalRamMb = (memInfo.totalMem / (1024 * 1024)).toInt(),
            glEsVersion = gles,
            sdkInt = Build.VERSION.SDK_INT,
            supportsRenderEffect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
            cpuCores = Runtime.getRuntime().availableProcessors(),
            refreshRateHz = if (refresh > 1f) refresh else 60f,
        )
    }
}

/**
 * [PerformanceMonitor]: device capabilities + thermal/power observation → [PerformancePolicy].
 *
 * Thermal sources:
 * - API 29+: `PowerManager.addThermalStatusListener`; API 30+: additionally `getThermalHeadroom(10s)` polled every
 *   10 s (headroom ≥ 1.0 ⇒ at least SEVERE, ≥ 0.85 ⇒ at least MODERATE: pre-emptive scaling before throttling).
 * - API 26–28: battery temperature (`ACTION_BATTERY_CHANGED`) mapped with [BatteryThermalMapper].
 * - Battery temperature is reported on every API (A-019); SoC temperature is not exposed to apps (deviceTempC null).
 * - Battery saver from `PowerManager.isPowerSaveMode` + `ACTION_POWER_SAVE_MODE_CHANGED`.
 */
@Singleton
class PerformanceMonitorImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    settings: SettingsRepository,
    private val clock: DriveClock,
    @ApplicationScope private val scope: CoroutineScope,
) : PerformanceMonitor {

    override val deviceCapabilities: DeviceCapabilities = DeviceCapabilitiesProbe.probe(context)

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val engine = PerformancePolicyEngine()

    private data class BatteryReading(val tempC: Float?)

    private val batteryTemps: Flow<BatteryReading> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(BatteryReading(intent.batteryTempC()))
            }
        }
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        sticky?.let { trySend(BatteryReading(it.batteryTempC())) }
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }.distinctUntilChanged()

    private val powerSave: Flow<Boolean> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(powerManager?.isPowerSaveMode == true)
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        trySend(powerManager?.isPowerSaveMode == true)
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }.distinctUntilChanged()

    /** Platform thermal status (API 29+), or null flow value on older APIs. */
    private val platformStatus: Flow<ThermalLevel?> = callbackFlow {
        val pm = powerManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || pm == null) {
            trySend(null)
            awaitClose { }
            return@callbackFlow
        }
        val listener = PowerManager.OnThermalStatusChangedListener { status -> trySend(status.toThermalLevel()) }
        trySend(pm.currentThermalStatus.toThermalLevel())
        val executor = Executor { it.run() }
        pm.addThermalStatusListener(executor, listener)
        awaitClose { runCatching { pm.removeThermalStatusListener(listener) } }
    }.distinctUntilChanged()

    /** Headroom-derived floor level (API 30+), polled every 10 s; NONE when unsupported. */
    private val headroomLevel: Flow<ThermalLevel> = flow {
        val pm = powerManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || pm == null) {
            emit(ThermalLevel.NONE)
            return@flow
        }
        while (true) {
            val h = runCatching { pm.getThermalHeadroom(HEADROOM_FORECAST_S) }.getOrDefault(Float.NaN)
            emit(
                when {
                    !h.isFinite() || h < 0f -> ThermalLevel.NONE
                    h >= 1.0f -> ThermalLevel.SEVERE
                    h >= 0.85f -> ThermalLevel.MODERATE
                    else -> ThermalLevel.NONE
                },
            )
            delay(HEADROOM_POLL_MS)
        }
    }.distinctUntilChanged()

    override val thermal: StateFlow<ThermalSnapshot> = run {
        val batteryMapper = BatteryThermalMapper()
        combine(batteryTemps, powerSave, platformStatus, headroomLevel) { battery, saver, status, headroom ->
            val batteryLevel = battery.tempC?.let { batteryMapper.update(it) } ?: ThermalLevel.NONE
            val base = status ?: batteryLevel
            ThermalSnapshot(
                level = maxOf(base, headroom),
                deviceTempC = null,
                batteryTempC = battery.tempC,
                isPowerSave = saver,
                timestampMs = clock.nowEpochMs(),
            )
        }
            .catch { emit(ThermalSnapshot.Nominal) }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), ThermalSnapshot.Nominal)
    }

    private val ticker: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(POLICY_TICK_MS)
        }
    }

    override val policy: StateFlow<PerformancePolicy> = combine(
        thermal,
        settings.theme.map { it.liteModeOverride }.onStart { emit(LiteModeOverride.AUTO) }.distinctUntilChanged(),
        ticker,
    ) { snapshot, override, _ ->
        synchronized(engine) {
            engine.evaluate(
                PolicyInputs(deviceCapabilities, snapshot.level, snapshot.isPowerSave, override),
                clock.elapsedRealtimeMs(),
            )
        }
    }
        .catch { emit(initialPolicy()) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, initialPolicy())

    private fun initialPolicy(): PerformancePolicy = PerformancePolicyEngine.target(
        PolicyInputs(deviceCapabilities, ThermalLevel.NONE, powerManager?.isPowerSaveMode == true, LiteModeOverride.AUTO),
    )

    private fun Intent.batteryTempC(): Float? {
        val tenths = getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (tenths == Int.MIN_VALUE || tenths <= -400) null else tenths / 10f
    }

    private fun Int.toThermalLevel(): ThermalLevel = when (this) {
        PowerManager.THERMAL_STATUS_NONE -> ThermalLevel.NONE
        PowerManager.THERMAL_STATUS_LIGHT -> ThermalLevel.LIGHT
        PowerManager.THERMAL_STATUS_MODERATE -> ThermalLevel.MODERATE
        PowerManager.THERMAL_STATUS_SEVERE -> ThermalLevel.SEVERE
        PowerManager.THERMAL_STATUS_CRITICAL -> ThermalLevel.CRITICAL
        PowerManager.THERMAL_STATUS_EMERGENCY -> ThermalLevel.EMERGENCY
        PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalLevel.SHUTDOWN
        else -> ThermalLevel.NONE
    }

    private companion object {
        const val HEADROOM_FORECAST_S = 10
        const val HEADROOM_POLL_MS = 10_000L
        const val POLICY_TICK_MS = 10_000L
    }
}
