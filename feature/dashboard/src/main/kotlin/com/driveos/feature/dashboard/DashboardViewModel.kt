package com.driveos.feature.dashboard

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.driveos.core.map.MapCameraAction
import com.driveos.core.map.MapCameraCommand
import com.driveos.core.map.MapCameraMode
import com.driveos.core.map.settings.MapEndpoints
import com.driveos.core.map.settings.MapServiceSettings
import com.driveos.core.map.settings.MapStylePreset
import com.driveos.core.map.settings.VoiceGuidanceMode
import com.driveos.core.map.voice.NavVoiceController
import com.driveos.core.model.AiAssistantConfig
import com.driveos.core.model.AmbientRepository
import com.driveos.core.model.CameraFeedConfig
import com.driveos.core.model.CameraFeedState
import com.driveos.core.model.CameraRepository
import com.driveos.core.model.CommsRepository
import com.driveos.core.model.DayNightMode
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.DockDestination
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DrivingStateRepository
import com.driveos.core.model.ExternalWidgetCard
import com.driveos.core.model.ExternalWidgetRepository
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.HandoffResult
import com.driveos.core.model.HostedAppWidget
import com.driveos.core.model.ImportMode
import com.driveos.core.model.MediaArtworkProvider
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.NavApp
import com.driveos.core.model.NavigationHandoff
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.NotificationFilterPolicy
import com.driveos.core.model.NotificationPriorityFilter
import com.driveos.core.model.ObdReading
import com.driveos.core.model.ObdRepository
import com.driveos.core.model.OverspeedMonitor
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.ProfileRepository
import com.driveos.core.model.SettingsRepository
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.VehicleInputAction
import com.driveos.core.model.VehicleInputDispatcher
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VoiceAssistant
import com.driveos.core.model.VoiceUiAction
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val vehicleRepository: VehicleRepository,
    private val speedLimitRepository: SpeedLimitRepository,
    private val overspeedMonitor: OverspeedMonitor,
    private val obdRepository: ObdRepository,
    private val navigationRepository: NavigationRepository,
    private val navigationHandoff: NavigationHandoff,
    private val mediaRepository: MediaRepository,
    private val mediaArtworkProvider: MediaArtworkProvider,
    private val commsRepository: CommsRepository,
    private val notificationPriorityFilter: NotificationPriorityFilter,
    private val cameraRepository: CameraRepository,
    private val externalWidgetRepository: ExternalWidgetRepository,
    private val settingsRepository: SettingsRepository,
    private val profileRepository: ProfileRepository,
    private val destinationRepository: DestinationRepository,
    private val performanceMonitor: PerformanceMonitor,
    private val ambientRepository: AmbientRepository,
    private val drivingStateRepository: DrivingStateRepository,
    private val voiceAssistant: VoiceAssistant,
    private val vehicleInputDispatcher: VehicleInputDispatcher,
    private val mapServiceSettings: MapServiceSettings,
    private val navVoiceController: NavVoiceController,
    private val clock: DriveClock,
) : ViewModel() {

    private val overlayState = MutableStateFlow(
        mapServiceSettings.endpoints.value.let { ep ->
            DashboardOverlayState(
                mapStyle = ep.mapStyle,
                cameraViewPreset = ep.cameraViewPreset,
                mapDetailLevel = ep.mapDetailLevel,
                show3dBuildings = ep.show3dBuildings,
                showNavExtraDetails = ep.showNavExtraDetails,
                voiceMode = ep.voiceMode,
                voiceProfile = ep.voiceProfile,
                voiceDetailLevel = ep.voiceDetailLevel,
                customTtsUrl = ep.customTtsUrl,
                customTtsApiKey = ep.customTtsApiKey,
                customTtsModel = ep.customTtsModel,
                customTtsVoice = ep.customTtsVoice,
                floatingDockEnabled = ep.floatingDockEnabled,
                splitScreenExternalNav = ep.splitScreenExternalNav,
            )
        },
    )
    private val artworkFlow = MutableStateFlow<ImageBitmap?>(null)
    private var previousOverlayBeforeReverse: DockDestination? = null
    private var reverseOverlayActive: Boolean = false
    private val cameraCommandSeq = AtomicLong(0L)
    private var preferredFollowMode: MapCameraMode = MapCameraMode.FOLLOW_3D
    private var autoRecenterJob: Job? = null
    @Volatile
    private var lockSearchWhileDriving: Boolean = false

    private val clockTicks: Flow<Pair<Long, Long>> = flow {
        while (true) {
            emit(clock.nowEpochMs() to clock.elapsedRealtimeMs())
            delay(15_000L)
        }
    }

    private val latestObdReading: Flow<ObdReading?> = obdRepository.readings
        .map<ObdReading, ObdReading?> { it }
        .onStart { emit(null) }

    private val vehicleBundle = combine(
        vehicleRepository.vehicleState,
        vehicleRepository.locationAvailability,
        speedLimitRepository.speedLimit,
        overspeedMonitor.alert,
        combine(obdRepository.connectionState, latestObdReading, ::Pair),
    ) { vehicle, locAvail, limit, alert, (obdConn, obdRead) ->
        VehicleBundle(vehicle, locAvail, limit, alert, obdConn, obdRead)
    }

    private val navigationBundle = combine(
        navigationRepository.state,
        navigationRepository.quickDestinationEtas,
        destinationRepository.home,
        destinationRepository.work,
        combine(destinationRepository.favorites, destinationRepository.recents, ::Pair),
    ) { navState, quickEtas, home, work, (favs, recents) ->
        NavigationBundle(navState, quickEtas, home, work, favs, recents)
    }

    private val mediaAndCommsBundle = combine(
        combine(mediaRepository.state, mediaRepository.accessState, mediaRepository.sources, artworkFlow, ::MediaBundle),
        combine(
            commsRepository.favorites,
            commsRepository.messages,
            commsRepository.callState,
            commsRepository.access,
            combine(notificationPriorityFilter.policy, drivingStateRepository.drivingState, ::Pair),
        ) { favorites, messages, callState, access, (policy, drivingState) ->
            val favoriteNames = favorites.mapTo(HashSet(favorites.size)) { it.name }
            val prioritized = notificationPriorityFilter.rank(
                notifications = messages,
                favoriteNames = favoriteNames,
                drivingState = drivingState,
            )
            CommsBundle(favorites, messages, prioritized, callState, access, policy)
        },
        ::Pair,
    )

    private val settingsBundle = combine(
        settingsRepository.appSettings,
        profileRepository.activeProfile,
        profileRepository.profiles,
        combine(
            settingsRepository.theme,
            settingsRepository.arrangements,
            settingsRepository.speedAlertSettings,
            settingsRepository.units,
            settingsRepository.preferredNavApp,
            ::ProfileSettingsBundle,
        ),
    ) { app, active, profiles, profSettings ->
        SettingsBundle(app, active, profiles, profSettings)
    }

    private val phase2HardwareBundle = combine(
        combine(
            cameraRepository.availableFeeds,
            cameraRepository.activeFeed,
            cameraRepository.feedState,
            cameraRepository.reverseAutoTriggered,
            ::CameraBundle,
        ),
        combine(
            externalWidgetRepository.pluginCards,
            externalWidgetRepository.hostedAppWidgets,
            ::WidgetsBundle,
        ),
        ::Pair,
    )

    private val voiceBundle = combine(
        voiceAssistant.state,
        voiceAssistant.partialTranscript,
        voiceAssistant.audioLevel,
        voiceAssistant.aiConfig,
        ::VoiceBundle,
    )

    private val systemBundle = combine(
        combine(performanceMonitor.thermal, performanceMonitor.policy, ambientRepository.state, ::Triple),
        combine(drivingStateRepository.drivingState, drivingStateRepository.uxRestrictions, voiceBundle, ::Triple),
        clockTicks,
        overlayState,
        phase2HardwareBundle,
    ) { (thermal, policy, ambient), (driving, ux, voice), (nowMs, elapsedMs), overlay, (camera, widgets) ->
        SystemBundle(thermal, policy, ambient, driving, ux, voice, nowMs, elapsedMs, overlay, camera, widgets)
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        vehicleBundle,
        navigationBundle,
        mediaAndCommsBundle,
        settingsBundle,
        systemBundle,
    ) { v, n, (m, c), s, sys ->
        DashboardUiState(
            vehicle = v.vehicle,
            locationAvailability = v.locationAvailability,
            speedLimit = v.speedLimit,
            overspeedAlert = v.overspeedAlert,
            obdConnection = v.obdConnection,
            latestObdReading = v.latestObdReading,
            navigation = n.navigation,
            quickEtas = n.quickEtas,
            homeDestination = n.home,
            workDestination = n.work,
            favoriteDestinations = n.favorites,
            recentDestinations = n.recents,
            media = m.state,
            mediaAccess = m.access,
            mediaSources = m.sources,
            mediaArtwork = m.artwork,
            favoriteContacts = c.favorites,
            messages = c.messages,
            prioritizedMessages = c.prioritizedMessages,
            notificationFilterPolicy = c.filterPolicy,
            callState = c.callState,
            commsAccess = c.access,
            cameraFeeds = sys.camera.feeds,
            activeCameraFeed = sys.camera.activeFeed,
            cameraFeedState = sys.camera.feedState,
            cameraReverseAutoTriggered = sys.camera.reverseAutoTriggered,
            externalWidgets = sys.widgets.pluginCards,
            hostedAppWidgets = sys.widgets.hostedAppWidgets,
            appSettings = s.appSettings,
            activeProfile = s.activeProfile,
            profiles = s.profiles,
            theme = s.profileSettings.theme,
            arrangements = s.profileSettings.arrangements,
            speedAlertSettings = s.profileSettings.speedAlert,
            units = s.profileSettings.units,
            preferredNavApp = s.profileSettings.preferredNavApp,
            thermal = sys.thermal,
            performancePolicy = sys.policy,
            ambient = sys.ambient,
            drivingState = sys.drivingState,
            uxRestrictions = sys.uxRestrictions,
            voiceState = sys.voice.state,
            voicePartialTranscript = sys.voice.partialTranscript,
            voiceAudioLevel = sys.voice.audioLevel,
            aiAssistantConfig = sys.voice.aiConfig,
            nowEpochMs = sys.nowEpochMs,
            elapsedRealtimeMs = sys.elapsedRealtimeMs,
            overlay = sys.overlay,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = DashboardUiState(
            nowEpochMs = clock.nowEpochMs(),
            elapsedRealtimeMs = clock.elapsedRealtimeMs(),
        ),
    )

    /** Global vehicle input stream (focus actions are consumed by [DashboardRoute]). */
    val inputActions: SharedFlow<VehicleInputAction> = vehicleInputDispatcher.actions

    init {
        refreshInstalledNavApps()
        observeMediaArtwork()
        observeVehicleInputActions()
        observeVoiceUiActions()
        observeReverseCameraTrigger()
        observeMapSettings()
        observeNavigationLifecycle()
        observeSearchLockSetting()
    }

    private fun observeVoiceUiActions() {
        viewModelScope.launch {
            voiceAssistant.uiActions.collect { action ->
                when (action) {
                    is VoiceUiAction.OpenDock -> {
                        val dest = action.destination
                        if (dest == null) {
                            onEvent(DashboardEvent.CloseOverlay)
                        } else {
                            overlayState.update {
                                it.copy(
                                    activeDockOverlay = dest,
                                    isCustomizingLayout = false,
                                    activeProjectionMode = null,
                                )
                            }
                        }
                    }
                    is VoiceUiAction.SetDayNight -> {
                        settingsRepository.updateTheme { it.copy(dayNightMode = action.mode) }
                        if (overlayState.value.mapStyle == MapStylePreset.BRIGHT ||
                            overlayState.value.mapStyle == MapStylePreset.DARK
                        ) {
                            mapServiceSettings.update { it.copy(mapStyle = MapStylePreset.AUTO) }
                            overlayState.update { it.copy(mapStyle = MapStylePreset.AUTO) }
                        }
                    }
                    is VoiceUiAction.SetMapStyle -> {
                        val preset = runCatching { MapStylePreset.valueOf(action.styleName) }
                            .getOrDefault(MapStylePreset.AUTO)
                        onEvent(DashboardEvent.SetMapStyle(preset))
                    }
                    VoiceUiAction.MapZoomIn -> onEvent(DashboardEvent.MapZoomIn)
                    VoiceUiAction.MapZoomOut -> onEvent(DashboardEvent.MapZoomOut)
                    VoiceUiAction.MapRecenter -> onEvent(DashboardEvent.MapRecenter)
                    VoiceUiAction.MapToggleOverview -> onEvent(DashboardEvent.MapToggleOverview)
                    VoiceUiAction.MapToggle3D -> onEvent(DashboardEvent.MapToggle3D)
                    is VoiceUiAction.SetShow3dBuildings -> onEvent(DashboardEvent.SetShow3dBuildings(action.show))
                    is VoiceUiAction.SetNavVoiceMuted -> {
                        val mode = if (action.muted) VoiceGuidanceMode.MUTED else VoiceGuidanceMode.AI_NEURAL
                        onEvent(DashboardEvent.SetVoiceMode(mode))
                    }
                }
            }
        }
    }

    private fun observeSearchLockSetting() {
        viewModelScope.launch {
            settingsRepository.appSettings.collect { settings ->
                lockSearchWhileDriving = settings.lockSearchWhileDriving
            }
        }
    }

    private fun observeMapSettings() {
        viewModelScope.launch {
            mapServiceSettings.endpoints.collect { ep ->
                    overlayState.update {
                        it.copy(
                            mapStyle = ep.mapStyle,
                            cameraViewPreset = ep.cameraViewPreset,
                            mapDetailLevel = ep.mapDetailLevel,
                            show3dBuildings = ep.show3dBuildings,
                            showNavExtraDetails = ep.showNavExtraDetails,
                            voiceMode = ep.voiceMode,
                            voiceProfile = ep.voiceProfile,
                            voiceDetailLevel = ep.voiceDetailLevel,
                            customTtsUrl = ep.customTtsUrl,
                            customTtsApiKey = ep.customTtsApiKey,
                            customTtsModel = ep.customTtsModel,
                            customTtsVoice = ep.customTtsVoice,
                            floatingDockEnabled = ep.floatingDockEnabled,
                            splitScreenExternalNav = ep.splitScreenExternalNav,
                        )
                    }
                }
        }
    }

    private fun observeNavigationLifecycle() {
        viewModelScope.launch {
            navigationRepository.state
                .map { it is NavigationState.Active }
                .distinctUntilChanged()
                .collect { isActive ->
                    if (!isActive) {
                        cancelAutoRecenter()
                        overlayState.update { it.copy(showTurnStepsSheet = false) }
                    }
                }
        }
    }

    private fun refreshInstalledNavApps() {
        viewModelScope.launch {
            val apps = runCatching { navigationHandoff.installedApps() }
                .getOrDefault(listOf(NavApp.BUILT_IN))
            overlayState.update { it.copy(installedNavApps = apps) }
        }
    }

    private fun observeMediaArtwork() {
        viewModelScope.launch {
            mediaRepository.state
                .map { it.track?.artworkKey }
                .distinctUntilChanged()
                .collectLatest { key ->
                    if (key == null) {
                        artworkFlow.value = null
                    } else {
                        val loaded = runCatching {
                            mediaArtworkProvider.artwork(key, maxSizePx = ARTWORK_MAX_PX)?.asImageBitmap()
                        }.getOrNull()
                        artworkFlow.value = loaded
                    }
                }
        }
    }

    private fun observeReverseCameraTrigger() {
        viewModelScope.launch {
            cameraRepository.reverseAutoTriggered
                .collect { triggered ->
                    if (triggered) {
                        if (!reverseOverlayActive) {
                            val current = overlayState.value.activeDockOverlay
                            previousOverlayBeforeReverse = if (current == DockDestination.CAMERA) null else current
                            reverseOverlayActive = true
                        }
                        overlayState.update {
                            it.copy(
                                activeDockOverlay = DockDestination.CAMERA,
                                isCustomizingLayout = false,
                                activeProjectionMode = null,
                            )
                        }
                    } else if (reverseOverlayActive) {
                        reverseOverlayActive = false
                        val restore = previousOverlayBeforeReverse
                        previousOverlayBeforeReverse = null
                        overlayState.update { cur ->
                            if (cur.activeDockOverlay == DockDestination.CAMERA) {
                                cur.copy(activeDockOverlay = restore)
                            } else {
                                cur
                            }
                        }
                    }
                }
        }
    }

    private fun observeVehicleInputActions() {
        viewModelScope.launch {
            vehicleInputDispatcher.actions.collect { action ->
                when (action) {
                    VehicleInputAction.MediaPlayPause -> mediaRepository.send(MediaCommand.TogglePlayPause)
                    VehicleInputAction.MediaNext -> mediaRepository.send(MediaCommand.Next)
                    VehicleInputAction.MediaPrevious -> mediaRepository.send(MediaCommand.Previous)
                    VehicleInputAction.Voice -> voiceAssistant.trigger()
                    VehicleInputAction.NavHome -> {
                        val home = uiState.value.homeDestination
                        if (home != null) {
                            launchNavigation(home, appOverride = null)
                        } else {
                            overlayState.update { it.copy(activeDockOverlay = DockDestination.NAVIGATION) }
                        }
                    }
                    VehicleInputAction.Back -> {
                        overlayState.update { cur ->
                            when {
                                cur.activeProjectionMode != null -> cur.copy(activeProjectionMode = null)
                                cur.isCustomizingLayout -> cur.copy(isCustomizingLayout = false)
                                cur.activeDockOverlay != null -> cur.copy(activeDockOverlay = null)
                                else -> cur
                            }
                        }
                    }
                    else -> Unit // Directional focus/rotary handled by Compose FocusManager in DashboardRoute
                }
            }
        }
    }

    fun onResume() {
        mediaRepository.refreshAccess()
        commsRepository.refreshAccess()
        vehicleRepository.onPermissionsChanged()
        cameraRepository.refreshCameras()
        externalWidgetRepository.refreshPlugins()
        refreshInstalledNavApps()
        viewModelScope.launch {
            val devices = runCatching { obdRepository.availableDevices() }.getOrDefault(emptyList())
            overlayState.update { it.copy(availableObdDevices = devices) }
        }
    }

    suspend fun exportProfilesJson(): String = profileRepository.exportJson()

    fun onEvent(event: DashboardEvent) {
        when (event) {
            is DashboardEvent.SelectDock -> handleSelectDock(event.destination)
            DashboardEvent.CloseOverlay -> {
                reverseOverlayActive = false
                previousOverlayBeforeReverse = null
                overlayState.update {
                    it.copy(activeDockOverlay = null, isCustomizingLayout = false)
                }
            }
            DashboardEvent.TriggerVoice -> viewModelScope.launch {
                val triggered = voiceAssistant.trigger()
                if (!triggered) {
                    showBanner(R.string.banner_voice_unavailable)
                }
            }
            is DashboardEvent.SubmitVoiceTranscript -> viewModelScope.launch {
                val transcript = event.transcript.trim()
                if (transcript.isEmpty()) return@launch
                val outcome = voiceAssistant.submitTranscript(transcript)
                if (outcome != null && !outcome.succeeded) {
                    showBanner(outcome.spokenResponse)
                }
            }
            DashboardEvent.StopVoiceListening -> voiceAssistant.stopListening()
            is DashboardEvent.UpdateAiAssistantConfig -> {
                voiceAssistant.updateAiConfig(event.config)
                showBanner(R.string.banner_ai_assistant_saved)
            }
            DashboardEvent.ClearAiConversation -> {
                voiceAssistant.clearConversation()
                showBanner(R.string.banner_ai_history_cleared)
            }
            DashboardEvent.DismissBanner -> overlayState.update { it.copy(bannerMessage = null) }

            DashboardEvent.OpenSearch -> overlayState.update {
                it.copy(activeDockOverlay = DockDestination.NAVIGATION, isCustomizingLayout = false)
            }
            is DashboardEvent.UpdateSearchQuery -> {
                if (!isSearchKeyboardAllowed()) {
                    showBanner(R.string.banner_keyboard_locked)
                    return
                }
                overlayState.update { it.copy(searchQuery = event.query, searchError = null) }
            }
            DashboardEvent.SubmitSearch -> handleSubmitSearch()
            is DashboardEvent.SearchCategory -> {
                overlayState.update {
                    it.copy(
                        activeDockOverlay = DockDestination.NAVIGATION,
                        isCustomizingLayout = false,
                        searchQuery = event.query,
                        searchError = null,
                    )
                }
                handleSubmitSearch(bypassKeyboardLock = true)
            }
            is DashboardEvent.SetLockSearchWhileDriving -> {
                lockSearchWhileDriving = event.locked
                viewModelScope.launch {
                    settingsRepository.updateAppSettings { it.copy(lockSearchWhileDriving = event.locked) }
                }
            }
            is DashboardEvent.NavigateToDestination -> viewModelScope.launch {
                launchNavigation(event.destination, event.appOverride)
            }
            is DashboardEvent.StartSimulatedDrive -> viewModelScope.launch {
                cancelAutoRecenter()
                val result = navigationRepository.startSimulatedDrive(event.destination)
                result.onSuccess {
                    overlayState.update {
                        it.copy(
                            activeDockOverlay = null,
                            droppedPin = null,
                            showTurnStepsSheet = false,
                            mapCameraMode = preferredFollowMode,
                        )
                    }
                    showBanner(R.string.nav_demo_banner_start)
                }.onFailure { err ->
                    val msg = err.message
                    if (msg.isNullOrBlank()) showBanner(R.string.banner_route_failed) else showBanner(msg)
                }
            }
            is DashboardEvent.SelectAlternativeRoute -> viewModelScope.launch {
                val switched = navigationRepository.selectAlternativeRoute(event.index)
                if (switched) {
                    showBanner(R.string.nav_alt_switched_banner)
                }
            }
            DashboardEvent.ToggleTurnSteps -> overlayState.update {
                if (navigationRepository.state.value is NavigationState.Active) {
                    it.copy(showTurnStepsSheet = !it.showTurnStepsSheet, activeDockOverlay = null)
                } else {
                    it.copy(showTurnStepsSheet = false)
                }
            }
            DashboardEvent.StopNavigation -> viewModelScope.launch {
                cancelAutoRecenter()
                navigationRepository.stop()
                overlayState.update {
                    it.copy(
                        mapCameraMode = preferredFollowMode,
                        showTurnStepsSheet = false,
                    )
                }
            }
            is DashboardEvent.SaveDestination -> viewModelScope.launch {
                destinationRepository.save(event.destination)
                showBanner(R.string.banner_saved_destination, event.destination.label)
            }
            is DashboardEvent.RemoveDestination -> viewModelScope.launch {
                destinationRepository.remove(event.destinationId)
            }

            DashboardEvent.MapUserGesture -> {
                overlayState.update {
                    if (it.mapCameraMode == MapCameraMode.FREE) it else it.copy(mapCameraMode = MapCameraMode.FREE)
                }
                if (navigationRepository.state.value is NavigationState.Active) {
                    scheduleAutoRecenter()
                }
            }
            DashboardEvent.MapRecenter -> recenterMap()
            DashboardEvent.MapZoomIn -> {
                val cmd = MapCameraCommand(cameraCommandSeq.incrementAndGet(), MapCameraAction.ZoomIn)
                overlayState.update { it.copy(mapCameraCommand = cmd) }
            }
            DashboardEvent.MapZoomOut -> {
                val cmd = MapCameraCommand(cameraCommandSeq.incrementAndGet(), MapCameraAction.ZoomOut)
                overlayState.update { it.copy(mapCameraCommand = cmd) }
            }
            DashboardEvent.MapToggleOverview -> {
                cancelAutoRecenter()
                overlayState.update { cur ->
                    val next = if (cur.mapCameraMode == MapCameraMode.OVERVIEW) preferredFollowMode else MapCameraMode.OVERVIEW
                    cur.copy(mapCameraMode = next)
                }
            }
            DashboardEvent.MapToggle3D -> {
                cancelAutoRecenter()
                preferredFollowMode = if (preferredFollowMode == MapCameraMode.FOLLOW_3D) {
                    MapCameraMode.FOLLOW_2D
                } else {
                    MapCameraMode.FOLLOW_3D
                }
                overlayState.update { it.copy(mapCameraMode = preferredFollowMode) }
            }
            is DashboardEvent.MapLongPress -> handleMapLongPress(event.point)
            DashboardEvent.ClearDroppedPin -> overlayState.update { it.copy(droppedPin = null) }
            DashboardEvent.ToggleDayNight -> viewModelScope.launch {
                val nextMode = if (uiState.value.isNight) DayNightMode.DAY else DayNightMode.NIGHT
                settingsRepository.updateTheme { it.copy(dayNightMode = nextMode) }
                val curStyle = overlayState.value.mapStyle
                if (curStyle == com.driveos.core.map.settings.MapStylePreset.BRIGHT ||
                    curStyle == com.driveos.core.map.settings.MapStylePreset.DARK
                ) {
                    mapServiceSettings.update { it.copy(mapStyle = com.driveos.core.map.settings.MapStylePreset.AUTO) }
                    overlayState.update { it.copy(mapStyle = com.driveos.core.map.settings.MapStylePreset.AUTO) }
                }
            }
            is DashboardEvent.SetMapStyle -> {
                mapServiceSettings.update { it.copy(mapStyle = event.style) }
                overlayState.update { it.copy(mapStyle = event.style) }
            }
            is DashboardEvent.SetCameraViewPreset -> {
                mapServiceSettings.update { it.copy(cameraViewPreset = event.preset) }
                overlayState.update { it.copy(cameraViewPreset = event.preset) }
            }
            is DashboardEvent.SetMapDetailLevel -> {
                mapServiceSettings.update { it.copy(mapDetailLevel = event.level) }
                overlayState.update { it.copy(mapDetailLevel = event.level) }
            }
            is DashboardEvent.SetShow3dBuildings -> {
                mapServiceSettings.update { it.copy(show3dBuildings = event.show) }
                overlayState.update { it.copy(show3dBuildings = event.show) }
            }
            is DashboardEvent.SetShowNavExtraDetails -> {
                mapServiceSettings.update { it.copy(showNavExtraDetails = event.show) }
                overlayState.update { it.copy(showNavExtraDetails = event.show) }
            }
            is DashboardEvent.SetVoiceMode -> {
                mapServiceSettings.update { it.copy(voiceMode = event.mode) }
                overlayState.update { it.copy(voiceMode = event.mode) }
                if (event.mode == VoiceGuidanceMode.MUTED) {
                    navVoiceController.stop()
                }
            }
            is DashboardEvent.SetVoiceProfile -> {
                mapServiceSettings.update { it.copy(voiceProfile = event.profile) }
                overlayState.update { it.copy(voiceProfile = event.profile) }
                if (overlayState.value.voiceMode != VoiceGuidanceMode.MUTED) {
                    viewModelScope.launch {
                        navVoiceController.previewSample(isTurkish = true)
                    }
                }
            }
            is DashboardEvent.SetVoiceDetailLevel -> {
                mapServiceSettings.update { it.copy(voiceDetailLevel = event.level) }
                overlayState.update { it.copy(voiceDetailLevel = event.level) }
            }
            DashboardEvent.CycleVoiceMode -> {
                val next = when (overlayState.value.voiceMode) {
                    VoiceGuidanceMode.AI_NEURAL -> VoiceGuidanceMode.CHIMES_ONLY
                    VoiceGuidanceMode.NATURAL_TTS -> VoiceGuidanceMode.CHIMES_ONLY
                    VoiceGuidanceMode.CHIMES_ONLY -> VoiceGuidanceMode.MUTED
                    VoiceGuidanceMode.MUTED -> VoiceGuidanceMode.AI_NEURAL
                }
                mapServiceSettings.update { it.copy(voiceMode = next) }
                overlayState.update { it.copy(voiceMode = next) }
                if (next == VoiceGuidanceMode.MUTED) {
                    navVoiceController.stop()
                }
                showBanner(R.string.banner_voice_mode_changed, next)
            }
            DashboardEvent.PreviewNavVoice -> viewModelScope.launch {
                val isTr = Locale.getDefault().language.equals("tr", ignoreCase = true)
                navVoiceController.previewSample(isTr)
            }
            is DashboardEvent.UpdateCustomTts -> {
                val cleanUrl = event.url.trim()
                val cleanKey = event.apiKey.trim()
                val cleanModel = event.model.trim().ifBlank { MapEndpoints.DEFAULT_CUSTOM_TTS_MODEL }
                val cleanVoice = event.voice.trim().ifBlank { MapEndpoints.DEFAULT_CUSTOM_TTS_VOICE }
                mapServiceSettings.update {
                    it.copy(
                        customTtsUrl = cleanUrl,
                        customTtsApiKey = cleanKey,
                        customTtsModel = cleanModel,
                        customTtsVoice = cleanVoice,
                    )
                }
                overlayState.update {
                    it.copy(
                        customTtsUrl = cleanUrl,
                        customTtsApiKey = cleanKey,
                        customTtsModel = cleanModel,
                        customTtsVoice = cleanVoice,
                    )
                }
                showBanner(R.string.banner_ai_voice_saved)
            }
            is DashboardEvent.SetFloatingDockEnabled -> {
                mapServiceSettings.update { it.copy(floatingDockEnabled = event.enabled) }
                overlayState.update { it.copy(floatingDockEnabled = event.enabled) }
            }
            is DashboardEvent.SetSplitScreenExternalNav -> {
                mapServiceSettings.update { it.copy(splitScreenExternalNav = event.enabled) }
                overlayState.update { it.copy(splitScreenExternalNav = event.enabled) }
            }

            is DashboardEvent.SendMediaCommand -> viewModelScope.launch {
                mediaRepository.send(event.command)
            }
            is DashboardEvent.SelectMediaSource -> viewModelScope.launch {
                mediaRepository.selectSource(event.packageName)
            }

            is DashboardEvent.CallContact -> viewModelScope.launch {
                commsRepository.call(event.contact)
            }
            is DashboardEvent.AddFavoriteContact -> {
                if (!requireSettingsUnlocked()) return
                val name = event.name.trim()
                val phone = event.phoneNumber.trim()
                if (name.isEmpty() || phone.isEmpty()) return
                viewModelScope.launch {
                    commsRepository.addFavorite(
                        FavoriteContact(
                            id = UUID.randomUUID().toString(),
                            name = name,
                            phoneNumber = phone,
                        ),
                    )
                }
            }
            is DashboardEvent.RemoveFavoriteContact -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch {
                    commsRepository.removeFavorite(event.contactId)
                }
            }
            is DashboardEvent.DismissMessage -> viewModelScope.launch {
                commsRepository.dismiss(event.key)
            }
            is DashboardEvent.ReplyMessage -> {
                if (!drivingStateRepository.uxRestrictions.value.keyboardAllowed) {
                    showBanner(R.string.banner_replies_locked)
                    return
                }
                viewModelScope.launch {
                    val sent = commsRepository.reply(event.key, event.text)
                    if (!sent) showBanner(R.string.banner_quick_reply_unsupported)
                }
            }
            is DashboardEvent.UpdateNotificationFilterPolicy -> {
                if (!requireSettingsUnlocked()) return
                notificationPriorityFilter.updatePolicy(event.transform)
            }

            DashboardEvent.RefreshObdDevices -> viewModelScope.launch {
                val devices = runCatching { obdRepository.availableDevices() }.getOrDefault(emptyList())
                overlayState.update { it.copy(availableObdDevices = devices) }
            }
            is DashboardEvent.ConnectObd -> viewModelScope.launch {
                val result = obdRepository.connect(event.device)
                result.onFailure { err ->
                    val msg = err.message
                    if (msg.isNullOrBlank()) showBanner(R.string.banner_obd_failed) else showBanner(msg)
                }
            }
            DashboardEvent.DisconnectObd -> viewModelScope.launch {
                obdRepository.disconnect()
            }

            is DashboardEvent.SelectCameraFeed -> cameraRepository.selectFeed(event.feedId)
            is DashboardEvent.AddRtspCamera -> {
                if (!requireSettingsUnlocked()) return
                val result = cameraRepository.addOrUpdateRtspFeed(
                    label = event.label.trim(),
                    rtspUrl = event.rtspUrl.trim(),
                    isReverseCamera = event.isReverseCamera,
                )
                result.onSuccess { feed ->
                    cameraRepository.selectFeed(feed.id)
                    showBanner(R.string.banner_camera_added, feed.label)
                }.onFailure { err ->
                    val msg = err.message
                    if (msg.isNullOrBlank()) showBanner(R.string.banner_rtsp_invalid) else showBanner(msg)
                }
            }
            is DashboardEvent.RemoveRtspCamera -> {
                if (!requireSettingsUnlocked()) return
                cameraRepository.removeRtspFeed(event.feedId)
            }
            DashboardEvent.ToggleCameraGuidelines -> cameraRepository.toggleGuidelines()
            DashboardEvent.RefreshCameras -> cameraRepository.refreshCameras()
            is DashboardEvent.ReportCameraStreamState -> cameraRepository.reportStreamState(event.state)

            is DashboardEvent.OpenProjection -> overlayState.update {
                it.copy(
                    activeProjectionMode = event.mode,
                    activeDockOverlay = null,
                    isCustomizingLayout = false,
                )
            }
            DashboardEvent.CloseProjection -> overlayState.update {
                it.copy(activeProjectionMode = null)
            }

            DashboardEvent.RefreshExternalWidgets -> externalWidgetRepository.refreshPlugins()
            is DashboardEvent.RegisterAppWidget -> {
                if (!requireSettingsUnlocked()) return
                externalWidgetRepository.registerAppWidget(event.widget)
            }
            is DashboardEvent.RemoveAppWidget -> {
                if (!requireSettingsUnlocked()) return
                externalWidgetRepository.removeAppWidget(event.appWidgetId)
            }

            is DashboardEvent.UpdateTheme -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch { settingsRepository.updateTheme(event.transform) }
            }
            is DashboardEvent.UpdateSpeedAlert -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch { settingsRepository.updateSpeedAlert(event.transform) }
            }
            is DashboardEvent.UpdateUnits -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch { settingsRepository.updateUnits(event.transform) }
            }
            is DashboardEvent.SetPreferredNavApp -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch { settingsRepository.setPreferredNavApp(event.app) }
            }
            is DashboardEvent.UpdateAppSettings -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch { settingsRepository.updateAppSettings(event.transform) }
            }
            is DashboardEvent.CreateProfile -> {
                if (!requireSettingsUnlocked()) return
                val name = event.name.trim()
                if (name.isEmpty()) return
                viewModelScope.launch {
                    val created = profileRepository.create(name, event.vehicleName.trim())
                    profileRepository.setActive(created.id)
                    showBanner(R.string.banner_profile_switched, created.name)
                }
            }
            is DashboardEvent.SelectProfile -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch { profileRepository.setActive(event.profileId) }
            }
            is DashboardEvent.DeleteProfile -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch {
                    profileRepository.delete(event.profileId)
                        .onFailure { err ->
                            val msg = err.message
                            if (msg.isNullOrBlank()) showBanner(R.string.banner_cannot_delete_last_profile) else showBanner(msg)
                        }
                }
            }
            is DashboardEvent.ImportProfiles -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch {
                    profileRepository.importJson(event.json, event.mode)
                        .onSuccess { summary ->
                            showBanner(
                                R.string.banner_profiles_imported,
                                summary.profilesImported,
                                summary.destinationsImported,
                            )
                        }
                        .onFailure { err ->
                            val msg = err.message
                            if (msg.isNullOrBlank()) showBanner(R.string.banner_import_failed) else showBanner(msg)
                        }
                }
            }
            is DashboardEvent.ReportBackupMessage -> showBanner(event.message)

            is DashboardEvent.OpenCustomization -> {
                if (!requireSettingsUnlocked()) return
                overlayState.update {
                    it.copy(
                        isCustomizingLayout = true,
                        customizingMode = event.mode,
                        activeDockOverlay = null,
                    )
                }
            }
            DashboardEvent.CloseCustomization -> overlayState.update {
                it.copy(isCustomizingLayout = false)
            }
            is DashboardEvent.SelectCustomizationMode -> overlayState.update {
                it.copy(customizingMode = event.mode)
            }
            is DashboardEvent.MoveWidget -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch {
                    val current = uiState.value.arrangementFor(event.mode)
                    settingsRepository.updateArrangement(current.move(event.fromIndex, event.toIndex))
                }
            }
            is DashboardEvent.ToggleWidgetVisibility -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch {
                    val current = uiState.value.arrangementFor(event.mode)
                    val next = if (event.visible) current.show(event.widget) else current.hide(event.widget)
                    settingsRepository.updateArrangement(next)
                }
            }
            is DashboardEvent.ResetArrangement -> {
                if (!requireSettingsUnlocked()) return
                viewModelScope.launch { settingsRepository.resetArrangement(event.mode) }
            }
        }
    }

    private fun handleSelectDock(destination: DockDestination) {
        val current = overlayState.value.activeDockOverlay
        val next = if (current == destination) null else destination
        if (next != DockDestination.CAMERA) {
            reverseOverlayActive = false
            previousOverlayBeforeReverse = null
        }
        overlayState.update {
            it.copy(
                activeDockOverlay = next,
                isCustomizingLayout = false,
                activeProjectionMode = null,
            )
        }
        viewModelScope.launch {
            settingsRepository.updateAppSettings { it.copy(lastDockDestination = destination) }
            if (next == DockDestination.VEHICLE) {
                val devices = runCatching { obdRepository.availableDevices() }.getOrDefault(emptyList())
                overlayState.update { it.copy(availableObdDevices = devices) }
            } else if (next == DockDestination.CAMERA) {
                cameraRepository.refreshCameras()
            } else if (next == DockDestination.SETTINGS) {
                externalWidgetRepository.refreshPlugins()
            }
        }
    }

    private fun isSearchKeyboardAllowed(): Boolean =
        !lockSearchWhileDriving || drivingStateRepository.uxRestrictions.value.keyboardAllowed

    private fun handleSubmitSearch(bypassKeyboardLock: Boolean = false) {
        if (!bypassKeyboardLock && !isSearchKeyboardAllowed()) {
            showBanner(R.string.banner_search_keyboard_locked)
            return
        }
        val query = overlayState.value.searchQuery.trim()
        if (query.isEmpty()) return
        overlayState.update { it.copy(isSearching = true, searchError = null) }
        viewModelScope.launch {
            val near = vehicleRepository.vehicleState.value.location
            val result = navigationRepository.search(query, near)
            result.onSuccess { hits ->
                overlayState.update {
                    it.copy(
                        isSearching = false,
                        searchResults = hits,
                        searchError = if (hits.isEmpty()) UiText.Resource(R.string.banner_no_places_found) else null,
                    )
                }
            }.onFailure { err ->
                overlayState.update {
                    it.copy(
                        isSearching = false,
                        searchError = err.message?.takeIf { m -> m.isNotBlank() }?.let { m -> UiText.Dynamic(m) }
                            ?: UiText.Resource(R.string.banner_search_unavailable),
                    )
                }
            }
        }
    }

    private fun handleMapLongPress(point: GeoPoint) {
        val cmd = MapCameraCommand(cameraCommandSeq.incrementAndGet(), MapCameraAction.FocusPoint(point, zoom = 15.5))
        overlayState.update {
            it.copy(
                mapCameraMode = MapCameraMode.FREE,
                mapCameraCommand = cmd,
                droppedPin = DroppedPinState(point = point, isResolving = true),
                activeDockOverlay = null,
            )
        }
        viewModelScope.launch {
            val geo = navigationRepository.reverseGeocode(point).getOrNull()
            overlayState.update { cur ->
                val active = cur.droppedPin ?: return@update cur
                if (active.point != point) return@update cur
                cur.copy(
                    droppedPin = active.copy(
                        label = geo?.label,
                        address = geo?.address,
                        isResolving = false,
                    ),
                )
            }
        }
    }

    private fun recenterMap() {
        cancelAutoRecenter()
        val cmd = MapCameraCommand(cameraCommandSeq.incrementAndGet(), MapCameraAction.Recenter)
        overlayState.update {
            it.copy(
                mapCameraMode = preferredFollowMode,
                mapCameraCommand = cmd,
                autoRecenterCountdownSec = null,
            )
        }
    }

    private fun scheduleAutoRecenter() {
        autoRecenterJob?.cancel()
        autoRecenterJob = viewModelScope.launch {
            for (sec in AUTO_RECENTER_SECONDS downTo 1) {
                overlayState.update { it.copy(autoRecenterCountdownSec = sec) }
                delay(1_000L)
            }
            if (overlayState.value.mapCameraMode == MapCameraMode.FREE &&
                navigationRepository.state.value is NavigationState.Active
            ) {
                recenterMap()
            } else {
                overlayState.update { it.copy(autoRecenterCountdownSec = null) }
            }
        }
    }

    private fun cancelAutoRecenter() {
        autoRecenterJob?.cancel()
        autoRecenterJob = null
        if (overlayState.value.autoRecenterCountdownSec != null) {
            overlayState.update { it.copy(autoRecenterCountdownSec = null) }
        }
    }

    private suspend fun launchNavigation(destination: Destination, appOverride: NavApp?) {
        val targetApp = appOverride ?: uiState.value.preferredNavApp
        if (targetApp == NavApp.BUILT_IN) {
            cancelAutoRecenter()
            val result = navigationRepository.startRoute(destination)
            result.onSuccess {
                overlayState.update {
                    it.copy(
                        activeDockOverlay = null,
                        droppedPin = null,
                        showTurnStepsSheet = false,
                        mapCameraMode = preferredFollowMode,
                    )
                }
            }.onFailure { err ->
                val msg = err.message
                if (msg.isNullOrBlank()) showBanner(R.string.banner_route_failed) else showBanner(msg)
            }
        } else {
            when (val handoff = navigationHandoff.launch(destination, targetApp)) {
                is HandoffResult.Launched -> {
                    destinationRepository.recordRecent(destination)
                    overlayState.update { it.copy(activeDockOverlay = null, droppedPin = null) }
                }
                is HandoffResult.AppNotInstalled -> showBanner(R.string.banner_nav_app_not_installed, targetApp)
                is HandoffResult.Failed -> showBanner(handoff.message)
            }
        }
    }

    private fun requireSettingsUnlocked(): Boolean {
        if (!drivingStateRepository.uxRestrictions.value.settingsEditingAllowed) {
            showBanner(R.string.banner_settings_locked)
            return false
        }
        return true
    }

    private fun showBanner(message: String) {
        overlayState.update { it.copy(bannerMessage = UiText.Dynamic(message)) }
    }

    private fun showBanner(@StringRes resId: Int, vararg args: Any) {
        overlayState.update { it.copy(bannerMessage = UiText.Resource(resId, args.toList())) }
    }

    companion object {
        private const val ARTWORK_MAX_PX = 256
        private const val AUTO_RECENTER_SECONDS = 8
    }
}

