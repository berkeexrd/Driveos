package com.driveos.feature.dashboard

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.driveos.core.adaptive.AdaptiveLayoutInfo
import com.driveos.core.camera.DriveCameraPreview
import com.driveos.core.designsystem.component.AccentDot
import com.driveos.core.designsystem.component.Artwork
import com.driveos.core.designsystem.component.ColorSwatch
import com.driveos.core.designsystem.component.DriveButton
import com.driveos.core.designsystem.component.DriveButtonStyle
import com.driveos.core.designsystem.component.DriveIcon
import com.driveos.core.designsystem.component.DriveIconButton
import com.driveos.core.designsystem.component.DriveSwitchRow
import com.driveos.core.designsystem.component.HairlineDivider
import com.driveos.core.designsystem.component.PlayPauseButton
import com.driveos.core.designsystem.component.SectionHeader
import com.driveos.core.designsystem.component.SegmentedChoice
import com.driveos.core.designsystem.component.glyph
import com.driveos.core.designsystem.focus.driveFocusable
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.glass.glassSurface
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.AnimationIntensity
import com.driveos.core.model.CallState
import com.driveos.core.model.CameraFeedState
import com.driveos.core.model.CameraFeedType
import com.driveos.core.model.DayNightMode
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DockDestination
import com.driveos.core.model.IconPack
import com.driveos.core.model.ImportMode
import com.driveos.core.model.LiteModeOverride
import com.driveos.core.model.MediaAccessState
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.NavApp
import com.driveos.core.model.NavigationState
import com.driveos.core.model.NotificationPriority
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.PrioritizedNotification
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureUnit
import com.driveos.core.model.ThemeSettings
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
internal fun DockDestination.localizedLabel(): String = when (this) {
    DockDestination.NAVIGATION -> stringResource(R.string.dock_navigation)
    DockDestination.MEDIA -> stringResource(R.string.dock_media)
    DockDestination.PHONE -> stringResource(R.string.dock_phone)
    DockDestination.VEHICLE -> stringResource(R.string.dock_vehicle)
    DockDestination.CAMERA -> stringResource(R.string.dock_camera)
    DockDestination.APPS -> stringResource(R.string.dock_apps)
    DockDestination.SETTINGS -> stringResource(R.string.dock_settings)
}

@Composable
internal fun DockOverlayContainer(
    destination: DockDestination,
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    onEvent: (DashboardEvent) -> Unit,
    installedApps: List<LauncherAppItem>,
    permissions: AppPermissionsState,
    onRequestPermissions: (PermissionGroup) -> Unit,
    onOpenAppSettings: () -> Unit,
    onLaunchApp: (String) -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onRequestExportProfiles: () -> Unit,
    onRequestImportProfiles: (ImportMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val title = destination.localizedLabel()
    val isPortrait = layoutInfo.composition == com.driveos.core.adaptive.LayoutComposition.PORTRAIT
    val isSideSheet = !isPortrait && layoutInfo.widthDp >= 760f && destination != DockDestination.CAMERA

    val containerAlignment = when {
        isPortrait -> Alignment.BottomCenter
        isSideSheet -> Alignment.CenterStart
        else -> Alignment.Center
    }
    val sheetModifier = when {
        destination == DockDestination.CAMERA -> Modifier
            .fillMaxSize()
            .widthIn(max = 980.dp)
        isPortrait -> Modifier
            .fillMaxWidth()
            .heightIn(max = (layoutInfo.heightDp * 0.78f).coerceAtLeast(360f).dp)
        isSideSheet -> {
            val maxW = when (destination) {
                DockDestination.NAVIGATION, DockDestination.MEDIA, DockDestination.PHONE -> 520.dp
                else -> 660.dp
            }
            Modifier
                .fillMaxSize()
                .widthIn(max = maxW)
        }
        else -> Modifier
            .fillMaxSize()
            .widthIn(max = 920.dp)
    }

    Box(
        modifier = modifier,
        contentAlignment = containerAlignment,
    ) {
        GlassPanel(modifier = sheetModifier) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (isPortrait) 16.dp else 20.dp, vertical = if (isPortrait) 14.dp else 18.dp),
            ) {
                if (isPortrait) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(bottom = 10.dp)
                            .size(width = 40.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(c.textMuted.copy(alpha = 0.45f)),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DriveIcon(destination.glyph(), contentDescription = null, tint = c.accent, size = 26.dp)
                        Text(title, style = DriveTheme.typography.title, color = c.textPrimary)
                    }
                    DriveIconButton(
                        glyph = DriveGlyph.CLOSE,
                        contentDescription = stringResource(R.string.dock_close_desc, title),
                        onClick = { onEvent(DashboardEvent.CloseOverlay) },
                        filled = true,
                        size = if (isPortrait) 46.dp else DriveTheme.dimens.minTouchTarget,
                    )
                }
                Spacer(Modifier.height(10.dp))
                HairlineDivider()
                Spacer(Modifier.height(12.dp))

                if (destination == DockDestination.CAMERA) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        CameraOverlayContent(
                            uiState = uiState,
                            permissions = permissions,
                            onRequestPermissions = onRequestPermissions,
                            onEvent = onEvent,
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        when (destination) {
                            DockDestination.NAVIGATION -> NavigationOverlayContent(
                                uiState = uiState,
                                permissions = permissions,
                                onRequestPermissions = onRequestPermissions,
                                onLaunchApp = onLaunchApp,
                                onEvent = onEvent,
                            )
                            DockDestination.MEDIA -> MediaOverlayContent(
                                uiState = uiState,
                                permissions = permissions,
                                onEvent = onEvent,
                                onOpenNotificationAccess = onOpenNotificationAccess,
                                onOpenAppSettings = onOpenAppSettings,
                            )
                            DockDestination.PHONE -> PhoneOverlayContent(
                                uiState = uiState,
                                permissions = permissions,
                                onEvent = onEvent,
                                onRequestPermissions = onRequestPermissions,
                                onOpenNotificationAccess = onOpenNotificationAccess,
                                onOpenAppSettings = onOpenAppSettings,
                            )
                            DockDestination.VEHICLE -> VehicleOverlayContent(
                                uiState = uiState,
                                permissions = permissions,
                                onRequestPermissions = onRequestPermissions,
                                onEvent = onEvent,
                            )
                            DockDestination.CAMERA -> Unit
                            DockDestination.APPS -> AppsOverlayContent(uiState, installedApps, onLaunchApp)
                            DockDestination.SETTINGS -> SettingsOverlayContent(
                                uiState = uiState,
                                layoutInfo = layoutInfo,
                                permissions = permissions,
                                onEvent = onEvent,
                                onRequestPermissions = onRequestPermissions,
                                onOpenNotificationAccess = onOpenNotificationAccess,
                                onOpenAppSettings = onOpenAppSettings,
                                onRequestExportProfiles = onRequestExportProfiles,
                                onRequestImportProfiles = onRequestImportProfiles,
                            )
                        }
                    }
                }
            }
        }
    }
}

