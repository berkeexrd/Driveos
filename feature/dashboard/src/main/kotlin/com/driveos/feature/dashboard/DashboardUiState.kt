package com.driveos.feature.dashboard

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.driveos.core.model.AmbientSource
import com.driveos.core.model.AmbientState
import com.driveos.core.model.AppSettings
import com.driveos.core.model.CallState
import com.driveos.core.model.CameraFeedConfig
import com.driveos.core.model.CameraFeedState
import com.driveos.core.model.CommsAccess
import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.Destination
import com.driveos.core.model.DockDestination
import com.driveos.core.model.DriverProfile
import com.driveos.core.model.DrivingState
import com.driveos.core.model.ExternalWidgetCard
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.GeocodeResult
import com.driveos.core.model.HostedAppWidget
import com.driveos.core.model.ImportMode
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.LocationAvailability
import com.driveos.core.model.MediaAccessState
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaSourceInfo
import com.driveos.core.model.MediaState
import com.driveos.core.model.MessageNotification
import com.driveos.core.model.NavApp
import com.driveos.core.model.NavigationState
import com.driveos.core.model.NotificationFilterPolicy
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.ObdDevice
import com.driveos.core.model.ObdReading
import com.driveos.core.model.OverspeedAlert
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.PerformanceTier
import com.driveos.core.model.PrioritizedNotification
import com.driveos.core.model.QuickDestinationEta
import com.driveos.core.model.SpeedAlertSettings
import com.driveos.core.model.SpeedLimit
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureSource
import com.driveos.core.model.TemperatureUnit
import com.driveos.core.model.ThemeSettings
import com.driveos.core.model.ThermalSnapshot
import com.driveos.core.model.UnitSettings
import com.driveos.core.model.UxRestrictions
import com.driveos.core.model.VehicleState
import com.driveos.core.model.VoiceAssistantState
import com.driveos.core.model.WidgetArrangement
import com.driveos.core.model.resolveIsNight
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

import com.driveos.core.map.MapCameraCommand
import com.driveos.core.map.MapCameraMode
import com.driveos.core.model.GeoPoint

/** Resource-backed or dynamic user-facing UI text resolved in Compose with the active locale. */
@Immutable
sealed interface UiText {
    data class Resource(@StringRes val resId: Int, val args: List<Any> = emptyList()) : UiText
    data class Dynamic(val text: String) : UiText
}

/** Active full-screen Mode B projection overlay role. */
enum class ProjectionOverlayMode {
    SOURCE,
    RECEIVER,
}

/** A launchable Android app entry for the Apps dock destination. */
@Immutable
data class LauncherAppItem(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap? = null,
)

/** A user long-press pin dropped directly on the map canvas. */
@Immutable
data class DroppedPinState(
    val point: GeoPoint,
    val label: String? = null,
    val address: String? = null,
    val isResolving: Boolean = false,
)

/** Transient UI state for navigation search, overlays, interactive map camera, projection, and customization editor. */
@Immutable
data class DashboardOverlayState(
    val activeDockOverlay: DockDestination? = null,
    val activeProjectionMode: ProjectionOverlayMode? = null,
    val isCustomizingLayout: Boolean = false,
    val customizingMode: LayoutMode = LayoutMode.STANDARD_LANDSCAPE,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchResults: List<GeocodeResult> = emptyList(),
    val searchError: UiText? = null,
    val installedNavApps: List<NavApp> = listOf(NavApp.BUILT_IN),
    val availableObdDevices: List<ObdDevice> = emptyList(),
    val bannerMessage: UiText? = null,
    val mapCameraMode: MapCameraMode = MapCameraMode.FOLLOW_3D,
    val mapCameraCommand: MapCameraCommand? = null,
    val droppedPin: DroppedPinState? = null,
    val mapStyle: com.driveos.core.map.settings.MapStylePreset = com.driveos.core.map.settings.MapStylePreset.AUTO,
    val cameraViewPreset: com.driveos.core.map.settings.CameraViewPreset = com.driveos.core.map.settings.CameraViewPreset.CLOSE_3D,
    val mapDetailLevel: com.driveos.core.map.settings.MapDetailLevel = com.driveos.core.map.settings.MapDetailLevel.STANDARD,
    val show3dBuildings: Boolean = true,
    val showNavExtraDetails: Boolean = true,
    val voiceMode: com.driveos.core.map.settings.VoiceGuidanceMode = com.driveos.core.map.settings.VoiceGuidanceMode.AI_NEURAL,
    val voiceProfile: com.driveos.core.map.settings.NavVoiceProfile = com.driveos.core.map.settings.NavVoiceProfile.NISA,
    val voiceDetailLevel: com.driveos.core.map.settings.VoiceDetailLevel = com.driveos.core.map.settings.VoiceDetailLevel.STANDARD,
    val customTtsUrl: String = "",
    val customTtsApiKey: String = "",
    val customTtsModel: String = com.driveos.core.map.settings.MapEndpoints.DEFAULT_CUSTOM_TTS_MODEL,
    val customTtsVoice: String = com.driveos.core.map.settings.MapEndpoints.DEFAULT_CUSTOM_TTS_VOICE,
    val floatingDockEnabled: Boolean = true,
    val splitScreenExternalNav: Boolean = false,
    val autoRecenterCountdownSec: Int? = null,
    val showTurnStepsSheet: Boolean = false,
)

