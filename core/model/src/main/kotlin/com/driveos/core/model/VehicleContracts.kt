package com.driveos.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * Vehicle, driving, ambient, performance and input contracts.
 * Implemented in :core:vehicle and bound in :app / :automotive via Hilt @Binds, @Singleton.
 *
 * General rules for every repository in this package:
 * - StateFlows always have a meaningful initial value and never throw; errors are modeled as state.
 * - Hardware listeners (GPS, sensors, thermal) are started lazily on first subscriber and stopped when the
 *   last subscriber leaves (e.g. `stateIn(appScope, SharingStarted.WhileSubscribed(5_000), initial)`),
 *   except where noted (navigation keeps GPS alive).
 * - Suspend commands are main-safe (switch to IO internally).
 */

/**
 * Fused live vehicle state: GPS (platform `LocationManager`, no Play Services dependency) and, when an
 * OBD adapter is connected, OBD speed (preferred, [SpeedSource.OBD]).
 *
 * - GPS request interval follows [PerformanceMonitor.policy] `gpsIntervalMs`, but never slower than 1 s
 *   while [NavigationRepository.state] is [NavigationState.Active].
 * - Heading is smoothed (no jumps when stationary: keep last heading while speed < ~3 kph).
 */
interface VehicleRepository {
    /** Latest fused state; [VehicleState.Unknown] until the first fix. */
    val vehicleState: StateFlow<VehicleState>

    /** Location permission/provider status; UI uses it to show the permission rationale flow. */
    val locationAvailability: StateFlow<LocationAvailability>

    /** Call after the user grants/revokes permissions so listeners are (re)registered. */
    fun onPermissionsChanged()
}

/**
 * Posted speed limit at the current position. Honest sources only (OSM `maxspeed` tags for the matched way,
 * vehicle data on AAOS, or route annotations). Emits null when unknown — never guesses.
 */
interface SpeedLimitRepository {
    val speedLimit: StateFlow<SpeedLimit?>
}

/**
 * Combines [VehicleRepository.vehicleState], [SpeedLimitRepository.speedLimit] and the active profile's
 * [SpeedAlertSettings] through [OverspeedAlert.evaluate]. Implementations also play the audible chime when
 * [OverspeedAlert.shouldPlayChime] (respecting audio focus: transient may-duck).
 */
interface OverspeedMonitor {
    val alert: StateFlow<OverspeedAlert>
}

/**
 * ELM327-compatible OBD-II adapter access (Phase 2 live gauges; speed feeds [VehicleRepository]).
 * When Bluetooth is absent or permission denied, [connectionState] is [ObdConnectionState.Unavailable].
 */
interface ObdRepository {
    val connectionState: StateFlow<ObdConnectionState>

    /** Hot stream of polling results while [ObdConnectionState.Connected]; empty otherwise. */
    val readings: Flow<ObdReading>

    /** Bonded/discovered adapters available for [connect]. Requires BLUETOOTH_CONNECT on API 31+. */
    suspend fun availableDevices(): List<ObdDevice>

    /** Connects and initializes the adapter (ATZ, ATE0, ATSP0...). Returns failure with a readable cause. */
    suspend fun connect(device: ObdDevice): Result<Unit>

    suspend fun disconnect()
}

/**
 * Coarse driving state for distraction lockouts. PARKED requires speed < ~5 kph sustained for a few
 * seconds (hysteresis). On AAOS, implementations should prefer `CarUxRestrictionsManager` data.
 * Consumers must treat [DrivingState.UNKNOWN] as moving.
 */
interface DrivingStateRepository {
    val drivingState: StateFlow<DrivingState>

    /** [UxRestrictions.forState] of [drivingState] (or platform restrictions on AAOS). */
    val uxRestrictions: StateFlow<UxRestrictions>
}

/**
 * Ambient conditions: solar sunrise/sunset from the last known location (pure NOAA algorithm, no network),
 * refined by the light sensor when present; outside temperature from OBD PID 0x46 / vehicle / device sensor.
 * [AmbientState.isNight] drives AUTO day/night via [resolveIsNight].
 */
interface AmbientRepository {
    val state: StateFlow<AmbientState>
}

/**
 * Device capability + thermal observer that computes the global [PerformancePolicy].
 *
 * - Thermal: `PowerManager.OnThermalStatusChangedListener` on API 29+, battery temperature
 *   (`ACTION_BATTERY_CHANGED` EXTRA_TEMPERATURE) mapped to [ThermalLevel] on API 26–28.
 * - Tier/budget mapping (blur tiers and thermal table): LITE for
 *   `isLowRamDevice`, low RAM + GLES < 3.0, battery saver or thermal >= SEVERE; BALANCED for MODERATE; else FULL.
 *   [ThemeSettings.liteModeOverride] ON/OFF wins (reason [PolicyReason.USER_OVERRIDE]) except that
 *   thermal >= CRITICAL always forces LITE.
 * - Battery saver lowers budgets but must never stop active navigation.
 */
interface PerformanceMonitor {
    val deviceCapabilities: DeviceCapabilities
    val thermal: StateFlow<ThermalSnapshot>
    val policy: StateFlow<PerformancePolicy>
}

/**
 * Thermal/performance telemetry recorder (bounded ring buffer, e.g. 1 sample / 5 s, last ~2 h).
 * Data stays on device (GDPR/KVKK minimization); export is user-initiated.
 */
interface TelemetryLogger {
    val isRecording: StateFlow<Boolean>

    fun start()

    fun stop()

    /** Adds a sample (e.g. from a FrameMetrics/JankStats collector). Thread-safe, non-blocking. */
    fun record(sample: TelemetrySample)

    /** Most recent samples, oldest first. */
    suspend fun recent(limit: Int = 720): List<TelemetrySample>

    /** CSV export (header + rows) for performance telemetry diagnostics. */
    suspend fun exportCsv(): String

    suspend fun clear()
}

/**
 * App-wide bus for semantic input. Raw sources (Activity `dispatchKeyEvent`, rotary, projection
 * back-channel, Car App) call [dispatch]; features collect [actions]. Focus actions are normally handled by
 * Compose focus directly — the bus carries global actions (media, voice, call, nav home) plus rotary
 * deltas for components that need them.
 */
interface VehicleInputDispatcher {
    val actions: SharedFlow<VehicleInputAction>

    /** @return true if the action was delivered to at least one collector. */
    fun dispatch(action: VehicleInputAction): Boolean
}

/** Voice trigger hook state. */
sealed interface VoiceAssistantState {
    data object Idle : VoiceAssistantState
    data object Listening : VoiceAssistantState
    data class Unavailable(val reason: String) : VoiceAssistantState
}

/**
 * Voice trigger hook (spec: "Voice trigger hook"; offline assistant is Phase 2).
 * MVP implementation hands off to the system assistant (`ACTION_VOICE_COMMAND` / `ACTION_ASSIST`)
 * and reports [VoiceAssistantState.Unavailable] when no handler exists.
 */
interface VoiceAssistant {
    val state: StateFlow<VoiceAssistantState>

    /** @return true if an assistant was launched / started listening. */
    suspend fun trigger(): Boolean
}