/* ------------------------------------ 1. NAVIGATION ------------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NavigationOverlayContent(
    uiState: DashboardUiState,
    permissions: AppPermissionsState,
    onRequestPermissions: (PermissionGroup) -> Unit,
    onLaunchApp: (String) -> Unit,
    onEvent: (DashboardEvent) -> Unit,
) {
    val c = DriveTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val keyboardAllowed = uiState.uxRestrictions.keyboardAllowed
    val searchKeyboardAllowed = uiState.searchKeyboardAllowed
    val maxItems = uiState.uxRestrictions.maxListItems

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!permissions.locationGranted) {
            PermissionPromptCard(
                title = stringResource(R.string.perm_location_card_title),
                body = stringResource(R.string.perm_location_card_body),
                glyph = DriveGlyph.MY_LOCATION,
                onRequest = { onRequestPermissions(PermissionGroup.LOCATION) },
            )
        }

        if (uiState.preferredNavApp != NavApp.BUILT_IN) {
            val navLabel = uiState.preferredNavApp.localizedLabel()
            val primaryPkg = uiState.preferredNavApp.packageNames.firstOrNull { pkg ->
                runCatching { context.packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)
            } ?: uiState.preferredNavApp.packageNames.firstOrNull()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(DriveTheme.dimens.buttonShape)
                    .background(c.accent.copy(alpha = 0.14f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.nav_external_floating_hint, navLabel),
                    style = DriveTheme.typography.label,
                    color = c.textPrimary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (primaryPkg != null) {
                        DriveButton(
                            text = stringResource(R.string.nav_external_open_direct, navLabel),
                            glyph = DriveGlyph.NAVIGATION,
                            style = DriveButtonStyle.PRIMARY,
                            onClick = { onLaunchApp(primaryPkg) },
                        )
                    }
                    if (uiState.overlay.floatingDockEnabled && !permissions.overlayGranted) {
                        DriveButton(
                            text = stringResource(R.string.settings_floating_dock_grant),
                            glyph = DriveGlyph.LAYOUT,
                            style = DriveButtonStyle.SECONDARY,
                            onClick = { openOverlayPermissionSettings(context) },
                        )
                    }
                }
            }
        }

        // Active route control
        val activeNav = uiState.navigation as? NavigationState.Active
        if (activeNav != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(DriveTheme.dimens.buttonShape)
                    .background(c.accent.copy(alpha = 0.14f))
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.nav_navigating_to, activeNav.destination.label),
                        style = DriveTheme.typography.heading,
                        color = c.textPrimary,
                    )
                    val (dist, unit) = DashboardFormatters.formatRouteDistance(activeNav.remainingMeters, uiState.units.speed)
                    Text(
                        stringResource(
                            R.string.dashboard_eta_dist_inline,
                            DashboardFormatters.formatEtaMinutes(activeNav.etaSeconds),
                            dist,
                            unit,
                        ),
                        style = DriveTheme.typography.label,
                        color = c.textSecondary,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DriveButton(
                        text = stringResource(R.string.nav_steps_tap_hint),
                        glyph = DriveGlyph.ROUTE_OVERVIEW,
                        style = DriveButtonStyle.SECONDARY,
                        onClick = { onEvent(DashboardEvent.ToggleTurnSteps) },
                    )
                    DriveButton(
                        text = stringResource(R.string.nav_stop),
                        glyph = DriveGlyph.CLOSE,
                        style = DriveButtonStyle.DANGER,
                        onClick = { onEvent(DashboardEvent.StopNavigation) },
                    )
                }
            }
        }

        // Search input (usable while driving unless strict search lock is enabled; explicit submit per A-013)
        if (!searchKeyboardAllowed) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LockoutNotice(stringResource(R.string.lockout_keyboard_search))
                DriveButton(
                    text = stringResource(R.string.nav_search_unlock_passenger),
                    glyph = DriveGlyph.SEARCH,
                    style = DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.SetLockSearchWhileDriving(false)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = uiState.overlay.searchQuery,
                        onValueChange = { onEvent(DashboardEvent.UpdateSearchQuery(it)) },
                        placeholder = { Text(stringResource(R.string.nav_search_placeholder), color = c.textMuted) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onEvent(DashboardEvent.SubmitSearch) }),
                        colors = driveTextFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                    DriveIconButton(
                        glyph = DriveGlyph.MIC,
                        contentDescription = stringResource(R.string.voice_trigger_desc),
                        onClick = { onEvent(DashboardEvent.TriggerVoice) },
                    )
                    DriveButton(
                        text = if (uiState.overlay.isSearching) {
                            stringResource(R.string.nav_searching)
                        } else {
                            stringResource(R.string.dashboard_search_short)
                        },
                        glyph = DriveGlyph.SEARCH,
                        style = DriveButtonStyle.PRIMARY,
                        enabled = !uiState.overlay.isSearching && uiState.overlay.searchQuery.isNotBlank(),
                        onClick = { onEvent(DashboardEvent.SubmitSearch) },
                    )
                }
                if (!keyboardAllowed) {
                    Text(
                        text = stringResource(R.string.nav_search_moving_hint),
                        style = DriveTheme.typography.labelSmall,
                        color = c.textMuted,
                    )
                }
            }
        }

        // 1-Tap Quick POI Categories (works even while driving — no typing required!)
        val fuelLabel = stringResource(R.string.poi_fuel)
        val chargeLabel = stringResource(R.string.poi_charging)
        val parkLabel = stringResource(R.string.poi_parking)
        val hospitalLabel = stringResource(R.string.poi_hospital)
        val coffeeLabel = stringResource(R.string.poi_coffee)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                Triple(DriveGlyph.FUEL, fuelLabel, "fuel"),
                Triple(DriveGlyph.CHARGER, chargeLabel, "charging station"),
                Triple(DriveGlyph.PARKING, parkLabel, "parking"),
                Triple(DriveGlyph.HOSPITAL, hospitalLabel, "hospital"),
                Triple(DriveGlyph.COFFEE, coffeeLabel, "cafe"),
            ).forEach { (glyph, label, query) ->
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(c.activePill)
                        .driveFocusable(CircleShape, onClick = { onEvent(DashboardEvent.SearchCategory(query)) })
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DriveIcon(glyph, contentDescription = null, tint = c.accent, size = 18.dp)
                    Text(label, style = DriveTheme.typography.label, color = c.textPrimary, maxLines = 1)
                }
            }
        }

        // 1-Tap Live 3D Drive Simulation Demo (tests real OSRM routing + Neural AI voice indoors without GPS)
        if (activeNav == null) {
            val demoDest = uiState.workDestination
                ?: uiState.homeDestination
                ?: Destination(
                    id = "demo-taksim",
                    label = "Taksim Meydanı",
                    point = com.driveos.core.model.GeoPoint(41.0370, 28.9850),
                    kind = DestinationKind.SEARCH,
                )
            DriveButton(
                text = stringResource(R.string.nav_simulate_demo_cta),
                glyph = DriveGlyph.PLAY,
                style = DriveButtonStyle.SECONDARY,
                onClick = { onEvent(DashboardEvent.StartSimulatedDrive(demoDest)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.activePill.copy(alpha = c.activePill.alpha * 0.55f))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DriveIcon(DriveGlyph.LOCATION, contentDescription = null, tint = c.accent, size = 18.dp)
            Text(
                stringResource(R.string.map_long_press_hint),
                style = DriveTheme.typography.labelSmall,
                color = c.textSecondary,
                maxLines = 2,
            )
        }

        uiState.overlay.searchError?.let { err ->
            Text(err.asString(), style = DriveTheme.typography.label, color = c.warning)
        }

        // Geocode results + hand-off chooser
        if (uiState.overlay.searchResults.isNotEmpty()) {
            SectionHeader(stringResource(R.string.nav_search_results))
            uiState.overlay.searchResults.take(maxItems).forEach { result ->
                val dest = result.toDestination(
                    id = result.providerId ?: UUID.randomUUID().toString(),
                    kind = DestinationKind.SEARCH,
                )
                DestinationActionRow(
                    destination = dest,
                    installedApps = uiState.overlay.installedNavApps,
                    onNavigate = { app -> onEvent(DashboardEvent.NavigateToDestination(dest, app)) },
                    onSimulate = { onEvent(DashboardEvent.StartSimulatedDrive(dest)) },
                    onSaveAs = if (keyboardAllowed) {
                        { kind -> onEvent(DashboardEvent.SaveDestination(dest.copy(kind = kind))) }
                    } else {
                        null
                    },
                )
            }
        }

        // Home & Work
        SectionHeader(stringResource(R.string.nav_home_and_work))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val home = uiState.homeDestination
            if (home != null) {
                DriveButton(
                    text = stringResource(R.string.nav_home_chip_label, home.label),
                    glyph = DriveGlyph.HOME,
                    style = DriveButtonStyle.PRIMARY,
                    onClick = { onEvent(DashboardEvent.NavigateToDestination(home)) },
                )
            } else {
                Text(stringResource(R.string.nav_home_not_set), style = DriveTheme.typography.labelSmall, color = c.textMuted)
            }
            val work = uiState.workDestination
            if (work != null) {
                DriveButton(
                    text = stringResource(R.string.nav_work_chip_label, work.label),
                    glyph = DriveGlyph.WORK,
                    style = DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.NavigateToDestination(work)) },
                )
            } else {
                Text(stringResource(R.string.nav_work_not_set), style = DriveTheme.typography.labelSmall, color = c.textMuted)
            }
        }

        // Favorites
        if (uiState.favoriteDestinations.isNotEmpty()) {
            SectionHeader(stringResource(R.string.nav_favorites))
            uiState.favoriteDestinations.take(maxItems).forEach { fav ->
                DestinationActionRow(
                    destination = fav,
                    installedApps = uiState.overlay.installedNavApps,
                    onNavigate = { app -> onEvent(DashboardEvent.NavigateToDestination(fav, app)) },
                    onSimulate = { onEvent(DashboardEvent.StartSimulatedDrive(fav)) },
                )
            }
        }

        // Recents
        if (uiState.recentDestinations.isNotEmpty()) {
            SectionHeader(stringResource(R.string.nav_recents))
            uiState.recentDestinations.take(maxItems).forEach { rec ->
                DestinationActionRow(
                    destination = rec,
                    installedApps = uiState.overlay.installedNavApps,
                    onNavigate = { app -> onEvent(DashboardEvent.NavigateToDestination(rec, app)) },
                    onSimulate = { onEvent(DashboardEvent.StartSimulatedDrive(rec)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DestinationActionRow(
    destination: Destination,
    installedApps: List<NavApp>,
    onNavigate: (NavApp?) -> Unit,
    onSimulate: (() -> Unit)? = null,
    onSaveAs: ((DestinationKind) -> Unit)? = null,
) {
    val c = DriveTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DriveTheme.dimens.buttonShape)
            .background(c.activePill)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(destination.label, style = DriveTheme.typography.labelLarge, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                destination.address?.let {
                    Text(it, style = DriveTheme.typography.labelSmall, color = c.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            DriveButton(
                text = stringResource(R.string.nav_go),
                glyph = DriveGlyph.NAVIGATION,
                style = DriveButtonStyle.PRIMARY,
                onClick = { onNavigate(null) },
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onSimulate != null) {
                DriveButton(
                    text = stringResource(R.string.nav_simulate_drive),
                    glyph = DriveGlyph.PLAY,
                    style = DriveButtonStyle.SECONDARY,
                    onClick = onSimulate,
                )
            }
            installedApps.forEach { app ->
                DriveButton(
                    text = app.localizedLabel(),
                    style = DriveButtonStyle.GHOST,
                    onClick = { onNavigate(app) },
                )
            }
            if (onSaveAs != null) {
                DriveButton(
                    text = stringResource(R.string.nav_set_home),
                    glyph = DriveGlyph.HOME,
                    style = DriveButtonStyle.GHOST,
                    onClick = { onSaveAs(DestinationKind.HOME) },
                )
                DriveButton(
                    text = stringResource(R.string.nav_set_work),
                    glyph = DriveGlyph.WORK,
                    style = DriveButtonStyle.GHOST,
                    onClick = { onSaveAs(DestinationKind.WORK) },
                )
                DriveButton(
                    text = stringResource(R.string.nav_save_favorite),
                    glyph = DriveGlyph.STAR,
                    style = DriveButtonStyle.GHOST,
                    onClick = { onSaveAs(DestinationKind.FAVORITE) },
                )
            }
        }
    }
}

/* ------------------------------------ 2. MEDIA ------------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaOverlayContent(
    uiState: DashboardUiState,
    permissions: AppPermissionsState,
    onEvent: (DashboardEvent) -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val c = DriveTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (uiState.mediaAccess == MediaAccessState.NOT_GRANTED) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(DriveTheme.dimens.buttonShape)
                    .background(c.warning.copy(alpha = 0.14f))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.media_notif_access_title), style = DriveTheme.typography.heading, color = c.warning)
                Text(
                    stringResource(R.string.media_notif_access_body),
                    style = DriveTheme.typography.label,
                    color = c.textSecondary,
                )
                if (permissions.isAndroid13Plus) {
                    Text(
                        stringResource(R.string.perm_restricted_hint_body),
                        style = DriveTheme.typography.labelSmall,
                        color = c.textSecondary,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (permissions.isAndroid13Plus) {
                        DriveButton(
                            text = stringResource(R.string.perm_action_open_app_info),
                            glyph = DriveGlyph.SETTINGS,
                            style = DriveButtonStyle.SECONDARY,
                            onClick = onOpenAppSettings,
                        )
                    }
                    DriveButton(
                        text = stringResource(R.string.media_open_notif_settings),
                        glyph = DriveGlyph.SETTINGS,
                        style = DriveButtonStyle.PRIMARY,
                        onClick = onOpenNotificationAccess,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(uiState.mediaArtwork, size = 128.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = uiState.media.track?.title ?: stringResource(R.string.media_no_active_session),
                    style = DriveTheme.typography.title,
                    color = c.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                uiState.media.track?.artist?.let {
                    Text(it, style = DriveTheme.typography.heading, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                uiState.media.track?.album?.let {
                    Text(it, style = DriveTheme.typography.label, color = c.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                uiState.media.source?.let {
                    Text(stringResource(R.string.media_source_label, it.label), style = DriveTheme.typography.labelSmall, color = c.accent)
                }
            }
        }

        // Progress bar
        val duration = uiState.media.track?.durationMs ?: 0L
        if (duration > 0L) {
            val estimatedPos = uiState.media.estimatedPositionMs(uiState.elapsedRealtimeMs)
            val progress = (estimatedPos.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    color = c.accent,
                    trackColor = c.activePill,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(DashboardFormatters.formatDurationMs(estimatedPos), style = DriveTheme.typography.labelSmall, color = c.textMuted)
                    Text(DashboardFormatters.formatDurationMs(duration), style = DriveTheme.typography.labelSmall, color = c.textMuted)
                }
            }
        }

        // Transport controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DriveIconButton(
                glyph = DriveGlyph.PREVIOUS,
                contentDescription = stringResource(R.string.media_previous_track),
                onClick = { onEvent(DashboardEvent.SendMediaCommand(MediaCommand.Previous)) },
                enabled = uiState.media.canSkipPrevious,
                size = 64.dp,
                filled = true,
            )
            PlayPauseButton(
                isPlaying = uiState.media.isPlaying,
                onClick = { onEvent(DashboardEvent.SendMediaCommand(MediaCommand.TogglePlayPause)) },
                size = 76.dp,
                enabled = uiState.media.canPlayPause || uiState.media.track != null,
            )
            DriveIconButton(
                glyph = DriveGlyph.NEXT,
                contentDescription = stringResource(R.string.media_next_track),
                onClick = { onEvent(DashboardEvent.SendMediaCommand(MediaCommand.Next)) },
                enabled = uiState.media.canSkipNext,
                size = 64.dp,
                filled = true,
            )
        }

        // Source switcher
        if (uiState.mediaSources.isNotEmpty()) {
            SectionHeader(stringResource(R.string.media_active_players))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                uiState.mediaSources.forEach { src ->
                    val isSelected = src.packageName == uiState.media.source?.packageName
                    DriveButton(
                        text = src.label,
                        glyph = DriveGlyph.MEDIA,
                        style = if (isSelected) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                        onClick = { onEvent(DashboardEvent.SelectMediaSource(src.packageName)) },
                    )
                }
            }
        }
    }
}

/* ------------------------------------ 3. PHONE ------------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhoneOverlayContent(
    uiState: DashboardUiState,
    permissions: AppPermissionsState,
    onEvent: (DashboardEvent) -> Unit,
    onRequestPermissions: (PermissionGroup) -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val c = DriveTheme.colors
    val isParked = uiState.uxRestrictions.settingsEditingAllowed
    var newName by remember { mutableStateOf("") }
    var newPhone by remember { mutableStateOf("") }
    val quickReplyText = stringResource(R.string.phone_quick_reply_on_my_way)

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!permissions.phoneAndContactsGranted) {
            PermissionPromptCard(
                title = stringResource(R.string.perm_phone_card_title),
                body = stringResource(R.string.perm_phone_card_body),
                glyph = DriveGlyph.PHONE,
                onRequest = { onRequestPermissions(PermissionGroup.CONTACTS_AND_CALLS) },
            )
        }

        // Call state
        when (val call = uiState.callState) {
            is CallState.Ringing -> StatusCard(
                title = stringResource(
                    R.string.phone_incoming_call,
                    call.contactName ?: call.number ?: stringResource(R.string.common_unknown),
                ),
                body = stringResource(R.string.phone_incoming_call_body),
                accent = c.success,
            )
            is CallState.Active -> StatusCard(
                title = stringResource(
                    R.string.phone_active_call,
                    call.contactName ?: call.number ?: stringResource(R.string.phone_in_progress),
                ),
                body = stringResource(R.string.phone_active_call_body),
                accent = c.accent,
            )
            is CallState.Unavailable -> StatusCard(
                title = stringResource(R.string.phone_call_unavailable),
                body = call.reason,
                accent = c.textMuted,
            )
            CallState.Idle -> Unit
        }

        SectionHeader(stringResource(R.string.phone_favorites_header))
        if (uiState.favoriteContacts.isEmpty()) {
            Text(stringResource(R.string.phone_no_favorites), style = DriveTheme.typography.label, color = c.textMuted)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                uiState.favoriteContacts.take(uiState.uxRestrictions.maxListItems).forEach { contact ->
                    Row(
                        modifier = Modifier
                            .clip(DriveTheme.dimens.buttonShape)
                            .background(c.activePill)
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DriveButton(
                            text = contact.name,
                            glyph = DriveGlyph.PHONE,
                            style = DriveButtonStyle.PRIMARY,
                            onClick = { onEvent(DashboardEvent.CallContact(contact)) },
                        )
                        if (isParked) {
                            DriveIconButton(
                                glyph = DriveGlyph.CLOSE,
                                contentDescription = stringResource(R.string.phone_remove_contact_desc, contact.name),
                                onClick = { onEvent(DashboardEvent.RemoveFavoriteContact(contact.id)) },
                                size = 48.dp,
                            )
                        }
                    }
                }
            }
        }

        if (isParked) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text(stringResource(R.string.phone_contact_name_placeholder), color = c.textMuted) },
                    singleLine = true,
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newPhone,
                    onValueChange = { newPhone = it },
                    placeholder = { Text(stringResource(R.string.phone_number_placeholder), color = c.textMuted) },
                    singleLine = true,
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                DriveButton(
                    text = stringResource(R.string.common_add),
                    glyph = DriveGlyph.PLUS,
                    style = DriveButtonStyle.SECONDARY,
                    enabled = newName.isNotBlank() && newPhone.isNotBlank(),
                    onClick = {
                        onEvent(DashboardEvent.AddFavoriteContact(newName, newPhone))
                        newName = ""
                        newPhone = ""
                    },
                )
            }
        }

        HairlineDivider()

        // Smart Notification Priority Filter controls
        NotificationFilterControls(
            uiState = uiState,
            editable = isParked,
            onEvent = onEvent,
        )

        HairlineDivider()

        SectionHeader(stringResource(R.string.dashboard_messages))
        if (!uiState.commsAccess.notificationAccessGranted) {
            if (permissions.isAndroid13Plus) {
                Text(
                    stringResource(R.string.perm_restricted_hint_body),
                    style = DriveTheme.typography.labelSmall,
                    color = c.textSecondary,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (permissions.isAndroid13Plus) {
                    DriveButton(
                        text = stringResource(R.string.perm_action_open_app_info),
                        glyph = DriveGlyph.SETTINGS,
                        style = DriveButtonStyle.GHOST,
                        onClick = onOpenAppSettings,
                    )
                }
                DriveButton(
                    text = stringResource(R.string.phone_enable_notif_access),
                    glyph = DriveGlyph.MESSAGE,
                    style = DriveButtonStyle.SECONDARY,
                    onClick = onOpenNotificationAccess,
                )
            }
        }
        if (!uiState.uxRestrictions.keyboardAllowed) {
            LockoutNotice(stringResource(R.string.lockout_messages_hidden))
        }
        val rankedMessages = if (uiState.prioritizedMessages.isNotEmpty()) {
            uiState.prioritizedMessages
        } else {
            uiState.messages.map {
                PrioritizedNotification(
                    notification = it,
                    priority = NotificationPriority.NORMAL,
                    suppressed = false,
                    reason = "",
                )
            }
        }
        if (rankedMessages.isEmpty()) {
            Text(stringResource(R.string.dashboard_no_unread_messages), style = DriveTheme.typography.label, color = c.textMuted)
        } else {
            rankedMessages.take(uiState.uxRestrictions.maxListItems).forEach { entry ->
                val msg = entry.notification
                val isMoving = !uiState.uxRestrictions.keyboardAllowed
                val preview = if (isMoving) {
                    msg.preview.take(minOf(uiState.uxRestrictions.maxMessagePreviewChars, 40))
                } else {
                    msg.preview
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DriveTheme.dimens.buttonShape)
                        .background(if (entry.suppressed) c.activePill.copy(alpha = 0.5f) else c.activePill)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DriveIcon(
                        DriveGlyph.MESSAGE,
                        contentDescription = null,
                        tint = if (entry.suppressed) c.textMuted else c.accent,
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "${msg.sender} · ${msg.appLabel}",
                                style = DriveTheme.typography.labelLarge,
                                color = if (entry.suppressed) c.textSecondary else c.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            PriorityBadgePill(priority = entry.priority)
                        }
                        Text(
                            text = if (entry.suppressed && entry.reason.isNotBlank()) {
                                "${stringResource(R.string.notif_suppressed_prefix)} ${entry.reason}"
                            } else {
                                preview
                            },
                            style = DriveTheme.typography.label,
                            color = if (entry.suppressed) c.textMuted else c.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!isMoving && msg.canReply) {
                        DriveButton(
                            text = quickReplyText,
                            style = DriveButtonStyle.SECONDARY,
                            onClick = { onEvent(DashboardEvent.ReplyMessage(msg.key, quickReplyText)) },
                        )
                    }
                    DriveIconButton(
                        glyph = DriveGlyph.CLOSE,
                        contentDescription = stringResource(R.string.phone_dismiss_message_desc),
                        onClick = { onEvent(DashboardEvent.DismissMessage(msg.key)) },
                        size = 48.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun NotificationFilterControls(
    uiState: DashboardUiState,
    editable: Boolean,
    onEvent: (DashboardEvent) -> Unit,
) {
    val policy = uiState.notificationFilterPolicy
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(stringResource(R.string.notif_filter_section))
        DriveSwitchRow(
            label = stringResource(R.string.notif_filter_quiet_moving),
            supporting = stringResource(R.string.notif_filter_quiet_moving_desc),
            checked = policy.quietWhileMoving,
            enabled = editable,
            onCheckedChange = { checked ->
                onEvent(DashboardEvent.UpdateNotificationFilterPolicy { it.copy(quietWhileMoving = checked) })
            },
        )
        DriveSwitchRow(
            label = stringResource(R.string.notif_filter_favorites),
            supporting = stringResource(R.string.notif_filter_favorites_desc),
            checked = policy.alwaysAllowFavorites,
            enabled = editable,
            onCheckedChange = { checked ->
                onEvent(DashboardEvent.UpdateNotificationFilterPolicy { it.copy(alwaysAllowFavorites = checked) })
            },
        )
        DriveSwitchRow(
            label = stringResource(R.string.notif_filter_allow_calls),
            supporting = stringResource(R.string.notif_filter_allow_calls_desc),
            checked = policy.allowCalls,
            enabled = editable,
            onCheckedChange = { checked ->
                onEvent(DashboardEvent.UpdateNotificationFilterPolicy { it.copy(allowCalls = checked) })
            },
        )
    }
}

/* ------------------------------------ 4. VEHICLE (OBD) ------------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VehicleOverlayContent(
    uiState: DashboardUiState,
    permissions: AppPermissionsState,
    onRequestPermissions: (PermissionGroup) -> Unit,
    onEvent: (DashboardEvent) -> Unit,
) {
    val c = DriveTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionHeader(stringResource(R.string.vehicle_live_telemetry))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MetricTile(
                stringResource(R.string.vehicle_metric_speed),
                "${uiState.speedText} ${uiState.speedUnitLabel}",
                stringResource(R.string.vehicle_source_prefix, uiState.vehicle.speedSource.localizedLabel()),
            )
            MetricTile(
                stringResource(R.string.vehicle_metric_gear),
                uiState.vehicle.gear.localizedLabel(),
                if (uiState.vehicle.gearInferred) {
                    stringResource(R.string.vehicle_gear_inferred)
                } else {
                    stringResource(R.string.vehicle_gear_bus)
                },
            )
            MetricTile(
                stringResource(R.string.vehicle_metric_speed_limit),
                uiState.displaySpeedLimit?.let { "$it ${uiState.speedUnitLabel}" } ?: stringResource(R.string.common_unknown),
                uiState.speedLimit?.source?.localizedLabel() ?: stringResource(R.string.vehicle_no_road_data),
            )
            MetricTile(
                stringResource(R.string.vehicle_metric_perf_tier),
                uiState.performancePolicy.tier.localizedLabel(),
                stringResource(
                    R.string.vehicle_fps_cap_reason,
                    uiState.performancePolicy.mapMaxFps,
                    uiState.performancePolicy.reason.localizedLabel(),
                ),
            )
            MetricTile(
                stringResource(R.string.vehicle_metric_thermal),
                uiState.thermal.level.localizedLabel(),
                uiState.localizedThermalFooterText(),
            )
        }

        HairlineDivider()
        ProjectionLaunchSection(onEvent = onEvent)

        HairlineDivider()
        SectionHeader(
            text = stringResource(R.string.vehicle_obd_header),
            trailing = {
                DriveButton(
                    text = stringResource(R.string.vehicle_obd_scan),
                    glyph = DriveGlyph.BLUETOOTH,
                    style = DriveButtonStyle.GHOST,
                    onClick = {
                        if (!permissions.bluetoothGranted) {
                            onRequestPermissions(PermissionGroup.BLUETOOTH)
                        } else {
                            onEvent(DashboardEvent.RefreshObdDevices)
                        }
                    },
                )
            },
        )

        if (!permissions.bluetoothGranted) {
            PermissionPromptCard(
                title = stringResource(R.string.perm_bluetooth_card_title),
                body = stringResource(R.string.perm_bluetooth_card_body),
                glyph = DriveGlyph.BLUETOOTH,
                onRequest = { onRequestPermissions(PermissionGroup.BLUETOOTH) },
            )
        }

        when (val conn = uiState.obdConnection) {
            ObdConnectionState.Disconnected -> {
                StatusCard(
                    title = stringResource(R.string.vehicle_obd_disconnected_title),
                    body = stringResource(R.string.vehicle_obd_disconnected_body),
                    accent = c.textMuted,
                )
            }
            is ObdConnectionState.Unavailable -> {
                if (permissions.bluetoothGranted) {
                    StatusCard(
                        title = stringResource(R.string.vehicle_obd_unavailable_title),
                        body = conn.reason,
                        accent = c.warning,
                    )
                }
            }
            is ObdConnectionState.Connecting -> {
                StatusCard(
                    title = stringResource(R.string.vehicle_obd_connecting_title, conn.device.name),
                    body = conn.device.address,
                    accent = c.accent,
                )
            }
            is ObdConnectionState.Error -> {
                StatusCard(
                    title = stringResource(R.string.vehicle_obd_error_title),
                    body = conn.message,
                    accent = c.overspeed,
                )
            }
            is ObdConnectionState.Connected -> {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.vehicle_obd_connected_label, conn.device.name, conn.protocol ?: "OBD-II"),
                        style = DriveTheme.typography.labelLarge,
                        color = c.success,
                    )
                    DriveButton(
                        text = stringResource(R.string.vehicle_obd_disconnect),
                        style = DriveButtonStyle.DANGER,
                        onClick = { onEvent(DashboardEvent.DisconnectObd) },
                    )
                }
                val r = uiState.latestObdReading
                if (r != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        MetricTile(
                            stringResource(R.string.vehicle_obd_rpm_label),
                            r.rpm?.toString() ?: "—",
                            stringResource(R.string.vehicle_obd_rpm_sub),
                        )
                        MetricTile(
                            stringResource(R.string.vehicle_obd_coolant_label),
                            r.coolantTempC?.let { DashboardFormatters.formatTemperature(it.toFloat(), uiState.units.temperature) } ?: "—",
                            "PID 0x05",
                        )
                        MetricTile(
                            stringResource(R.string.vehicle_obd_engine_load_label),
                            r.engineLoadPct?.let { "${it.roundToInt()}%" } ?: "—",
                            "PID 0x04",
                        )
                        MetricTile(
                            stringResource(R.string.vehicle_obd_throttle_label),
                            r.throttlePct?.let { "${it.roundToInt()}%" } ?: "—",
                            "PID 0x11",
                        )
                        MetricTile(
                            stringResource(R.string.vehicle_obd_fuel_label),
                            r.fuelLevelPct?.let { "${it.roundToInt()}%" } ?: "—",
                            "PID 0x2F",
                        )
                        MetricTile(
                            stringResource(R.string.vehicle_obd_battery_label),
                            r.controlModuleVoltage?.let { String.format(Locale.getDefault(), "%.1f V", it) } ?: "—",
                            stringResource(R.string.vehicle_obd_battery_sub),
                        )
                    }
                }
            }
        }

        if (uiState.overlay.availableObdDevices.isNotEmpty() && uiState.obdConnection !is ObdConnectionState.Connected) {
            uiState.overlay.availableObdDevices.forEach { dev ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DriveTheme.dimens.buttonShape)
                        .background(c.activePill)
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(dev.name, style = DriveTheme.typography.labelLarge, color = c.textPrimary)
                        Text("${dev.transport.localizedLabel()} · ${dev.address}", style = DriveTheme.typography.labelSmall, color = c.textMuted)
                    }
                    DriveButton(
                        text = stringResource(R.string.vehicle_obd_connect),
                        glyph = DriveGlyph.BLUETOOTH,
                        style = DriveButtonStyle.PRIMARY,
                        onClick = { onEvent(DashboardEvent.ConnectObd(dev)) },
                    )
                }
            }
        }
    }
}

/* ------------------------------------ 5. CAMERA (USB UVC / REAR / IP RTSP) ------------------------------------ */