/**
 * Single immutable UI model consumed by stateless [DashboardScreen].
 */
@Immutable
data class DashboardUiState(
    val vehicle: VehicleState = VehicleState.Unknown,
    val locationAvailability: LocationAvailability = LocationAvailability.AVAILABLE,
    val speedLimit: SpeedLimit? = null,
    val overspeedAlert: OverspeedAlert = OverspeedAlert.None,
    val obdConnection: ObdConnectionState = ObdConnectionState.Disconnected,
    val latestObdReading: ObdReading? = null,
    val navigation: NavigationState = NavigationState.Idle,
    val quickEtas: List<QuickDestinationEta> = emptyList(),
    val homeDestination: Destination? = null,
    val workDestination: Destination? = null,
    val favoriteDestinations: List<Destination> = emptyList(),
    val recentDestinations: List<Destination> = emptyList(),
    val media: MediaState = MediaState.Empty,
    val mediaAccess: MediaAccessState = MediaAccessState.NOT_GRANTED,
    val mediaSources: List<MediaSourceInfo> = emptyList(),
    val mediaArtwork: ImageBitmap? = null,
    val favoriteContacts: List<FavoriteContact> = emptyList(),
    val messages: List<MessageNotification> = emptyList(),
    val prioritizedMessages: List<PrioritizedNotification> = emptyList(),
    val notificationFilterPolicy: NotificationFilterPolicy = NotificationFilterPolicy(),
    val callState: CallState = CallState.Idle,
    val commsAccess: CommsAccess = CommsAccess(
        contactsGranted = false,
        callPhoneGranted = false,
        phoneStateGranted = false,
        notificationAccessGranted = false,
    ),
    val cameraFeeds: List<CameraFeedConfig> = emptyList(),
    val activeCameraFeed: CameraFeedConfig? = null,
    val cameraFeedState: CameraFeedState = CameraFeedState.Idle,
    val cameraReverseAutoTriggered: Boolean = false,
    val externalWidgets: List<ExternalWidgetCard> = emptyList(),
    val hostedAppWidgets: List<HostedAppWidget> = emptyList(),
    val appSettings: AppSettings = AppSettings(),
    val activeProfile: DriverProfile = DriverProfile.default(),
    val profiles: List<DriverProfile> = listOf(DriverProfile.default()),
    val theme: ThemeSettings = ThemeSettings(),
    val arrangements: Map<LayoutMode, WidgetArrangement> = WidgetArrangement.defaults(),
    val speedAlertSettings: SpeedAlertSettings = SpeedAlertSettings(),
    val units: UnitSettings = UnitSettings(),
    val preferredNavApp: NavApp = NavApp.BUILT_IN,
    val thermal: ThermalSnapshot = ThermalSnapshot.Nominal,
    val performancePolicy: PerformancePolicy = PerformancePolicy.Full,
    val ambient: AmbientState = AmbientState(
        outsideTempC = null,
        temperatureSource = TemperatureSource.NONE,
        isNight = true,
        sunriseEpochMs = null,
        sunsetEpochMs = null,
        lux = null,
        source = AmbientSource.TIME_OF_DAY_FALLBACK,
    ),
    val drivingState: DrivingState = DrivingState.PARKED,
    val uxRestrictions: UxRestrictions = UxRestrictions.Unrestricted,
    val voiceState: VoiceAssistantState = VoiceAssistantState.Idle,
    val voicePartialTranscript: String = "",
    val voiceAudioLevel: Float = 0f,
    val aiAssistantConfig: com.driveos.core.model.AiAssistantConfig = com.driveos.core.model.AiAssistantConfig(),
    val nowEpochMs: Long = 0L,
    val elapsedRealtimeMs: Long = 0L,
    val overlay: DashboardOverlayState = DashboardOverlayState(),
) {
    val isNight: Boolean get() = resolveIsNight(theme.dayNightMode, ambient)

    val isLiteMode: Boolean get() = performancePolicy.tier == PerformanceTier.LITE

    /** Address search keyboard is usable while driving unless the user explicitly enables strict driving search lock. */
    val searchKeyboardAllowed: Boolean get() = !appSettings.lockSearchWhileDriving || uxRestrictions.keyboardAllowed

    /** Third-party plugin cards explicitly marked driving-safe for glanceable dashboard rendering. */
    val drivingSafeExternalWidgets: List<ExternalWidgetCard>
        get() = externalWidgets.filter { it.drivingSafe }

    /** External plugin cards allowed in the current [drivingState] (all when PARKED, driving-safe only when MOVING/UNKNOWN). */
    val visibleExternalWidgets: List<ExternalWidgetCard>
        get() = if (drivingState == DrivingState.PARKED) externalWidgets else drivingSafeExternalWidgets

    /** Hosted Android AppWidgets strictly hidden while MOVING/UNKNOWN per COMPLIANCE.md. */
    val visibleHostedAppWidgets: List<HostedAppWidget>
        get() = if (drivingState == DrivingState.PARKED) hostedAppWidgets else emptyList()

    fun arrangementFor(mode: LayoutMode): WidgetArrangement =
        arrangements[mode]?.normalized() ?: WidgetArrangement.default(mode)

    val clockText: String get() = DashboardFormatters.formatClock(nowEpochMs, units.use24HourClock)

    val outsideTempText: String? get() = ambient.outsideTempC?.let {
        DashboardFormatters.formatTemperature(it, units.temperature)
    }

    val effectiveSpeedKph: Float?
        get() = (navigation as? NavigationState.Active)
            ?.takeIf { it.isSimulated }
            ?.simulatedSpeedKph
            ?: vehicle.speedKph

    val speedText: String get() = DashboardFormatters.formatSpeed(effectiveSpeedKph, units.speed)

    val speedUnitLabel: String get() = if (units.speed == SpeedUnit.MPH) "mph" else "km/h"

    val displaySpeedLimit: Int? get() = speedLimit?.let {
        DashboardFormatters.convertSpeedLimit(it.kph, units.speed)
    }

    val thermalFooterText: String get() = DashboardFormatters.formatThermalFooter(
        policy = performancePolicy,
        thermal = thermal,
        tempUnit = units.temperature,
    )

    val isThermalWarning: Boolean get() = thermal.level.ordinal >= com.driveos.core.model.ThermalLevel.MODERATE.ordinal
}

