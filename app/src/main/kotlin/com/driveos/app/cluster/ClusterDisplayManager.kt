package com.driveos.app.cluster

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.driveos.app.R
import com.driveos.core.designsystem.component.GearSelector
import com.driveos.core.designsystem.component.HairlineDivider
import com.driveos.core.designsystem.component.NextTurnCard
import com.driveos.core.designsystem.component.SpeedLimitSign
import com.driveos.core.designsystem.component.SpeedReadout
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.Gear
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.OverspeedAlert
import com.driveos.core.model.OverspeedMonitor
import com.driveos.core.model.SettingsRepository
import com.driveos.core.model.SpeedLimit
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.ThemeSettings
import com.driveos.core.model.UnitSettings
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VehicleState
import com.driveos.feature.dashboard.DashboardFormatters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Lightweight immutable state rendered on a secondary instrument cluster display. */
@Immutable
data class ClusterHudState(
    val speedText: String = "—",
    val speedUnit: String = "km/h",
    val speedLimit: Int? = null,
    val isOverspeed: Boolean = false,
    val gear: Gear = Gear.P,
    val gearInferred: Boolean = true,
    val nextManeuverType: ManeuverType? = null,
    val nextManeuverDistance: String? = null,
    val nextManeuverUnit: String? = null,
    val nextManeuverStreet: String? = null,
)

/** Candidate display descriptor for pure unit-testable secondary display selection. */
data class DisplayCandidate(
    val displayId: Int,
    val isValid: Boolean,
)

/**
 * Pure helper functions for secondary instrument cluster display selection and HUD formatting.
 */
object ClusterDisplayHelper {
    val CLUSTER_CANVAS_COLOR = Color(0xFF0C0F13)

    fun selectSecondaryDisplayId(
        candidates: List<DisplayCandidate>,
        defaultDisplayId: Int = Display.DEFAULT_DISPLAY,
    ): Int? = candidates
        .firstOrNull { it.isValid && it.displayId != defaultDisplayId }
        ?.displayId

    fun selectPresentationDisplay(
        displays: Array<Display>,
        defaultDisplayId: Int = Display.DEFAULT_DISPLAY,
    ): Display? {
        val targetId = selectSecondaryDisplayId(
            candidates = displays.map { DisplayCandidate(it.displayId, it.isValid) },
            defaultDisplayId = defaultDisplayId,
        ) ?: return null
        return displays.firstOrNull { it.displayId == targetId }
    }

    fun buildHudState(
        vehicle: VehicleState,
        speedLimit: SpeedLimit?,
        overspeedAlert: OverspeedAlert,
        navigation: NavigationState,
        units: UnitSettings,
    ): ClusterHudState {
        val activeNav = navigation as? NavigationState.Active
        val nextManeuver = activeNav?.nextManeuver
        val distMeters = if (activeNav != null && nextManeuver != null) {
            activeNav.distanceToNextManeuverMeters ?: nextManeuver.distanceMeters
        } else {
            null
        }
        val formattedDist = distMeters?.let { DashboardFormatters.formatShortDistance(it, units.speed) }
        return ClusterHudState(
            speedText = DashboardFormatters.formatSpeed(vehicle.speedKph, units.speed),
            speedUnit = if (units.speed == SpeedUnit.MPH) "mph" else "km/h",
            speedLimit = speedLimit?.let { DashboardFormatters.convertSpeedLimit(it.kph, units.speed) },
            isOverspeed = overspeedAlert.isOverspeed,
            gear = vehicle.gear,
            gearInferred = vehicle.gearInferred,
            nextManeuverType = nextManeuver?.type,
            nextManeuverDistance = formattedDist?.first,
            nextManeuverUnit = formattedDist?.second,
            nextManeuverStreet = nextManeuver?.streetName ?: activeNav?.destination?.label,
        )
    }
}

/**
 * Observes `DisplayManager.DisplayListener` for `DISPLAY_CATEGORY_PRESENTATION` secondary screens
 * (automotive instrument clusters / external HDMI/USB-C displays) and hosts a minimal dark-canvas
 * [ClusterPresentation] HUD showing speed (104sp Inter Light), speed limit, gear row, and next-turn arrow.
 */