@Composable
private fun CameraOverlayContent(
    uiState: DashboardUiState,
    permissions: AppPermissionsState,
    onRequestPermissions: (PermissionGroup) -> Unit,
    onEvent: (DashboardEvent) -> Unit,
) {
    val c = DriveTheme.colors
    val editable = uiState.uxRestrictions.settingsEditingAllowed
    val activeFeed = uiState.activeCameraFeed
    var showAddRtspForm by remember { mutableStateOf(false) }
    var rtspLabel by remember { mutableStateOf("") }
    var rtspUrl by remember { mutableStateOf("") }
    var rtspIsReverse by remember { mutableStateOf(true) }
    val defaultIpCameraLabel = stringResource(R.string.camera_default_ip_label)

    LaunchedEffect(editable) {
        if (!editable) showAddRtspForm = false
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!permissions.cameraGranted) {
            PermissionPromptCard(
                title = stringResource(R.string.perm_camera_card_title),
                body = stringResource(R.string.perm_camera_card_body),
                glyph = DriveGlyph.CAMERA,
                onRequest = { onRequestPermissions(PermissionGroup.CAMERA) },
            )
        }

        // Top camera control bar: source chips, guidelines toggle, Refresh Cameras, + RTSP
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            uiState.cameraFeeds.forEach { feed ->
                val isSelected = feed.id == activeFeed?.id
                val chipLabel = if (feed.isReverseCamera) {
                    "${feed.label} · ${stringResource(R.string.camera_reverse_badge)}"
                } else {
                    feed.label
                }
                DriveButton(
                    text = chipLabel,
                    glyph = DriveGlyph.CAMERA,
                    style = if (isSelected) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.SelectCameraFeed(feed.id)) },
                )
            }

            if (activeFeed != null) {
                DriveButton(
                    text = if (activeFeed.showGuidelines) {
                        stringResource(R.string.camera_guidelines_on)
                    } else {
                        stringResource(R.string.camera_guidelines_off)
                    },
                    glyph = DriveGlyph.LAYOUT,
                    style = if (activeFeed.showGuidelines) DriveButtonStyle.PRIMARY else DriveButtonStyle.GHOST,
                    onClick = { onEvent(DashboardEvent.ToggleCameraGuidelines) },
                )
            }

            DriveButton(
                text = stringResource(R.string.camera_refresh),
                glyph = DriveGlyph.RESET,
                style = DriveButtonStyle.GHOST,
                onClick = { onEvent(DashboardEvent.RefreshCameras) },
            )

            DriveButton(
                text = stringResource(R.string.camera_add_rtsp),
                glyph = DriveGlyph.PLUS,
                style = DriveButtonStyle.SECONDARY,
                enabled = editable,
                onClick = { showAddRtspForm = !showAddRtspForm },
            )

            if (editable && activeFeed != null && activeFeed.type == CameraFeedType.IP_RTSP) {
                DriveButton(
                    text = stringResource(R.string.camera_remove_feed),
                    glyph = DriveGlyph.CLOSE,
                    style = DriveButtonStyle.DANGER,
                    onClick = { onEvent(DashboardEvent.RemoveRtspCamera(activeFeed.id)) },
                )
            }
        }

        if (!editable) {
            LockoutNotice(stringResource(R.string.lockout_rtsp_park))
        }

        // Inline RTSP camera configuration form (parked only)
        if (showAddRtspForm && editable) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(DriveTheme.dimens.buttonShape)
                    .background(c.activePill)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = rtspLabel,
                        onValueChange = { rtspLabel = it },
                        placeholder = { Text(stringResource(R.string.camera_rtsp_label_placeholder), color = c.textMuted) },
                        singleLine = true,
                        colors = driveTextFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = rtspUrl,
                        onValueChange = { rtspUrl = it },
                        placeholder = { Text(stringResource(R.string.camera_rtsp_url_placeholder), color = c.textMuted) },
                        singleLine = true,
                        colors = driveTextFieldColors(),
                        modifier = Modifier.weight(1.5f),
                    )
                }
                DriveSwitchRow(
                    label = stringResource(R.string.camera_rtsp_is_reverse),
                    checked = rtspIsReverse,
                    enabled = editable,
                    onCheckedChange = { rtspIsReverse = it },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DriveButton(
                        text = stringResource(R.string.camera_rtsp_save),
                        glyph = DriveGlyph.CHECK,
                        style = DriveButtonStyle.PRIMARY,
                        enabled = rtspUrl.isNotBlank(),
                        onClick = {
                            onEvent(
                                DashboardEvent.AddRtspCamera(
                                    label = rtspLabel.ifBlank { defaultIpCameraLabel },
                                    rtspUrl = rtspUrl,
                                    isReverseCamera = rtspIsReverse,
                                ),
                            )
                            rtspLabel = ""
                            rtspUrl = ""
                            showAddRtspForm = false
                        },
                    )
                    DriveButton(
                        text = stringResource(R.string.camera_rtsp_cancel),
                        style = DriveButtonStyle.GHOST,
                        onClick = { showAddRtspForm = false },
                    )
                }
            }
        }

        // Full-bleed live camera viewer inside the glass container
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(c.mapBackground),
            contentAlignment = Alignment.Center,
        ) {
            if (activeFeed != null) {
                DriveCameraPreview(
                    feed = activeFeed,
                    feedState = uiState.cameraFeedState,
                    onStateChanged = { nextState ->
                        onEvent(DashboardEvent.ReportCameraStreamState(nextState))
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                // Live camera status pill overlay
                val (statusText, statusColor) = when (val st = uiState.cameraFeedState) {
                    CameraFeedState.Idle -> activeFeed.label to c.textSecondary
                    CameraFeedState.Connecting -> stringResource(R.string.camera_state_connecting) to c.accent
                    is CameraFeedState.Streaming -> {
                        val label = if (st.width > 0 && st.height > 0) {
                            stringResource(R.string.camera_state_streaming, st.width, st.height)
                        } else {
                            stringResource(R.string.camera_state_streaming_simple)
                        }
                        label to c.success
                    }
                    is CameraFeedState.LockedWhileMoving -> st.reason.ifBlank {
                        stringResource(R.string.camera_state_locked)
                    } to c.warning
                    is CameraFeedState.Unavailable -> st.reason.ifBlank {
                        stringResource(R.string.camera_state_unavailable)
                    } to c.warning
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp)
                        .glassSurface(CircleShape)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AccentDot(color = statusColor, size = 8.dp)
                    Text(statusText, style = DriveTheme.typography.labelSmall, color = c.textPrimary, maxLines = 1)
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .background(c.activePill),
                        contentAlignment = Alignment.Center,
                    ) {
                        DriveIcon(DriveGlyph.CAMERA, contentDescription = null, tint = c.textSecondary, size = 36.dp)
                    }
                    Text(stringResource(R.string.camera_no_feed_title), style = DriveTheme.typography.title, color = c.textPrimary)
                    Text(
                        stringResource(R.string.camera_no_feed_body),
                        style = DriveTheme.typography.body,
                        color = c.textSecondary,
                    )
                }
            }
        }
    }
}