/** Semantic user events emitted by [DashboardScreen] and handled by [DashboardViewModel]. */
sealed interface DashboardEvent {
    data class SelectDock(val destination: DockDestination) : DashboardEvent
    data object CloseOverlay : DashboardEvent
    data object TriggerVoice : DashboardEvent
    data class SubmitVoiceTranscript(val transcript: String) : DashboardEvent
    data object StopVoiceListening : DashboardEvent
    data class UpdateAiAssistantConfig(val config: com.driveos.core.model.AiAssistantConfig) : DashboardEvent
    data object ClearAiConversation : DashboardEvent
    data object DismissBanner : DashboardEvent

    // Navigation
    data object OpenSearch : DashboardEvent
    data class UpdateSearchQuery(val query: String) : DashboardEvent
    data object SubmitSearch : DashboardEvent
    data class SearchCategory(val query: String) : DashboardEvent
    data class SetLockSearchWhileDriving(val locked: Boolean) : DashboardEvent
    data class NavigateToDestination(val destination: Destination, val appOverride: NavApp? = null) : DashboardEvent
    data class StartSimulatedDrive(val destination: Destination) : DashboardEvent
    data class SelectAlternativeRoute(val index: Int) : DashboardEvent
    data object ToggleTurnSteps : DashboardEvent
    data object StopNavigation : DashboardEvent
    data class SaveDestination(val destination: Destination) : DashboardEvent
    data class RemoveDestination(val destinationId: String) : DashboardEvent

