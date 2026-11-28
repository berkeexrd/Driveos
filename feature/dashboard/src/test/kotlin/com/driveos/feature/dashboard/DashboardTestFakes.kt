package com.driveos.feature.dashboard

import android.graphics.Bitmap
import com.driveos.core.model.AmbientRepository
import com.driveos.core.model.AmbientSource
import com.driveos.core.model.AmbientState
import com.driveos.core.model.AppSettings
import com.driveos.core.model.CallResult
import com.driveos.core.model.CallState
import com.driveos.core.model.CommsAccess
import com.driveos.core.model.CommsRepository
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.DeviceCapabilities
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriverProfile
import com.driveos.core.model.DrivingState
import com.driveos.core.model.DrivingStateRepository
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.GeocodeResult
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.HandoffResult
import com.driveos.core.model.ImportMode
import com.driveos.core.model.ImportSummary
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.LocationAvailability
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.MediaAccessState
import com.driveos.core.model.MediaArtworkProvider
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.MediaSourceInfo
import com.driveos.core.model.MediaState
import com.driveos.core.model.MessageNotification
import com.driveos.core.model.NavApp
import com.driveos.core.model.NavigationHandoff
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.ObdDevice
import com.driveos.core.model.ObdReading
import com.driveos.core.model.ObdRepository
import com.driveos.core.model.OverspeedAlert
import com.driveos.core.model.OverspeedMonitor
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.ProfileBackup
import com.driveos.core.model.ProfileBackupCodec
import com.driveos.core.model.ProfileRepository
import com.driveos.core.model.QuickDestinationEta
import com.driveos.core.model.Route
import com.driveos.core.model.SettingsRepository
import com.driveos.core.model.SpeedAlertSettings
import com.driveos.core.model.SpeedLimit
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.TemperatureSource
import com.driveos.core.model.ThemeSettings
import com.driveos.core.model.ThermalSnapshot
import com.driveos.core.model.UnitSettings
import com.driveos.core.model.UxRestrictions
import com.driveos.core.model.VehicleInputAction
import com.driveos.core.model.VehicleInputDispatcher
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VehicleState
import com.driveos.core.model.VoiceAssistant
import com.driveos.core.model.VoiceAssistantState
import com.driveos.core.model.WidgetArrangement
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

internal class FakeDriveClock(var nowMs: Long = 1_700_000_000_000L, var elapsedMs: Long = 50_000L) : DriveClock {
    override fun nowEpochMs(): Long = nowMs
    override fun elapsedRealtimeMs(): Long = elapsedMs
}

internal class FakeVehicleRepository : VehicleRepository {
    override val vehicleState = MutableStateFlow(VehicleState.Unknown)
    override val locationAvailability = MutableStateFlow(LocationAvailability.AVAILABLE)
    var permissionsRefreshCount = 0
    override fun onPermissionsChanged() { permissionsRefreshCount++ }
}

internal class FakeSpeedLimitRepository : SpeedLimitRepository {
    override val speedLimit = MutableStateFlow<SpeedLimit?>(null)
}

internal class FakeOverspeedMonitor : OverspeedMonitor {
    override val alert = MutableStateFlow(OverspeedAlert.None)
}

internal class FakeObdRepository : ObdRepository {
    override val connectionState = MutableStateFlow<ObdConnectionState>(ObdConnectionState.Disconnected)
    val readingsFlow = MutableSharedFlow<ObdReading>(replay = 1)
    override val readings: Flow<ObdReading> = readingsFlow
    var devices: List<ObdDevice> = emptyList()
    var lastConnected: ObdDevice? = null

    override suspend fun availableDevices(): List<ObdDevice> = devices
    override suspend fun connect(device: ObdDevice): Result<Unit> {
        lastConnected = device
        connectionState.value = ObdConnectionState.Connected(device, "ISO 15765-4")
        return Result.success(Unit)
    }
    override suspend fun disconnect() {
        connectionState.value = ObdConnectionState.Disconnected
    }
}

internal class FakeNavVoiceController : com.driveos.core.map.voice.NavVoiceController {
    val announced = mutableListOf<com.driveos.core.map.voice.NavigationAnnouncement>()
    var previewCount = 0
    var stopCount = 0

    override suspend fun announce(announcement: com.driveos.core.map.voice.NavigationAnnouncement) {
        announced += announcement
    }

    override suspend fun previewSample(isTurkish: Boolean) {
        previewCount++
    }

    override fun stop() {
        stopCount++
    }
}

