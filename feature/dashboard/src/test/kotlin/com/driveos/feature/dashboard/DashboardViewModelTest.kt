package com.driveos.feature.dashboard

import com.driveos.core.model.CameraFeedConfig
import com.driveos.core.model.CameraFeedState
import com.driveos.core.model.CameraFeedType
import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DockDestination
import com.driveos.core.model.DrivingState
import com.driveos.core.model.ExternalWidgetCard
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.Gear
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.GeocodeResult
import com.driveos.core.model.HostedAppWidget
import com.driveos.core.model.IconPack
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MessageNotification
import com.driveos.core.model.NavApp
import com.driveos.core.model.NavigationState
import com.driveos.core.model.NotificationPriority
import com.driveos.core.model.OverspeedAlert
import com.driveos.core.model.OverspeedLevel
import com.driveos.core.model.SpeedLimit
import com.driveos.core.model.SpeedLimitSource
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureUnit
import com.driveos.core.model.VehicleInputAction
import com.driveos.core.model.VehicleState
import com.driveos.core.model.VoiceAssistantState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
    private lateinit var notificationFilter: FakeNotificationPriorityFilter
    private lateinit var cameraRepo: FakeCameraRepository
    private lateinit var externalWidgetRepo: FakeExternalWidgetRepository
    private lateinit var settingsAndProfiles: FakeProfileAndSettingsRepository
    private lateinit var destRepo: FakeDestinationRepository
    private lateinit var perfMonitor: FakePerformanceMonitor
    private lateinit var ambientRepo: FakeAmbientRepository
    private lateinit var drivingStateRepo: FakeDrivingStateRepository
    private lateinit var voiceAssistant: FakeVoiceAssistant
    private lateinit var inputDispatcher: FakeVehicleInputDispatcher
    private lateinit var navVoiceController: FakeNavVoiceController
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
        notificationFilter = FakeNotificationPriorityFilter()
        cameraRepo = FakeCameraRepository()
        externalWidgetRepo = FakeExternalWidgetRepository()
        settingsAndProfiles = FakeProfileAndSettingsRepository()
        destRepo = FakeDestinationRepository()
        perfMonitor = FakePerformanceMonitor()
        ambientRepo = FakeAmbientRepository()
        drivingStateRepo = FakeDrivingStateRepository()
        voiceAssistant = FakeVoiceAssistant()
        inputDispatcher = FakeVehicleInputDispatcher()
        navVoiceController = FakeNavVoiceController()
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
            notificationPriorityFilter = notificationFilter,
            cameraRepository = cameraRepo,
            externalWidgetRepository = externalWidgetRepo,
            settingsRepository = settingsAndProfiles,
            profileRepository = settingsAndProfiles,
            destinationRepository = destRepo,
            performanceMonitor = perfMonitor,
            ambientRepository = ambientRepo,
            drivingStateRepository = drivingStateRepo,
            voiceAssistant = voiceAssistant,
            vehicleInputDispatcher = inputDispatcher,
            mapServiceSettings = com.driveos.core.map.settings.InMemoryMapServiceSettings(),
            navVoiceController = navVoiceController,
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
    fun uxLockouts_rejectThemeCustomizationAndRespectOptionalDrivingSearchLock() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        runCurrent()

        // While MOVING: theme/layout settings stay locked, while destination search typing stays allowed by default
        drivingStateRepo.setState(DrivingState.MOVING)
        runCurrent()

        vm.onEvent(DashboardEvent.UpdateTheme { it.copy(iconPack = IconPack.BOLD) })
        vm.onEvent(DashboardEvent.OpenCustomization(LayoutMode.STANDARD_LANDSCAPE))
        vm.onEvent(DashboardEvent.UpdateSearchQuery("Galata"))
        runCurrent()

        assertThat(vm.uiState.value.theme.iconPack).isEqualTo(IconPack.LINE)
        assertThat(vm.uiState.value.overlay.isCustomizingLayout).isFalse()
        assertThat(vm.uiState.value.overlay.searchQuery).isEqualTo("Galata")
        assertThat(vm.uiState.value.searchKeyboardAllowed).isTrue()
        assertThat(vm.uiState.value.overlay.bannerMessage).isNotNull()

        // Enabling strict driving search lock blocks further query edits while MOVING
        vm.onEvent(DashboardEvent.SetLockSearchWhileDriving(true))
        runCurrent()
        vm.onEvent(DashboardEvent.UpdateSearchQuery("Taksim"))
        runCurrent()
        assertThat(vm.uiState.value.searchKeyboardAllowed).isFalse()
        assertThat(vm.uiState.value.overlay.searchQuery).isEqualTo("Galata")

        // UNKNOWN treated as MOVING
        drivingStateRepo.setState(DrivingState.UNKNOWN)
        runCurrent()
        vm.onEvent(DashboardEvent.CreateProfile("Blocked", "Car"))
        runCurrent()
        assertThat(vm.uiState.value.profiles).hasSize(1)

        // PARKED unlocks editing & strict search keyboard
        drivingStateRepo.setState(DrivingState.PARKED)
        runCurrent()
        vm.onEvent(DashboardEvent.UpdateTheme { it.copy(iconPack = IconPack.BOLD) })
        vm.onEvent(DashboardEvent.UpdateSearchQuery("Taksim"))
        vm.onEvent(DashboardEvent.OpenCustomization(LayoutMode.STANDARD_LANDSCAPE))
        runCurrent()

        assertThat(vm.uiState.value.theme.iconPack).isEqualTo(IconPack.BOLD)
        assertThat(vm.uiState.value.overlay.searchQuery).isEqualTo("Taksim")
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
    fun cameraFeeds_selectRtspGuidelinesAndReverseAutoOpenDismiss() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        val usbFeed = CameraFeedConfig(
            id = "usb_0",
            label = "USB Rear",
            type = CameraFeedType.USB_UVC_EXTERNAL,
            cameraId = "0",
            isReverseCamera = true,
            showGuidelines = true,
        )
        cameraRepo.availableFeeds.value = listOf(usbFeed)
        runCurrent()

        vm.onEvent(DashboardEvent.SelectCameraFeed("usb_0"))
        vm.onEvent(DashboardEvent.ReportCameraStreamState(CameraFeedState.Streaming(1280, 720, 30f)))
        runCurrent()
        assertThat(vm.uiState.value.activeCameraFeed?.id).isEqualTo("usb_0")
        assertThat(vm.uiState.value.cameraFeedState).isEqualTo(CameraFeedState.Streaming(1280, 720, 30f))

        vm.onEvent(DashboardEvent.ToggleCameraGuidelines)
        runCurrent()
        assertThat(vm.uiState.value.activeCameraFeed?.showGuidelines).isFalse()

        // RTSP add blocked while MOVING
        drivingStateRepo.setState(DrivingState.MOVING)
        runCurrent()
        vm.onEvent(DashboardEvent.AddRtspCamera("Dashcam", "rtsp://192.168.1.50/live", false))
        runCurrent()
        assertThat(vm.uiState.value.cameraFeeds).hasSize(1)

        // RTSP add allowed while PARKED
        drivingStateRepo.setState(DrivingState.PARKED)
        runCurrent()
        vm.onEvent(DashboardEvent.AddRtspCamera("Dashcam", "rtsp://192.168.1.50/live", false))
        runCurrent()
        assertThat(vm.uiState.value.cameraFeeds).hasSize(2)
        assertThat(vm.uiState.value.activeCameraFeed?.label).isEqualTo("Dashcam")

        // Reverse auto-trigger opens Camera overlay and restores previous overlay when gear leaves R
        vm.onEvent(DashboardEvent.SelectDock(DockDestination.MEDIA))
        runCurrent()
        assertThat(vm.uiState.value.overlay.activeDockOverlay).isEqualTo(DockDestination.MEDIA)

        cameraRepo.reverseAutoTriggered.value = true
        runCurrent()
        assertThat(vm.uiState.value.overlay.activeDockOverlay).isEqualTo(DockDestination.CAMERA)

        cameraRepo.reverseAutoTriggered.value = false
        runCurrent()
        assertThat(vm.uiState.value.overlay.activeDockOverlay).isEqualTo(DockDestination.MEDIA)

        collector.cancel()
    }

    @Test
    fun voiceAssistant_triggerSubmitTranscriptAndStopTransitionsState() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        runCurrent()

        vm.onEvent(DashboardEvent.TriggerVoice)
        runCurrent()
        assertThat(vm.uiState.value.voiceState).isEqualTo(VoiceAssistantState.Listening)

        vm.onEvent(DashboardEvent.SubmitVoiceTranscript("Navigate Home"))
        runCurrent()
        assertThat(voiceAssistant.submittedTranscripts).containsExactly("Navigate Home")
        assertThat(vm.uiState.value.voiceState).isInstanceOf(VoiceAssistantState.Executed::class.java)

        vm.onEvent(DashboardEvent.StopVoiceListening)
        runCurrent()
        assertThat(vm.uiState.value.voiceState).isEqualTo(VoiceAssistantState.Idle)
        assertThat(voiceAssistant.stopCount).isEqualTo(1)

        collector.cancel()
    }

    @Test
    fun notificationFilter_updatesPolicyWhenParkedAndRanksMessages() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        commsRepo.favorites.value = listOf(FavoriteContact("f1", "Alex", "+905551112233"))
        commsRepo.messages.value = listOf(
            MessageNotification("m1", "com.chat", "Chat", "Random", "Hey", 10L, false),
            MessageNotification("m2", "com.chat", "Chat", "Alex", "On my way", 20L, true),
        )
        drivingStateRepo.setState(DrivingState.MOVING)
        runCurrent()

        // Favorite ranked HIGH and unsuppressed; non-favorite suppressed while moving
        val ranked = vm.uiState.value.prioritizedMessages
        assertThat(ranked).hasSize(2)
        assertThat(ranked[0].notification.sender).isEqualTo("Alex")
        assertThat(ranked[0].priority).isEqualTo(NotificationPriority.HIGH)
        assertThat(ranked[0].suppressed).isFalse()
        assertThat(ranked[1].notification.sender).isEqualTo("Random")
        assertThat(ranked[1].suppressed).isTrue()

        // Policy edit locked while MOVING
        vm.onEvent(DashboardEvent.UpdateNotificationFilterPolicy { it.copy(quietWhileMoving = false) })
        runCurrent()
        assertThat(vm.uiState.value.notificationFilterPolicy.quietWhileMoving).isTrue()

        // Policy edit unlocked while PARKED
        drivingStateRepo.setState(DrivingState.PARKED)
        runCurrent()
        vm.onEvent(DashboardEvent.UpdateNotificationFilterPolicy { it.copy(quietWhileMoving = false) })
        runCurrent()
        assertThat(vm.uiState.value.notificationFilterPolicy.quietWhileMoving).isFalse()

        collector.cancel()
    }

    @Test
    fun externalWidgets_filterDrivingSafeAndHideAppWidgetsWhileMoving() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        val safeCard = ExternalWidgetCard("pkg/safe", "pkg", "safe", "EV Range", "310 km", drivingSafe = true)
        val parkedCard = ExternalWidgetCard("pkg/parked", "pkg", "parked", "News Feed", "5 items", drivingSafe = false)
        externalWidgetRepo.pluginCards.value = listOf(safeCard, parkedCard)
        vm.onEvent(DashboardEvent.RegisterAppWidget(HostedAppWidget(7, "Calendar", "com.cal")))
        runCurrent()

        assertThat(vm.uiState.value.visibleExternalWidgets).containsExactly(safeCard, parkedCard)
        assertThat(vm.uiState.value.drivingSafeExternalWidgets).containsExactly(safeCard)
        assertThat(vm.uiState.value.visibleHostedAppWidgets).hasSize(1)

        // While MOVING: only drivingSafe plugins visible, and AppWidgets strictly hidden
        drivingStateRepo.setState(DrivingState.MOVING)
        runCurrent()
        assertThat(vm.uiState.value.visibleExternalWidgets).containsExactly(safeCard)
        assertThat(vm.uiState.value.visibleHostedAppWidgets).isEmpty()

        collector.cancel()
    }

    @Test
    fun projectionOverlay_opensAndDismissesViaBackInput() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        vm.onEvent(DashboardEvent.OpenProjection(ProjectionOverlayMode.SOURCE))
        runCurrent()
        assertThat(vm.uiState.value.overlay.activeProjectionMode).isEqualTo(ProjectionOverlayMode.SOURCE)

        inputDispatcher.dispatch(VehicleInputAction.Back)
        runCurrent()
        assertThat(vm.uiState.value.overlay.activeProjectionMode).isNull()

        collector.cancel()
    }

    @Test
    fun interactiveMapControls_cameraModesDroppedPinAndCategorySearch() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapCameraMode).isEqualTo(com.driveos.core.map.MapCameraMode.FOLLOW_3D)

        vm.onEvent(DashboardEvent.MapUserGesture)
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapCameraMode).isEqualTo(com.driveos.core.map.MapCameraMode.FREE)

        vm.onEvent(DashboardEvent.MapZoomIn)
        vm.onEvent(DashboardEvent.MapZoomOut)
        vm.onEvent(DashboardEvent.MapRecenter)
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapCameraMode).isEqualTo(com.driveos.core.map.MapCameraMode.FOLLOW_3D)
        assertThat(vm.uiState.value.overlay.mapCameraCommand?.action).isEqualTo(com.driveos.core.map.MapCameraAction.Recenter)

        vm.onEvent(DashboardEvent.MapToggle3D)
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapCameraMode).isEqualTo(com.driveos.core.map.MapCameraMode.FOLLOW_2D)

        vm.onEvent(DashboardEvent.MapToggleOverview)
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapCameraMode).isEqualTo(com.driveos.core.map.MapCameraMode.OVERVIEW)

        val pinPoint = GeoPoint(41.025, 28.975)
        vm.onEvent(DashboardEvent.MapLongPress(pinPoint))
        runCurrent()
        assertThat(vm.uiState.value.overlay.droppedPin?.point).isEqualTo(pinPoint)
        assertThat(vm.uiState.value.overlay.mapCameraMode).isEqualTo(com.driveos.core.map.MapCameraMode.FREE)

        vm.onEvent(DashboardEvent.ClearDroppedPin)
        runCurrent()
        assertThat(vm.uiState.value.overlay.droppedPin).isNull()

        vm.onEvent(DashboardEvent.SearchCategory("fuel"))
        runCurrent()
        assertThat(vm.uiState.value.overlay.activeDockOverlay).isEqualTo(DockDestination.NAVIGATION)
        assertThat(vm.uiState.value.overlay.searchQuery).isEqualTo("fuel")

        vm.onEvent(DashboardEvent.SetMapStyle(com.driveos.core.map.settings.MapStylePreset.SATELLITE))
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapStyle).isEqualTo(com.driveos.core.map.settings.MapStylePreset.SATELLITE)

        vm.onEvent(DashboardEvent.SetMapStyle(com.driveos.core.map.settings.MapStylePreset.BRIGHT))
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapStyle).isEqualTo(com.driveos.core.map.settings.MapStylePreset.BRIGHT)

        vm.onEvent(DashboardEvent.ToggleDayNight)
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapStyle).isEqualTo(com.driveos.core.map.settings.MapStylePreset.AUTO)

        collector.cancel()
    }

    @Test
    fun aiVoiceAndLiveNavigation_controlsWorkEndToEnd() = runTest(testDispatcher) {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        runCurrent()

        // Default AI_NEURAL mode + NISA speaker -> SetVoiceProfile switches & plays instant preview
        assertThat(vm.uiState.value.overlay.voiceMode).isEqualTo(com.driveos.core.map.settings.VoiceGuidanceMode.AI_NEURAL)
        assertThat(vm.uiState.value.overlay.voiceProfile).isEqualTo(com.driveos.core.map.settings.NavVoiceProfile.NISA)
        vm.onEvent(DashboardEvent.SetVoiceProfile(com.driveos.core.map.settings.NavVoiceProfile.DEFNE))
        runCurrent()
        assertThat(vm.uiState.value.overlay.voiceProfile).isEqualTo(com.driveos.core.map.settings.NavVoiceProfile.DEFNE)
        assertThat(navVoiceController.previewCount).isEqualTo(1)

        vm.onEvent(DashboardEvent.SetVoiceProfile(com.driveos.core.map.settings.NavVoiceProfile.MERT))
        runCurrent()
        assertThat(vm.uiState.value.overlay.voiceProfile).isEqualTo(com.driveos.core.map.settings.NavVoiceProfile.MERT)
        assertThat(navVoiceController.previewCount).isEqualTo(2)

        vm.onEvent(DashboardEvent.PreviewNavVoice)
        runCurrent()
        assertThat(navVoiceController.previewCount).isEqualTo(3)

        vm.onEvent(DashboardEvent.CycleVoiceMode)
        runCurrent()
        assertThat(vm.uiState.value.overlay.voiceMode).isEqualTo(com.driveos.core.map.settings.VoiceGuidanceMode.CHIMES_ONLY)

        vm.onEvent(DashboardEvent.CycleVoiceMode)
        runCurrent()
        assertThat(vm.uiState.value.overlay.voiceMode).isEqualTo(com.driveos.core.map.settings.VoiceGuidanceMode.MUTED)
        assertThat(navVoiceController.stopCount).isAtLeast(1)

        vm.onEvent(DashboardEvent.CycleVoiceMode)
        runCurrent()
        assertThat(vm.uiState.value.overlay.voiceMode).isEqualTo(com.driveos.core.map.settings.VoiceGuidanceMode.AI_NEURAL)

        // Custom Cloud AI TTS API persistence
        vm.onEvent(
            DashboardEvent.UpdateCustomTts(
                url = "https://api.example.com/v1/audio/speech",
                apiKey = "sk-test",
                model = "tts-1-hd",
                voice = "nova",
            ),
        )
        runCurrent()
        assertThat(vm.uiState.value.overlay.customTtsUrl).isEqualTo("https://api.example.com/v1/audio/speech")
        assertThat(vm.uiState.value.overlay.customTtsVoice).isEqualTo("nova")

        // Start Simulated Drive -> surfaces simulated speed & alternative route & turn steps toggle
        val dest = Destination("d1", "Taksim", GeoPoint(41.037, 28.985), DestinationKind.SEARCH)
        vm.onEvent(DashboardEvent.StartSimulatedDrive(dest))
        runCurrent()
        assertThat(navRepo.simulatedStartCount).isEqualTo(1)
        assertThat(vm.uiState.value.speedText).isEqualTo("58")

        vm.onEvent(DashboardEvent.ToggleTurnSteps)
        runCurrent()
        assertThat(vm.uiState.value.overlay.showTurnStepsSheet).isTrue()

        vm.onEvent(DashboardEvent.SelectAlternativeRoute(0))
        runCurrent()
        assertThat(navRepo.lastSelectedAltIndex).isEqualTo(0)

        // Pan while actively navigating -> starts 8s auto-recenter countdown -> auto-recenters back to FOLLOW_3D!
        vm.onEvent(DashboardEvent.MapUserGesture)
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapCameraMode).isEqualTo(com.driveos.core.map.MapCameraMode.FREE)
        assertThat(vm.uiState.value.overlay.autoRecenterCountdownSec).isEqualTo(8)

        testScheduler.advanceTimeBy(8_500L)
        runCurrent()
        assertThat(vm.uiState.value.overlay.mapCameraMode).isEqualTo(com.driveos.core.map.MapCameraMode.FOLLOW_3D)
        assertThat(vm.uiState.value.overlay.autoRecenterCountdownSec).isNull()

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