private data class VehicleBundle(
    val vehicle: com.driveos.core.model.VehicleState,
    val locationAvailability: com.driveos.core.model.LocationAvailability,
    val speedLimit: com.driveos.core.model.SpeedLimit?,
    val overspeedAlert: com.driveos.core.model.OverspeedAlert,
    val obdConnection: com.driveos.core.model.ObdConnectionState,
    val latestObdReading: ObdReading?,
)

private data class NavigationBundle(
    val navigation: com.driveos.core.model.NavigationState,
    val quickEtas: List<com.driveos.core.model.QuickDestinationEta>,
    val home: Destination?,
    val work: Destination?,
    val favorites: List<Destination>,
    val recents: List<Destination>,
)

private data class MediaBundle(
    val state: com.driveos.core.model.MediaState,
    val access: com.driveos.core.model.MediaAccessState,
    val sources: List<com.driveos.core.model.MediaSourceInfo>,
    val artwork: ImageBitmap?,
)

private data class CommsBundle(
    val favorites: List<FavoriteContact>,
    val messages: List<com.driveos.core.model.MessageNotification>,
    val prioritizedMessages: List<com.driveos.core.model.PrioritizedNotification>,
    val callState: com.driveos.core.model.CallState,
    val access: com.driveos.core.model.CommsAccess,
    val filterPolicy: NotificationFilterPolicy,
)

