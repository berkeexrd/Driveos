package com.driveos.automotive

import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.Speed
import androidx.car.app.hardware.info.CarSensors
import androidx.car.app.hardware.info.Compass
import java.io.Closeable
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Honest AAOS hardware telemetry signal (ADR-018: never fabricate values when VHAL/CarInfo omits them). */
sealed interface CarHardwareSignal<out T> {
    data class Available<T>(val value: T, val timestampMs: Long) : CarHardwareSignal<T>
    data class Unavailable(val reason: String) : CarHardwareSignal<Nothing>
}

/** Snapshot of vehicle hardware properties exposed by AAOS `CarHardwareManager`. */
data class CarHardwareTelemetry(
    val speedKph: CarHardwareSignal<Float> = CarHardwareSignal.Unavailable("Not started"),
    val compassHeadingDeg: CarHardwareSignal<Float> = CarHardwareSignal.Unavailable("Not started"),
    val energyPercent: CarHardwareSignal<Float> = CarHardwareSignal.Unavailable("Not started"),
)

/**
 * AAOS `CarHardwareManager` adapter reading `CarInfo` (speed, energy) and `CarSensors` (compass)
 * with honest [CarHardwareSignal.Unavailable] fallback whenever a signal is unimplemented,
 * unpermitted, or the host does not expose `CarHardwareManager`.
 */