    // Interactive Map & Quick Controls
    data object MapUserGesture : DashboardEvent
    data object MapRecenter : DashboardEvent
    data object MapZoomIn : DashboardEvent
    data object MapZoomOut : DashboardEvent
    data object MapToggleOverview : DashboardEvent
    data object MapToggle3D : DashboardEvent
    data class MapLongPress(val point: GeoPoint) : DashboardEvent
    data object ClearDroppedPin : DashboardEvent
    data object ToggleDayNight : DashboardEvent
    data class SetMapStyle(val style: com.driveos.core.map.settings.MapStylePreset) : DashboardEvent
    data class SetCameraViewPreset(val preset: com.driveos.core.map.settings.CameraViewPreset) : DashboardEvent
    data class SetMapDetailLevel(val level: com.driveos.core.map.settings.MapDetailLevel) : DashboardEvent
    data class SetShow3dBuildings(val show: Boolean) : DashboardEvent
    data class SetShowNavExtraDetails(val show: Boolean) : DashboardEvent
    data class SetVoiceMode(val mode: com.driveos.core.map.settings.VoiceGuidanceMode) : DashboardEvent
    data class SetVoiceProfile(val profile: com.driveos.core.map.settings.NavVoiceProfile) : DashboardEvent
    data class SetVoiceDetailLevel(val level: com.driveos.core.map.settings.VoiceDetailLevel) : DashboardEvent
    data object CycleVoiceMode : DashboardEvent
    data object PreviewNavVoice : DashboardEvent
    data class UpdateCustomTts(
        val url: String,
        val apiKey: String,
        val model: String,
        val voice: String,
    ) : DashboardEvent
    data class SetFloatingDockEnabled(val enabled: Boolean) : DashboardEvent
    data class SetSplitScreenExternalNav(val enabled: Boolean) : DashboardEvent

    // Media
    data class SendMediaCommand(val command: MediaCommand) : DashboardEvent
    data class SelectMediaSource(val packageName: String) : DashboardEvent

    // Phone / Comms / Notification Filter
    data class CallContact(val contact: FavoriteContact) : DashboardEvent
    data class AddFavoriteContact(val name: String, val phoneNumber: String) : DashboardEvent
    data class RemoveFavoriteContact(val contactId: String) : DashboardEvent
    data class DismissMessage(val key: String) : DashboardEvent
    data class ReplyMessage(val key: String, val text: String) : DashboardEvent
    data class UpdateNotificationFilterPolicy(
        val transform: (NotificationFilterPolicy) -> NotificationFilterPolicy,
    ) : DashboardEvent

    // Vehicle / OBD
    data object RefreshObdDevices : DashboardEvent
    data class ConnectObd(val device: ObdDevice) : DashboardEvent
    data object DisconnectObd : DashboardEvent

    // Camera (USB UVC / Rear / IP RTSP)
    data class SelectCameraFeed(val feedId: String?) : DashboardEvent
    data class AddRtspCamera(val label: String, val rtspUrl: String, val isReverseCamera: Boolean) : DashboardEvent
    data class RemoveRtspCamera(val feedId: String) : DashboardEvent
    data object ToggleCameraGuidelines : DashboardEvent
    data object RefreshCameras : DashboardEvent
    data class ReportCameraStreamState(val state: CameraFeedState) : DashboardEvent

    // Mode B Projection
    data class OpenProjection(val mode: ProjectionOverlayMode) : DashboardEvent
    data object CloseProjection : DashboardEvent

    // Third-Party Widgets & Parked AppWidgets
    data object RefreshExternalWidgets : DashboardEvent
    data class RegisterAppWidget(val widget: HostedAppWidget) : DashboardEvent
    data class RemoveAppWidget(val appWidgetId: Int) : DashboardEvent

    // Settings / Theme / Profiles
    data class UpdateTheme(val transform: (ThemeSettings) -> ThemeSettings) : DashboardEvent
    data class UpdateSpeedAlert(val transform: (SpeedAlertSettings) -> SpeedAlertSettings) : DashboardEvent
    data class UpdateUnits(val transform: (UnitSettings) -> UnitSettings) : DashboardEvent
    data class SetPreferredNavApp(val app: NavApp) : DashboardEvent
    data class UpdateAppSettings(val transform: (AppSettings) -> AppSettings) : DashboardEvent
    data class CreateProfile(val name: String, val vehicleName: String) : DashboardEvent
    data class SelectProfile(val profileId: String) : DashboardEvent
    data class DeleteProfile(val profileId: String) : DashboardEvent
    data class ImportProfiles(val json: String, val mode: ImportMode) : DashboardEvent
    data class ReportBackupMessage(val message: String) : DashboardEvent

