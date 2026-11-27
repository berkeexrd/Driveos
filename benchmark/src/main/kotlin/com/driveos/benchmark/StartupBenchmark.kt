package com.driveos.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.driveos.benchmark.BenchmarkInteractions.dismissOnboardingIfPresent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Startup Macrobenchmark suite measuring `timeToInitialDisplayMs` across Cold, Warm, and Hot
 * launches and comparing uncompiled (`CompilationMode.None()`) vs Baseline-Profile-compiled
 * (`CompilationMode.Partial()`) execution.
 *
 * Target startup budget:
 * - Cold start `timeToInitialDisplayMs` < 1,500 ms ([COLD_START_TARGET_MS]).
 *
 * Device execution command (requires an attached API 28+ Android device / head unit):
 * ```bash
 * ./gradlew :benchmark:connectedBenchmarkReleaseAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.driveos.benchmark.StartupBenchmark
 * ```
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    /** Cold launch baseline without AOT/baseline profile compilation. */
    @Test
    fun startupColdCompilationNone() = measureStartup(
        startupMode = StartupMode.COLD,
        compilationMode = CompilationMode.None(),
    )

    /** Cold launch with Baseline Profile compilation (target < 1,500 ms). */
    @Test
    fun startupColdCompilationPartial() = measureStartup(
        startupMode = StartupMode.COLD,
        compilationMode = CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.UseIfAvailable,
        ),
    )

    /** Warm launch (process alive, Activity recreated) with Baseline Profile compilation. */
    @Test
    fun startupWarmCompilationPartial() = measureStartup(
        startupMode = StartupMode.WARM,
        compilationMode = CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.UseIfAvailable,
        ),
    )

    /** Hot launch (Activity brought back from background) with Baseline Profile compilation. */
    @Test
    fun startupHotCompilationPartial() = measureStartup(
        startupMode = StartupMode.HOT,
        compilationMode = CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.UseIfAvailable,
        ),
    )

    private fun measureStartup(
        startupMode: StartupMode,
        compilationMode: CompilationMode,
    ) = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = compilationMode,
        iterations = STARTUP_ITERATIONS,
        startupMode = startupMode,
        setupBlock = {
            pressHome()
        },
    ) {
        startActivityAndWait()
        dismissOnboardingIfPresent()
    }

    private companion object {
        const val STARTUP_ITERATIONS = 5
    }
}
