package com.driveos.feature.dashboard

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.driveos.core.adaptive.AdaptiveLayoutInfo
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
import com.driveos.core.designsystem.component.label
import com.driveos.core.designsystem.focus.driveFocusable
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.AnimationIntensity
import com.driveos.core.model.CallState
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
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureUnit
import com.driveos.core.model.ThemeSettings
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
internal fun DockOverlayContainer(
    destination: DockDestination,
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    onEvent: (DashboardEvent) -> Unit,
    installedApps: List<LauncherAppItem>,
    onLaunchApp: (String) -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onRequestExportProfiles: () -> Unit,
    onRequestImportProfiles: (ImportMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        GlassPanel(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 980.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DriveIcon(destination.glyph(), contentDescription = null, tint = c.accent, size = 28.dp)
                        Text(destination.label(), style = DriveTheme.typography.title, color = c.textPrimary)
                    }
                    DriveIconButton(
                        glyph = DriveGlyph.CLOSE,
                        contentDescription = "Close ${destination.label()}",
                        onClick = { onEvent(DashboardEvent.CloseOverlay) },
                        filled = true,
                    )
                }
                Spacer(Modifier.height(12.dp))
                HairlineDivider()
                Spacer(Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    when (destination) {
                        DockDestination.NAVIGATION -> NavigationOverlayContent(uiState, onEvent)
                        DockDestination.MEDIA -> MediaOverlayContent(uiState, onEvent, onOpenNotificationAccess)
                        DockDestination.PHONE -> PhoneOverlayContent(uiState, onEvent, onOpenNotificationAccess)
                        DockDestination.VEHICLE -> VehicleOverlayContent(uiState, onEvent)
                        DockDestination.CAMERA -> CameraOverlayContent()
                        DockDestination.APPS -> AppsOverlayContent(uiState, installedApps, onLaunchApp)
                        DockDestination.SETTINGS -> SettingsOverlayContent(
                            uiState = uiState,
                            layoutInfo = layoutInfo,
                            onEvent = onEvent,
                            onRequestExportProfiles = onRequestExportProfiles,
                            onRequestImportProfiles = onRequestImportProfiles,
                        )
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
    onEvent: (DashboardEvent) -> Unit,
) {
    val c = DriveTheme.colors
    val keyboardAllowed = uiState.uxRestrictions.keyboardAllowed
    val maxItems = uiState.uxRestrictions.maxListItems

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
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
                    Text("Navigating to ${activeNav.destination.label}", style = DriveTheme.typography.heading, color = c.textPrimary)
                    val (dist, unit) = DashboardFormatters.formatRouteDistance(activeNav.remainingMeters, uiState.units.speed)
                    Text(
                        "${DashboardFormatters.formatEtaMinutes(activeNav.etaSeconds)} min · $dist $unit",
                        style = DriveTheme.typography.label,
                        color = c.textSecondary,
                    )
                }
                DriveButton(
                    text = "Stop",
                    glyph = DriveGlyph.CLOSE,
                    style = DriveButtonStyle.DANGER,
                    onClick = { onEvent(DashboardEvent.StopNavigation) },
                )
            }
        }

        // Search input (keyboard locked while moving per ADR-012; explicit submit per A-013)
        if (!keyboardAllowed) {
            LockoutNotice("Keyboard search is locked while moving. Select Home, Work, Favorites, or Recents below.")
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = uiState.overlay.searchQuery,
                    onValueChange = { onEvent(DashboardEvent.UpdateSearchQuery(it)) },
                    placeholder = { Text("Search address or place", color = c.textMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onEvent(DashboardEvent.SubmitSearch) }),
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                DriveButton(
                    text = if (uiState.overlay.isSearching) "Searching…" else "Search",
                    glyph = DriveGlyph.SEARCH,
                    style = DriveButtonStyle.PRIMARY,
                    enabled = !uiState.overlay.isSearching && uiState.overlay.searchQuery.isNotBlank(),
                    onClick = { onEvent(DashboardEvent.SubmitSearch) },
                )
            }
        }

        uiState.overlay.searchError?.let { err ->
            Text(err, style = DriveTheme.typography.label, color = c.warning)
        }

        // Geocode results + hand-off chooser
        if (uiState.overlay.searchResults.isNotEmpty()) {
            SectionHeader("Search Results")
            uiState.overlay.searchResults.take(maxItems).forEach { result ->
                val dest = result.toDestination(
                    id = result.providerId ?: UUID.randomUUID().toString(),
                    kind = DestinationKind.SEARCH,
                )
                DestinationActionRow(
                    destination = dest,
                    installedApps = uiState.overlay.installedNavApps,
                    onNavigate = { app -> onEvent(DashboardEvent.NavigateToDestination(dest, app)) },
                    onSaveAs = if (keyboardAllowed) {
                        { kind -> onEvent(DashboardEvent.SaveDestination(dest.copy(kind = kind))) }
                    } else {
                        null
                    },
                )
            }
        }

        // Home & Work
        SectionHeader("Home & Work")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val home = uiState.homeDestination
            if (home != null) {
                DriveButton(
                    text = "Home · ${home.label}",
                    glyph = DriveGlyph.HOME,
                    style = DriveButtonStyle.PRIMARY,
                    onClick = { onEvent(DashboardEvent.NavigateToDestination(home)) },
                )
            } else {
                Text("Home not set — search a place while parked to save as Home.", style = DriveTheme.typography.labelSmall, color = c.textMuted)
            }
            val work = uiState.workDestination
            if (work != null) {
                DriveButton(
                    text = "Work · ${work.label}",
                    glyph = DriveGlyph.WORK,
                    style = DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.NavigateToDestination(work)) },
                )
            } else {
                Text("Work not set.", style = DriveTheme.typography.labelSmall, color = c.textMuted)
            }
        }

        // Favorites
        if (uiState.favoriteDestinations.isNotEmpty()) {
            SectionHeader("Favorites")
            uiState.favoriteDestinations.take(maxItems).forEach { fav ->
                DestinationActionRow(
                    destination = fav,
                    installedApps = uiState.overlay.installedNavApps,
                    onNavigate = { app -> onEvent(DashboardEvent.NavigateToDestination(fav, app)) },
                )
            }
        }

        // Recents
        if (uiState.recentDestinations.isNotEmpty()) {
            SectionHeader("Recents")
            uiState.recentDestinations.take(maxItems).forEach { rec ->
                DestinationActionRow(
                    destination = rec,
                    installedApps = uiState.overlay.installedNavApps,
                    onNavigate = { app -> onEvent(DashboardEvent.NavigateToDestination(rec, app)) },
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
                text = "Go",
                glyph = DriveGlyph.NAVIGATION,
                style = DriveButtonStyle.PRIMARY,
                onClick = { onNavigate(null) },
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            installedApps.forEach { app ->
                DriveButton(
                    text = app.displayName(),
                    style = DriveButtonStyle.GHOST,
                    onClick = { onNavigate(app) },
                )
            }
            if (onSaveAs != null) {
                DriveButton(text = "Set Home", glyph = DriveGlyph.HOME, style = DriveButtonStyle.GHOST, onClick = { onSaveAs(DestinationKind.HOME) })
                DriveButton(text = "Set Work", glyph = DriveGlyph.WORK, style = DriveButtonStyle.GHOST, onClick = { onSaveAs(DestinationKind.WORK) })
                DriveButton(text = "Favorite", glyph = DriveGlyph.STAR, style = DriveButtonStyle.GHOST, onClick = { onSaveAs(DestinationKind.FAVORITE) })
            }
        }
    }
}