class ClusterDisplayManager(
    private val context: Context,
    private val vehicleRepository: VehicleRepository,
    private val speedLimitRepository: SpeedLimitRepository,
    private val overspeedMonitor: OverspeedMonitor,
    private val navigationRepository: NavigationRepository,
    private val settingsRepository: SettingsRepository,
) {
    private val displayManager: DisplayManager? =
        context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var presentation: ClusterPresentation? = null
    private var started: Boolean = false

    private val hudStateFlow: Flow<ClusterHudState> = combine(
        vehicleRepository.vehicleState,
        speedLimitRepository.speedLimit,
        overspeedMonitor.alert,
        navigationRepository.state,
        settingsRepository.units,
    ) { vehicle, limit, alert, nav, units ->
        ClusterDisplayHelper.buildHudState(vehicle, limit, alert, nav, units)
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = syncClusterDisplay()
        override fun onDisplayChanged(displayId: Int) = syncClusterDisplay()
        override fun onDisplayRemoved(displayId: Int) = syncClusterDisplay()
    }

    fun start() {
        if (started) return
        started = true
        displayManager?.registerDisplayListener(displayListener, mainHandler)
        syncClusterDisplay()
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        dismissPresentation()
    }

    private fun syncClusterDisplay() {
        val dm = displayManager ?: return
        val displays = runCatching {
            dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        }.getOrDefault(emptyArray())
        val target = ClusterDisplayHelper.selectPresentationDisplay(displays)
        val current = presentation

        if (target == null) {
            dismissPresentation()
            return
        }
        if (current != null && current.display.displayId == target.displayId && current.isShowing) {
            return
        }
        dismissPresentation()
        runCatching {
            val created = ClusterPresentation(
                outerContext = context,
                display = target,
                hudStateFlow = hudStateFlow,
            )
            created.show()
            presentation = created
        }
    }

    private fun dismissPresentation() {
        val current = presentation ?: return
        presentation = null
        runCatching { current.dismiss() }
    }
}

internal class ClusterPresentation(
    outerContext: Context,
    display: Display,
    private val hudStateFlow: Flow<ClusterHudState>,
) : Presentation(outerContext, display), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedStateController.performRestore(savedInstanceState)
        window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(this)
            decor.setViewTreeViewModelStoreOwner(this)
            decor.setViewTreeSavedStateRegistryOwner(this)
        }
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val hudState by hudStateFlow.collectAsState(initial = ClusterHudState())
                ClusterHudScreen(state = hudState)
            }
        }
        setContentView(composeView)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun dismiss() {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        store.clear()
        super.dismiss()
    }
}

@Composable
internal fun ClusterHudScreen(
    state: ClusterHudState,
    modifier: Modifier = Modifier,
) {
    DriveTheme(
        themeSettings = ThemeSettings(),
        isNight = true,
        liteMode = true,
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(ClusterDisplayHelper.CLUSTER_CANVAS_COLOR)
                .padding(horizontal = 36.dp, vertical = 28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left/Center: Inter Light 104sp speed + speed limit sign + gear row
                Column(
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        SpeedReadout(
                            speed = state.speedText,
                            unit = state.speedUnit,
                            overspeed = state.isOverspeed,
                            compact = false,
                        )
                        SpeedLimitSign(
                            limit = state.speedLimit,
                            size = 76.dp,
                            pulsing = state.isOverspeed,
                        )
                    }
                    GearSelector(
                        active = state.gear,
                        inferred = state.gearInferred,
                    )
                }

                // Right: Next-turn maneuver arrow + distance when actively navigating
                val maneuverType = state.nextManeuverType
                val maneuverDist = state.nextManeuverDistance
                val maneuverUnit = state.nextManeuverUnit
                if (maneuverType != null && maneuverDist != null && maneuverUnit != null) {
                    Spacer(Modifier.width(24.dp))
                    HairlineDivider(
                        vertical = true,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    Spacer(Modifier.width(24.dp))
                    NextTurnCard(
                        maneuver = maneuverType,
                        distance = maneuverDist,
                        distanceUnit = maneuverUnit,
                        street = state.nextManeuverStreet ?: stringResource(R.string.cluster_ready_guidance),
                        compact = false,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Text(
                        text = stringResource(R.string.cluster_ready_guidance),
                        style = DriveTheme.typography.heading,
                        color = DriveTheme.colors.textMuted,
                    )
                }
            }
        }
    }
}
