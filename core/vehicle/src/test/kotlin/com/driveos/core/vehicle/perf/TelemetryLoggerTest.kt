package com.driveos.core.vehicle.perf

import com.driveos.core.model.DeviceCapabilities
import com.driveos.core.model.DriveClock
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.PerformanceTier
import com.driveos.core.model.TelemetrySample
import com.driveos.core.model.ThermalLevel
import com.driveos.core.model.ThermalSnapshot
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TelemetryLoggerTest {
    @Test
    fun `parses proc self stat with spaces and parens in comm name`() {
        // pid (comm with ) spaces) state ppid pgrp session tty tpgid flags minflt cminflt majflt cmajflt utime stime ...
        val stat = "1234 (com.driveos (main)) S 1 1 1 0 -1 4194304 100 0 0 0 150 50 0 0 20 0 12"
        assertThat(TelemetryCodec.parseProcSelfStatTicks(stat)).isEqualTo(200L)
        val cpu = TelemetryCodec.computeCpuPercent(deltaTicks = 100L, deltaWallMs = 2_000L, clockTicksPerSecond = 100L, cpuCores = 4)
        // 100 ticks @ 100Hz = 1000ms CPU over 2000ms * 4 cores = 12.5%
        assertThat(cpu).isWithin(0.01f).of(12.5f)
    }

    @Test
    fun `frame metrics window computes fps and jank percent`() {
        val window = FrameMetricsWindow(refreshRateHz = 60f) // jank > 20.83ms
        val frame16ms = 16_666_667L
        val frame33ms = 33_333_334L
        var t = 1_000_000_000L
        window.onFrame(t)
        repeat(3) {
            t += frame16ms
            window.onFrame(t)
        }
        t += frame33ms // 1 janky frame out of 4
        window.onFrame(t)

        val (fps, jankPct) = window.snapshotAndReset()
        assertThat(fps).isWithin(1f).of(48f)
        assertThat(jankPct).isWithin(0.1f).of(25f)
    }

    @Test
    fun `ring buffer bounds capacity and exports valid csv and jsonl`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val perf = object : PerformanceMonitor {
            override val deviceCapabilities = DeviceCapabilities(false, 4096, 0x30002, 34, true, 4, 60f)
            override val thermal: StateFlow<ThermalSnapshot> = MutableStateFlow(ThermalSnapshot.Nominal)
            override val policy: StateFlow<PerformancePolicy> = MutableStateFlow(PerformancePolicy.Full)
        }
        val clock = object : DriveClock {
            override fun nowEpochMs(): Long = 1000L
            override fun elapsedRealtimeMs(): Long = 1000L
        }
        val logger = TelemetryLoggerImpl(
            context = null,
            performanceMonitor = perf,
            clock = clock,
            io = dispatcher,
            scope = this,
            maxSamples = 3,
        )
        for (i in 1..5) {
            logger.record(
                TelemetrySample(
                    timestampMs = i * 1000L,
                    thermalLevel = ThermalLevel.NONE,
                    deviceTempC = null,
                    batteryTempC = 35f + i,
                    tier = PerformanceTier.FULL,
                    fps = 60f,
                    jankPercent = 0.5f,
                    cpuPercent = 2.1f,
                    javaHeapMb = 42f,
                    nativeHeapMb = 18f,
                    note = if (i == 5) "comma, \"quote\"" else null,
                ),
            )
        }
        val recent = logger.recent(10)
        assertThat(recent.map { it.timestampMs }).containsExactly(3000L, 4000L, 5000L).inOrder()

        val csv = logger.exportCsv()
        assertThat(csv).contains(TelemetryCodec.CSV_HEADER)
        assertThat(csv).contains("\"comma, \"\"quote\"\"\"")

        val jsonl = logger.exportJsonl()
        assertThat(jsonl.trim().lines()).hasSize(3)
        assertThat(jsonl).contains("\"batteryTempC\":40.00")
        assertThat(jsonl).contains("\"note\":\"comma, \\\"quote\\\"\"")

        logger.clear()
        assertThat(logger.recent()).isEmpty()
    }
}
