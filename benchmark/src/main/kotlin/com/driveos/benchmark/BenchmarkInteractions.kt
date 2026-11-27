package com.driveos.benchmark

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

internal const val TARGET_PACKAGE = "com.driveos.app"

/** Product spec target: cold start timeToInitialDisplayMs < 1.5 s (1,500 ms). */
internal const val COLD_START_TARGET_MS = 1_500L

private const val DEFAULT_TIMEOUT_MS = 5_000L

/**
 * Shared UI Automator journeys matching real DriveOS dashboard semantics (`MainActivity`,
 * `PermissionOnboardingSheet`, `Dock`, `DockDestinationOverlays`, `CustomizationEditor`).
 *
 * Designed to work across all 5 adaptive layout modes (phone portrait, compact landscape,
 * standard landscape, ultra-wide, and square fallback) without assuming hardcoded coordinates.
 */
internal object BenchmarkInteractions {

    /** Dismisses the first-run privacy/permission onboarding sheet if shown. */
    fun MacrobenchmarkScope.dismissOnboardingIfPresent() {
        val openDashboard = device.wait(Until.findObject(By.text("Open Dashboard")), 2_000L)
            ?: device.findObject(By.text("Skip for now"))
        if (openDashboard != null) {
            openDashboard.click()
            device.waitForIdle()
        }
    }

    /**
     * Finds a dock destination by text label (standard/ultra-wide) or contentDescription
     * (compact icon-only dock where labels are omitted to preserve 76dp targets).
     */
    fun MacrobenchmarkScope.findDockDestination(label: String): UiObject2? {
        return device.wait(Until.findObject(By.text(label)), 1_500L)
            ?: device.findObject(By.desc(label))
    }

    /** Opens a dock destination overlay, waits for settle, optionally runs [onOpen], then closes it. */
    fun MacrobenchmarkScope.visitDockDestination(
        label: String,
        onOpen: MacrobenchmarkScope.() -> Unit = {},
    ) {
        val item = findDockDestination(label) ?: return
        item.click()
        device.waitForIdle()
        onOpen()
        closeOverlayIfPresent(label)
    }

    /** Closes an open dock overlay via its explicit Close icon button or system Back fallback. */
    fun MacrobenchmarkScope.closeOverlayIfPresent(label: String) {
        val closeButton = device.findObject(By.desc("Close $label"))
            ?: device.findObject(By.text("Done"))
        if (closeButton != null) {
            closeButton.click()
        } else {
            device.pressBack()
        }
        device.waitForIdle()
    }

    /** Scrolls an open overlay container downward and back up to exercise smooth 60 FPS scrolling. */
    fun MacrobenchmarkScope.scrollOverlayContent() {
        val scrollable = device.findObject(By.scrollable(true)) ?: return
        scrollable.setGestureMargin(device.displayWidth / 8)
        scrollable.fling(Direction.DOWN)
        device.waitForIdle()
        scrollable.fling(Direction.UP)
        device.waitForIdle()
    }

    /** Opens the top-right "Where to?" search trigger, waits for the navigation overlay, and closes it. */
    fun MacrobenchmarkScope.exerciseSearchTrigger() {
        val searchTrigger = device.wait(Until.findObject(By.text("Where to?")), 1_500L)
        if (searchTrigger != null) {
            searchTrigger.click()
            device.waitForIdle()
            scrollOverlayContent()
            closeOverlayIfPresent("Navigation")
        }
    }

    /** Exercises live-preview theme controls (Day/Night & Glass blur toggle) inside Settings. */
    fun MacrobenchmarkScope.exerciseThemePreviewInSettings() {
        visitDockDestination("Settings") {
            device.wait(Until.hasObject(By.text("Live-Preview Theme Engine")), DEFAULT_TIMEOUT_MS)
            // Toggle Day -> Night to exercise live DriveTheme recomposition across all surfaces.
            device.findObject(By.text("Day"))?.let {
                it.click()
                device.waitForIdle()
            }
            device.findObject(By.text("Night"))?.let {
                it.click()
                device.waitForIdle()
            }
            scrollOverlayContent()
        }
    }

    /** Exercises a gentle drag pan over the map canvas center when no overlay is open. */
    fun MacrobenchmarkScope.panMapCanvas() {
        val cx = device.displayWidth / 2
        val cy = device.displayHeight / 2
        val dx = (device.displayWidth * 0.15f).toInt().coerceAtLeast(48)
        device.swipe(cx, cy, cx - dx, cy, 20)
        device.waitForIdle()
        device.swipe(cx - dx, cy, cx, cy, 20)
        device.waitForIdle()
    }
}