internal class FakeNavigationRepository : NavigationRepository {
    override val state = MutableStateFlow<NavigationState>(NavigationState.Idle)
    override val quickDestinationEtas = MutableStateFlow<List<QuickDestinationEta>>(emptyList())
    var searchResults: List<GeocodeResult> = emptyList()
    var lastSearchQuery: String? = null
    var lastSelectedAltIndex: Int? = null
    var simulatedStartCount: Int = 0

    override suspend fun search(query: String, near: GeoPoint?, limit: Int): Result<List<GeocodeResult>> {
        lastSearchQuery = query
        return Result.success(searchResults.take(limit))
    }

    override suspend fun reverseGeocode(point: GeoPoint): Result<GeocodeResult?> = Result.success(null)

    override suspend fun startRoute(destination: Destination): Result<Route> {
        val route = Route(
            geometry = listOf(GeoPoint(41.0, 29.0), destination.point),
            distanceMeters = 8400.0,
            durationSec = 840.0,
            maneuvers = listOf(Maneuver(ManeuverType.RIGHT, 350.0, "Barbaros Blv")),
        )
        val altRoute = Route(
            geometry = listOf(GeoPoint(41.0, 29.0), GeoPoint(41.005, 29.005), destination.point),
            distanceMeters = 9100.0,
            durationSec = 960.0,
            maneuvers = listOf(Maneuver(ManeuverType.LEFT, 500.0, "Sahil Yolu")),
        )
        state.value = NavigationState.Active(
            destination = destination,
            route = route,
            nextManeuver = route.maneuvers.first(),
            distanceToNextManeuverMeters = 350.0,
            remainingMeters = 8400.0,
            etaSeconds = 840L,
            arrivalEpochMs = 1_700_000_840_000L,
            alternativeRoutes = listOf(altRoute),
        )
        return Result.success(route)
    }

    override suspend fun startSimulatedDrive(destination: Destination): Result<Route> {
        simulatedStartCount++
        val route = startRoute(destination).getOrThrow()
        val cur = state.value as NavigationState.Active
        state.value = cur.copy(isSimulated = true, simulatedSpeedKph = 58f)
        return Result.success(route)
    }

    override suspend fun selectAlternativeRoute(index: Int): Boolean {
        val cur = state.value as? NavigationState.Active ?: return false
        val chosen = cur.alternativeRoutes.getOrNull(index) ?: return false
        lastSelectedAltIndex = index
        state.value = cur.copy(
            route = chosen,
            nextManeuver = chosen.maneuvers.firstOrNull(),
            alternativeRoutes = listOf(cur.route),
        )
        return true
    }

    override suspend fun stop() {
        state.value = NavigationState.Idle
    }
}

internal class FakeNavigationHandoff : NavigationHandoff {
    var apps: List<NavApp> = listOf(NavApp.BUILT_IN, NavApp.GOOGLE_MAPS, NavApp.WAZE)
    var lastLaunched: Pair<Destination, NavApp>? = null
    override suspend fun installedApps(): List<NavApp> = apps
    override suspend fun launch(destination: Destination, app: NavApp): HandoffResult {
        lastLaunched = destination to app
        return HandoffResult.Launched(app)
    }
}

internal class FakeMediaRepository : MediaRepository {
    override val state = MutableStateFlow(MediaState.Empty)
    override val accessState = MutableStateFlow(MediaAccessState.GRANTED)
    override val sources = MutableStateFlow<List<MediaSourceInfo>>(emptyList())
    val sentCommands = mutableListOf<MediaCommand>()
    var selectedSourcePkg: String? = null
    var refreshCount = 0

    override suspend fun send(command: MediaCommand): Boolean {
        sentCommands += command
        return true
    }

    override suspend fun selectSource(packageName: String) {
        selectedSourcePkg = packageName
    }

    override fun refreshAccess() { refreshCount++ }
}

internal class FakeMediaArtworkProvider : MediaArtworkProvider {
    override suspend fun artwork(artworkKey: String, maxSizePx: Int): Bitmap? = null
}

internal class FakeCommsRepository : CommsRepository {
    override val favorites = MutableStateFlow<List<FavoriteContact>>(emptyList())
    override val messages = MutableStateFlow<List<MessageNotification>>(emptyList())
    override val callState = MutableStateFlow<CallState>(CallState.Idle)
    override val access = MutableStateFlow(CommsAccess(true, true, true, true))
    val calledContacts = mutableListOf<FavoriteContact>()
    val dismissedKeys = mutableListOf<String>()
    val replies = mutableListOf<Pair<String, String>>()

    override suspend fun call(contact: FavoriteContact): CallResult {
        calledContacts += contact
        return CallResult.STARTED
    }