    // Per-mode Customization Editor
    data class OpenCustomization(val mode: LayoutMode) : DashboardEvent
    data object CloseCustomization : DashboardEvent
    data class SelectCustomizationMode(val mode: LayoutMode) : DashboardEvent
    data class MoveWidget(val mode: LayoutMode, val fromIndex: Int, val toIndex: Int) : DashboardEvent
    data class ToggleWidgetVisibility(val mode: LayoutMode, val widget: DashboardWidget, val visible: Boolean) : DashboardEvent
    data class ResetArrangement(val mode: LayoutMode) : DashboardEvent
}

/** Pure, locale-safe display formatters (metric internal values -> display units). */
object DashboardFormatters {
    private const val KPH_TO_MPH = 0.621371f
    private const val METERS_TO_MILES = 0.000621371
    private const val METERS_TO_YARDS = 1.09361

    fun formatSpeed(speedKph: Float?, unit: SpeedUnit): String {
        if (speedKph == null) return "—"
        val value = if (unit == SpeedUnit.MPH) speedKph * KPH_TO_MPH else speedKph
        return value.coerceAtLeast(0f).roundToInt().toString()
    }

    fun convertSpeedLimit(limitKph: Int, unit: SpeedUnit): Int =
        if (unit == SpeedUnit.MPH) {
            // Round to nearest 5 mph for realistic display
            (((limitKph * KPH_TO_MPH) / 5f).roundToInt() * 5).coerceAtLeast(5)
        } else {
            limitKph
        }

    fun formatTemperature(tempC: Float, unit: TemperatureUnit): String {
        val value = if (unit == TemperatureUnit.FAHRENHEIT) tempC * 9f / 5f + 32f else tempC
        val suffix = if (unit == TemperatureUnit.FAHRENHEIT) "°F" else "°C"
        return "${value.roundToInt()}$suffix"
    }

    fun formatClock(epochMs: Long, use24Hour: Boolean, locale: Locale = Locale.getDefault()): String {
        if (epochMs <= 0L) return "--:--"
        val pattern = if (use24Hour) "HH:mm" else "h:mm a"
        return SimpleDateFormat(pattern, locale).format(Date(epochMs))
    }

    fun formatShortDistance(meters: Double, unit: SpeedUnit, locale: Locale = Locale.getDefault()): Pair<String, String> {
        val clamped = meters.coerceAtLeast(0.0)
        return if (unit == SpeedUnit.MPH) {
            val miles = clamped * METERS_TO_MILES
            if (miles >= 0.2) {
                String.format(locale, "%.1f", miles) to "mi"
            } else {
                val yards = ((clamped * METERS_TO_YARDS) / 10.0).roundToInt() * 10
                yards.coerceAtLeast(10).toString() to "yd"
            }
        } else {
            if (clamped >= 1000.0) {
                String.format(locale, "%.1f", clamped / 1000.0) to "km"
            } else {
                val rounded = ((clamped / 10.0).roundToInt() * 10).coerceAtLeast(10)
                rounded.toString() to "m"
            }
        }
    }

    fun formatRouteDistance(meters: Double, unit: SpeedUnit, locale: Locale = Locale.getDefault()): Pair<String, String> {
        val clamped = meters.coerceAtLeast(0.0)
        return if (unit == SpeedUnit.MPH) {
            String.format(locale, "%.1f", clamped * METERS_TO_MILES) to "mi"
        } else {
            String.format(locale, "%.1f", clamped / 1000.0) to "km"
        }
    }

    fun formatEtaMinutes(etaSeconds: Long): String {
        val minutes = ((etaSeconds.coerceAtLeast(0L) + 30L) / 60L).coerceAtLeast(1L)
        return minutes.toString()
    }

    fun formatThermalFooter(
        policy: PerformancePolicy,
        thermal: ThermalSnapshot,
        tempUnit: TemperatureUnit,
    ): String {
        val tierLabel = when (policy.tier) {
            PerformanceTier.FULL -> "Adaptive performance"
            PerformanceTier.BALANCED -> "Balanced performance"
            PerformanceTier.LITE -> "Lite mode"
        }
        val tempC = thermal.deviceTempC ?: thermal.batteryTempC
        return if (tempC != null) {
            "$tierLabel · ${formatTemperature(tempC, tempUnit)}"
        } else {
            tierLabel
        }
    }

    fun formatDurationMs(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return "$min:${sec.toString().padStart(2, '0')}"
    }
}
