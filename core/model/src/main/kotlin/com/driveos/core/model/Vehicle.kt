package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/** Where the displayed speed comes from. OBD is preferred when connected (no GPS lag). */
@Serializable
enum class SpeedSource { GPS, OBD, NONE }

/** Gear selector state shown as `P R N D`. */
@Serializable
enum class Gear { P, R, N, D, UNKNOWN }

/** Display units. Internal values are always metric (kph, °C, meters). */
@Serializable
enum class SpeedUnit { KPH, MPH }

@Serializable
enum class TemperatureUnit { CELSIUS, FAHRENHEIT }

/** WGS84 coordinate in degrees. */
@Immutable
@Serializable
data class GeoPoint(val lat: Double, val lon: Double) {
    init {
        require(lat in -90.0..90.0) { "lat out of range: $lat" }
        require(lon in -180.0..180.0) { "lon out of range: $lon" }
    }
}

/**
 * Fused live vehicle state. All physical values are metric; nullable = currently unknown.
 *
 * @property speedKph ground speed (>= 0) or null when no fix / no OBD.
 * @property gear true gear only when [gearInferred] is false (e.g. AAOS VHAL). Phone/head-unit builds
 *   without vehicle bus access report [Gear.UNKNOWN] or an *inferred* gear (D while moving, P when parked)
 *   with [gearInferred] = true so the UI can render it honestly.
 * @property headingDeg course over ground 0..360 (0 = north), null when stationary/unknown.
 * @property timestampMs wall-clock epoch millis of the newest contributing sample.
 */
@Immutable
data class VehicleState(
    val speedKph: Float?,
    val speedSource: SpeedSource,
    val gear: Gear,
    val gearInferred: Boolean,
    val headingDeg: Float?,
    val location: GeoPoint?,
    val accuracyM: Float?,
    val timestampMs: Long,
) {
    companion object {
        val Unknown = VehicleState(
            speedKph = null,
            speedSource = SpeedSource.NONE,
            gear = Gear.UNKNOWN,
            gearInferred = false,
            headingDeg = null,
            location = null,
            accuracyM = null,
            timestampMs = 0L,
        )
    }
}

/** Status of location access for the live vehicle state. */
enum class LocationAvailability { AVAILABLE, PERMISSION_DENIED, PROVIDER_DISABLED, UNAVAILABLE }

/** Origin of a speed limit value. */
enum class SpeedLimitSource { OSM, VEHICLE, ROUTE, NONE }

/** Posted speed limit at the current position. */
@Immutable
data class SpeedLimit(val kph: Int, val source: SpeedLimitSource)

/** Speed-alert preferences (per [DriverProfile]). */
@Immutable
@Serializable
data class SpeedAlertSettings(
    val enabled: Boolean = true,
    /** Allowed overshoot before alerting, in kph. */
    val toleranceKph: Int = 3,
    val audioEnabled: Boolean = true,
)

enum class OverspeedLevel { NONE, OVER }

/**
 * Overspeed alert state. [shouldPlayChime] is true only on the transition into [OverspeedLevel.OVER]
 * (edge-triggered) so the audio alert is not repeated every sample.
 */
@Immutable
data class OverspeedAlert(
    val level: OverspeedLevel,
    val speedKph: Float?,
    val limitKph: Int?,
    val overByKph: Float,
    val shouldPlayChime: Boolean,
) {
    val isOverspeed: Boolean get() = level == OverspeedLevel.OVER

    companion object {
        val None = OverspeedAlert(OverspeedLevel.NONE, null, null, 0f, false)

        /**
         * Pure evaluation. Hysteresis: once OVER, stays OVER until speed drops to <= limit
         * (prevents flicker around the threshold).
         */
        fun evaluate(
            speedKph: Float?,
            limit: SpeedLimit?,
            settings: SpeedAlertSettings,
            previous: OverspeedAlert = None,
        ): OverspeedAlert {
            if (!settings.enabled || speedKph == null || limit == null || limit.kph <= 0) return None
            val over = speedKph - limit.kph
            val isOver = if (previous.isOverspeed) over > 0f else over > settings.toleranceKph
            if (!isOver) return OverspeedAlert(OverspeedLevel.NONE, speedKph, limit.kph, 0f, false)
            return OverspeedAlert(
                level = OverspeedLevel.OVER,
                speedKph = speedKph,
                limitKph = limit.kph,
                overByKph = over,
                shouldPlayChime = settings.audioEnabled && !previous.isOverspeed,
            )
        }
    }
}

/** Coarse driving state used for distraction lockouts. UNKNOWN must be treated as MOVING by UX code. */
enum class DrivingState { PARKED, MOVING, UNKNOWN }

/**
 * UX restrictions derived from [DrivingState] (mirrors the intent of AAOS CarUxRestrictions).
 */
@Immutable
data class UxRestrictions(
    val keyboardAllowed: Boolean,
    val maxListItems: Int,
    val maxMessagePreviewChars: Int,
    val videoAllowed: Boolean,
    val settingsEditingAllowed: Boolean,
) {
    companion object {
        val Unrestricted = UxRestrictions(true, Int.MAX_VALUE, Int.MAX_VALUE, true, true)
        val Driving = UxRestrictions(false, 6, 60, false, false)

        fun forState(state: DrivingState): UxRestrictions =
            if (state == DrivingState.PARKED) Unrestricted else Driving
    }
}

/** OBD-II adapter transport (ELM327 family). */
enum class ObdTransport { BLUETOOTH_CLASSIC, BLUETOOTH_LE, WIFI }

@Immutable
data class ObdDevice(val address: String, val name: String, val transport: ObdTransport)

/** OBD adapter connection lifecycle. */
sealed interface ObdConnectionState {
    data object Disconnected : ObdConnectionState
    /** Hardware/permission prerequisite missing (e.g. no Bluetooth, permission denied). */
    data class Unavailable(val reason: String) : ObdConnectionState
    data class Connecting(val device: ObdDevice) : ObdConnectionState
    data class Connected(val device: ObdDevice, val protocol: String?) : ObdConnectionState
    data class Error(val device: ObdDevice?, val message: String) : ObdConnectionState
}

/** One OBD-II polling cycle. Every PID is nullable (not every ECU supports every PID). */
@Immutable
data class ObdReading(
    val timestampMs: Long,
    val speedKph: Int? = null,
    val rpm: Int? = null,
    val coolantTempC: Int? = null,
    val intakeAirTempC: Int? = null,
    val ambientAirTempC: Int? = null,
    val engineLoadPct: Float? = null,
    val throttlePct: Float? = null,
    val fuelLevelPct: Float? = null,
    val controlModuleVoltage: Float? = null,
)