    override suspend fun addFavorite(contact: FavoriteContact) {
        favorites.value = favorites.value + contact
    }

    override suspend fun removeFavorite(contactId: String) {
        favorites.value = favorites.value.filterNot { it.id == contactId }
    }

    override suspend fun dismiss(key: String) {
        dismissedKeys += key
        messages.value = messages.value.filterNot { it.key == key }
    }

    override suspend fun reply(key: String, text: String): Boolean {
        replies += key to text
        return true
    }

    override fun refreshAccess() {}
}

internal class FakeDestinationRepository : DestinationRepository {
    override val home = MutableStateFlow<Destination?>(null)
    override val work = MutableStateFlow<Destination?>(null)
    override val favorites = MutableStateFlow<List<Destination>>(emptyList())
    override val recents = MutableStateFlow<List<Destination>>(emptyList())

    override suspend fun save(destination: Destination) {
        when (destination.kind) {
            DestinationKind.HOME -> home.value = destination
            DestinationKind.WORK -> work.value = destination
            DestinationKind.FAVORITE -> favorites.value = favorites.value + destination
            else -> recents.value = listOf(destination) + recents.value
        }
    }

    override suspend fun recordRecent(destination: Destination) {
        recents.value = listOf(destination.copy(kind = DestinationKind.RECENT)) + recents.value
    }

    override suspend fun remove(destinationId: String) {
        if (home.value?.id == destinationId) home.value = null
        if (work.value?.id == destinationId) work.value = null
        favorites.value = favorites.value.filterNot { it.id == destinationId }
        recents.value = recents.value.filterNot { it.id == destinationId }
    }

    override suspend fun all(): List<Destination> = listOfNotNull(home.value, work.value) + favorites.value + recents.value

    override suspend fun replaceAll(destinations: List<Destination>, merge: Boolean) {
        if (!merge) {
            home.value = null; work.value = null; favorites.value = emptyList(); recents.value = emptyList()
        }
        destinations.forEach { save(it) }
    }
}

internal class FakeProfileAndSettingsRepository : ProfileRepository, SettingsRepository {
    private val defaultProfile = DriverProfile.default()
    private val profilesFlow = MutableStateFlow(listOf(defaultProfile))
    override val profiles: Flow<List<DriverProfile>> = profilesFlow
    override val activeProfile = MutableStateFlow(defaultProfile)
    override val appSettings = MutableStateFlow(AppSettings())

    override val theme: Flow<ThemeSettings> = activeProfile.map { it.theme.normalized() }
    override val arrangements: Flow<Map<LayoutMode, WidgetArrangement>> =
        activeProfile.map { p -> LayoutMode.entries.associateWith { p.arrangementFor(it) } }
    override val speedAlertSettings: Flow<SpeedAlertSettings> = activeProfile.map { it.speedAlert }
    override val units: Flow<UnitSettings> = activeProfile.map { it.units }
    override val preferredNavApp: Flow<NavApp> = activeProfile.map { it.preferredNavApp }
    override fun arrangement(mode: LayoutMode): Flow<WidgetArrangement> = activeProfile.map { it.arrangementFor(mode) }

    override suspend fun create(name: String, vehicleName: String): DriverProfile {
        val created = DriverProfile(id = "p-${profilesFlow.value.size + 1}", name = name, vehicleName = vehicleName)
        profilesFlow.value = profilesFlow.value + created
        return created
    }

    override suspend fun update(profile: DriverProfile) {
        val norm = profile.normalized()
        profilesFlow.value = profilesFlow.value.map { if (it.id == norm.id) norm else it }
        if (activeProfile.value.id == norm.id) activeProfile.value = norm
    }

    override suspend fun delete(profileId: String): Result<Unit> {
        if (profilesFlow.value.size <= 1) return Result.failure(IllegalStateException("Last profile"))
        profilesFlow.value = profilesFlow.value.filterNot { it.id == profileId }
        if (activeProfile.value.id == profileId) activeProfile.value = profilesFlow.value.first()
        return Result.success(Unit)
    }

    override suspend fun setActive(profileId: String) {
        profilesFlow.value.firstOrNull { it.id == profileId }?.let { activeProfile.value = it }
    }

    override suspend fun exportJson(): String = ProfileBackupCodec.encode(
        ProfileBackup(
            exportedAtEpochMs = 1L,
            appVersion = "1.0.0",
            activeProfileId = activeProfile.value.id,
            profiles = profilesFlow.value,
        ),
    )