/* ------------------------------------ 6. APPS LAUNCHER ------------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppsOverlayContent(
    uiState: DashboardUiState,
    installedApps: List<LauncherAppItem>,
    onLaunchApp: (String) -> Unit,
) {
    val c = DriveTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!uiState.uxRestrictions.settingsEditingAllowed) {
            LockoutNotice(stringResource(R.string.lockout_apps_limited))
        }
        val visibleApps = installedApps.take(uiState.uxRestrictions.maxListItems)
        if (visibleApps.isEmpty()) {
            Text(stringResource(R.string.apps_no_launchable), style = DriveTheme.typography.label, color = c.textMuted)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                visibleApps.forEach { app ->
                    Column(
                        modifier = Modifier
                            .width(128.dp)
                            .clip(DriveTheme.dimens.buttonShape)
                            .background(c.activePill)
                            .driveFocusable(DriveTheme.dimens.buttonShape, onClick = { onLaunchApp(app.packageName) })
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (app.icon != null) {
                            Image(
                                bitmap = app.icon,
                                contentDescription = app.label,
                                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)),
                            )
                        } else {
                            DriveIcon(DriveGlyph.APPS, contentDescription = null, tint = c.accent, size = 40.dp)
                        }
                        Text(
                            text = app.label,
                            style = DriveTheme.typography.labelSmall,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/* ------------------------------------ 7. SETTINGS + THEME ENGINE + PROFILES ------------------------------------ */