private data class CameraBundle(
    val feeds: List<CameraFeedConfig>,
    val activeFeed: CameraFeedConfig?,
    val feedState: CameraFeedState,
    val reverseAutoTriggered: Boolean,
)

private data class WidgetsBundle(
    val pluginCards: List<ExternalWidgetCard>,
    val hostedAppWidgets: List<HostedAppWidget>,
)

private data class ProfileSettingsBundle(
    val theme: com.driveos.core.model.ThemeSettings,
    val arrangements: Map<com.driveos.core.model.LayoutMode, com.driveos.core.model.WidgetArrangement>,
    val speedAlert: com.driveos.core.model.SpeedAlertSettings,
    val units: com.driveos.core.model.UnitSettings,
    val preferredNavApp: NavApp,
)

private data class SettingsBundle(
    val appSettings: com.driveos.core.model.AppSettings,
    val activeProfile: com.driveos.core.model.DriverProfile,
    val profiles: List<com.driveos.core.model.DriverProfile>,
    val profileSettings: ProfileSettingsBundle,
)

private data class VoiceBundle(
    val state: com.driveos.core.model.VoiceAssistantState,
    val partialTranscript: String,
    val audioLevel: Float,
    val aiConfig: AiAssistantConfig,
)

private data class SystemBundle(
    val thermal: com.driveos.core.model.ThermalSnapshot,
    val policy: com.driveos.core.model.PerformancePolicy,
    val ambient: com.driveos.core.model.AmbientState,
    val drivingState: com.driveos.core.model.DrivingState,
    val uxRestrictions: com.driveos.core.model.UxRestrictions,
    val voice: VoiceBundle,
    val nowEpochMs: Long,
    val elapsedRealtimeMs: Long,
    val overlay: DashboardOverlayState,
    val camera: CameraBundle,
    val widgets: WidgetsBundle,
)