class CarHardwareVehicleAdapter(
    private val executor: Executor = Executor { it.run() },
) : Closeable {

    private val _telemetry = MutableStateFlow(CarHardwareTelemetry())
    val telemetry: StateFlow<CarHardwareTelemetry> = _telemetry.asStateFlow()

    private var carInfo: CarInfo? = null
    private var carSensors: CarSensors? = null

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        val mapped = mapSpeed(speed)
        _telemetry.update { it.copy(speedKph = mapped) }
    }

    private val energyListener = OnCarDataAvailableListener<EnergyLevel> { energy ->
        val mapped = mapEnergyPercent(energy)
        _telemetry.update { it.copy(energyPercent = mapped) }
    }

    private val compassListener = OnCarDataAvailableListener<Compass> { compass ->
        val mapped = mapCompassHeading(compass)
        _telemetry.update { it.copy(compassHeadingDeg = mapped) }
    }

    /** Attaches to the AAOS [CarContext]'s `CarHardwareManager` and registers listeners safely. */
    fun start(carContext: CarContext) {
        val manager = runCatching { carContext.getCarService(CarHardwareManager::class.java) }.getOrNull()
        if (manager == null) {
            setAllUnavailable("CarHardwareManager unavailable on this host")
            return
        }
        startWithManager(manager)
    }

    internal fun startWithManager(manager: CarHardwareManager) {
        val info = runCatching { manager.carInfo }.getOrNull()
        val sensors = runCatching { manager.carSensors }.getOrNull()
        carInfo = info
        carSensors = sensors

        if (info == null) {
            _telemetry.update {
                it.copy(
                    speedKph = CarHardwareSignal.Unavailable("CarInfo unsupported by host"),
                    energyPercent = CarHardwareSignal.Unavailable("CarInfo unsupported by host"),
                )
            }
        } else {
            runCatching { info.addSpeedListener(executor, speedListener) }.onFailure { err ->
                Log.w(TAG, "Speed listener unavailable: ${err.message}")
                _telemetry.update { it.copy(speedKph = CarHardwareSignal.Unavailable(err.message ?: "Speed permission denied")) }
            }
            runCatching { info.addEnergyLevelListener(executor, energyListener) }.onFailure { err ->
                Log.w(TAG, "Energy listener unavailable: ${err.message}")
                _telemetry.update { it.copy(energyPercent = CarHardwareSignal.Unavailable(err.message ?: "Energy permission denied")) }
            }
        }

        if (sensors == null) {
            _telemetry.update { it.copy(compassHeadingDeg = CarHardwareSignal.Unavailable("CarSensors unsupported by host")) }
        } else {
            runCatching {
                sensors.addCompassListener(CarSensors.UPDATE_RATE_NORMAL, executor, compassListener)
            }.onFailure { err ->
                Log.w(TAG, "Compass listener unavailable: ${err.message}")
                _telemetry.update { it.copy(compassHeadingDeg = CarHardwareSignal.Unavailable(err.message ?: "Compass unavailable")) }
            }
        }
    }

    override fun close() {
        runCatching { carInfo?.removeSpeedListener(speedListener) }
        runCatching { carInfo?.removeEnergyLevelListener(energyListener) }
        runCatching { carSensors?.removeCompassListener(compassListener) }
        carInfo = null
        carSensors = null
    }

    private fun setAllUnavailable(reason: String) {
        _telemetry.value = CarHardwareTelemetry(
            speedKph = CarHardwareSignal.Unavailable(reason),
            compassHeadingDeg = CarHardwareSignal.Unavailable(reason),
            energyPercent = CarHardwareSignal.Unavailable(reason),
        )
    }

    companion object {
        private const val TAG = "DriveOsCarHardware"

        /** Converts AAOS `Speed` (`displaySpeedMetersPerSecond` or `rawSpeedMetersPerSecond`) to km/h. */
        fun mapSpeed(speed: Speed): CarHardwareSignal<Float> {
            val primary = mapCarValue(speed.displaySpeedMetersPerSecond, "Display speed")
            if (primary is CarHardwareSignal.Available) {
                return CarHardwareSignal.Available((primary.value * 3.6f).coerceAtLeast(0f), primary.timestampMs)
            }
            val raw = mapCarValue(speed.rawSpeedMetersPerSecond, "Vehicle speed")
            return when (raw) {
                is CarHardwareSignal.Available ->
                    CarHardwareSignal.Available((raw.value * 3.6f).coerceAtLeast(0f), raw.timestampMs)
                is CarHardwareSignal.Unavailable -> raw
            }
        }

        /** Maps AAOS `EnergyLevel` (prefers battery %, falls back to fuel %). */
        fun mapEnergyPercent(energy: EnergyLevel): CarHardwareSignal<Float> {
            val battery = mapCarValue(energy.batteryPercent, "Battery level")
            if (battery is CarHardwareSignal.Available) return battery
            val fuel = mapCarValue(energy.fuelPercent, "Fuel level")
            return when (fuel) {
                is CarHardwareSignal.Available -> fuel
                is CarHardwareSignal.Unavailable -> CarHardwareSignal.Unavailable("Energy level unavailable")
            }
        }

        /** Maps AAOS `Compass` orientations (index 0 = azimuth degrees normalized to 0..360). */
        fun mapCompassHeading(compass: Compass): CarHardwareSignal<Float> {
            val orientations = mapCarValue(compass.orientations, "Compass")
            return when (orientations) {
                is CarHardwareSignal.Available -> {
                    val azimuth = orientations.value.firstOrNull()
                        ?: return CarHardwareSignal.Unavailable("Empty compass orientation")
                    val normalized = ((azimuth % 360f) + 360f) % 360f
                    CarHardwareSignal.Available(normalized, orientations.timestampMs)
                }
                is CarHardwareSignal.Unavailable -> orientations
            }
        }

        fun <T> mapCarValue(carValue: CarValue<T>, label: String): CarHardwareSignal<T> = when (carValue.status) {
            CarValue.STATUS_SUCCESS -> {
                val v = carValue.value
                if (v != null) {
                    CarHardwareSignal.Available(v, carValue.timestampMillis)
                } else {
                    CarHardwareSignal.Unavailable("$label returned null")
                }
            }
            CarValue.STATUS_UNIMPLEMENTED -> CarHardwareSignal.Unavailable("$label not implemented by vehicle")
            CarValue.STATUS_UNAVAILABLE -> CarHardwareSignal.Unavailable("$label currently unavailable")
            else -> CarHardwareSignal.Unavailable("$label status unknown")
        }
    }
}
