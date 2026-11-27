package com.driveos.core.vehicle.di

import com.driveos.core.model.AmbientRepository
import com.driveos.core.model.DrivingStateRepository
import com.driveos.core.model.ObdRepository
import com.driveos.core.model.OverspeedMonitor
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.TelemetryLogger
import com.driveos.core.model.VehicleInputDispatcher
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VoiceAssistant
import com.driveos.core.vehicle.ambient.AmbientRepositoryImpl
import com.driveos.core.vehicle.driving.DrivingStateRepositoryImpl
import com.driveos.core.vehicle.input.VehicleInputDispatcherImpl
import com.driveos.core.vehicle.location.VehicleRepositoryImpl
import com.driveos.core.vehicle.obd.ObdRepositoryImpl
import com.driveos.core.vehicle.overspeed.OverspeedMonitorImpl
import com.driveos.core.vehicle.perf.PerformanceMonitorImpl
import com.driveos.core.vehicle.perf.TelemetryLoggerImpl
import com.driveos.core.vehicle.speedlimit.SpeedLimitRepositoryImpl
import com.driveos.core.vehicle.voice.AndroidTtsSpeaker
import com.driveos.core.vehicle.voice.VoiceAssistantImpl
import com.driveos.core.vehicle.voice.VoiceSpeaker
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class VehicleModule {
    @Binds
    @Singleton
    abstract fun bindVehicleRepository(impl: VehicleRepositoryImpl): VehicleRepository

    @Binds
    @Singleton
    abstract fun bindSpeedLimitRepository(impl: SpeedLimitRepositoryImpl): SpeedLimitRepository

    @Binds
    @Singleton
    abstract fun bindOverspeedMonitor(impl: OverspeedMonitorImpl): OverspeedMonitor

    @Binds
    @Singleton
    abstract fun bindObdRepository(impl: ObdRepositoryImpl): ObdRepository

    @Binds
    @Singleton
    abstract fun bindDrivingStateRepository(impl: DrivingStateRepositoryImpl): DrivingStateRepository

    @Binds
    @Singleton
    abstract fun bindAmbientRepository(impl: AmbientRepositoryImpl): AmbientRepository

    @Binds
    @Singleton
    abstract fun bindPerformanceMonitor(impl: PerformanceMonitorImpl): PerformanceMonitor

    @Binds
    @Singleton
    abstract fun bindTelemetryLogger(impl: TelemetryLoggerImpl): TelemetryLogger

    @Binds
    @Singleton
    abstract fun bindVehicleInputDispatcher(impl: VehicleInputDispatcherImpl): VehicleInputDispatcher

    @Binds
    @Singleton
    abstract fun bindVoiceAssistant(impl: VoiceAssistantImpl): VoiceAssistant

    @Binds
    @Singleton
    abstract fun bindVoiceSpeaker(impl: AndroidTtsSpeaker): VoiceSpeaker
}