/* ------------------------------------ 2. MEDIA ------------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaOverlayContent(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    onOpenNotificationAccess: () -> Unit,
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
                Text("Notification access required", style = DriveTheme.typography.heading, color = c.warning)
                Text(
                    "Grant DriveOS Notification Listener access to read track metadata, artwork, and control Spotify, YouTube Music, Poweramp, and local players.",
                    style = DriveTheme.typography.label,
                    color = c.textSecondary,
                )
                DriveButton(
                    text = "Open Notification Access Settings",
                    glyph = DriveGlyph.SETTINGS,
                    style = DriveButtonStyle.PRIMARY,
                    onClick = onOpenNotificationAccess,
                )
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
                    text = uiState.media.track?.title ?: "No active media session",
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
                    Text("Source: ${it.label}", style = DriveTheme.typography.labelSmall, color = c.accent)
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
                contentDescription = "Previous track",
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
                contentDescription = "Next track",
                onClick = { onEvent(DashboardEvent.SendMediaCommand(MediaCommand.Next)) },
                enabled = uiState.media.canSkipNext,
                size = 64.dp,
                filled = true,
            )
        }

        // Source switcher
        if (uiState.mediaSources.isNotEmpty()) {
            SectionHeader("Active Players")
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
    onEvent: (DashboardEvent) -> Unit,
    onOpenNotificationAccess: () -> Unit,
) {
    val c = DriveTheme.colors
    val isParked = uiState.uxRestrictions.settingsEditingAllowed
    var newName by remember { mutableStateOf("") }
    var newPhone by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Call state
        when (val call = uiState.callState) {
            is CallState.Ringing -> StatusCard(
                title = "Incoming call: ${call.contactName ?: call.number ?: "Unknown"}",
                body = "Answer on your steering wheel or phone dialer.",
                accent = c.success,
            )
            is CallState.Active -> StatusCard(
                title = "Active call: ${call.contactName ?: call.number ?: "In progress"}",
                body = "Call in progress.",
                accent = c.accent,
            )
            is CallState.Unavailable -> StatusCard(
                title = "Call state unavailable",
                body = call.reason,
                accent = c.textMuted,
            )
            CallState.Idle -> Unit
        }

        SectionHeader("Favorites (One-Tap Call)")
        if (uiState.favoriteContacts.isEmpty()) {
            Text("No favorite contacts saved.", style = DriveTheme.typography.label, color = c.textMuted)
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
                                contentDescription = "Remove ${contact.name}",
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
                    placeholder = { Text("Contact name", color = c.textMuted) },
                    singleLine = true,
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newPhone,
                    onValueChange = { newPhone = it },
                    placeholder = { Text("Phone number", color = c.textMuted) },
                    singleLine = true,
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                DriveButton(
                    text = "Add",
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

        SectionHeader("Messages (Distraction-Safe)")
        if (!uiState.commsAccess.notificationAccessGranted) {
            DriveButton(
                text = "Enable Notification Access for Messages",
                glyph = DriveGlyph.MESSAGE,
                style = DriveButtonStyle.SECONDARY,
                onClick = onOpenNotificationAccess,
            )
        }
        if (!uiState.uxRestrictions.keyboardAllowed) {
            LockoutNotice("Message bodies and replies are hidden while moving.")
        }
        if (uiState.messages.isEmpty()) {
            Text("No messaging notifications.", style = DriveTheme.typography.label, color = c.textMuted)
        } else {
            uiState.messages.take(uiState.uxRestrictions.maxListItems).forEach { msg ->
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
                        .background(c.activePill)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DriveIcon(DriveGlyph.MESSAGE, contentDescription = null, tint = c.accent)
                    Column(Modifier.weight(1f)) {
                        Text("${msg.sender} · ${msg.appLabel}", style = DriveTheme.typography.labelLarge, color = c.textPrimary, maxLines = 1)
                        Text(preview, style = DriveTheme.typography.label, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!isMoving && msg.canReply) {
                        DriveButton(
                            text = "On my way",
                            style = DriveButtonStyle.SECONDARY,
                            onClick = { onEvent(DashboardEvent.ReplyMessage(msg.key, "On my way")) },
                        )
                    }
                    DriveIconButton(
                        glyph = DriveGlyph.CLOSE,
                        contentDescription = "Dismiss message",
                        onClick = { onEvent(DashboardEvent.DismissMessage(msg.key)) },
                        size = 48.dp,
                    )
                }
            }
        }
    }
}

/* ------------------------------------ 4. VEHICLE (OBD) ------------------------------------ */

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VehicleOverlayContent(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
) {
    val c = DriveTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionHeader("Live Vehicle Telemetry")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MetricTile("Speed", "${uiState.speedText} ${uiState.speedUnitLabel}", "Source: ${uiState.vehicle.speedSource.name}")
            MetricTile(
                "Gear",
                uiState.vehicle.gear.name,
                if (uiState.vehicle.gearInferred) "Inferred" else "Vehicle bus",
            )
            MetricTile(
                "Speed Limit",
                uiState.displaySpeedLimit?.let { "$it ${uiState.speedUnitLabel}" } ?: "Unknown",
                uiState.speedLimit?.source?.name ?: "No road data",
            )
            MetricTile(
                "Performance Tier",
                uiState.performancePolicy.tier.name,
                "${uiState.performancePolicy.mapMaxFps} FPS cap · ${uiState.performancePolicy.reason.name}",
            )
            MetricTile(
                "Thermal State",
                uiState.thermal.level.name,
                uiState.thermalFooterText,
            )
        }

        HairlineDivider()
        SectionHeader(
            text = "OBD-II Adapter (ELM327)",
            trailing = {
                DriveButton(
                    text = "Scan",
                    glyph = DriveGlyph.BLUETOOTH,
                    style = DriveButtonStyle.GHOST,
                    onClick = { onEvent(DashboardEvent.RefreshObdDevices) },
                )
            },
        )

        when (val conn = uiState.obdConnection) {
            ObdConnectionState.Disconnected -> {
                StatusCard(
                    title = "Not connected",
                    body = "Pair an ELM327 Bluetooth or Wi-Fi OBD-II adapter to view live RPM, coolant, and fuel gauges.",
                    accent = c.textMuted,
                )
            }
            is ObdConnectionState.Unavailable -> {
                StatusCard(title = "OBD unavailable", body = conn.reason, accent = c.warning)
            }
            is ObdConnectionState.Connecting -> {
                StatusCard(title = "Connecting to ${conn.device.name}…", body = conn.device.address, accent = c.accent)
            }
            is ObdConnectionState.Error -> {
                StatusCard(title = "Connection error", body = conn.message, accent = c.overspeed)
            }
            is ObdConnectionState.Connected -> {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Connected to ${conn.device.name} (${conn.protocol ?: "OBD-II"})", style = DriveTheme.typography.labelLarge, color = c.success)
                    DriveButton(
                        text = "Disconnect",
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
                        MetricTile("RPM", r.rpm?.toString() ?: "—", "Engine speed")
                        MetricTile(
                            "Coolant",
                            r.coolantTempC?.let { DashboardFormatters.formatTemperature(it.toFloat(), uiState.units.temperature) } ?: "—",
                            "PID 0x05",
                        )
                        MetricTile("Engine Load", r.engineLoadPct?.let { "${it.roundToInt()}%" } ?: "—", "PID 0x04")
                        MetricTile("Throttle", r.throttlePct?.let { "${it.roundToInt()}%" } ?: "—", "PID 0x11")
                        MetricTile("Fuel", r.fuelLevelPct?.let { "${it.roundToInt()}%" } ?: "—", "PID 0x2F")
                        MetricTile(
                            "Battery",
                            r.controlModuleVoltage?.let { String.format(Locale.getDefault(), "%.1f V", it) } ?: "—",
                            "Control module",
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
                        Text("${dev.transport.name} · ${dev.address}", style = DriveTheme.typography.labelSmall, color = c.textMuted)
                    }
                    DriveButton(
                        text = "Connect",
                        glyph = DriveGlyph.BLUETOOTH,
                        style = DriveButtonStyle.PRIMARY,
                        onClick = { onEvent(DashboardEvent.ConnectObd(dev)) },
                    )
                }
            }
        }
    }
}