private val AccentPalette = listOf(
    Color(ThemeSettings.DEFAULT_ACCENT_ARGB),
    Color(0xFF2ED573),
    Color(0xFFFF6B4A),
    Color(0xFFA855F7),
    Color(0xFF00D2D3),
    Color(0xFFF59E0B),
    Color(0xFFEC4899),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsOverlayContent(
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    permissions: AppPermissionsState,
    onEvent: (DashboardEvent) -> Unit,
    onRequestPermissions: (PermissionGroup) -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestExportProfiles: () -> Unit,
    onRequestImportProfiles: (ImportMode) -> Unit,
) {
    val c = DriveTheme.colors
    val editable = uiState.uxRestrictions.settingsEditingAllowed
    val theme = uiState.theme

    // Debounced live sliders (~150ms) so dragging feels 60fps without flooding DataStore/Room.
    var fontScaleDraft by remember(theme.fontScale) { mutableFloatStateOf(theme.fontScale) }
    var radiusScaleDraft by remember(theme.cornerRadiusScale) { mutableFloatStateOf(theme.cornerRadiusScale) }
    LaunchedEffect(fontScaleDraft) {
        if (editable && kotlin.math.abs(fontScaleDraft - theme.fontScale) > 0.005f) {
            delay(150L)
            onEvent(DashboardEvent.UpdateTheme { it.copy(fontScale = fontScaleDraft) })
        }
    }
    LaunchedEffect(radiusScaleDraft) {
        if (editable && kotlin.math.abs(radiusScaleDraft - theme.cornerRadiusScale) > 0.005f) {
            delay(150L)
            onEvent(DashboardEvent.UpdateTheme { it.copy(cornerRadiusScale = radiusScaleDraft) })
        }
    }

    var newProfileName by remember { mutableStateOf("") }
    var newVehicleName by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (!editable) {
            LockoutNotice(stringResource(R.string.lockout_settings_park))
        }

        // In-App Permissions Hub (always active so permissions can be granted cleanly on-screen)
        AppPermissionsSettingsSection(
            uiState = uiState,
            permissions = permissions,
            onRequestPermissions = onRequestPermissions,
            onOpenNotificationAccess = onOpenNotificationAccess,
            onOpenAppSettings = onOpenAppSettings,
        )

        HairlineDivider()

        // Customize Dashboard Layout CTA
        DriveButton(
            text = stringResource(R.string.settings_customize_layout, layoutInfo.mode.localizedLabel()),
            glyph = DriveGlyph.LAYOUT,
            style = DriveButtonStyle.PRIMARY,
            enabled = editable,
            onClick = { onEvent(DashboardEvent.OpenCustomization(layoutInfo.mode)) },
            modifier = Modifier.fillMaxWidth(),
        )

        // Mode B Projection Launcher
        ProjectionLaunchSection(onEvent = onEvent)

        HairlineDivider()

        // Live-Preview Theme Engine
        SectionHeader(stringResource(R.string.settings_theme_engine))

        Text(stringResource(R.string.settings_accent_color), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AccentPalette.forEach { swatch ->
                val argb = swatch.toArgbInt()
                ColorSwatch(
                    color = swatch,
                    selected = theme.accentArgb == argb,
                    enabled = editable,
                    onClick = { onEvent(DashboardEvent.UpdateTheme { it.copy(accentArgb = argb) }) },
                )
            }
        }

        Column {
            Text(
                stringResource(R.string.settings_font_scale, String.format(Locale.getDefault(), "%.2fx", fontScaleDraft)),
                style = DriveTheme.typography.labelLarge,
                color = c.textPrimary,
            )
            Slider(
                value = fontScaleDraft,
                onValueChange = { fontScaleDraft = it },
                valueRange = ThemeSettings.FONT_SCALE_RANGE,
                enabled = editable,
                colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
            )
        }

        Column {
            Text(
                stringResource(R.string.settings_corner_radius, String.format(Locale.getDefault(), "%.2fx", radiusScaleDraft)),
                style = DriveTheme.typography.labelLarge,
                color = c.textPrimary,
            )
            Slider(
                value = radiusScaleDraft,
                onValueChange = { radiusScaleDraft = it },
                valueRange = ThemeSettings.CORNER_SCALE_RANGE,
                enabled = editable,
                colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
            )
        }

        Text(stringResource(R.string.settings_icon_pack), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        SegmentedChoice(
            options = IconPack.entries,
            selected = theme.iconPack,
            label = { it.localizedLabel() },
            enabled = editable,
            onSelect = { pack -> onEvent(DashboardEvent.UpdateTheme { it.copy(iconPack = pack) }) },
        )

        Text(stringResource(R.string.settings_animation_intensity), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        SegmentedChoice(
            options = AnimationIntensity.entries,
            selected = theme.animationIntensity,
            label = { it.localizedLabel() },
            enabled = editable,
            onSelect = { intensity -> onEvent(DashboardEvent.UpdateTheme { it.copy(animationIntensity = intensity) }) },
        )

        Text(stringResource(R.string.settings_day_night_mode), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        SegmentedChoice(
            options = DayNightMode.entries,
            selected = theme.dayNightMode,
            label = { it.localizedLabel() },
            enabled = editable,
            onSelect = { mode -> onEvent(DashboardEvent.UpdateTheme { it.copy(dayNightMode = mode) }) },
        )

        Text(stringResource(R.string.settings_lite_mode_override), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        SegmentedChoice(
            options = LiteModeOverride.entries,
            selected = theme.liteModeOverride,
            label = { it.localizedLabel() },
            enabled = editable,
            onSelect = { override -> onEvent(DashboardEvent.UpdateTheme { it.copy(liteModeOverride = override) }) },
        )

        DriveSwitchRow(
            label = stringResource(R.string.settings_glass_blur),
            supporting = stringResource(R.string.settings_glass_blur_desc),
            checked = theme.glassBlurEnabled,
            enabled = editable,
            onCheckedChange = { enabled -> onEvent(DashboardEvent.UpdateTheme { it.copy(glassBlurEnabled = enabled) }) },
        )

        HairlineDivider()

        // Units & Navigation & Speed Alerts
        SectionHeader(stringResource(R.string.settings_units_nav))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            SegmentedChoice(
                options = SpeedUnit.entries,
                selected = uiState.units.speed,
                label = { it.localizedLabel() },
                enabled = editable,
                onSelect = { u -> onEvent(DashboardEvent.UpdateUnits { it.copy(speed = u) }) },
            )
            SegmentedChoice(
                options = TemperatureUnit.entries,
                selected = uiState.units.temperature,
                label = { it.localizedLabel() },
                enabled = editable,
                onSelect = { t -> onEvent(DashboardEvent.UpdateUnits { it.copy(temperature = t) }) },
            )
        }

        DriveSwitchRow(
            label = stringResource(R.string.settings_24h_clock),
            checked = uiState.units.use24HourClock,
            enabled = editable,
            onCheckedChange = { use24 -> onEvent(DashboardEvent.UpdateUnits { it.copy(use24HourClock = use24) }) },
        )

        DriveSwitchRow(
            label = stringResource(R.string.settings_lock_search_while_driving),
            supporting = stringResource(R.string.settings_lock_search_while_driving_desc),
            checked = uiState.appSettings.lockSearchWhileDriving,
            enabled = editable,
            onCheckedChange = { locked -> onEvent(DashboardEvent.SetLockSearchWhileDriving(locked)) },
        )

        DriveSwitchRow(
            label = stringResource(R.string.settings_overspeed_alert),
            supporting = stringResource(R.string.settings_overspeed_tolerance_desc, uiState.speedAlertSettings.toleranceKph),
            checked = uiState.speedAlertSettings.enabled,
            enabled = editable,
            onCheckedChange = { en -> onEvent(DashboardEvent.UpdateSpeedAlert { it.copy(enabled = en) }) },
        )

        DriveSwitchRow(
            label = stringResource(R.string.settings_overspeed_audio),
            checked = uiState.speedAlertSettings.audioEnabled,
            enabled = editable && uiState.speedAlertSettings.enabled,
            onCheckedChange = { audio -> onEvent(DashboardEvent.UpdateSpeedAlert { it.copy(audioEnabled = audio) }) },
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_overspeed_tolerance), style = DriveTheme.typography.label, color = c.textSecondary)
            SegmentedChoice(
                options = listOf(0, 3, 5, 10),
                selected = uiState.speedAlertSettings.toleranceKph,
                label = { "+$it" },
                enabled = editable && uiState.speedAlertSettings.enabled,
                onSelect = { tol -> onEvent(DashboardEvent.UpdateSpeedAlert { it.copy(toleranceKph = tol) }) },
            )
        }

        // In-App Map Style Selector (instant visual switch: Auto, Classic Bright, Dark 3D, Satellite Hybrid)
        Text(stringResource(R.string.map_style_section_title), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        Text(stringResource(R.string.map_style_section_hint), style = DriveTheme.typography.labelSmall, color = c.textMuted)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            com.driveos.core.map.settings.MapStylePreset.entries.forEach { preset ->
                DriveButton(
                    text = preset.localizedLabel(),
                    glyph = DriveGlyph.LAYERS,
                    style = if (uiState.overlay.mapStyle == preset) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.SetMapStyle(preset)) },
                )
            }
        }

        // 3D Driving Camera Perspective (Close 3D / Balanced 3D / Wide)
        Text(stringResource(R.string.settings_nav_camera_title), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        Text(stringResource(R.string.settings_nav_camera_hint), style = DriveTheme.typography.labelSmall, color = c.textMuted)
        SegmentedChoice(
            options = com.driveos.core.map.settings.CameraViewPreset.entries,
            selected = uiState.overlay.cameraViewPreset,
            label = { it.localizedLabel() },
            enabled = true,
            onSelect = { preset -> onEvent(DashboardEvent.SetCameraViewPreset(preset)) },
        )

        // Map Visual Detail Density (Minimal / Normal / Detailed) + 3D Buildings + HUD Detail toggles
        Text(stringResource(R.string.settings_map_detail_title), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        Text(stringResource(R.string.settings_map_detail_hint), style = DriveTheme.typography.labelSmall, color = c.textMuted)
        SegmentedChoice(
            options = com.driveos.core.map.settings.MapDetailLevel.entries,
            selected = uiState.overlay.mapDetailLevel,
            label = { it.localizedLabel() },
            enabled = true,
            onSelect = { level -> onEvent(DashboardEvent.SetMapDetailLevel(level)) },
        )

        DriveSwitchRow(
            label = stringResource(R.string.settings_show_3d_buildings),
            supporting = stringResource(R.string.settings_show_3d_buildings_desc),
            checked = uiState.overlay.show3dBuildings,
            enabled = uiState.overlay.mapDetailLevel != com.driveos.core.map.settings.MapDetailLevel.MINIMAL,
            onCheckedChange = { show -> onEvent(DashboardEvent.SetShow3dBuildings(show)) },
        )

        DriveSwitchRow(
            label = stringResource(R.string.settings_nav_hud_extra),
            supporting = stringResource(R.string.settings_nav_hud_extra_desc),
            checked = uiState.overlay.showNavExtraDetails,
            enabled = true,
            onCheckedChange = { show -> onEvent(DashboardEvent.SetShowNavExtraDetails(show)) },
        )

        HairlineDivider()

        // AI Voice Navigation Studio (Built-in CC0 Neural Voice Pack, Neural Street-Name TTS, Luxury Chimes, or Optional Cloud AI API)
        var showCloudTtsForm by remember { mutableStateOf(uiState.overlay.customTtsUrl.isNotBlank()) }
        var ttsUrlDraft by remember(uiState.overlay.customTtsUrl) { mutableStateOf(uiState.overlay.customTtsUrl) }
        var ttsKeyDraft by remember(uiState.overlay.customTtsApiKey) { mutableStateOf(uiState.overlay.customTtsApiKey) }
        var ttsModelDraft by remember(uiState.overlay.customTtsModel) { mutableStateOf(uiState.overlay.customTtsModel) }
        var ttsVoiceDraft by remember(uiState.overlay.customTtsVoice) { mutableStateOf(uiState.overlay.customTtsVoice) }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.settings_ai_voice_section),
                    style = DriveTheme.typography.labelLarge,
                    color = c.textPrimary,
                )
                Text(
                    stringResource(R.string.settings_ai_voice_hint),
                    style = DriveTheme.typography.labelSmall,
                    color = c.textMuted,
                )
            }
            Spacer(Modifier.width(10.dp))
            DriveButton(
                text = stringResource(R.string.settings_ai_voice_test),
                glyph = DriveGlyph.SPEAKER,
                style = DriveButtonStyle.PRIMARY,
                enabled = uiState.overlay.voiceMode != com.driveos.core.map.settings.VoiceGuidanceMode.MUTED,
                onClick = { onEvent(DashboardEvent.PreviewNavVoice) },
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            com.driveos.core.map.settings.VoiceGuidanceMode.entries.forEach { mode ->
                val isSelected = uiState.overlay.voiceMode == mode
                DriveButton(
                    text = mode.localizedLabel(),
                    glyph = if (mode == com.driveos.core.map.settings.VoiceGuidanceMode.MUTED) DriveGlyph.SPEAKER_OFF else DriveGlyph.SPEAKER,
                    style = if (isSelected) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.SetVoiceMode(mode)) },
                )
            }
        }
        if (uiState.overlay.voiceMode != com.driveos.core.map.settings.VoiceGuidanceMode.MUTED) {
            Text(
                stringResource(R.string.settings_voice_detail_title),
                style = DriveTheme.typography.labelLarge,
                color = c.textPrimary,
            )
            SegmentedChoice(
                options = com.driveos.core.map.settings.VoiceDetailLevel.entries,
                selected = uiState.overlay.voiceDetailLevel,
                label = { it.localizedLabel() },
                enabled = true,
                onSelect = { level -> onEvent(DashboardEvent.SetVoiceDetailLevel(level)) },
            )
        }
        if (uiState.overlay.voiceMode == com.driveos.core.map.settings.VoiceGuidanceMode.AI_NEURAL) {
            Text(
                stringResource(R.string.settings_ai_voice_speaker_label),
                style = DriveTheme.typography.labelLarge,
                color = c.textPrimary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                com.driveos.core.map.settings.NavVoiceProfile.entries.forEach { profile ->
                    val isPicked = uiState.overlay.voiceProfile == profile
                    DriveButton(
                        text = profile.localizedLabel(),
                        glyph = if (isPicked) DriveGlyph.CHECK else DriveGlyph.USER,
                        style = if (isPicked) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                        onClick = { onEvent(DashboardEvent.SetVoiceProfile(profile)) },
                    )
                }
            }
        }
        if (editable && uiState.overlay.voiceMode == com.driveos.core.map.settings.VoiceGuidanceMode.AI_NEURAL) {
            DriveButton(
                text = stringResource(R.string.settings_ai_voice_cloud_toggle),
                glyph = if (showCloudTtsForm) DriveGlyph.CHEVRON_UP else DriveGlyph.CHEVRON_DOWN,
                style = DriveButtonStyle.GHOST,
                onClick = { showCloudTtsForm = !showCloudTtsForm },
            )
            if (showCloudTtsForm) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DriveTheme.dimens.buttonShape)
                        .background(c.activePill)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        stringResource(R.string.settings_ai_voice_cloud_hint),
                        style = DriveTheme.typography.labelSmall,
                        color = c.textSecondary,
                    )
                    OutlinedTextField(
                        value = ttsUrlDraft,
                        onValueChange = { ttsUrlDraft = it },
                        placeholder = { Text(stringResource(R.string.settings_ai_voice_url_placeholder), color = c.textMuted) },
                        singleLine = true,
                        colors = driveTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = ttsKeyDraft,
                        onValueChange = { ttsKeyDraft = it },
                        placeholder = { Text(stringResource(R.string.settings_ai_voice_key_placeholder), color = c.textMuted) },
                        singleLine = true,
                        colors = driveTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = ttsModelDraft,
                            onValueChange = { ttsModelDraft = it },
                            placeholder = { Text(stringResource(R.string.settings_ai_voice_model_placeholder), color = c.textMuted) },
                            singleLine = true,
                            colors = driveTextFieldColors(),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = ttsVoiceDraft,
                            onValueChange = { ttsVoiceDraft = it },
                            placeholder = { Text(stringResource(R.string.settings_ai_voice_voice_placeholder), color = c.textMuted) },
                            singleLine = true,
                            colors = driveTextFieldColors(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DriveButton(
                            text = stringResource(R.string.settings_ai_voice_save),
                            glyph = DriveGlyph.CHECK,
                            style = DriveButtonStyle.PRIMARY,
                            onClick = {
                                onEvent(
                                    DashboardEvent.UpdateCustomTts(
                                        url = ttsUrlDraft,
                                        apiKey = ttsKeyDraft,
                                        model = ttsModelDraft,
                                        voice = ttsVoiceDraft,
                                    ),
                                )
                            },
                        )
                        DriveButton(
                            text = stringResource(R.string.settings_ai_voice_clear),
                            style = DriveButtonStyle.GHOST,
                            onClick = {
                                ttsUrlDraft = ""
                                ttsKeyDraft = ""
                                ttsModelDraft = com.driveos.core.map.settings.MapEndpoints.DEFAULT_CUSTOM_TTS_MODEL
                                ttsVoiceDraft = com.driveos.core.map.settings.MapEndpoints.DEFAULT_CUSTOM_TTS_VOICE
                                onEvent(
                                    DashboardEvent.UpdateCustomTts(
                                        url = "",
                                        apiKey = "",
                                        model = ttsModelDraft,
                                        voice = ttsVoiceDraft,
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }

        HairlineDivider()

        Text(stringResource(R.string.settings_preferred_nav_app), style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        Text(stringResource(R.string.settings_preferred_nav_app_hint), style = DriveTheme.typography.labelSmall, color = c.textMuted)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NavApp.entries.forEach { app ->
                DriveButton(
                    text = app.localizedLabel(),
                    style = if (uiState.preferredNavApp == app) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                    enabled = editable,
                    onClick = { onEvent(DashboardEvent.SetPreferredNavApp(app)) },
                )
            }
        }

        val overlayContext = androidx.compose.ui.platform.LocalContext.current
        DriveSwitchRow(
            label = stringResource(R.string.settings_floating_dock_title),
            supporting = stringResource(R.string.settings_floating_dock_desc),
            checked = uiState.overlay.floatingDockEnabled,
            enabled = true,
            onCheckedChange = { enabled ->
                onEvent(DashboardEvent.SetFloatingDockEnabled(enabled))
                if (enabled && !permissions.overlayGranted) {
                    openOverlayPermissionSettings(overlayContext)
                }
            },
        )
        if (uiState.overlay.floatingDockEnabled) {
            if (permissions.overlayGranted) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AccentDot(color = c.success, size = 8.dp)
                    Text(
                        text = stringResource(R.string.settings_floating_dock_ready),
                        style = DriveTheme.typography.labelSmall,
                        color = c.textSecondary,
                    )
                }
            } else {
                DriveButton(
                    text = stringResource(R.string.settings_floating_dock_grant),
                    glyph = DriveGlyph.LAYOUT,
                    style = DriveButtonStyle.PRIMARY,
                    onClick = { openOverlayPermissionSettings(overlayContext) },
                )
            }
        }
        DriveSwitchRow(
            label = stringResource(R.string.settings_split_screen_title),
            supporting = stringResource(R.string.settings_split_screen_desc),
            checked = uiState.overlay.splitScreenExternalNav,
            enabled = true,
            onCheckedChange = { enabled -> onEvent(DashboardEvent.SetSplitScreenExternalNav(enabled)) },
        )

        HairlineDivider()

        // Driver / Vehicle Profiles CRUD + JSON Backup
        SectionHeader(stringResource(R.string.settings_profiles))
        uiState.profiles.forEach { profile ->
            val isActive = profile.id == uiState.activeProfile.id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(DriveTheme.dimens.buttonShape)
                    .background(if (isActive) c.accent.copy(alpha = 0.16f) else c.activePill)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (isActive) {
                            stringResource(R.string.settings_profile_active_name, profile.name)
                        } else {
                            profile.name
                        },
                        style = DriveTheme.typography.labelLarge,
                        color = c.textPrimary,
                    )
                    if (profile.vehicleName.isNotBlank()) {
                        Text(profile.vehicleName, style = DriveTheme.typography.labelSmall, color = c.textMuted)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isActive) {
                        DriveButton(
                            text = stringResource(R.string.settings_profile_activate),
                            style = DriveButtonStyle.PRIMARY,
                            enabled = editable,
                            onClick = { onEvent(DashboardEvent.SelectProfile(profile.id)) },
                        )
                    }
                    DriveIconButton(
                        glyph = DriveGlyph.CLOSE,
                        contentDescription = stringResource(R.string.settings_profile_delete_desc, profile.name),
                        enabled = editable && uiState.profiles.size > 1,
                        onClick = { onEvent(DashboardEvent.DeleteProfile(profile.id)) },
                        size = 48.dp,
                    )
                }
            }
        }

        if (editable) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = newProfileName,
                    onValueChange = { newProfileName = it },
                    placeholder = { Text(stringResource(R.string.settings_driver_name_placeholder), color = c.textMuted) },
                    singleLine = true,
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newVehicleName,
                    onValueChange = { newVehicleName = it },
                    placeholder = { Text(stringResource(R.string.settings_vehicle_name_placeholder), color = c.textMuted) },
                    singleLine = true,
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                DriveButton(
                    text = stringResource(R.string.settings_profile_create),
                    glyph = DriveGlyph.PLUS,
                    style = DriveButtonStyle.PRIMARY,
                    enabled = newProfileName.isNotBlank(),
                    onClick = {
                        onEvent(DashboardEvent.CreateProfile(newProfileName, newVehicleName))
                        newProfileName = ""
                        newVehicleName = ""
                    },
                )
            }
        }

        // JSON Backup via Storage Access Framework
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DriveButton(
                text = stringResource(R.string.settings_export_backup),
                glyph = DriveGlyph.EXPORT,
                style = DriveButtonStyle.SECONDARY,
                enabled = editable,
                onClick = onRequestExportProfiles,
            )
            DriveButton(
                text = stringResource(R.string.settings_import_merge),
                glyph = DriveGlyph.IMPORT,
                style = DriveButtonStyle.SECONDARY,
                enabled = editable,
                onClick = { onRequestImportProfiles(ImportMode.MERGE) },
            )
            DriveButton(
                text = stringResource(R.string.settings_import_replace),
                glyph = DriveGlyph.IMPORT,
                style = DriveButtonStyle.DANGER,
                enabled = editable,
                onClick = { onRequestImportProfiles(ImportMode.REPLACE) },
            )
        }

        HairlineDivider()

        // Smart Notification Priority Filter
        NotificationFilterControls(
            uiState = uiState,
            editable = editable,
            onEvent = onEvent,
        )

        HairlineDivider()

        // Voice & AI Copilot Assistant Settings
        VoiceAssistantSettingsSection(
            uiState = uiState,
            editable = editable,
            onEvent = onEvent,
        )

        HairlineDivider()

        // Third-Party Widgets & Parked AppWidgets
        ExternalWidgetsSettingsSection(
            uiState = uiState,
            editable = editable,
            onEvent = onEvent,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectionLaunchSection(
    onEvent: (DashboardEvent) -> Unit,
) {
    val c = DriveTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(stringResource(R.string.projection_section_title))
        Text(
            text = stringResource(R.string.projection_section_hint),
            style = DriveTheme.typography.labelSmall,
            color = c.textMuted,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DriveButton(
                text = stringResource(R.string.projection_launch_source),
                glyph = DriveGlyph.LAYOUT,
                style = DriveButtonStyle.PRIMARY,
                onClick = { onEvent(DashboardEvent.OpenProjection(ProjectionOverlayMode.SOURCE)) },
            )
            DriveButton(
                text = stringResource(R.string.projection_launch_receiver),
                glyph = DriveGlyph.VEHICLE,
                style = DriveButtonStyle.SECONDARY,
                onClick = { onEvent(DashboardEvent.OpenProjection(ProjectionOverlayMode.RECEIVER)) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceAssistantSettingsSection(
    uiState: DashboardUiState,
    editable: Boolean,
    onEvent: (DashboardEvent) -> Unit,
) {
    val c = DriveTheme.colors
    val aiCfg = uiState.aiAssistantConfig
    var promptDraft by remember { mutableStateOf("") }
    var showCloudForm by remember { mutableStateOf(aiCfg.hasRemoteLlm) }
    var urlDraft by remember(aiCfg.apiUrl) { mutableStateOf(aiCfg.apiUrl) }
    var keyDraft by remember(aiCfg.apiKey) { mutableStateOf(aiCfg.apiKey) }
    var modelDraft by remember(aiCfg.model) { mutableStateOf(aiCfg.model) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(
            text = stringResource(R.string.voice_section_title),
            trailing = {
                DriveButton(
                    text = stringResource(R.string.voice_trigger_desc),
                    glyph = DriveGlyph.MIC,
                    style = DriveButtonStyle.PRIMARY,
                    onClick = { onEvent(DashboardEvent.TriggerVoice) },
                )
            },
        )
        Text(
            text = stringResource(R.string.voice_ai_section_hint),
            style = DriveTheme.typography.labelSmall,
            color = c.textMuted,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AccentDot(color = if (aiCfg.hasRemoteLlm) c.success else c.accent, size = 8.dp)
            Text(
                text = if (aiCfg.hasRemoteLlm) {
                    stringResource(R.string.voice_ai_status_cloud, aiCfg.model)
                } else {
                    stringResource(R.string.voice_ai_status_builtin)
                },
                style = DriveTheme.typography.label,
                color = c.textPrimary,
            )
        }

        // Direct interactive command/question input + quick driving chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = promptDraft,
                onValueChange = { promptDraft = it },
                placeholder = { Text(stringResource(R.string.voice_ai_ask_placeholder)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            DriveButton(
                text = stringResource(R.string.voice_ai_send),
                glyph = DriveGlyph.MIC,
                style = DriveButtonStyle.SECONDARY,
                enabled = promptDraft.isNotBlank(),
                onClick = {
                    val q = promptDraft.trim()
                    if (q.isNotEmpty()) {
                        onEvent(DashboardEvent.SubmitVoiceTranscript(q))
                        promptDraft = ""
                    }
                },
            )
        }

        val cmdFuel = stringResource(R.string.voice_cmd_nearby_fuel)
        val cmdWeather = stringResource(R.string.voice_cmd_weather)
        val cmdHome = stringResource(R.string.voice_cmd_navigate_home)
        val cmdNight = stringResource(R.string.voice_cmd_night_mode)
        val cmdPlay = stringResource(R.string.voice_cmd_play)
        val cmdRead = stringResource(R.string.voice_cmd_read_last_message)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(cmdFuel, cmdWeather, cmdHome, cmdNight, cmdPlay, cmdRead).forEach { cmd ->
                DriveButton(
                    text = cmd,
                    glyph = DriveGlyph.MIC,
                    style = DriveButtonStyle.GHOST,
                    onClick = { onEvent(DashboardEvent.SubmitVoiceTranscript(cmd)) },
                )
            }
        }

        if (editable) {
            DriveButton(
                text = stringResource(R.string.voice_ai_cloud_toggle),
                glyph = if (showCloudForm) DriveGlyph.CHEVRON_UP else DriveGlyph.CHEVRON_DOWN,
                style = DriveButtonStyle.GHOST,
                onClick = { showCloudForm = !showCloudForm },
            )
            if (showCloudForm) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DriveTheme.dimens.buttonShape)
                        .background(c.activePill)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.voice_ai_cloud_hint),
                        style = DriveTheme.typography.labelSmall,
                        color = c.textMuted,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DriveButton(
                            text = stringResource(R.string.voice_ai_preset_gemini),
                            style = if (urlDraft == com.driveos.core.model.AiAssistantConfig.GEMINI_OPENAI_URL) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                            onClick = {
                                urlDraft = com.driveos.core.model.AiAssistantConfig.GEMINI_OPENAI_URL
                                modelDraft = "gemini-2.5-flash"
                            },
                        )
                        DriveButton(
                            text = stringResource(R.string.voice_ai_preset_groq),
                            style = if (urlDraft == com.driveos.core.model.AiAssistantConfig.GROQ_OPENAI_URL) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                            onClick = {
                                urlDraft = com.driveos.core.model.AiAssistantConfig.GROQ_OPENAI_URL
                                modelDraft = "llama-3.3-70b-versatile"
                            },
                        )
                        DriveButton(
                            text = stringResource(R.string.voice_ai_preset_openai),
                            style = if (urlDraft == com.driveos.core.model.AiAssistantConfig.OPENAI_URL) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                            onClick = {
                                urlDraft = com.driveos.core.model.AiAssistantConfig.OPENAI_URL
                                modelDraft = "gpt-4o-mini"
                            },
                        )
                    }
                    OutlinedTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        placeholder = { Text(stringResource(R.string.voice_ai_url_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        placeholder = { Text(stringResource(R.string.voice_ai_key_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = modelDraft,
                        onValueChange = { modelDraft = it },
                        placeholder = { Text(stringResource(R.string.voice_ai_model_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DriveButton(
                            text = stringResource(R.string.voice_ai_save),
                            glyph = DriveGlyph.CHECK,
                            style = DriveButtonStyle.PRIMARY,
                            onClick = {
                                onEvent(
                                    DashboardEvent.UpdateAiAssistantConfig(
                                        com.driveos.core.model.AiAssistantConfig(
                                            enabled = true,
                                            apiUrl = urlDraft,
                                            apiKey = keyDraft,
                                            model = modelDraft,
                                        ),
                                    ),
                                )
                            },
                        )
                        DriveButton(
                            text = stringResource(R.string.voice_ai_clear),
                            style = DriveButtonStyle.SECONDARY,
                            onClick = {
                                urlDraft = ""
                                keyDraft = ""
                                modelDraft = com.driveos.core.model.AiAssistantConfig.DEFAULT_MODEL
                                onEvent(
                                    DashboardEvent.UpdateAiAssistantConfig(
                                        com.driveos.core.model.AiAssistantConfig(enabled = true),
                                    ),
                                )
                            },
                        )
                        DriveButton(
                            text = stringResource(R.string.voice_ai_clear_history),
                            glyph = DriveGlyph.RESET,
                            style = DriveButtonStyle.GHOST,
                            onClick = { onEvent(DashboardEvent.ClearAiConversation) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExternalWidgetsSettingsSection(
    uiState: DashboardUiState,
    editable: Boolean,
    onEvent: (DashboardEvent) -> Unit,
) {
    val c = DriveTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(
            text = stringResource(R.string.widgets_section_title),
            trailing = {
                DriveButton(
                    text = stringResource(R.string.widgets_refresh_plugins),
                    glyph = DriveGlyph.RESET,
                    style = DriveButtonStyle.GHOST,
                    onClick = { onEvent(DashboardEvent.RefreshExternalWidgets) },
                )
            },
        )

        val plugins = uiState.visibleExternalWidgets
        if (plugins.isEmpty()) {
            Text(
                text = stringResource(R.string.widgets_no_plugins),
                style = DriveTheme.typography.label,
                color = c.textMuted,
            )
        } else {
            plugins.forEach { card ->
                val badgeColor = if (card.drivingSafe) c.success else c.warning
                val badgeLabel = if (card.drivingSafe) {
                    stringResource(R.string.widgets_badge_driving_safe)
                } else {
                    stringResource(R.string.widgets_badge_parked_only)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DriveTheme.dimens.buttonShape)
                        .background(c.activePill)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(card.title, style = DriveTheme.typography.labelLarge, color = c.textPrimary, maxLines = 1)
                        Text(
                            text = if (card.subtitle.isNotBlank()) "${card.primaryValue} · ${card.subtitle}" else card.primaryValue,
                            style = DriveTheme.typography.labelSmall,
                            color = c.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(badgeColor.copy(alpha = 0.18f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(badgeLabel, style = DriveTheme.typography.labelSmall, color = badgeColor, maxLines = 1)
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.widgets_parked_appwidgets_title),
            style = DriveTheme.typography.labelLarge,
            color = c.textPrimary,
        )
        if (!editable) {
            LockoutNotice(stringResource(R.string.lockout_appwidgets_park))
        } else if (uiState.visibleHostedAppWidgets.isEmpty()) {
            Text(
                text = stringResource(R.string.widgets_no_appwidgets),
                style = DriveTheme.typography.label,
                color = c.textMuted,
            )
        } else {
            uiState.visibleHostedAppWidgets.forEach { hosted ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DriveTheme.dimens.buttonShape)
                        .background(c.activePill)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(hosted.label, style = DriveTheme.typography.labelLarge, color = c.textPrimary)
                        Text(hosted.packageName, style = DriveTheme.typography.labelSmall, color = c.textMuted)
                    }
                    DriveButton(
                        text = stringResource(R.string.widgets_remove_widget),
                        glyph = DriveGlyph.CLOSE,
                        style = DriveButtonStyle.DANGER,
                        onClick = { onEvent(DashboardEvent.RemoveAppWidget(hosted.appWidgetId)) },
                    )
                }
            }
        }
    }
}

/* ------------------------------------ HELPERS ------------------------------------ */

@Composable
private fun PermissionPromptCard(
    title: String,
    body: String,
    glyph: DriveGlyph,
    onRequest: () -> Unit,
) {
    val c = DriveTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DriveTheme.dimens.buttonShape)
            .background(c.accent.copy(alpha = 0.14f))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DriveIcon(glyph, contentDescription = null, tint = c.accent, size = 22.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = DriveTheme.typography.labelLarge, color = c.textPrimary)
                Text(body, style = DriveTheme.typography.labelSmall, color = c.textSecondary)
            }
        }
        DriveButton(
            text = stringResource(R.string.perm_action_grant),
            glyph = glyph,
            style = DriveButtonStyle.PRIMARY,
            onClick = onRequest,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppPermissionsSettingsSection(
    uiState: DashboardUiState,
    permissions: AppPermissionsState,
    onRequestPermissions: (PermissionGroup) -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val c = DriveTheme.colors
    val mediaGranted = uiState.mediaAccess == MediaAccessState.GRANTED
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(stringResource(R.string.settings_permissions_section))
        Text(
            text = if (permissions.allRuntimeGranted) {
                stringResource(R.string.settings_permissions_all_ok)
            } else {
                stringResource(R.string.settings_permissions_missing_count, permissions.missingRuntimeCount)
            },
            style = DriveTheme.typography.label,
            color = if (permissions.allRuntimeGranted) c.success else c.textSecondary,
        )

        if (!permissions.allRuntimeGranted) {
            DriveButton(
                text = stringResource(R.string.perm_action_request_all),
                glyph = DriveGlyph.SETTINGS,
                style = DriveButtonStyle.PRIMARY,
                onClick = { onRequestPermissions(PermissionGroup.ALL_MISSING) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        PermissionStatusRow(
            label = stringResource(R.string.perm_row_location),
            granted = permissions.locationGranted,
            onAction = { onRequestPermissions(PermissionGroup.LOCATION) },
        )
        PermissionStatusRow(
            label = stringResource(R.string.perm_row_notifications),
            granted = permissions.notificationsGranted,
            onAction = { onRequestPermissions(PermissionGroup.NOTIFICATIONS) },
        )
        PermissionStatusRow(
            label = stringResource(R.string.perm_row_camera),
            granted = permissions.cameraGranted,
            onAction = { onRequestPermissions(PermissionGroup.CAMERA) },
        )
        PermissionStatusRow(
            label = stringResource(R.string.perm_row_bluetooth),
            granted = permissions.bluetoothGranted,
            onAction = { onRequestPermissions(PermissionGroup.BLUETOOTH) },
        )
        PermissionStatusRow(
            label = stringResource(R.string.perm_row_phone),
            granted = permissions.phoneAndContactsGranted,
            onAction = { onRequestPermissions(PermissionGroup.CONTACTS_AND_CALLS) },
        )
        PermissionStatusRow(
            label = stringResource(R.string.perm_row_microphone),
            granted = permissions.microphoneGranted,
            onAction = { onRequestPermissions(PermissionGroup.MICROPHONE) },
        )
        PermissionStatusRow(
            label = stringResource(R.string.perm_row_media_access),
            granted = mediaGranted,
            actionLabel = stringResource(R.string.media_open_notif_settings),
            onAction = onOpenNotificationAccess,
        )

        if (permissions.isAndroid13Plus && !mediaGranted) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(DriveTheme.dimens.buttonShape)
                    .background(c.warning.copy(alpha = 0.12f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.perm_restricted_hint_title),
                    style = DriveTheme.typography.labelLarge,
                    color = c.warning,
                )
                Text(
                    stringResource(R.string.perm_restricted_hint_body),
                    style = DriveTheme.typography.labelSmall,
                    color = c.textSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DriveButton(
                        text = stringResource(R.string.perm_action_open_app_info),
                        glyph = DriveGlyph.SETTINGS,
                        style = DriveButtonStyle.SECONDARY,
                        onClick = onOpenAppSettings,
                    )
                    DriveButton(
                        text = stringResource(R.string.media_open_notif_settings),
                        glyph = DriveGlyph.MESSAGE,
                        style = DriveButtonStyle.GHOST,
                        onClick = onOpenNotificationAccess,
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    label: String,
    granted: Boolean,
    onAction: () -> Unit,
    actionLabel: String = stringResource(R.string.perm_action_grant),
) {
    val c = DriveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DriveTheme.dimens.buttonShape)
            .background(c.activePill)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AccentDot(color = if (granted) c.success else c.warning, size = 8.dp)
            Text(
                text = label,
                style = DriveTheme.typography.labelLarge,
                color = c.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        if (granted) {
            Text(
                text = stringResource(R.string.perm_action_granted),
                style = DriveTheme.typography.labelSmall,
                color = c.success,
            )
        } else {
            DriveButton(
                text = actionLabel,
                style = DriveButtonStyle.SECONDARY,
                onClick = onAction,
            )
        }
    }
}

@Composable
private fun LockoutNotice(message: String) {
    val c = DriveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DriveTheme.dimens.buttonShape)
            .background(c.warning.copy(alpha = 0.14f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DriveIcon(DriveGlyph.LOCK, contentDescription = null, tint = c.warning, size = 22.dp)
        Text(message, style = DriveTheme.typography.label, color = c.warning)
    }
}

@Composable
private fun StatusCard(title: String, body: String, accent: Color) {
    val c = DriveTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DriveTheme.dimens.buttonShape)
            .background(c.activePill)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = DriveTheme.typography.labelLarge, color = accent)
        Text(body, style = DriveTheme.typography.label, color = c.textSecondary)
    }
}

@Composable
private fun MetricTile(label: String, value: String, subtitle: String) {
    val c = DriveTheme.colors
    Column(
        modifier = Modifier
            .widthIn(min = 160.dp)
            .clip(DriveTheme.dimens.buttonShape)
            .background(c.activePill)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = DriveTheme.typography.labelSmall, color = c.textMuted)
        Text(value, style = DriveTheme.typography.eta, color = c.textPrimary)
        Text(subtitle, style = DriveTheme.typography.labelSmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun driveTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = DriveTheme.colors.textPrimary,
    unfocusedTextColor = DriveTheme.colors.textPrimary,
    focusedBorderColor = DriveTheme.colors.accent,
    unfocusedBorderColor = DriveTheme.colors.glassBorder,
    cursorColor = DriveTheme.colors.accent,
)

private fun Color.toArgbInt(): Int {
    val a = (alpha * 255f).roundToInt().coerceIn(0, 255)
    val r = (red * 255f).roundToInt().coerceIn(0, 255)
    val g = (green * 255f).roundToInt().coerceIn(0, 255)
    val b = (blue * 255f).roundToInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}
