package com.driveos.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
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
 * Generates `baseline-prof.txt` and `startup-prof.txt` for `:app`, exercising the full DriveOS
 * critical user journey:
 * 1. Cold launch + first frame render (`includeInStartupProfile = true`).
 * 2. Dismissing onboarding (if present) and rendering the live map canvas + floating glass panels.
 * 3. Dock navigation across Navigation, Media, Phone, Vehicle, and Settings overlays.
 * 4. Search trigger ("Where to?") and Settings live-preview theme + scroll interaction.
 * 5. Returning to the map canvas and panning smoothly.
 *
 * Run on a physical API 33+ device (or rooted API 28+ device):
 * ```bash
 * ./gradlew :app:generateBaselineProfile
 * ```
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(
        packageName = TARGET_PACKAGE,
        includeInStartupProfile = true,
    ) {
        // 1. Cold launch into MainActivity + DashboardRoute.
        pressHome()
        startActivityAndWait()
        dismissOnboardingIfPresent()
        device.waitForIdle()

        // 2. Exercise map canvas rendering & pan.
        panMapCanvas()

        // 3. Exercise quick search trigger ("Where to?").
        exerciseSearchTrigger()

        // 4. Exercise dock switching across core destinations.
        visitDockDestination("Navigation") { scrollOverlayContent() }
        visitDockDestination("Media")
        visitDockDestination("Phone")
        visitDockDestination("Vehicle")

        // 5. Exercise Settings live-preview theme engine & scrolling.
        exerciseThemePreviewInSettings()
    }
}
