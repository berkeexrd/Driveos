package com.driveos.feature.dashboard

import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DockDestination
import com.driveos.core.model.DrivingState
import com.driveos.core.model.Gear
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.GeocodeResult
import com.driveos.core.model.IconPack
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.NavApp
import com.driveos.core.model.NavigationState
import com.driveos.core.model.OverspeedAlert
import com.driveos.core.model.OverspeedLevel
import com.driveos.core.model.SpeedLimit
import com.driveos.core.model.SpeedLimitSource
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureUnit
import com.driveos.core.model.VehicleInputAction
import com.driveos.core.model.VehicleState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var vehicleRepo: FakeVehicleRepository
    private lateinit var speedLimitRepo: FakeSpeedLimitRepository
    private lateinit var overspeedMonitor: FakeOverspeedMonitor
    private lateinit var obdRepo: FakeObdRepository
    private lateinit var navRepo: FakeNavigationRepository
    private lateinit var navHandoff: FakeNavigationHandoff
    private lateinit var mediaRepo: FakeMediaRepository
    private lateinit var commsRepo: FakeCommsRepository
    private lateinit var settingsAndProfiles: FakeProfileAndSettingsRepository
    private lateinit var destRepo: FakeDestinationRepository
    private lateinit var perfMonitor: FakePerformanceMonitor
    private lateinit var ambientRepo: FakeAmbientRepository
    private lateinit var drivingStateRepo: FakeDrivingStateRepository
    private lateinit var voiceAssistant: FakeVoiceAssistant
    private lateinit var inputDispatcher: FakeVehicleInputDispatcher
    private lateinit var clock: FakeDriveClock
    private lateinit var vm: DashboardViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        vehicleRepo = FakeVehicleRepository()
        speedLimitRepo = FakeSpeedLimitRepository()
        overspeedMonitor = FakeOverspeedMonitor()
        obdRepo = FakeObdRepository()
        navRepo = FakeNavigationRepository()
        navHandoff = FakeNavigationHandoff()
        mediaRepo = FakeMediaRepository()
        commsRepo = FakeCommsRepository()
        settingsAndProfiles = FakeProfileAndSettingsRepository()
        destRepo = FakeDestinationRepository()
        perfMonitor = FakePerformanceMonitor()
        ambientRepo = FakeAmbientRepository()
        drivingStateRepo = FakeDrivingStateRepository()
        voiceAssistant = FakeVoiceAssistant()
        inputDispatcher = FakeVehicleInputDispatcher()
        clock = FakeDriveClock()

        vm = DashboardViewModel(
            vehicleRepository = vehicleRepo,
            speedLimitRepository = speedLimitRepo,
            overspeedMonitor = overspeedMonitor,
            obdRepository = obdRepo,
            navigationRepository = navRepo,
            navigationHandoff = navHandoff,
            mediaRepository = mediaRepo,
            mediaArtworkProvider = FakeMediaArtworkProvider(),
            commsRepository = commsRepo,
            settingsRepository = settingsAndProfiles,
            profileRepository = settingsAndProfiles,
            destinationRepository = destRepo,
            performanceMonitor = perfMonitor,
            ambientRepository = ambientRepo,
            drivingStateRepository = drivingStateRepo,
            voiceAssistant = voiceAssistant,
            vehicleInputDispatcher = inputDispatcher,
            clock = clock,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun uiState_combinesVehicleSpeedLimitOverspeedAndAmbient() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }

        vehicleRepo.vehicleState.value = VehicleState(
            speedKph = 84f,
            speedSource = SpeedSource.GPS,
            gear = Gear.D,
            gearInferred = false,
            headingDeg = 90f,
            location = GeoPoint(41.0, 29.0),
            accuracyM = 5f,
            timestampMs = 1_000L,
        )
        speedLimitRepo.speedLimit.value = SpeedLimit(70, SpeedLimitSource.OSM)
        overspeedMonitor.alert.value = OverspeedAlert(OverspeedLevel.OVER, 84f, 70, 14f, true)
        runCurrent()

        val state = vm.uiState.value
        assertThat(state.speedText).isEqualTo("84")
        assertThat(state.displaySpeedLimit).isEqualTo(70)
        assertThat(state.overspeedAlert.isOverspeed).isTrue()
        assertThat(state.outsideTempText).isEqualTo("21°C")

        collector.cancel()
    }

    @Test
    fun uxLockouts_rejectThemeCustomizationAndKeyboardWhileMovingOrUnknown() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        runCurrent()

        // While MOVING: settings & search keyboard rejected
        drivingStateRepo.setState(DrivingState.MOVING)
        runCurrent()

        vm.onEvent(DashboardEvent.UpdateTheme { it.copy(iconPack = IconPack.BOLD) })
        vm.onEvent(DashboardEvent.UpdateSearchQuery("Galata"))
        vm.onEvent(DashboardEvent.OpenCustomization(LayoutMode.STANDARD_LANDSCAPE))
        runCurrent()

        assertThat(vm.uiState.value.theme.iconPack).isEqualTo(IconPack.LINE)
        assertThat(vm.uiState.value.overlay.searchQuery).isEmpty()
        assertThat(vm.uiState.value.overlay.isCustomizingLayout).isFalse()
        assertThat(vm.uiState.value.overlay.bannerMessage).isNotNull()

        // UNKNOWN treated as MOVING
        drivingStateRepo.setState(DrivingState.UNKNOWN)
        runCurrent()
        vm.onEvent(DashboardEvent.CreateProfile("Blocked", "Car"))
        runCurrent()
        assertThat(vm.uiState.value.profiles).hasSize(1)

        // PARKED unlocks editing
        drivingStateRepo.setState(DrivingState.PARKED)
        runCurrent()
        vm.onEvent(DashboardEvent.UpdateTheme { it.copy(iconPack = IconPack.BOLD) })
        vm.onEvent(DashboardEvent.UpdateSearchQuery("Galata"))
        vm.onEvent(DashboardEvent.OpenCustomization(LayoutMode.STANDARD_LANDSCAPE))
        runCurrent()

        assertThat(vm.uiState.value.theme.iconPack).isEqualTo(IconPack.BOLD)
        assertThat(vm.uiState.value.overlay.searchQuery).isEqualTo("Galata")
        assertThat(vm.uiState.value.overlay.isCustomizingLayout).isTrue()

        collector.cancel()
    }

    @Test
    fun navigationSearch_builtInAndExternalHandoff_workEndToEnd() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        navRepo.searchResults = listOf(
            GeocodeResult("Galata Tower", "Beyoglu, Istanbul", GeoPoint(41.0256, 28.9744)),
        )
        vm.onEvent(DashboardEvent.UpdateSearchQuery("Galata"))
        vm.onEvent(DashboardEvent.SubmitSearch)
        runCurrent()

        assertThat(vm.uiState.value.overlay.searchResults).hasSize(1)
        val dest = Destination("g1", "Galata Tower", GeoPoint(41.0256, 28.9744), DestinationKind.SEARCH)

        vm.onEvent(DashboardEvent.NavigateToDestination(dest, appOverride = NavApp.BUILT_IN))
        runCurrent()
        assertThat(vm.uiState.value.navigation).isInstanceOf(NavigationState.Active::class.java)

        vm.onEvent(DashboardEvent.NavigateToDestination(dest, appOverride = NavApp.WAZE))
        runCurrent()
        assertThat(navHandoff.lastLaunched).isEqualTo(dest to NavApp.WAZE)

        vm.onEvent(DashboardEvent.StopNavigation)
        runCurrent()
        assertThat(vm.uiState.value.navigation).isEqualTo(NavigationState.Idle)

        collector.cancel()
    }

    @Test
    fun vehicleInputDispatcher_routesMediaVoiceAndBackActions() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        vm.onEvent(DashboardEvent.SelectDock(DockDestination.SETTINGS))
        runCurrent()
        assertThat(vm.uiState.value.overlay.activeDockOverlay).isEqualTo(DockDestination.SETTINGS)

        inputDispatcher.dispatch(VehicleInputAction.MediaPlayPause)
        inputDispatcher.dispatch(VehicleInputAction.MediaNext)
        inputDispatcher.dispatch(VehicleInputAction.Voice)
        inputDispatcher.dispatch(VehicleInputAction.Back)
        runCurrent()

        assertThat(mediaRepo.sentCommands).containsExactly(MediaCommand.TogglePlayPause, MediaCommand.Next).inOrder()
        assertThat(voiceAssistant.triggerCount).isEqualTo(1)
        assertThat(vm.uiState.value.overlay.activeDockOverlay).isNull()

        collector.cancel()
    }

    @Test
    fun customizationArrangement_reorderHideShowReset_persistsViaSettings() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        runCurrent()
        val mode = LayoutMode.STANDARD_LANDSCAPE
        val before = vm.uiState.value.arrangementFor(mode)

        vm.onEvent(DashboardEvent.ToggleWidgetVisibility(mode, DashboardWidget.STATUS_PILL, visible = false))
        runCurrent()
        assertThat(vm.uiState.value.arrangementFor(mode).isVisible(DashboardWidget.STATUS_PILL)).isFalse()

        // Essential widget cannot be hidden
        vm.onEvent(DashboardEvent.ToggleWidgetVisibility(mode, DashboardWidget.INFO_PANEL, visible = false))
        runCurrent()
        assertThat(vm.uiState.value.arrangementFor(mode).isVisible(DashboardWidget.INFO_PANEL)).isTrue()

        vm.onEvent(DashboardEvent.MoveWidget(mode, 0, 1))
        runCurrent()
        assertThat(vm.uiState.value.arrangementFor(mode).orderedVisibleWidgets[1])
            .isEqualTo(before.orderedVisibleWidgets[0])

        vm.onEvent(DashboardEvent.ResetArrangement(mode))
        runCurrent()
        assertThat(vm.uiState.value.arrangementFor(mode)).isEqualTo(before)

        collector.cancel()
    }

    @Test
    fun formatters_handleMetricAndImperialUnits() {
        assertThat(DashboardFormatters.formatSpeed(100f, SpeedUnit.KPH)).isEqualTo("100")
        assertThat(DashboardFormatters.formatSpeed(100f, SpeedUnit.MPH)).isEqualTo("62")
        assertThat(DashboardFormatters.formatTemperature(20f, TemperatureUnit.CELSIUS)).isEqualTo("20°C")
        assertThat(DashboardFormatters.formatTemperature(20f, TemperatureUnit.FAHRENHEIT)).isEqualTo("68°F")
        assertThat(DashboardFormatters.formatShortDistance(350.0, SpeedUnit.KPH)).isEqualTo("350" to "m")
        assertThat(DashboardFormatters.formatShortDistance(1500.0, SpeedUnit.KPH)).isEqualTo("1.5" to "km")
    }
}