    override suspend fun importJson(json: String, mode: ImportMode): Result<ImportSummary> {
        val decoded = ProfileBackupCodec.decode(json).getOrElse { return Result.failure(it) }
        profilesFlow.value = if (mode == ImportMode.REPLACE) decoded.profiles else (profilesFlow.value + decoded.profiles).distinctBy { it.id }
        return Result.success(ImportSummary(decoded.profiles.size, decoded.destinations.size, decoded.activeProfileId))
    }

    override suspend fun updateTheme(transform: (ThemeSettings) -> ThemeSettings) {
        update(activeProfile.value.copy(theme = transform(activeProfile.value.theme)))
    }

    override suspend fun updateArrangement(arrangement: WidgetArrangement) {
        val norm = arrangement.normalized()
        update(activeProfile.value.copy(arrangements = activeProfile.value.arrangements + (norm.mode to norm)))
    }

    override suspend fun resetArrangement(mode: LayoutMode) {
        update(activeProfile.value.copy(arrangements = activeProfile.value.arrangements - mode))
    }

    override suspend fun updateSpeedAlert(transform: (SpeedAlertSettings) -> SpeedAlertSettings) {
        update(activeProfile.value.copy(speedAlert = transform(activeProfile.value.speedAlert)))
    }

    override suspend fun updateUnits(transform: (UnitSettings) -> UnitSettings) {
        update(activeProfile.value.copy(units = transform(activeProfile.value.units)))
    }

    override suspend fun setPreferredNavApp(app: NavApp) {
        update(activeProfile.value.copy(preferredNavApp = app))
    }

    override suspend fun updateAppSettings(transform: (AppSettings) -> AppSettings) {
        appSettings.value = transform(appSettings.value)
    }
}

internal class FakePerformanceMonitor : PerformanceMonitor {
    override val deviceCapabilities = DeviceCapabilities(false, 8192, 0x00030002, 34, true, 8, 60f)
    override val thermal = MutableStateFlow(ThermalSnapshot.Nominal)
    override val policy = MutableStateFlow(PerformancePolicy.Full)
}

internal class FakeAmbientRepository : AmbientRepository {
    override val state = MutableStateFlow(
        AmbientState(21f, TemperatureSource.WEATHER_SERVICE, isNight = true, null, null, null, AmbientSource.SOLAR_CALCULATION),
    )
}

internal class FakeDrivingStateRepository : DrivingStateRepository {
    override val drivingState = MutableStateFlow(DrivingState.PARKED)
    override val uxRestrictions = MutableStateFlow(UxRestrictions.Unrestricted)

    fun setState(state: DrivingState) {
        drivingState.value = state
        uxRestrictions.value = UxRestrictions.forState(state)
    }
}

internal class FakeVoiceAssistant : VoiceAssistant {
    override val state = MutableStateFlow<VoiceAssistantState>(VoiceAssistantState.Idle)
    var triggerCount = 0
    var stopCount = 0
    val submittedTranscripts = mutableListOf<String>()

    override suspend fun trigger(): Boolean {
        triggerCount++
        state.value = VoiceAssistantState.Listening
        return true
    }

    override suspend fun submitTranscript(transcript: String): com.driveos.core.model.VoiceCommandOutcome {
        submittedTranscripts += transcript
        val cmd = when {
            transcript.contains("home", ignoreCase = true) -> com.driveos.core.model.VoiceCommand.NavigateHome
            transcript.contains("play", ignoreCase = true) -> com.driveos.core.model.VoiceCommand.MediaPlay
            else -> com.driveos.core.model.VoiceCommand.Unknown(transcript)
        }
        val outcome = com.driveos.core.model.VoiceCommandOutcome(
            command = cmd,
            spokenResponse = "Executed: $transcript",
            succeeded = cmd !is com.driveos.core.model.VoiceCommand.Unknown,
        )
        state.value = VoiceAssistantState.Executed(outcome)
        return outcome
    }

    override fun stopListening() {
        stopCount++
        state.value = VoiceAssistantState.Idle
    }
}

internal class FakeVehicleInputDispatcher : VehicleInputDispatcher {
    private val _actions = MutableSharedFlow<VehicleInputAction>(extraBufferCapacity = 16)
    override val actions: SharedFlow<VehicleInputAction> = _actions
    override fun dispatch(action: VehicleInputAction): Boolean = _actions.tryEmit(action)
}

internal class FakeCameraRepository : com.driveos.core.model.CameraRepository {
    override val availableFeeds = MutableStateFlow<List<com.driveos.core.model.CameraFeedConfig>>(emptyList())
    override val activeFeed = MutableStateFlow<com.driveos.core.model.CameraFeedConfig?>(null)
    override val feedState = MutableStateFlow<com.driveos.core.model.CameraFeedState>(com.driveos.core.model.CameraFeedState.Idle)
    override val reverseAutoTriggered = MutableStateFlow(false)

