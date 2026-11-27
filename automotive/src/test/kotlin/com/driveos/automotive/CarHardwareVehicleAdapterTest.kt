package com.driveos.automotive

import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.info.Compass
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.Speed
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CarHardwareVehicleAdapterTest {

    @Test
    fun mapsSpeedFromMetersPerSecondToKphWithRawFallbackAndHonestUnavailable() {
        val displaySpeed = Speed.Builder()
            .setDisplaySpeedMetersPerSecond(CarValue(20f, 1_000L, CarValue.STATUS_SUCCESS))
            .build()
        val mapped = CarHardwareVehicleAdapter.mapSpeed(displaySpeed) as CarHardwareSignal.Available
        assertThat(mapped.value).isWithin(0.01f).of(72f)
        assertThat(mapped.timestampMs).isEqualTo(1_000L)

        val rawOnly = Speed.Builder()
            .setDisplaySpeedMetersPerSecond(CarValue(null, 0L, CarValue.STATUS_UNIMPLEMENTED))
            .setRawSpeedMetersPerSecond(CarValue(10f, 2_000L, CarValue.STATUS_SUCCESS))
            .build()
        val rawMapped = CarHardwareVehicleAdapter.mapSpeed(rawOnly) as CarHardwareSignal.Available
        assertThat(rawMapped.value).isWithin(0.01f).of(36f)

        val unimpl = Speed.Builder()
            .setDisplaySpeedMetersPerSecond(CarValue(null, 0L, CarValue.STATUS_UNIMPLEMENTED))
            .setRawSpeedMetersPerSecond(CarValue(null, 0L, CarValue.STATUS_UNIMPLEMENTED))
            .build()
        assertThat(CarHardwareVehicleAdapter.mapSpeed(unimpl)).isInstanceOf(CarHardwareSignal.Unavailable::class.java)
    }

    @Test
    fun mapsEnergyAndCompassAndNormalizesNegativeAzimuth() {
        val evEnergy = EnergyLevel.Builder()
            .setBatteryPercent(CarValue(82.5f, 3_000L, CarValue.STATUS_SUCCESS))
            .build()
        val ev = CarHardwareVehicleAdapter.mapEnergyPercent(evEnergy) as CarHardwareSignal.Available
        assertThat(ev.value).isWithin(0.01f).of(82.5f)

        val iceEnergy = EnergyLevel.Builder()
            .setBatteryPercent(CarValue(null, 0L, CarValue.STATUS_UNIMPLEMENTED))
            .setFuelPercent(CarValue(55f, 4_000L, CarValue.STATUS_SUCCESS))
            .build()
        val ice = CarHardwareVehicleAdapter.mapEnergyPercent(iceEnergy) as CarHardwareSignal.Available
        assertThat(ice.value).isWithin(0.01f).of(55f)

        val compass = Compass(CarValue(listOf(-45f, 0f, 0f), 5_000L, CarValue.STATUS_SUCCESS))
        val heading = CarHardwareVehicleAdapter.mapCompassHeading(compass) as CarHardwareSignal.Available
        assertThat(heading.value).isWithin(0.01f).of(315f)
    }
}
