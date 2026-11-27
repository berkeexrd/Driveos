package com.driveos.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.driveos.benchmark.BenchmarkInteractions.dismissOnboardingIfPresent
import com.driveos.benchmark.BenchmarkInteractions.exerciseSearchTrigger
import com.driveos.benchmark.BenchmarkInteractions.exerciseThemePreviewInSettings
import com.driveos.benchmark.BenchmarkInteractions.panMapCanvas
import com.driveos.benchmark.BenchmarkInteractions.scrollOverlayContent
import com.driveos.benchmark.BenchmarkInteractions.visitDockDestination
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Steady-state frame timing Macrobenchmark validating DriveOS's 60 FPS (`frameDurationCpuMs` P95
 * < 16.67 ms) and `< 1%` jank (`frameOverrunMs` <= 0 ms) targets across interactive dashboard CUJs:
 * 1. Dock destination switching (Navigation, Media, Phone, Vehicle, Settings).
 * 2. Live-preview theme switching (Day/Night) and Settings scrolling.
 * 3. Search trigger & map canvas panning.
 *
 * Device execution command (requires an attached API 28+ Android device / head unit):
 * ```bash
 * ./gradlew :benchmark:connectedBenchmarkReleaseAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.driveos.benchmark.FrameTimingBenchmark
 * ```
 */
@RunWith(AndroidJUnit4::class)
class FrameTimingBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    /** Measures frame timing while cycling through the core 5 dock destinations and scrolling. */
    @Test
    fun dockSwitchingAndScroll() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.UseIfAvailable,
        ),
        iterations = FRAME_ITERATIONS,
        startupMode = StartupMode.WARM,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            dismissOnboardingIfPresent()
        },
    ) {
        visitDockDestination("Navigation") { scrollOverlayContent() }
        visitDockDestination("Media")
        visitDockDestination("Phone")
        visitDockDestination("Vehicle")
        visitDockDestination("Settings") { scrollOverlayContent() }
    }

    /** Measures frame timing during live-preview theme toggling (Day/Night) and Settings scrolling. */
    @Test
    fun settingsThemePreviewAndScroll() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.UseIfAvailable,
        ),
        iterations = FRAME_ITERATIONS,
        startupMode = StartupMode.WARM,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            dismissOnboardingIfPresent()
        },
    ) {
        exerciseThemePreviewInSettings()
    }

    /** Measures frame timing across the quick search trigger and continuous map canvas pan gestures. */
    @Test
    fun mapPanAndSearchInteraction() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.UseIfAvailable,
        ),
        iterations = FRAME_ITERATIONS,
        startupMode = StartupMode.WARM,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            dismissOnboardingIfPresent()
        },
    ) {
        exerciseSearchTrigger()
        panMapCanvas()
    }

    private companion object {
        const val FRAME_ITERATIONS = 5
    }
}