    var refreshCount = 0

    override fun selectFeed(feedId: String?) {
        activeFeed.value = if (feedId == null) null else availableFeeds.value.firstOrNull { it.id == feedId }
    }

    override fun addOrUpdateRtspFeed(
        label: String,
        rtspUrl: String,
        isReverseCamera: Boolean,
    ): Result<com.driveos.core.model.CameraFeedConfig> {
        if (!rtspUrl.startsWith("rtsp://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("URL must start with rtsp://"))
        }
        val feed = com.driveos.core.model.CameraFeedConfig(
            id = "rtsp_${availableFeeds.value.size + 1}",
            label = label,
            type = com.driveos.core.model.CameraFeedType.IP_RTSP,
            rtspUrl = rtspUrl,
            isReverseCamera = isReverseCamera,
            showGuidelines = isReverseCamera,
        )
        availableFeeds.value = availableFeeds.value + feed
        return Result.success(feed)
    }

    override fun removeRtspFeed(feedId: String) {
        availableFeeds.value = availableFeeds.value.filterNot { it.id == feedId }
        if (activeFeed.value?.id == feedId) activeFeed.value = availableFeeds.value.firstOrNull()
    }

    override fun toggleGuidelines() {
        val current = activeFeed.value ?: return
        val toggled = current.copy(showGuidelines = !current.showGuidelines)
        activeFeed.value = toggled
        availableFeeds.value = availableFeeds.value.map { if (it.id == toggled.id) toggled else it }
    }

    override fun refreshCameras() {
        refreshCount++
    }

    override fun reportStreamState(state: com.driveos.core.model.CameraFeedState) {
        feedState.value = state
    }
}

internal class FakeNotificationPriorityFilter : com.driveos.core.model.NotificationPriorityFilter {
    override val policy = MutableStateFlow(com.driveos.core.model.NotificationFilterPolicy())

    override fun updatePolicy(
        transform: (com.driveos.core.model.NotificationFilterPolicy) -> com.driveos.core.model.NotificationFilterPolicy,
    ) {
        policy.value = transform(policy.value)
    }

    override fun evaluate(
        notification: MessageNotification,
        favoriteNames: Set<String>,
        drivingState: DrivingState,
    ): com.driveos.core.model.PrioritizedNotification {
        val p = policy.value
        val isFav = favoriteNames.any { it.equals(notification.sender, ignoreCase = true) }
        val isMoving = drivingState != DrivingState.PARKED
        val priority = when {
            notification.appPackage in p.mutedPackages -> com.driveos.core.model.NotificationPriority.MUTED
            isFav && p.alwaysAllowFavorites -> com.driveos.core.model.NotificationPriority.HIGH
            else -> com.driveos.core.model.NotificationPriority.NORMAL
        }
        val suppressed = priority == com.driveos.core.model.NotificationPriority.MUTED ||
            (isMoving && p.quietWhileMoving && priority == com.driveos.core.model.NotificationPriority.NORMAL)
        return com.driveos.core.model.PrioritizedNotification(
            notification = notification,
            priority = priority,
            suppressed = suppressed,
            reason = if (suppressed) "Quiet while moving" else "",
        )
    }

    override fun rank(
        notifications: List<MessageNotification>,
        favoriteNames: Set<String>,
        drivingState: DrivingState,
    ): List<com.driveos.core.model.PrioritizedNotification> = notifications
        .map { evaluate(it, favoriteNames, drivingState) }
        .sortedBy { it.priority.ordinal }
}

internal class FakeExternalWidgetRepository : com.driveos.core.model.ExternalWidgetRepository {
    override val pluginCards = MutableStateFlow<List<com.driveos.core.model.ExternalWidgetCard>>(emptyList())
    override val hostedAppWidgets = MutableStateFlow<List<com.driveos.core.model.HostedAppWidget>>(emptyList())
    var refreshCount = 0

    override fun refreshPlugins() {
        refreshCount++
    }

    override fun registerAppWidget(widget: com.driveos.core.model.HostedAppWidget) {
        hostedAppWidgets.value = hostedAppWidgets.value.filterNot { it.appWidgetId == widget.appWidgetId } + widget
    }

    override fun removeAppWidget(appWidgetId: Int) {
        hostedAppWidgets.value = hostedAppWidgets.value.filterNot { it.appWidgetId == appWidgetId }
    }
}