/* ------------------------------------ 5. CAMERA (HONEST PHASE-2 HOOK) ------------------------------------ */

@Composable
private fun CameraOverlayContent() {
    val c = DriveTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(c.activePill),
            contentAlignment = Alignment.Center,
        ) {
            DriveIcon(DriveGlyph.CAMERA, contentDescription = null, tint = c.textSecondary, size = 40.dp)
        }
        Text("No camera feed connected", style = DriveTheme.typography.title, color = c.textPrimary)
        Text(
            "USB UVC reverse camera and IP/RTSP dashcam viewer are wired as Phase-2 hardware hooks. Connect a supported UVC capture adapter or configure an RTSP stream once Phase-2 camera drivers are enabled.",
            style = DriveTheme.typography.body,
            color = c.textSecondary,
        )
        StatusCard(
            title = "Reverse & Dashcam Interface Status",
            body = "Feed state: Unavailable (Phase 2 — USB UVC / IP RTSP hook). No simulated or placeholder video is rendered.",
            accent = c.textMuted,
        )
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
            LockoutNotice("App list is limited while moving to reduce driver distraction.")
        }
        val visibleApps = installedApps.take(uiState.uxRestrictions.maxListItems)
        if (visibleApps.isEmpty()) {
            Text("No launchable apps reported by PackageManager.", style = DriveTheme.typography.label, color = c.textMuted)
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
    onEvent: (DashboardEvent) -> Unit,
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
            LockoutNotice("Settings and customization are locked while moving. Park the vehicle to edit.")
        }

        // Customize Dashboard Layout CTA
        DriveButton(
            text = "Customize Dashboard Layout (${layoutInfo.mode.displayName()})",
            glyph = DriveGlyph.LAYOUT,
            style = DriveButtonStyle.PRIMARY,
            enabled = editable,
            onClick = { onEvent(DashboardEvent.OpenCustomization(layoutInfo.mode)) },
            modifier = Modifier.fillMaxWidth(),
        )

        // Live-Preview Theme Engine
        SectionHeader("Live-Preview Theme Engine")

        Text("Accent Color", style = DriveTheme.typography.labelLarge, color = c.textPrimary)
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
                "Font Scale: ${String.format(Locale.getDefault(), "%.2fx", fontScaleDraft)}",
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
                "Corner Radius Scale: ${String.format(Locale.getDefault(), "%.2fx", radiusScaleDraft)}",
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

        Text("Icon Pack", style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        SegmentedChoice(
            options = IconPack.entries,
            selected = theme.iconPack,
            label = { it.name.lowercase(Locale.ROOT).replaceFirstChar { ch -> ch.uppercase(Locale.ROOT) } },
            enabled = editable,
            onSelect = { pack -> onEvent(DashboardEvent.UpdateTheme { it.copy(iconPack = pack) }) },
        )

        Text("Animation Intensity", style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        SegmentedChoice(
            options = AnimationIntensity.entries,
            selected = theme.animationIntensity,
            label = { it.name.lowercase(Locale.ROOT).replaceFirstChar { ch -> ch.uppercase(Locale.ROOT) } },
            enabled = editable,
            onSelect = { intensity -> onEvent(DashboardEvent.UpdateTheme { it.copy(animationIntensity = intensity) }) },
        )

        Text("Day / Night Mode", style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        SegmentedChoice(
            options = DayNightMode.entries,
            selected = theme.dayNightMode,
            label = { it.name.lowercase(Locale.ROOT).replaceFirstChar { ch -> ch.uppercase(Locale.ROOT) } },
            enabled = editable,
            onSelect = { mode -> onEvent(DashboardEvent.UpdateTheme { it.copy(dayNightMode = mode) }) },
        )

        Text("Lite Mode Override", style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        SegmentedChoice(
            options = LiteModeOverride.entries,
            selected = theme.liteModeOverride,
            label = { it.name.lowercase(Locale.ROOT).replaceFirstChar { ch -> ch.uppercase(Locale.ROOT) } },
            enabled = editable,
            onSelect = { override -> onEvent(DashboardEvent.UpdateTheme { it.copy(liteModeOverride = override) }) },
        )

        DriveSwitchRow(
            label = "Frosted Glass Blur",
            supporting = "Cached downsampled blur; falls back to translucent fill in Lite Mode.",
            checked = theme.glassBlurEnabled,
            enabled = editable,
            onCheckedChange = { enabled -> onEvent(DashboardEvent.UpdateTheme { it.copy(glassBlurEnabled = enabled) }) },
        )

        HairlineDivider()

        // Units & Navigation & Speed Alerts
        SectionHeader("Units, Speed Alerts & Navigation")
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            SegmentedChoice(
                options = SpeedUnit.entries,
                selected = uiState.units.speed,
                label = { if (it == SpeedUnit.KPH) "km/h" else "mph" },
                enabled = editable,
                onSelect = { u -> onEvent(DashboardEvent.UpdateUnits { it.copy(speed = u) }) },
            )
            SegmentedChoice(
                options = TemperatureUnit.entries,
                selected = uiState.units.temperature,
                label = { if (it == TemperatureUnit.CELSIUS) "°C" else "°F" },
                enabled = editable,
                onSelect = { t -> onEvent(DashboardEvent.UpdateUnits { it.copy(temperature = t) }) },
            )
        }

        DriveSwitchRow(
            label = "24-Hour Clock",
            checked = uiState.units.use24HourClock,
            enabled = editable,
            onCheckedChange = { use24 -> onEvent(DashboardEvent.UpdateUnits { it.copy(use24HourClock = use24) }) },
        )

        DriveSwitchRow(
            label = "Speed Limit Overspeed Alert",
            supporting = "Tolerance: +${uiState.speedAlertSettings.toleranceKph} km/h",
            checked = uiState.speedAlertSettings.enabled,
            enabled = editable,
            onCheckedChange = { en -> onEvent(DashboardEvent.UpdateSpeedAlert { it.copy(enabled = en) }) },
        )

        DriveSwitchRow(
            label = "Overspeed Audio Chime",
            checked = uiState.speedAlertSettings.audioEnabled,
            enabled = editable && uiState.speedAlertSettings.enabled,
            onCheckedChange = { audio -> onEvent(DashboardEvent.UpdateSpeedAlert { it.copy(audioEnabled = audio) }) },
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Overspeed Tolerance:", style = DriveTheme.typography.label, color = c.textSecondary)
            SegmentedChoice(
                options = listOf(0, 3, 5, 10),
                selected = uiState.speedAlertSettings.toleranceKph,
                label = { "+$it" },
                enabled = editable && uiState.speedAlertSettings.enabled,
                onSelect = { tol -> onEvent(DashboardEvent.UpdateSpeedAlert { it.copy(toleranceKph = tol) }) },
            )
        }

        Text("Preferred Navigation App", style = DriveTheme.typography.labelLarge, color = c.textPrimary)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NavApp.entries.forEach { app ->
                DriveButton(
                    text = app.displayName(),
                    style = if (uiState.preferredNavApp == app) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                    enabled = editable,
                    onClick = { onEvent(DashboardEvent.SetPreferredNavApp(app)) },
                )
            }
        }

        HairlineDivider()

        // Driver / Vehicle Profiles CRUD + JSON Backup
        SectionHeader("Driver & Vehicle Profiles")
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
                        text = if (isActive) "${profile.name} (Active)" else profile.name,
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
                            text = "Activate",
                            style = DriveButtonStyle.PRIMARY,
                            enabled = editable,
                            onClick = { onEvent(DashboardEvent.SelectProfile(profile.id)) },
                        )
                    }
                    DriveIconButton(
                        glyph = DriveGlyph.CLOSE,
                        contentDescription = "Delete ${profile.name}",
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
                    placeholder = { Text("Driver name", color = c.textMuted) },
                    singleLine = true,
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newVehicleName,
                    onValueChange = { newVehicleName = it },
                    placeholder = { Text("Vehicle (e.g. Sedan)", color = c.textMuted) },
                    singleLine = true,
                    colors = driveTextFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                DriveButton(
                    text = "Create",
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
                text = "Export Backup JSON",
                glyph = DriveGlyph.EXPORT,
                style = DriveButtonStyle.SECONDARY,
                enabled = editable,
                onClick = onRequestExportProfiles,
            )
            DriveButton(
                text = "Import (Merge)",
                glyph = DriveGlyph.IMPORT,
                style = DriveButtonStyle.SECONDARY,
                enabled = editable,
                onClick = { onRequestImportProfiles(ImportMode.MERGE) },
            )
            DriveButton(
                text = "Import (Replace)",
                glyph = DriveGlyph.IMPORT,
                style = DriveButtonStyle.DANGER,
                enabled = editable,
                onClick = { onRequestImportProfiles(ImportMode.REPLACE) },
            )
        }
    }
}

/* ------------------------------------ HELPERS ------------------------------------ */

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

internal fun NavApp.displayName(): String = when (this) {
    NavApp.BUILT_IN -> "DriveOS Map"
    NavApp.GOOGLE_MAPS -> "Google Maps"
    NavApp.WAZE -> "Waze"
    NavApp.YANDEX_NAVI -> "Yandex Navi"
    NavApp.OSMAND -> "OsmAnd"
}

internal fun com.driveos.core.model.LayoutMode.displayName(): String = when (this) {
    com.driveos.core.model.LayoutMode.COMPACT_LANDSCAPE -> "Compact"
    com.driveos.core.model.LayoutMode.STANDARD_LANDSCAPE -> "Standard"
    com.driveos.core.model.LayoutMode.ULTRA_WIDE -> "Ultra-Wide"
    com.driveos.core.model.LayoutMode.PORTRAIT -> "Portrait"
    com.driveos.core.model.LayoutMode.SQUARE_FALLBACK -> "Square"
}
