package com.driveos.feature.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.driveos.core.adaptive.AdaptiveLayoutInfo
import com.driveos.core.adaptive.AdaptiveTransitionContainer
import com.driveos.core.adaptive.LayoutComposition
import com.driveos.core.adaptive.adaptiveAnimateBounds
import com.driveos.core.adaptive.contentPadding
import com.driveos.core.designsystem.component.AccentDot
import com.driveos.core.designsystem.component.Dock
import com.driveos.core.designsystem.component.DriveButton
import com.driveos.core.designsystem.component.DriveButtonStyle
import com.driveos.core.designsystem.component.DriveIcon
import com.driveos.core.designsystem.component.DriveIconButton
import com.driveos.core.designsystem.component.EtaBlock
import com.driveos.core.designsystem.component.GearSelector
import com.driveos.core.designsystem.component.HairlineDivider
import com.driveos.core.designsystem.component.MiniPlayer
import com.driveos.core.designsystem.component.NextTurnCard
import com.driveos.core.designsystem.component.QuickChip
import com.driveos.core.designsystem.component.SearchTrigger
import com.driveos.core.designsystem.component.SpeedLimitSign
import com.driveos.core.designsystem.component.SpeedReadout
import com.driveos.core.designsystem.component.StatusPill
import com.driveos.core.designsystem.component.ThermalFooter
import com.driveos.core.designsystem.component.VehicleChevron
import com.driveos.core.designsystem.component.glyph
import com.driveos.core.designsystem.component.zoneWidth
import com.driveos.core.designsystem.focus.driveFocusable
import com.driveos.core.designsystem.glass.GlassBackdropState
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.glass.LocalGlassBackdrop
import com.driveos.core.designsystem.glass.glassBackdropSource
import com.driveos.core.designsystem.glass.glassSurface
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.icon.glyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.map.DriveMap
import com.driveos.core.map.DriveMapState
import com.driveos.core.map.MapCameraMode
import com.driveos.core.map.MapSafeMargins
import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DockDestination
import com.driveos.core.model.ExternalWidgetCard
import com.driveos.core.model.ImportMode
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.NavigationState
import com.driveos.core.model.NotificationPriority
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.VoiceAssistantState
import com.driveos.core.model.WidgetArrangement
import java.util.Locale
import java.util.UUID

/**
 * Stateless adaptive dashboard supporting all 5 layout modes (Compact Landscape, Standard Landscape,
 * Ultra-Wide, Portrait, Square Fallback) and foldable postures inside a single [LookaheadScope].
 */
@Composable
fun DashboardScreen(
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
    useLiteMapRenderer: Boolean = uiState.isLiteMode,
    installedApps: List<LauncherAppItem> = emptyList(),
    permissions: AppPermissionsState = AppPermissionsState.AllGranted,
    onRequestPermissions: (PermissionGroup) -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onLaunchApp: (String) -> Unit = {},
    onOpenNotificationAccess: () -> Unit = {},
    onRequestExportProfiles: () -> Unit = {},
    onRequestImportProfiles: (ImportMode) -> Unit = {},
) {
    DriveTheme(
        themeSettings = uiState.theme,
        isNight = uiState.isNight,
        performancePolicy = uiState.performancePolicy,
        liteMode = uiState.isLiteMode,
    ) {
        val backdrop = remember { GlassBackdropState() }
        val focusManager = LocalFocusManager.current
        val glassStyle = DriveTheme.glass

        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
            AdaptiveTransitionContainer {
                val lookaheadScope = this
                val safeMargins = when {
                    layoutInfo.hingeSplit || layoutInfo.composition == LayoutComposition.PORTRAIT ->
                        MapSafeMargins(leftFraction = 0.08f, topFraction = 0.18f, rightFraction = 0.16f, bottomFraction = 0.36f)
                    layoutInfo.composition == LayoutComposition.COMPACT ->
                        MapSafeMargins(leftFraction = 0.34f, topFraction = 0.10f, rightFraction = 0.12f, bottomFraction = 0.22f)
                    layoutInfo.composition == LayoutComposition.ULTRA_WIDE ->
                        MapSafeMargins(leftFraction = 0.24f, topFraction = 0.14f, rightFraction = 0.24f, bottomFraction = 0.20f)
                    else ->
                        MapSafeMargins(leftFraction = 0.30f, topFraction = 0.14f, rightFraction = 0.10f, bottomFraction = 0.18f)
                }
                val (anchorX, anchorY) = when {
                    layoutInfo.hingeSplit || layoutInfo.composition == LayoutComposition.PORTRAIT -> {
                        val effectiveMapShare = if (layoutInfo.mode == com.driveos.core.model.LayoutMode.SQUARE_FALLBACK && layoutInfo.heightDp <= 760f) {
                            0.44f
                        } else {
                            0.62f
                        }
                        0.50f to (effectiveMapShare * 0.68f).coerceIn(0.28f, 0.44f)
                    }
                    layoutInfo.composition == LayoutComposition.COMPACT -> 0.60f to 0.62f
                    layoutInfo.composition == LayoutComposition.ULTRA_WIDE -> 0.50f to 0.65f
                    else -> 0.57f to 0.64f
                }
                val activeNavForMap = uiState.navigation as? NavigationState.Active
                val mapState = remember(
                    uiState.vehicle,
                    activeNavForMap,
                    uiState.effectiveSpeedKph,
                    uiState.theme.accentArgb,
                    uiState.isNight,
                    uiState.performancePolicy.mapMaxFps,
                    useLiteMapRenderer,
                    anchorX,
                    anchorY,
                    uiState.overlay.mapCameraMode,
                    uiState.overlay.mapCameraCommand,
                    uiState.overlay.droppedPin?.point,
                    uiState.overlay.mapStyle,
                    uiState.overlay.cameraViewPreset,
                    uiState.overlay.mapDetailLevel,
                    uiState.overlay.show3dBuildings,
                    safeMargins,
                ) {
                    DriveMapState(
                        vehicle = uiState.vehicle,
                        route = activeNavForMap?.route,
                        accentArgb = uiState.theme.accentArgb,
                        isNight = uiState.isNight,
                        followVehicle = uiState.overlay.mapCameraMode == MapCameraMode.FOLLOW_3D ||
                            uiState.overlay.mapCameraMode == MapCameraMode.FOLLOW_2D,
                        maxFps = uiState.performancePolicy.mapMaxFps,
                        useLiteRenderer = useLiteMapRenderer,
                        anchorXFraction = anchorX,
                        anchorYFraction = anchorY,
                        cameraMode = uiState.overlay.mapCameraMode,
                        cameraCommand = uiState.overlay.mapCameraCommand,
                        droppedPin = uiState.overlay.droppedPin?.point,
                        safeMargins = safeMargins,
                        mapStyle = uiState.overlay.mapStyle,
                        cameraViewPreset = uiState.overlay.cameraViewPreset,
                        mapDetailLevel = uiState.overlay.mapDetailLevel,
                        show3dBuildings = uiState.overlay.show3dBuildings,
                        remainingRouteGeometry = activeNavForMap?.remainingGeometry,
                        alternativeRoutes = activeNavForMap?.alternativeRoutes.orEmpty(),
                        nextManeuverLocation = activeNavForMap?.nextManeuver?.location,
                        distanceToNextManeuverMeters = activeNavForMap?.distanceToNextManeuverMeters,
                        snappedLocation = activeNavForMap?.snappedLocation,
                        snappedBearingDeg = activeNavForMap?.snappedBearingDeg,
                        drivingSpeedKph = uiState.effectiveSpeedKph,
                        routeTraveledMeters = activeNavForMap?.traveledMeters,
                        isOffRoute = activeNavForMap?.isOffRoute == true,
                    )
                }

                Box(
                    modifier = modifier
                        .fillMaxSize()
                        .background(DriveTheme.colors.mapBackground)
                        .onRotaryScrollEvent { ev ->
                            val delta = ev.verticalScrollPixels
                            if (delta > 0f) {
                                focusManager.moveFocus(FocusDirection.Next)
                            } else if (delta < 0f) {
                                focusManager.moveFocus(FocusDirection.Previous)
                            }
                            true
                        },
                ) {
                    // Single persistent map node across all layout modes (ADR-006: never re-created on mode change).
                    // IMPORTANT: glassBackdropSource uses GraphicsLayer.record + toImageBitmap, which only works
                    // on Compose-drawn canvases (LiteMapRenderer) and blanks out hardware MapView TextureView/SurfaceView.
                    val onMapUserGesture = remember(onEvent) { { onEvent(DashboardEvent.MapUserGesture) } }
                    val onMapLongClick = remember(onEvent) { { point: com.driveos.core.model.GeoPoint -> onEvent(DashboardEvent.MapLongPress(point)) } }
                    val onSelectAltRoute = remember(onEvent) { { idx: Int -> onEvent(DashboardEvent.SelectAlternativeRoute(idx)) } }
                    key("drive_map_canvas") {
                        DriveMap(
                            state = mapState,
                            modifier = Modifier.fillMaxSize(),
                            composeCanvasModifier = Modifier.glassBackdropSource(backdrop, glassStyle),
                            onUserGesture = onMapUserGesture,
                            onMapLongClick = onMapLongClick,
                            onSelectAlternativeRoute = onSelectAltRoute,
                        )
                    }

                    val arrangement = uiState.arrangementFor(layoutInfo.mode)
                    val isPhonePortrait = layoutInfo.composition == LayoutComposition.PORTRAIT && layoutInfo.widthDp < 580f
                    val margin = when {
                        isPhonePortrait -> 14.dp
                        layoutInfo.composition == LayoutComposition.COMPACT -> DriveTheme.dimens.compactOuterMargin
                        else -> DriveTheme.dimens.outerMargin
                    }
                    val pad = layoutInfo.safeInsets.contentPadding(margin)

                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(start = pad.start, top = pad.top, end = pad.end, bottom = pad.bottom),
                    ) {
                        when {
                            layoutInfo.hingeSplit && layoutInfo.hinge != null -> {
                                PortraitDashboardLayout(
                                    uiState = uiState,
                                    layoutInfo = layoutInfo,
                                    arrangement = arrangement,
                                    lookaheadScope = lookaheadScope,
                                    onEvent = onEvent,
                                )
                            }
                            layoutInfo.twoPane && layoutInfo.hinge != null -> {
                                BookTwoPaneLayout(
                                    uiState = uiState,
                                    layoutInfo = layoutInfo,
                                    arrangement = arrangement,
                                    lookaheadScope = lookaheadScope,
                                    onEvent = onEvent,
                                )
                            }
                            layoutInfo.composition == LayoutComposition.COMPACT -> {
                                CompactLandscapeLayout(
                                    uiState = uiState,
                                    layoutInfo = layoutInfo,
                                    arrangement = arrangement,
                                    lookaheadScope = lookaheadScope,
                                    onEvent = onEvent,
                                )
                            }
                            layoutInfo.composition == LayoutComposition.ULTRA_WIDE -> {
                                UltraWideDashboardLayout(
                                    uiState = uiState,
                                    layoutInfo = layoutInfo,
                                    arrangement = arrangement,
                                    lookaheadScope = lookaheadScope,
                                    onEvent = onEvent,
                                )
                            }
                            layoutInfo.composition == LayoutComposition.PORTRAIT -> {
                                PortraitDashboardLayout(
                                    uiState = uiState,
                                    layoutInfo = layoutInfo,
                                    arrangement = arrangement,
                                    lookaheadScope = lookaheadScope,
                                    onEvent = onEvent,
                                )
                            }
                            else -> {
                                StandardLandscapeLayout(
                                    uiState = uiState,
                                    layoutInfo = layoutInfo,
                                    arrangement = arrangement,
                                    lookaheadScope = lookaheadScope,
                                    onEvent = onEvent,
                                )
                            }
                        }

                        // Dropped Pin floating action sheet (long-press anywhere on the map).
                        val droppedPin = uiState.overlay.droppedPin
                        if (droppedPin != null && uiState.overlay.activeDockOverlay == null) {
                            DroppedPinCard(
                                pin = droppedPin,
                                onEvent = onEvent,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = if (isPhonePortrait) 210.dp else DriveTheme.dimens.dockTarget + 18.dp)
                                    .widthIn(max = 480.dp),
                            )
                        }

                        // Landscape Alternative Route switcher pills (Portrait renders them directly below the top turn banner).
                        if (!isPhonePortrait &&
                            layoutInfo.composition != LayoutComposition.PORTRAIT &&
                            activeNavForMap != null &&
                            uiState.overlay.showNavExtraDetails &&
                            activeNavForMap.alternativeRoutes.isNotEmpty() &&
                            uiState.overlay.activeDockOverlay == null &&
                            !uiState.overlay.showTurnStepsSheet
                        ) {
                            AlternativeRoutesRow(
                                activeNav = activeNavForMap,
                                speedUnit = uiState.units.speed,
                                onSelectAlternative = { idx -> onEvent(DashboardEvent.SelectAlternativeRoute(idx)) },
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 64.dp),
                            )
                        }

                        // Expandable Turn-by-Turn Route Steps Sheet (triggered by tapping top turn banner or info panel maneuver).
                        if (activeNavForMap != null &&
                            uiState.overlay.showTurnStepsSheet &&
                            uiState.overlay.activeDockOverlay == null
                        ) {
                            TurnStepsOverlayCard(
                                activeNav = activeNavForMap,
                                speedUnit = uiState.units.speed,
                                onClose = { onEvent(DashboardEvent.ToggleTurnSteps) },
                                modifier = Modifier
                                    .align(if (isPhonePortrait) Alignment.BottomCenter else Alignment.CenterStart)
                                    .padding(bottom = if (isPhonePortrait) 78.dp else DriveTheme.dimens.dockTarget + 18.dp)
                                    .widthIn(max = if (isPhonePortrait) 520.dp else 440.dp),
                            )
                        }

                        // Arrival confirmation banner when reaching the destination.
                        val arrived = uiState.navigation as? NavigationState.Arrived
                        if (arrived != null && uiState.overlay.activeDockOverlay == null) {
                            ArrivedOverlayCard(
                                destinationLabel = arrived.destination.label,
                                onDone = { onEvent(DashboardEvent.StopNavigation) },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = if (isPhonePortrait) 210.dp else DriveTheme.dimens.dockTarget + 22.dp)
                                    .widthIn(max = 460.dp),
                            )
                        }

                        // Floating 1-tap GPS permission prompt when location access has not been granted yet.
                        if (!permissions.locationGranted &&
                            uiState.overlay.activeDockOverlay == null &&
                            !uiState.overlay.isCustomizingLayout
                        ) {
                            LocationPermissionPill(
                                onRequestLocation = { onRequestPermissions(PermissionGroup.LOCATION) },
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = if (isPhonePortrait) 78.dp else 56.dp),
                            )
                        }

                        // Overspeed visual alert banner (essential widget).
                        if (uiState.overspeedAlert.isOverspeed) {
                            OverspeedAlertBanner(
                                uiState = uiState,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = if (isPhonePortrait) 78.dp else 56.dp),
                            )
                        }

                        // Dock destination overlay modal (floating side-sheet on landscape, bottom-sheet on portrait).
                        val activeOverlay = uiState.overlay.activeDockOverlay
                        if (activeOverlay != null) {
                            DockOverlayContainer(
                                destination = activeOverlay,
                                uiState = uiState,
                                layoutInfo = layoutInfo,
                                onEvent = onEvent,
                                installedApps = installedApps,
                                permissions = permissions,
                                onRequestPermissions = onRequestPermissions,
                                onOpenAppSettings = onOpenAppSettings,
                                onLaunchApp = onLaunchApp,
                                onOpenNotificationAccess = onOpenNotificationAccess,
                                onRequestExportProfiles = onRequestExportProfiles,
                                onRequestImportProfiles = onRequestImportProfiles,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(bottom = if (isPhonePortrait) 74.dp else DriveTheme.dimens.dockTarget + 16.dp),
                            )
                        }

                        // Per-mode Drag-and-Drop Customization Editor.
                        if (uiState.overlay.isCustomizingLayout) {
                            CustomizationEditorOverlay(
                                uiState = uiState,
                                onEvent = onEvent,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        // Floating glass Voice Assistant Pill (Listening / Processing / Executed).
                        if (uiState.voiceState !is VoiceAssistantState.Idle) {
                            VoiceAssistantPill(
                                uiState = uiState,
                                onEvent = onEvent,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = if (isPhonePortrait) 78.dp else DriveTheme.dimens.dockTarget + 20.dp)
                                    .widthIn(max = 560.dp),
                            )
                        }

                        // Transient banner (lockout warnings, backup results, handoff status).
                        val banner = uiState.overlay.bannerMessage?.asString()
                        if (banner != null) {
                            StatusToastBanner(
                                message = banner,
                                onDismiss = { onEvent(DashboardEvent.DismissBanner) },
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactLandscapeLayout(
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    arrangement: WidgetArrangement,
    lookaheadScope: LookaheadScope,
    onEvent: (DashboardEvent) -> Unit,
) {
    val isTiny = minOf(layoutInfo.widthDp, layoutInfo.heightDp) < 320f
    Box(Modifier.fillMaxSize().semantics { testTag = "layout_compact_landscape" }) {
        // Single compact glass info card on left; secondary widgets collapsed.
        key("info_panel") {
            DashboardInfoPanel(
                uiState = uiState,
                compact = true,
                onEvent = onEvent,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .widthIn(min = 240.dp, max = 300.dp)
                    .padding(bottom = DriveTheme.dimens.dockTarget + 16.dp)
                    .adaptiveAnimateBounds(lookaheadScope),
            )
        }

        if (!isTiny && arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
            key("status_pill") {
                StatusPill(
                    clock = uiState.clockText,
                    temperature = uiState.outsideTempText,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
        }

        if (!isTiny) {
            MapControlStack(
                uiState = uiState,
                onEvent = onEvent,
                compact = true,
                showThemeToggle = false,
                showZoomCapsule = layoutInfo.heightDp >= 540f,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(top = 36.dp, bottom = 16.dp),
            )
        }

        key("dock") {
            AdaptiveDock(
                selected = uiState.overlay.activeDockOverlay,
                availableWidthDp = layoutInfo.widthDp,
                isTiny = isTiny,
                showLabels = false,
                onSelect = { onEvent(DashboardEvent.SelectDock(it)) },
                onLongPress = { onEvent(DashboardEvent.TriggerVoice) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .adaptiveAnimateBounds(lookaheadScope),
            )
        }
    }
}

@Composable
private fun StandardLandscapeLayout(
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    arrangement: WidgetArrangement,
    lookaheadScope: LookaheadScope,
    onEvent: (DashboardEvent) -> Unit,
) {
    val d = DriveTheme.dimens
    Box(Modifier.fillMaxSize().semantics { testTag = "layout_standard_landscape" }) {
        // Left glass info panel
        key("info_panel") {
            DashboardInfoPanel(
                uiState = uiState,
                compact = layoutInfo.heightDp < 680f,
                onEvent = onEvent,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .width(d.infoPanelWidth)
                    .padding(bottom = d.dockTarget + 20.dp)
                    .adaptiveAnimateBounds(lookaheadScope),
            )
        }

        // Top-center status pill (anchored right of info panel on 1280dp displays so top-right search+mic+chips never overlap)
        if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
            key("status_pill") {
                val statusMod = if (layoutInfo.widthDp < 1440f) {
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(start = d.infoPanelWidth + d.gutter)
                        .adaptiveAnimateBounds(lookaheadScope)
                } else {
                    Modifier
                        .align(Alignment.TopCenter)
                        .adaptiveAnimateBounds(lookaheadScope)
                }
                StatusPill(
                    clock = uiState.clockText,
                    temperature = uiState.outsideTempText,
                    modifier = statusMod,
                )
            }
        }

        // Top-right search + Home/Work chips
        if (arrangement.isVisible(DashboardWidget.SEARCH_BAR) || arrangement.isVisible(DashboardWidget.QUICK_DESTINATIONS)) {
            key("search_and_chips") {
                SearchAndQuickChipsBar(
                    uiState = uiState,
                    showSearch = arrangement.isVisible(DashboardWidget.SEARCH_BAR),
                    showChips = arrangement.isVisible(DashboardWidget.QUICK_DESTINATIONS),
                    compact = layoutInfo.widthDp < 1180f,
                    onEvent = onEvent,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
        }

        // Floating interactive map controls on right edge between top chips and bottom mini-player
        MapControlStack(
            uiState = uiState,
            onEvent = onEvent,
            compact = layoutInfo.heightDp < 740f,
            showThemeToggle = layoutInfo.heightDp >= 740f,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(top = 12.dp, bottom = 36.dp),
        )

        // Bottom-right mini media player (cleanly separated from bottom-center dock)
        if (arrangement.isVisible(DashboardWidget.MEDIA_PLAYER)) {
            val stackAboveDock = layoutInfo.widthDp < 1200f
            key("mini_player") {
                DashboardMiniPlayer(
                    uiState = uiState,
                    onEvent = onEvent,
                    showNextButton = layoutInfo.widthDp >= 1400f,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = if (stackAboveDock) d.dockTarget + 16.dp else 0.dp)
                        .widthIn(min = 240.dp, max = if (layoutInfo.widthDp < 1400f) 296.dp else d.miniPlayerWidth)
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
        }

        // Bottom-center 7-destination dock
        key("dock") {
            AdaptiveDock(
                selected = uiState.overlay.activeDockOverlay,
                availableWidthDp = layoutInfo.widthDp,
                isTiny = layoutInfo.collapseSecondary,
                showLabels = layoutInfo.widthDp >= 1360f,
                onSelect = { onEvent(DashboardEvent.SelectDock(it)) },
                onLongPress = { onEvent(DashboardEvent.TriggerVoice) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = d.dockMaxWidth)
                    .adaptiveAnimateBounds(lookaheadScope),
            )
        }
    }
}

@Composable
private fun UltraWideDashboardLayout(
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    arrangement: WidgetArrangement,
    lookaheadScope: LookaheadScope,
    onEvent: (DashboardEvent) -> Unit,
) {
    val d = DriveTheme.dimens
    val zoneWidth = minOf(d.ultraWideZoneMaxWidth, (layoutInfo.widthDp * 0.28f).dp)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTag = "layout_ultra_wide" },
        horizontalArrangement = Arrangement.spacedBy(d.gutter),
    ) {
        // Zone 1 (Left): Info panel with max-width constraint (<= 400dp)
        Column(
            modifier = Modifier
                .width(zoneWidth)
                .zoneWidth(d.ultraWideZoneMaxWidth)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(d.gutter),
        ) {
            key("info_panel") {
                DashboardInfoPanel(
                    uiState = uiState,
                    compact = layoutInfo.heightDp < 600f,
                    onEvent = onEvent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
        }

        // Zone 2 (Center): Open map view + top bar + interactive map controls + centered dock (<= 720dp)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                key("status_pill") {
                    StatusPill(
                        clock = uiState.clockText,
                        temperature = uiState.outsideTempText,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .adaptiveAnimateBounds(lookaheadScope),
                    )
                }
            }

            if (arrangement.isVisible(DashboardWidget.SEARCH_BAR) || arrangement.isVisible(DashboardWidget.QUICK_DESTINATIONS)) {
                key("search_and_chips") {
                    SearchAndQuickChipsBar(
                        uiState = uiState,
                        showSearch = arrangement.isVisible(DashboardWidget.SEARCH_BAR),
                        showChips = arrangement.isVisible(DashboardWidget.QUICK_DESTINATIONS),
                        compact = layoutInfo.widthDp < 1500f,
                        onEvent = onEvent,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .adaptiveAnimateBounds(lookaheadScope),
                    )
                }
            }

            MapControlStack(
                uiState = uiState,
                onEvent = onEvent,
                compact = true,
                showThemeToggle = true,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(bottom = 32.dp),
            )

            key("dock") {
                AdaptiveDock(
                    selected = uiState.overlay.activeDockOverlay,
                    availableWidthDp = layoutInfo.widthDp - zoneWidth.value * 2f - 64f,
                    isTiny = layoutInfo.collapseSecondary,
                    showLabels = layoutInfo.widthDp >= 1600f,
                    onSelect = { onEvent(DashboardEvent.SelectDock(it)) },
                    onLongPress = { onEvent(DashboardEvent.TriggerVoice) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .widthIn(max = d.dockMaxWidth)
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
        }

        // Zone 3 (Right): Media + secondary widgets with max-width constraint (<= 400dp), ordered by WidgetArrangement
        Column(
            modifier = Modifier
                .width(zoneWidth)
                .zoneWidth(d.ultraWideZoneMaxWidth)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(d.gutter),
        ) {
            val rightWidgets = arrangement.orderedVisibleWidgets.filter {
                it == DashboardWidget.MEDIA_PLAYER ||
                    it == DashboardWidget.QUICK_CALLS ||
                    it == DashboardWidget.MESSAGES ||
                    it == DashboardWidget.VEHICLE_GAUGES
            }
            rightWidgets.forEach { widget ->
                when (widget) {
                    DashboardWidget.MEDIA_PLAYER -> key("mini_player") {
                        DashboardMiniPlayer(
                            uiState = uiState,
                            onEvent = onEvent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .adaptiveAnimateBounds(lookaheadScope),
                        )
                    }
                    DashboardWidget.QUICK_CALLS -> key("quick_calls") {
                        QuickCallsWidgetCard(
                            uiState = uiState,
                            onEvent = onEvent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .adaptiveAnimateBounds(lookaheadScope),
                        )
                    }
                    DashboardWidget.MESSAGES -> key("messages_card") {
                        MessagesWidgetCard(
                            uiState = uiState,
                            onEvent = onEvent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .adaptiveAnimateBounds(lookaheadScope),
                        )
                    }
                    DashboardWidget.VEHICLE_GAUGES -> key("vehicle_gauges_card") {
                        VehicleGaugesMiniCard(
                            uiState = uiState,
                            onOpenVehicle = { onEvent(DashboardEvent.SelectDock(DockDestination.VEHICLE)) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .adaptiveAnimateBounds(lookaheadScope),
                        )
                    }
                    else -> Unit
                }
            }
            uiState.drivingSafeExternalWidgets.forEach { card ->
                key("external_widget_${card.pluginId}") {
                    ExternalWidgetGlassCard(
                        card = card,
                        modifier = Modifier
                            .fillMaxWidth()
                            .adaptiveAnimateBounds(lookaheadScope),
                    )
                }
            }
        }
    }
}

/** Foldable Book Posture (ADR-005 P2): start pane = map, hinge gutter dead zone, end pane = info + media + dock. */
@Composable
private fun BookTwoPaneLayout(
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    arrangement: WidgetArrangement,
    lookaheadScope: LookaheadScope,
    onEvent: (DashboardEvent) -> Unit,
) {
    val hinge = layoutInfo.hinge ?: return
    val d = DriveTheme.dimens
    val startPaneWidth = hinge.hingeStartDp.coerceAtLeast(160f).dp
    val hingeGap = (hinge.hingeEndDp - hinge.hingeStartDp).coerceAtLeast(16f).dp

    Row(Modifier.fillMaxSize().semantics { testTag = "layout_book_two_pane" }) {
        // Start pane: map + status pill + map controls
        Box(Modifier.width(startPaneWidth).fillMaxHeight()) {
            if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                StatusPill(
                    clock = uiState.clockText,
                    temperature = uiState.outsideTempText,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }
            MapControlStack(
                uiState = uiState,
                onEvent = onEvent,
                compact = true,
                showThemeToggle = false,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
        Spacer(Modifier.width(hingeGap))
        // End pane: info panel stacked over media + centered dock
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(d.gutter),
            ) {
                DashboardInfoPanel(
                    uiState = uiState,
                    compact = true,
                    onEvent = onEvent,
                    modifier = Modifier.fillMaxWidth().adaptiveAnimateBounds(lookaheadScope),
                )
                if (arrangement.isVisible(DashboardWidget.MEDIA_PLAYER)) {
                    DashboardMiniPlayer(
                        uiState = uiState,
                        onEvent = onEvent,
                        modifier = Modifier.fillMaxWidth().adaptiveAnimateBounds(lookaheadScope),
                    )
                }
            }
            Spacer(Modifier.height(d.gutter))
            AdaptiveDock(
                selected = uiState.overlay.activeDockOverlay,
                availableWidthDp = (layoutInfo.widthDp - hinge.hingeEndDp).coerceAtLeast(240f),
                isTiny = layoutInfo.collapseSecondary,
                showLabels = false,
                onSelect = { onEvent(DashboardEvent.SelectDock(it)) },
                onLongPress = { onEvent(DashboardEvent.TriggerVoice) },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

/**
 * Portrait (open ~62% top map with CarPlay/Tesla top guidance banner + right-edge floating map controls,
 * slim bottom driving strip + media + zero-clip symmetrical dock) + Square-Portrait + Tabletop Hinge-Split.
 */
@Composable
private fun PortraitDashboardLayout(
    uiState: DashboardUiState,
    layoutInfo: AdaptiveLayoutInfo,
    arrangement: WidgetArrangement,
    lookaheadScope: LookaheadScope,
    onEvent: (DashboardEvent) -> Unit,
) {
    val isShortSquare = layoutInfo.mode == com.driveos.core.model.LayoutMode.SQUARE_FALLBACK && layoutInfo.heightDp <= 760f
    val isPhoneWidth = layoutInfo.widthDp < 580f
    val activeNav = uiState.navigation as? NavigationState.Active
    val showTopNavBanner = activeNav != null && !isShortSquare
    val hingeGap = if (layoutInfo.hingeSplit && layoutInfo.hinge != null) {
        (layoutInfo.hinge!!.hingeEndDp - layoutInfo.hinge!!.hingeStartDp).coerceAtLeast(12f).dp
    } else {
        8.dp
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .semantics {
                testTag = if (layoutInfo.mode == com.driveos.core.model.LayoutMode.SQUARE_FALLBACK) {
                    "layout_square_fallback"
                } else {
                    "layout_portrait"
                }
            },
    ) {
        // Top Map Zone (~62–66% of phone screen!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            Column(
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showTopNavBanner && activeNav != null) {
                    // Prominent CarPlay/Tesla Turn-by-Turn Top Guidance Card (tap maneuver to view all steps)
                    ActiveNavTopBanner(
                        activeNav = activeNav,
                        speedUnit = uiState.units.speed,
                        showExtraDetails = uiState.overlay.showNavExtraDetails,
                        onToggleSteps = { onEvent(DashboardEvent.ToggleTurnSteps) },
                        onOpenSearch = { onEvent(DashboardEvent.OpenSearch) },
                        onStop = { onEvent(DashboardEvent.StopNavigation) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (uiState.overlay.showNavExtraDetails &&
                        activeNav.alternativeRoutes.isNotEmpty() &&
                        !uiState.overlay.showTurnStepsSheet
                    ) {
                        AlternativeRoutesRow(
                            activeNav = activeNav,
                            speedUnit = uiState.units.speed,
                            onSelectAlternative = { idx -> onEvent(DashboardEvent.SelectAlternativeRoute(idx)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            key("status_pill") {
                                StatusPill(
                                    clock = uiState.clockText,
                                    temperature = uiState.outsideTempText,
                                    modifier = Modifier.adaptiveAnimateBounds(lookaheadScope),
                                )
                            }
                            DriveIconButton(
                                glyph = DriveGlyph.MIC,
                                contentDescription = stringResource(R.string.voice_trigger_desc),
                                onClick = { onEvent(DashboardEvent.TriggerVoice) },
                                filled = uiState.voiceState is VoiceAssistantState.Listening,
                                size = 46.dp,
                                modifier = Modifier.glassSurface(CircleShape),
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (arrangement.isVisible(DashboardWidget.SEARCH_BAR)) {
                            key("search_bar") {
                                SearchTrigger(
                                    onClick = { onEvent(DashboardEvent.OpenSearch) },
                                    label = if (isPhoneWidth) {
                                        stringResource(R.string.dashboard_where_to)
                                    } else {
                                        stringResource(R.string.dashboard_where_to)
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .adaptiveAnimateBounds(lookaheadScope),
                                )
                            }
                            DriveIconButton(
                                glyph = DriveGlyph.MIC,
                                contentDescription = stringResource(R.string.voice_trigger_desc),
                                onClick = { onEvent(DashboardEvent.TriggerVoice) },
                                filled = uiState.voiceState is VoiceAssistantState.Listening,
                                size = if (isPhoneWidth) 52.dp else DriveTheme.dimens.minTouchTarget,
                                modifier = Modifier.glassSurface(CircleShape),
                            )
                        }
                        if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                            key("status_pill") {
                                StatusPill(
                                    clock = uiState.clockText,
                                    temperature = uiState.outsideTempText,
                                    modifier = Modifier.adaptiveAnimateBounds(lookaheadScope),
                                )
                            }
                        }
                    }
                    if (!isShortSquare && arrangement.isVisible(DashboardWidget.QUICK_DESTINATIONS)) {
                        QuickChipsRow(
                            uiState = uiState,
                            onEvent = onEvent,
                            compact = isPhoneWidth,
                            includePoiShortcuts = isPhoneWidth,
                        )
                    }
                }
            }

            // Floating interactive map controls on right edge of the live map window
            MapControlStack(
                uiState = uiState,
                onEvent = onEvent,
                compact = true,
                showThemeToggle = !isShortSquare,
                showZoomCapsule = !isShortSquare,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = 8.dp),
            )
        }

        Spacer(Modifier.height(hingeGap))

        // Bottom Driving Zone: sleek compact telemetry + slim media + zero-clip dock
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            key("info_panel") {
                DashboardInfoPanel(
                    uiState = uiState,
                    compact = true,
                    horizontalSummary = true,
                    hideNextTurnInCard = showTopNavBanner,
                    onEvent = onEvent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
            if (arrangement.isVisible(DashboardWidget.MEDIA_PLAYER) && !isShortSquare) {
                key("mini_player") {
                    DashboardMiniPlayer(
                        uiState = uiState,
                        onEvent = onEvent,
                        showNextButton = layoutInfo.widthDp >= 520f,
                        compact = isPhoneWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .adaptiveAnimateBounds(lookaheadScope),
                    )
                }
            }

            key("dock") {
                AdaptiveDock(
                    selected = uiState.overlay.activeDockOverlay,
                    availableWidthDp = layoutInfo.widthDp,
                    isTiny = layoutInfo.collapseSecondary,
                    showLabels = false,
                    onSelect = { onEvent(DashboardEvent.SelectDock(it)) },
                    onLongPress = { onEvent(DashboardEvent.TriggerVoice) },
                    modifier = Modifier
                        .then(if (isPhoneWidth) Modifier.fillMaxWidth() else Modifier)
                        .align(Alignment.CenterHorizontally)
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
        }
    }
}

/**
 * Cockpit Info Panel: Speed + SpeedLimitSign, Gear row (P R N D), next-turn guidance, ETA with 1-tap
 * route overview/stop actions. Thermal footer is hidden during nominal operation and only shown on thermal warning.
 */
@Composable
internal fun DashboardInfoPanel(
    uiState: DashboardUiState,
    compact: Boolean,
    modifier: Modifier = Modifier,
    horizontalSummary: Boolean = false,
    hideNextTurnInCard: Boolean = false,
    onEvent: ((DashboardEvent) -> Unit)? = null,
) {
    val d = DriveTheme.dimens
    val c = DriveTheme.colors
    val activeNav = uiState.navigation as? NavigationState.Active

    GlassPanel(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(if (horizontalSummary) 12.dp else if (compact) 16.dp else d.panelPadding),
            verticalArrangement = Arrangement.spacedBy(if (horizontalSummary) 8.dp else if (compact) 10.dp else 14.dp),
        ) {
            if (horizontalSummary) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SpeedReadout(
                            speed = uiState.speedText,
                            unit = uiState.speedUnitLabel,
                            overspeed = uiState.overspeedAlert.isOverspeed,
                            compact = true,
                        )
                        SpeedLimitSign(
                            limit = uiState.displaySpeedLimit,
                            size = 44.dp,
                            pulsing = uiState.overspeedAlert.isOverspeed,
                        )
                    }
                    if (hideNextTurnInCard && activeNav != null) {
                        // Sleek inline ETA + Arrival + active gear badge when turn banner is at top of map
                        val (remDist, remUnit) = DashboardFormatters.formatRouteDistance(
                            activeNav.remainingMeters,
                            uiState.units.speed,
                        )
                        val arrivalText = DashboardFormatters.formatClock(
                            activeNav.arrivalEpochMs,
                            uiState.units.use24HourClock,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = stringResource(
                                        R.string.dashboard_eta_min_short,
                                        DashboardFormatters.formatEtaMinutes(activeNav.etaSeconds).toIntOrNull() ?: 1,
                                    ),
                                    style = DriveTheme.typography.eta,
                                    color = c.accent,
                                    maxLines = 1,
                                )
                                Text(
                                    text = "$remDist $remUnit · $arrivalText",
                                    style = DriveTheme.typography.labelSmall,
                                    color = c.textSecondary,
                                    maxLines = 1,
                                )
                            }
                            if (uiState.vehicle.gear != com.driveos.core.model.Gear.UNKNOWN) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 34.dp, height = 34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(c.activePill),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = uiState.vehicle.gear.name,
                                        style = DriveTheme.typography.labelLarge,
                                        color = if (uiState.vehicle.gearInferred) c.textPrimary else c.accent,
                                    )
                                }
                            }
                        }
                    } else {
                        GearSelector(
                            active = uiState.vehicle.gear,
                            inferred = uiState.vehicle.gearInferred,
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SpeedReadout(
                        speed = uiState.speedText,
                        unit = uiState.speedUnitLabel,
                        overspeed = uiState.overspeedAlert.isOverspeed,
                        compact = compact,
                    )
                    SpeedLimitSign(
                        limit = uiState.displaySpeedLimit,
                        size = if (compact) 54.dp else d.speedSignSize,
                        pulsing = uiState.overspeedAlert.isOverspeed,
                    )
                }

                GearSelector(
                    active = uiState.vehicle.gear,
                    inferred = uiState.vehicle.gearInferred,
                )
            }

            if (activeNav != null && !hideNextTurnInCard) {
                HairlineDivider()
                val next = activeNav.nextManeuver
                if (horizontalSummary) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (onEvent != null) {
                                    Modifier.driveFocusable(RoundedCornerShape(12.dp), onClick = {
                                        onEvent(DashboardEvent.ToggleTurnSteps)
                                    })
                                } else {
                                    Modifier
                                },
                            ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (next != null) {
                            val distMeters = activeNav.distanceToNextManeuverMeters ?: next.distanceMeters
                            val (distVal, distUnit) = DashboardFormatters.formatShortDistance(distMeters, uiState.units.speed)
                            NextTurnCard(
                                maneuver = next.type,
                                distance = distVal,
                                distanceUnit = distUnit,
                                street = next.streetName ?: activeNav.destination.label,
                                compact = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        val (remDist, remUnit) = DashboardFormatters.formatRouteDistance(
                            activeNav.remainingMeters,
                            uiState.units.speed,
                        )
                        Text(
                            text = stringResource(
                                R.string.dashboard_eta_dist_inline,
                                DashboardFormatters.formatEtaMinutes(activeNav.etaSeconds),
                                remDist,
                                remUnit,
                            ),
                            style = DriveTheme.typography.labelLarge,
                            color = c.textSecondary,
                            maxLines = 1,
                        )
                    }
                } else {
                    if (next != null) {
                        val distMeters = activeNav.distanceToNextManeuverMeters ?: next.distanceMeters
                        val (distVal, distUnit) = DashboardFormatters.formatShortDistance(distMeters, uiState.units.speed)
                        val exitSuffix = next.exitNumber?.let { " · ${stringResource(R.string.nav_roundabout_exit, it)}" }.orEmpty()
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (onEvent != null) {
                                        Modifier.driveFocusable(RoundedCornerShape(14.dp), onClick = {
                                            onEvent(DashboardEvent.ToggleTurnSteps)
                                        })
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            NextTurnCard(
                                maneuver = next.type,
                                distance = distVal,
                                distanceUnit = distUnit,
                                street = (next.streetName ?: activeNav.destination.label) + exitSuffix,
                                compact = compact,
                            )
                        }
                    }
                    val following = activeNav.followingManeuver
                    if (following != null && !compact && uiState.overlay.showNavExtraDetails) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.activePill)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.nav_then_prefix),
                                style = DriveTheme.typography.labelSmall,
                                color = c.textMuted,
                            )
                            DriveIcon(
                                glyph = following.type.glyph(),
                                contentDescription = null,
                                tint = c.accent,
                                size = 18.dp,
                            )
                            Text(
                                text = following.streetName?.takeIf { it.isNotBlank() }
                                    ?: following.exitNumber?.let { stringResource(R.string.nav_roundabout_exit, it) }
                                    ?: "",
                                style = DriveTheme.typography.labelSmall,
                                color = c.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (activeNav.isOffRoute) {
                        Text(
                            text = stringResource(R.string.nav_recalculating),
                            style = DriveTheme.typography.labelSmall,
                            color = c.warning,
                            maxLines = 1,
                        )
                    } else if (activeNav.isSimulated) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(c.accent.copy(alpha = 0.22f))
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.nav_simulation_badge),
                                style = DriveTheme.typography.labelSmall,
                                color = c.accent,
                                maxLines = 1,
                            )
                        }
                    }
                    if (!compact) {
                        HairlineDivider()
                        val (remDist, remUnit) = DashboardFormatters.formatRouteDistance(
                            activeNav.remainingMeters,
                            uiState.units.speed,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            EtaBlock(
                                minutes = DashboardFormatters.formatEtaMinutes(activeNav.etaSeconds),
                                distance = remDist,
                                arrival = DashboardFormatters.formatClock(
                                    activeNav.arrivalEpochMs,
                                    uiState.units.use24HourClock,
                                ),
                                distanceUnit = remUnit,
                            )
                            if (onEvent != null) {
                                DriveIconButton(
                                    glyph = DriveGlyph.CLOSE,
                                    contentDescription = stringResource(R.string.nav_stop),
                                    onClick = { onEvent(DashboardEvent.StopNavigation) },
                                    filled = true,
                                    tint = c.overspeed,
                                    size = 44.dp,
                                )
                            }
                        }
                    }
                }
            } else if (activeNav == null && !compact) {
                HairlineDivider()
                Text(
                    text = stringResource(R.string.dashboard_ready_to_navigate),
                    style = DriveTheme.typography.labelLarge,
                    color = c.textSecondary,
                    maxLines = 1,
                )
                Text(
                    text = stringResource(R.string.dashboard_tap_where_to_begin),
                    style = DriveTheme.typography.labelSmall,
                    color = c.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Keep cockpit spotless during normal driving; only surface thermal indicator if device is actually warming.
            if (uiState.isThermalWarning) {
                ThermalFooter(
                    text = uiState.localizedThermalFooterText(),
                    warning = true,
                )
            }
        }
    }
}

@Composable
private fun SearchAndQuickChipsBar(
    uiState: DashboardUiState,
    showSearch: Boolean,
    showChips: Boolean,
    compact: Boolean,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showSearch) {
            SearchTrigger(
                onClick = { onEvent(DashboardEvent.OpenSearch) },
                label = if (compact) {
                    stringResource(R.string.dashboard_search_short)
                } else {
                    stringResource(R.string.dashboard_where_to)
                },
            )
            DriveIconButton(
                glyph = DriveGlyph.MIC,
                contentDescription = stringResource(R.string.voice_trigger_desc),
                onClick = { onEvent(DashboardEvent.TriggerVoice) },
                filled = uiState.voiceState is VoiceAssistantState.Listening,
                size = DriveTheme.dimens.minTouchTarget,
                modifier = Modifier.glassSurface(CircleShape),
            )
        }
        if (showChips) {
            QuickChipsRow(uiState = uiState, onEvent = onEvent)
        }
    }
}

@Composable
private fun QuickChipsRow(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    includePoiShortcuts: Boolean = false,
) {
    val homeEta = uiState.quickEtas
        .firstOrNull { it.destination.kind == DestinationKind.HOME }
        ?.etaMinutes
        ?.let { stringResource(R.string.dashboard_eta_min_short, it) }
    val workEta = uiState.quickEtas
        .firstOrNull { it.destination.kind == DestinationKind.WORK }
        ?.etaMinutes
        ?.let { stringResource(R.string.dashboard_eta_min_short, it) }

    Row(
        modifier = if (includePoiShortcuts) modifier.horizontalScroll(rememberScrollState()) else modifier,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QuickChip(
            glyph = DriveGlyph.HOME,
            label = stringResource(R.string.dashboard_home),
            eta = homeEta,
            compact = compact,
            onClick = {
                val dest = uiState.homeDestination
                if (dest != null) {
                    onEvent(DashboardEvent.NavigateToDestination(dest))
                } else {
                    onEvent(DashboardEvent.SelectDock(DockDestination.NAVIGATION))
                }
            },
        )
        QuickChip(
            glyph = DriveGlyph.WORK,
            label = stringResource(R.string.dashboard_work),
            eta = workEta,
            compact = compact,
            onClick = {
                val dest = uiState.workDestination
                if (dest != null) {
                    onEvent(DashboardEvent.NavigateToDestination(dest))
                } else {
                    onEvent(DashboardEvent.SelectDock(DockDestination.NAVIGATION))
                }
            },
        )
        if (includePoiShortcuts) {
            QuickChip(
                glyph = DriveGlyph.FUEL,
                label = stringResource(R.string.poi_fuel),
                eta = null,
                compact = true,
                onClick = { onEvent(DashboardEvent.SearchCategory("fuel")) },
            )
            QuickChip(
                glyph = DriveGlyph.PARKING,
                label = stringResource(R.string.poi_parking),
                eta = null,
                compact = true,
                onClick = { onEvent(DashboardEvent.SearchCategory("parking")) },
            )
        }
    }
}

@Composable
private fun DashboardMiniPlayer(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
    showNextButton: Boolean = true,
    compact: Boolean = false,
) {
    val track = uiState.media.track
    val title = track?.title ?: if (uiState.mediaAccess == com.driveos.core.model.MediaAccessState.NOT_GRANTED) {
        stringResource(R.string.dashboard_enable_media_access)
    } else {
        stringResource(R.string.dashboard_nothing_playing)
    }
    val artist = track?.artist ?: uiState.media.source?.label

    MiniPlayer(
        title = title,
        artist = artist,
        artwork = uiState.mediaArtwork,
        isPlaying = uiState.media.isPlaying,
        onPlayPause = { onEvent(DashboardEvent.SendMediaCommand(MediaCommand.TogglePlayPause)) },
        onOpen = { onEvent(DashboardEvent.SelectDock(DockDestination.MEDIA)) },
        onNext = if (showNextButton && uiState.media.canSkipNext) {
            { onEvent(DashboardEvent.SendMediaCommand(MediaCommand.Next)) }
        } else {
            null
        },
        controlsEnabled = uiState.media.canPlayPause || track != null,
        compact = compact,
        modifier = modifier,
    )
}

@Composable
private fun QuickCallsWidgetCard(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    GlassPanel(modifier = modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.dashboard_quick_calls), style = DriveTheme.typography.heading, color = c.textSecondary)
                DriveIconButton(
                    glyph = DriveGlyph.PHONE,
                    contentDescription = stringResource(R.string.dashboard_open_phone),
                    onClick = { onEvent(DashboardEvent.SelectDock(DockDestination.PHONE)) },
                    size = 48.dp,
                )
            }
            val contacts = uiState.favoriteContacts.take(3)
            if (contacts.isEmpty()) {
                Text(
                    stringResource(R.string.dashboard_no_favorites_short),
                    style = DriveTheme.typography.labelSmall,
                    color = c.textMuted,
                )
            } else {
                contacts.forEach { contact ->
                    DriveButton(
                        text = contact.name,
                        glyph = DriveGlyph.PHONE,
                        onClick = { onEvent(DashboardEvent.CallContact(contact)) },
                        style = DriveButtonStyle.SECONDARY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun MessagesWidgetCard(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val maxPreview = uiState.uxRestrictions.maxMessagePreviewChars
    GlassPanel(modifier = modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.dashboard_messages), style = DriveTheme.typography.heading, color = c.textSecondary)
            val visiblePrioritized = uiState.prioritizedMessages.filterNot { it.suppressed }
            if (visiblePrioritized.isNotEmpty()) {
                visiblePrioritized.take(2).forEach { entry ->
                    val msg = entry.notification
                    val safePreview = if (!uiState.uxRestrictions.keyboardAllowed) {
                        msg.preview.take(minOf(maxPreview, 40))
                    } else {
                        msg.preview.take(maxPreview)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.activePill)
                            .driveFocusable(RoundedCornerShape(14.dp), onClick = {
                                onEvent(DashboardEvent.SelectDock(DockDestination.PHONE))
                            })
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        DriveIcon(DriveGlyph.MESSAGE, contentDescription = null, tint = c.accent, size = 20.dp)
                        Column(Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    msg.sender,
                                    style = DriveTheme.typography.labelLarge,
                                    color = c.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                PriorityBadgePill(priority = entry.priority)
                            }
                            Text(
                                safePreview,
                                style = DriveTheme.typography.labelSmall,
                                color = c.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else {
                val msgs = uiState.messages.take(2)
                if (msgs.isEmpty()) {
                    Text(
                        stringResource(R.string.dashboard_no_unread_messages),
                        style = DriveTheme.typography.labelSmall,
                        color = c.textMuted,
                    )
                } else {
                    msgs.forEach { msg ->
                        val safePreview = if (!uiState.uxRestrictions.keyboardAllowed) {
                            msg.preview.take(minOf(maxPreview, 40))
                        } else {
                            msg.preview.take(maxPreview)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.activePill)
                                .driveFocusable(RoundedCornerShape(14.dp), onClick = {
                                    onEvent(DashboardEvent.SelectDock(DockDestination.PHONE))
                                })
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            DriveIcon(DriveGlyph.MESSAGE, contentDescription = null, tint = c.accent, size = 20.dp)
                            Column(Modifier.weight(1f)) {
                                Text(msg.sender, style = DriveTheme.typography.labelLarge, color = c.textPrimary, maxLines = 1)
                                Text(safePreview, style = DriveTheme.typography.labelSmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VehicleGaugesMiniCard(
    uiState: DashboardUiState,
    onOpenVehicle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    GlassPanel(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .driveFocusable(DriveTheme.dimens.panelShape, onClick = onOpenVehicle)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.dashboard_vehicle_obd), style = DriveTheme.typography.heading, color = c.textSecondary)
            val reading = uiState.latestObdReading
            if (uiState.obdConnection is ObdConnectionState.Connected && reading != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        stringResource(R.string.dashboard_obd_rpm, reading.rpm?.toString() ?: "—"),
                        style = DriveTheme.typography.label,
                        color = c.textPrimary,
                    )
                    Text(
                        stringResource(
                            R.string.dashboard_obd_coolant,
                            reading.coolantTempC?.let { DashboardFormatters.formatTemperature(it.toFloat(), uiState.units.temperature) } ?: "—",
                        ),
                        style = DriveTheme.typography.label,
                        color = c.textSecondary,
                    )
                }
            } else {
                Text(stringResource(R.string.dashboard_obd_not_connected), style = DriveTheme.typography.labelSmall, color = c.textMuted)
            }
        }
    }
}

@Composable
internal fun ExternalWidgetGlassCard(
    card: ExternalWidgetCard,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val dotColor = card.accentArgb?.let { Color(it.toInt()) } ?: c.accent
    GlassPanel(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AccentDot(color = dotColor, size = 8.dp)
                Text(
                    text = card.title,
                    style = DriveTheme.typography.heading,
                    color = c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = card.primaryValue,
                style = DriveTheme.typography.eta,
                color = c.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (card.subtitle.isNotBlank()) {
                Text(
                    text = card.subtitle,
                    style = DriveTheme.typography.labelSmall,
                    color = c.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceAssistantPill(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val voiceState = uiState.voiceState

    val statusText = when (voiceState) {
        VoiceAssistantState.Idle -> return
        VoiceAssistantState.Listening -> {
            val partial = uiState.voicePartialTranscript.trim()
            if (partial.isNotEmpty()) "“$partial”" else stringResource(R.string.voice_listening)
        }
        is VoiceAssistantState.Processing -> stringResource(R.string.voice_processing, voiceState.transcript)
        is VoiceAssistantState.Executed -> voiceState.outcome.spokenResponse
        is VoiceAssistantState.Unavailable -> voiceState.reason
    }
    val tint = when (voiceState) {
        VoiceAssistantState.Listening -> c.accent
        is VoiceAssistantState.Processing -> c.accent
        is VoiceAssistantState.Executed -> if (voiceState.outcome.succeeded) c.success else c.warning
        is VoiceAssistantState.Unavailable -> c.warning
        VoiceAssistantState.Idle -> c.textMuted
    }
    val dotSize = if (voiceState is VoiceAssistantState.Listening) {
        (10f + uiState.voiceAudioLevel.coerceIn(0f, 1f) * 7f).dp
    } else {
        10.dp
    }

    GlassPanel(modifier = modifier.semantics { testTag = "voice_assistant_pill" }) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AccentDot(color = tint, size = dotSize)
                DriveIcon(DriveGlyph.MIC, contentDescription = null, tint = tint, size = 22.dp)
                Text(
                    text = statusText,
                    style = DriveTheme.typography.labelLarge,
                    color = c.textPrimary,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (voiceState is VoiceAssistantState.Executed) {
                    DriveButton(
                        text = stringResource(R.string.voice_ask_again),
                        glyph = DriveGlyph.MIC,
                        style = DriveButtonStyle.PRIMARY,
                        onClick = { onEvent(DashboardEvent.TriggerVoice) },
                    )
                }
                DriveButton(
                    text = stringResource(R.string.voice_stop),
                    glyph = DriveGlyph.CLOSE,
                    style = DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.StopVoiceListening) },
                )
            }

            if (voiceState is VoiceAssistantState.Listening) {
                val cmdFuel = stringResource(R.string.voice_cmd_nearby_fuel)
                val cmdWeather = stringResource(R.string.voice_cmd_weather)
                val cmdHome = stringResource(R.string.voice_cmd_navigate_home)
                val cmdPlay = stringResource(R.string.voice_cmd_play)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(cmdFuel, cmdWeather, cmdHome, cmdPlay).forEach { cmd ->
                        DriveButton(
                            text = cmd,
                            style = DriveButtonStyle.GHOST,
                            onClick = { onEvent(DashboardEvent.SubmitVoiceTranscript(cmd)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PriorityBadgePill(
    priority: NotificationPriority,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val (labelRes, color) = when (priority) {
        NotificationPriority.CRITICAL -> R.string.notif_priority_critical to c.overspeed
        NotificationPriority.HIGH -> R.string.notif_priority_high to c.accent
        NotificationPriority.NORMAL -> R.string.notif_priority_normal to c.textSecondary
        NotificationPriority.LOW -> R.string.notif_priority_low to c.textMuted
        NotificationPriority.MUTED -> R.string.notif_priority_muted to c.textMuted
    }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.18f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = stringResource(labelRes),
            style = DriveTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun OverspeedAlertBanner(
    uiState: DashboardUiState,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val limit = uiState.displaySpeedLimit ?: return
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(c.overspeed)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DriveIcon(
            DriveGlyph.WARNING,
            contentDescription = stringResource(R.string.dashboard_overspeed_alert_desc),
            tint = c.onAccent,
            size = 22.dp,
        )
        Text(
            text = stringResource(R.string.dashboard_over_speed_limit, limit, uiState.speedUnitLabel),
            style = DriveTheme.typography.labelLarge,
            color = c.onAccent,
            maxLines = 1,
        )
    }
}

@Composable
private fun StatusToastBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    Row(
        modifier = modifier
            .glassSurface(CircleShape)
            .driveFocusable(CircleShape, onClick = onDismiss)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DriveIcon(DriveGlyph.INFO, contentDescription = null, tint = c.accent, size = 20.dp)
        Text(message, style = DriveTheme.typography.label, color = c.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        DriveIcon(DriveGlyph.CLOSE, contentDescription = stringResource(R.string.dashboard_dismiss), tint = c.textMuted, size = 18.dp)
    }
}

/**
 * Floating vertical map control rail: Zoom +/-, 3D/2D perspective, Route Overview (when navigating),
 * Recenter (accent-highlighted when panned free), and optional quick Day/Night theme switch.
 */
@Composable
private fun MapControlStack(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    compact: Boolean,
    showThemeToggle: Boolean,
    modifier: Modifier = Modifier,
    showZoomCapsule: Boolean = true,
) {
    val c = DriveTheme.colors
    val btnSize = if (compact) 44.dp else 48.dp
    val iconSize = if (compact) 20.dp else 22.dp
    val cameraMode = uiState.overlay.mapCameraMode
    val isNavigating = uiState.navigation is NavigationState.Active
    val is3d = cameraMode == MapCameraMode.FOLLOW_3D
    val isOverview = cameraMode == MapCameraMode.OVERVIEW
    val isDetached = cameraMode == MapCameraMode.FREE || cameraMode == MapCameraMode.OVERVIEW
    val activeStyle = uiState.overlay.mapStyle
    var showStylePicker by remember { mutableStateOf(false) }

    Row(
        modifier = modifier.semantics { testTag = "map_control_stack" },
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showStylePicker) {
            Column(
                modifier = Modifier
                    .glassSurface(RoundedCornerShape(18.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                com.driveos.core.map.settings.MapStylePreset.entries.forEach { preset ->
                    val selected = preset == activeStyle
                    val chipShape = RoundedCornerShape(12.dp)
                    Row(
                        modifier = Modifier
                            .clip(chipShape)
                            .background(if (selected) c.accent.copy(alpha = 0.22f) else Color.Transparent)
                            .driveFocusable(
                                chipShape,
                                onClickLabel = preset.localizedLabel(),
                                onClick = {
                                    onEvent(DashboardEvent.SetMapStyle(preset))
                                    showStylePicker = false
                                },
                            )
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AccentDot(
                            color = if (selected) c.accent else c.textMuted.copy(alpha = 0.4f),
                            size = 7.dp,
                        )
                        Text(
                            text = preset.localizedLabel(),
                            style = DriveTheme.typography.labelLarge,
                            color = if (selected) c.textPrimary else c.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Grouped Zoom +/- glass capsule (hidden on ultra-short 480dp/720-square screens where pinch-zoom suffices)
            if (showZoomCapsule) {
                Column(
                    modifier = Modifier
                        .glassSurface(RoundedCornerShape(18.dp))
                        .width(btnSize),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .driveFocusable(
                                RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                                onClick = { onEvent(DashboardEvent.MapZoomIn) },
                                onClickLabel = stringResource(R.string.map_zoom_in_desc),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        DriveIcon(DriveGlyph.PLUS, contentDescription = stringResource(R.string.map_zoom_in_desc), tint = c.textPrimary, size = iconSize)
                    }
                    HairlineDivider(modifier = Modifier.padding(horizontal = 8.dp))
                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .driveFocusable(
                                RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp),
                                onClick = { onEvent(DashboardEvent.MapZoomOut) },
                                onClickLabel = stringResource(R.string.map_zoom_out_desc),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        DriveIcon(DriveGlyph.MINUS, contentDescription = stringResource(R.string.map_zoom_out_desc), tint = c.textPrimary, size = iconSize)
                    }
                }
            }

            // 3D / 2D perspective toggle
            Box(
                modifier = Modifier
                    .size(btnSize)
                    .glassSurface(CircleShape)
                    .background(if (is3d) c.accent.copy(alpha = 0.22f) else Color.Transparent, CircleShape)
                    .driveFocusable(
                        CircleShape,
                        onClick = { onEvent(DashboardEvent.MapToggle3D) },
                        onClickLabel = stringResource(R.string.map_toggle_3d_desc),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (is3d) stringResource(R.string.map_mode_3d) else stringResource(R.string.map_mode_2d),
                    style = DriveTheme.typography.labelSmall,
                    color = if (is3d) c.accent else c.textPrimary,
                    maxLines = 1,
                )
            }

            // 1-tap Voice Guidance toggle + Route Overview toggle (when actively navigating)
            if (isNavigating) {
                val voiceMode = uiState.overlay.voiceMode
                val isMuted = voiceMode == com.driveos.core.map.settings.VoiceGuidanceMode.MUTED
                val isChimesOnly = voiceMode == com.driveos.core.map.settings.VoiceGuidanceMode.CHIMES_ONLY
                val voiceTint = when {
                    isMuted -> c.textMuted
                    isChimesOnly -> c.warning
                    else -> c.accent
                }
                Box(
                    modifier = Modifier
                        .size(btnSize)
                        .glassSurface(CircleShape)
                        .background(
                            if (!isMuted) voiceTint.copy(alpha = 0.18f) else Color.Transparent,
                            CircleShape,
                        )
                        .driveFocusable(
                            CircleShape,
                            onClick = { onEvent(DashboardEvent.CycleVoiceMode) },
                            onClickLabel = stringResource(R.string.map_voice_toggle_desc),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    DriveIcon(
                        glyph = if (isMuted) DriveGlyph.SPEAKER_OFF else DriveGlyph.SPEAKER,
                        contentDescription = stringResource(R.string.map_voice_toggle_desc),
                        tint = voiceTint,
                        size = iconSize,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(btnSize)
                        .glassSurface(CircleShape)
                        .background(if (isOverview) c.accent else Color.Transparent, CircleShape)
                        .driveFocusable(
                            CircleShape,
                            onClick = { onEvent(DashboardEvent.MapToggleOverview) },
                            onClickLabel = stringResource(R.string.map_overview_desc),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    DriveIcon(
                        DriveGlyph.ROUTE_OVERVIEW,
                        contentDescription = stringResource(R.string.map_overview_desc),
                        tint = if (isOverview) c.onAccent else c.textPrimary,
                        size = iconSize,
                    )
                }
            }

            // Recenter on vehicle button (accent-filled highlight whenever user panned away; displays auto-recenter countdown)
            val countdownSec = uiState.overlay.autoRecenterCountdownSec
            Box(
                modifier = Modifier
                    .size(btnSize)
                    .glassSurface(CircleShape)
                    .background(if (isDetached) c.accent else Color.Transparent, CircleShape)
                    .driveFocusable(
                        CircleShape,
                        onClick = { onEvent(DashboardEvent.MapRecenter) },
                        onClickLabel = stringResource(R.string.map_recenter_desc),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (countdownSec != null && isDetached) {
                    Text(
                        text = "${countdownSec}s",
                        style = DriveTheme.typography.labelLarge,
                        color = c.onAccent,
                        maxLines = 1,
                    )
                } else {
                    DriveIcon(
                        DriveGlyph.MY_LOCATION,
                        contentDescription = stringResource(R.string.map_recenter_desc),
                        tint = if (isDetached) c.onAccent else c.accent,
                        size = iconSize,
                    )
                }
            }

            // Quick Map Style / Layers button (Auto · Classic Bright · Dark 3D · Satellite Hybrid)
            val layersHighlighted = showStylePicker || activeStyle != com.driveos.core.map.settings.MapStylePreset.AUTO
            Box(
                modifier = Modifier
                    .size(btnSize)
                    .glassSurface(CircleShape)
                    .background(if (layersHighlighted) c.accent.copy(alpha = 0.22f) else Color.Transparent, CircleShape)
                    .driveFocusable(
                        CircleShape,
                        onClick = { showStylePicker = !showStylePicker },
                        onClickLabel = stringResource(R.string.map_style_layers_desc),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                DriveIcon(
                    glyph = DriveGlyph.LAYERS,
                    contentDescription = stringResource(R.string.map_style_layers_desc),
                    tint = if (layersHighlighted) c.accent else c.textPrimary,
                    size = iconSize,
                )
            }

            // Quick Day/Night theme switch
            if (showThemeToggle) {
                Box(
                    modifier = Modifier
                        .size(btnSize)
                        .glassSurface(CircleShape)
                        .driveFocusable(
                            CircleShape,
                            onClick = { onEvent(DashboardEvent.ToggleDayNight) },
                            onClickLabel = stringResource(R.string.map_toggle_theme_desc),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    DriveIcon(
                        glyph = if (uiState.isNight) DriveGlyph.SUN else DriveGlyph.MOON,
                        contentDescription = stringResource(R.string.map_toggle_theme_desc),
                        tint = c.textSecondary,
                        size = iconSize,
                    )
                }
            }
        }
    }
}

/**
 * Prominent top turn-by-turn guidance card for Portrait phones/tablets: crisp maneuver icon badge,
 * large distance, roundabout exit pill, tappable Turn Steps sheet trigger, "Then" secondary maneuver bar,
 * simulation/off-route indicator, quick search, and 1-tap Stop Route action.
 */
@Composable
private fun ActiveNavTopBanner(
    activeNav: NavigationState.Active,
    speedUnit: com.driveos.core.model.SpeedUnit,
    showExtraDetails: Boolean,
    onToggleSteps: () -> Unit,
    onOpenSearch: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val next = activeNav.nextManeuver
    val distMeters = activeNav.distanceToNextManeuverMeters ?: next?.distanceMeters ?: activeNav.remainingMeters
    val (distVal, distUnit) = DashboardFormatters.formatShortDistance(distMeters, speedUnit)
    val streetTitle = next?.streetName?.takeIf { it.isNotBlank() } ?: activeNav.destination.label

    GlassPanel(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Tappable maneuver block opens full scrollable Turn-by-Turn Route Steps sheet
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .driveFocusable(
                            RoundedCornerShape(14.dp),
                            onClick = onToggleSteps,
                            onClickLabel = stringResource(R.string.nav_steps_title),
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(c.accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        DriveIcon(
                            glyph = (next?.type ?: com.driveos.core.model.ManeuverType.STRAIGHT).glyph(),
                            contentDescription = null,
                            tint = c.onAccent,
                            size = 32.dp,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = distVal,
                                style = DriveTheme.typography.eta,
                                color = c.textPrimary,
                                maxLines = 1,
                            )
                            Text(
                                text = distUnit,
                                style = DriveTheme.typography.label,
                                color = c.accent,
                            )
                            next?.exitNumber?.let { exitNum ->
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(c.accent.copy(alpha = 0.22f))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.nav_roundabout_exit, exitNum),
                                        style = DriveTheme.typography.labelSmall,
                                        color = c.accent,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (activeNav.isSimulated) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(c.accent.copy(alpha = 0.18f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.nav_simulation_badge),
                                        style = DriveTheme.typography.labelSmall,
                                        color = c.accent,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = if (activeNav.isOffRoute) {
                                    stringResource(R.string.nav_recalculating)
                                } else {
                                    streetTitle
                                },
                                style = DriveTheme.typography.labelLarge,
                                color = if (activeNav.isOffRoute) c.warning else c.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            DriveIcon(
                                glyph = DriveGlyph.CHEVRON_DOWN,
                                contentDescription = stringResource(R.string.nav_steps_title),
                                tint = c.textMuted,
                                size = 16.dp,
                            )
                        }
                    }
                }
                DriveIconButton(
                    glyph = DriveGlyph.SEARCH,
                    contentDescription = stringResource(R.string.dashboard_where_to),
                    onClick = onOpenSearch,
                    filled = true,
                    size = 44.dp,
                )
                DriveIconButton(
                    glyph = DriveGlyph.CLOSE,
                    contentDescription = stringResource(R.string.nav_stop),
                    onClick = onStop,
                    filled = true,
                    tint = c.overspeed,
                    size = 44.dp,
                )
            }

            // "Then ..." secondary maneuver strip when two turns follow closely
            val following = activeNav.followingManeuver
            if (following != null && showExtraDetails) {
                HairlineDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(c.activePill.copy(alpha = 0.5f))
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.nav_then_prefix),
                        style = DriveTheme.typography.labelSmall,
                        color = c.textMuted,
                    )
                    DriveIcon(
                        glyph = following.type.glyph(),
                        contentDescription = null,
                        tint = c.accent,
                        size = 18.dp,
                    )
                    Text(
                        text = following.streetName?.takeIf { it.isNotBlank() }
                            ?: following.exitNumber?.let { stringResource(R.string.nav_roundabout_exit, it) }
                            ?: "",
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

/** Scrollable horizontal pills allowing 1-tap switching to alternative OSRM routes (with live ETA delta). */
@Composable
private fun AlternativeRoutesRow(
    activeNav: NavigationState.Active,
    speedUnit: com.driveos.core.model.SpeedUnit,
    onSelectAlternative: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val primaryMin = kotlin.math.round(activeNav.route.durationSec / 60.0).toInt()
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        activeNav.alternativeRoutes.forEachIndexed { idx, alt ->
            val altMin = kotlin.math.round(alt.durationSec / 60.0).toInt()
            val deltaMin = altMin - primaryMin
            val (dist, unit) = DashboardFormatters.formatRouteDistance(alt.distanceMeters, speedUnit)
            val label = when {
                deltaMin < 0 -> stringResource(R.string.nav_alt_route_delta_faster, -deltaMin, dist, unit)
                deltaMin > 0 -> stringResource(R.string.nav_alt_route_delta_slower, deltaMin, dist, unit)
                else -> stringResource(R.string.nav_alt_route_delta_same, dist, unit)
            }
            Row(
                modifier = Modifier
                    .glassSurface(CircleShape)
                    .driveFocusable(CircleShape, onClick = { onSelectAlternative(idx) })
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                DriveIcon(DriveGlyph.ROUTE_OVERVIEW, contentDescription = null, tint = c.accent, size = 16.dp)
                Text(
                    text = label,
                    style = DriveTheme.typography.labelSmall,
                    color = if (deltaMin < 0) c.success else c.textPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Expandable Turn-by-Turn Route Steps Sheet showing every remaining maneuver along the active route. */
@Composable
private fun TurnStepsOverlayCard(
    activeNav: NavigationState.Active,
    speedUnit: com.driveos.core.model.SpeedUnit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val remainingSteps = remember(activeNav.route, activeNav.nextManeuverIndex) {
        val all = activeNav.route.maneuvers
        if (all.isEmpty()) emptyList() else all.drop(activeNav.nextManeuverIndex.coerceIn(0, all.lastIndex))
    }

    GlassPanel(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.nav_steps_title),
                        style = DriveTheme.typography.title,
                        color = c.textPrimary,
                    )
                    Text(
                        text = stringResource(R.string.nav_steps_count, remainingSteps.size),
                        style = DriveTheme.typography.labelSmall,
                        color = c.textSecondary,
                    )
                }
                DriveIconButton(
                    glyph = DriveGlyph.CLOSE,
                    contentDescription = stringResource(R.string.dashboard_dismiss),
                    onClick = onClose,
                    filled = true,
                    size = 42.dp,
                )
            }
            HairlineDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                remainingSteps.forEachIndexed { idx, step ->
                    val distMeters = if (idx == 0) {
                        activeNav.distanceToNextManeuverMeters ?: step.distanceMeters
                    } else {
                        step.distanceMeters
                    }
                    val (dVal, dUnit) = DashboardFormatters.formatShortDistance(distMeters, speedUnit)
                    val title = step.streetName?.takeIf { it.isNotBlank() }
                        ?: step.instruction?.takeIf { it.isNotBlank() }
                        ?: activeNav.destination.label
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (idx == 0) c.accent.copy(alpha = 0.16f) else c.activePill)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (idx == 0) c.accent else c.glassFill),
                            contentAlignment = Alignment.Center,
                        ) {
                            DriveIcon(
                                glyph = step.type.glyph(),
                                contentDescription = null,
                                tint = if (idx == 0) c.onAccent else c.textPrimary,
                                size = 22.dp,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = DriveTheme.typography.labelLarge,
                                color = c.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = buildString {
                                append("$dVal $dUnit")
                                step.exitNumber?.let { append(" · ${stringResource(R.string.nav_roundabout_exit, it)}") }
                            }
                            Text(
                                text = meta,
                                style = DriveTheme.typography.labelSmall,
                                color = if (idx == 0) c.accent else c.textSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Luxury glass confirmation card shown upon arriving at the destination. */
@Composable
private fun ArrivedOverlayCard(
    destinationLabel: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    GlassPanel(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(c.success.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                DriveIcon(DriveGlyph.CHECK, contentDescription = null, tint = c.success, size = 26.dp)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.nav_arrived_title),
                    style = DriveTheme.typography.heading,
                    color = c.textPrimary,
                    maxLines = 1,
                )
                Text(
                    text = destinationLabel,
                    style = DriveTheme.typography.labelSmall,
                    color = c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DriveButton(
                text = stringResource(R.string.nav_arrived_done),
                style = DriveButtonStyle.PRIMARY,
                onClick = onDone,
            )
        }
    }
}

/**
 * Floating card shown when the user long-presses anywhere on the map to inspect a location, start a route,
 * or launch an interactive live simulated drive.
 */
@Composable
private fun DroppedPinCard(
    pin: DroppedPinState,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val coordsLabel = remember(pin.point) {
        String.format(Locale.US, "%.5f, %.5f", pin.point.lat, pin.point.lon)
    }
    val fallbackTitle = stringResource(R.string.map_dropped_pin_title)
    val title = when {
        pin.isResolving -> stringResource(R.string.map_dropped_pin_resolving)
        !pin.label.isNullOrBlank() -> pin.label
        else -> fallbackTitle
    }
    val subtitle = pin.address?.takeIf { it.isNotBlank() && it != title } ?: coordsLabel

    GlassPanel(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFFF6B4A).copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    DriveIcon(DriveGlyph.LOCATION, contentDescription = null, tint = Color(0xFFFF6B4A), size = 22.dp)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = DriveTheme.typography.heading, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = DriveTheme.typography.labelSmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DriveIconButton(
                    glyph = DriveGlyph.CLOSE,
                    contentDescription = stringResource(R.string.dashboard_dismiss),
                    onClick = { onEvent(DashboardEvent.ClearDroppedPin) },
                    size = 40.dp,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val targetDest = Destination(
                    id = "pin-${UUID.randomUUID()}",
                    label = pin.label?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                    point = pin.point,
                    kind = DestinationKind.SEARCH,
                )
                DriveButton(
                    text = stringResource(R.string.map_dropped_pin_navigate),
                    glyph = DriveGlyph.NAVIGATION,
                    style = DriveButtonStyle.PRIMARY,
                    onClick = { onEvent(DashboardEvent.NavigateToDestination(targetDest)) },
                    modifier = Modifier.weight(1f),
                )
                DriveButton(
                    text = stringResource(R.string.nav_simulate_drive),
                    glyph = DriveGlyph.PLAY,
                    style = DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.StartSimulatedDrive(targetDest)) },
                )
                DriveIconButton(
                    glyph = DriveGlyph.STAR,
                    contentDescription = stringResource(R.string.map_dropped_pin_save),
                    filled = true,
                    size = 48.dp,
                    onClick = {
                        onEvent(DashboardEvent.SaveDestination(targetDest.copy(kind = DestinationKind.FAVORITE)))
                        onEvent(DashboardEvent.ClearDroppedPin)
                    },
                )
            }
        }
    }
}

/**
 * Adaptive dock preserving ergonomic targets and zero horizontal clipping across every screen size:
 * - Standard / Ultra-Wide (>= 580dp): full 7 destinations centered (`>= 76dp` targets).
 * - Phone Portrait (< 580dp): symmetrical full-width 5-slot glass dock (`Navigation`, `Media`, `Phone`, `Vehicle`, `More`)
 *   with a sleek floating overflow drawer (`Camera`, `Apps`, `Settings`) — ZERO cut-off icons!
 * - Tiny window (ADR-005 T1, min side < 320dp): 4 primary destinations + overflow toggle.
 */
@Composable
private fun AdaptiveDock(
    selected: DockDestination?,
    availableWidthDp: Float,
    isTiny: Boolean,
    showLabels: Boolean,
    onSelect: (DockDestination) -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showOverflow by remember { mutableStateOf(false) }
    val primaryTiny = remember {
        listOf(
            DockDestination.NAVIGATION,
            DockDestination.MEDIA,
            DockDestination.PHONE,
            DockDestination.SETTINGS,
        )
    }
    val secondaryTiny = remember {
        listOf(
            DockDestination.VEHICLE,
            DockDestination.CAMERA,
            DockDestination.APPS,
        )
    }
    val phonePrimary = remember {
        listOf(
            DockDestination.NAVIGATION,
            DockDestination.MEDIA,
            DockDestination.PHONE,
            DockDestination.VEHICLE,
        )
    }
    val phoneOverflow = remember {
        listOf(
            DockDestination.CAMERA,
            DockDestination.APPS,
            DockDestination.SETTINGS,
        )
    }

    val effectiveSelected = selected ?: DockDestination.NAVIGATION

    if (isTiny) {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dock(
                selected = effectiveSelected,
                onSelect = onSelect,
                destinations = if (showOverflow) secondaryTiny else primaryTiny,
                showLabels = false,
                onLongPress = onLongPress,
            )
            DriveIconButton(
                glyph = if (showOverflow) DriveGlyph.CHEVRON_LEFT else DriveGlyph.MORE,
                contentDescription = if (showOverflow) {
                    stringResource(R.string.dashboard_primary_dock)
                } else {
                    stringResource(R.string.dashboard_more_destinations)
                },
                onClick = { showOverflow = !showOverflow },
                size = DriveTheme.dimens.dockTarget,
                filled = true,
            )
        }
    } else if (availableWidthDp < 580f) {
        val c = DriveTheme.colors
        val d = DriveTheme.dimens
        val overflowSelected = selected in phoneOverflow
        val itemShape = RoundedCornerShape(d.dockRadius - 6.dp)
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (showOverflow) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassSurface(d.dockShape)
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    phoneOverflow.forEach { dest ->
                        val isActive = dest == selected
                        val destLabel = dest.localizedLabel()
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(itemShape)
                                .background(if (isActive) c.activePill else Color.Transparent)
                                .driveFocusable(itemShape, onClick = {
                                    showOverflow = false
                                    onSelect(dest)
                                })
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DriveIcon(dest.glyph(), contentDescription = null, tint = if (isActive) c.accent else c.textPrimary, size = 20.dp)
                            Text(destLabel, style = DriveTheme.typography.labelSmall, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            // Symmetrical 5-slot phone dock: 4 primary + More (zero clipping!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassSurface(d.dockShape)
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                phonePrimary.forEach { dest ->
                    val isActive = dest == effectiveSelected && !overflowSelected
                    val destLabel = dest.localizedLabel()
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(itemShape)
                            .background(if (isActive) c.activePill else Color.Transparent)
                            .driveFocusable(
                                itemShape,
                                onClickLabel = destLabel,
                                onLongClick = onLongPress,
                                onClick = {
                                    showOverflow = false
                                    onSelect(dest)
                                },
                            )
                            .padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        DriveIcon(
                            dest.glyph(),
                            contentDescription = destLabel,
                            tint = if (isActive) c.textPrimary else c.textSecondary,
                            size = 24.dp,
                        )
                        Box(
                            modifier = Modifier
                                .padding(top = 5.dp)
                                .size(width = 16.dp, height = 3.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (isActive) c.accent else Color.Transparent),
                        )
                    }
                }
                // 5th slot: More (Camera, Apps, Settings)
                val moreActive = showOverflow || overflowSelected
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(itemShape)
                        .background(if (moreActive) c.activePill else Color.Transparent)
                        .driveFocusable(
                            itemShape,
                            onClickLabel = stringResource(R.string.dashboard_dock_more),
                            onClick = { showOverflow = !showOverflow },
                        )
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    DriveIcon(
                        if (showOverflow) DriveGlyph.CLOSE else DriveGlyph.MORE,
                        contentDescription = stringResource(R.string.dashboard_dock_more),
                        tint = if (moreActive) c.textPrimary else c.textSecondary,
                        size = 24.dp,
                    )
                    Box(
                        modifier = Modifier
                            .padding(top = 5.dp)
                            .size(width = 16.dp, height = 3.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (moreActive) c.accent else Color.Transparent),
                    )
                }
            }
        }
    } else {
        Dock(
            selected = effectiveSelected,
            onSelect = onSelect,
            showLabels = showLabels,
            onLongPress = onLongPress,
            modifier = modifier,
        )
    }
}

@Composable
private fun LocationPermissionPill(
    onRequestLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    Row(
        modifier = modifier
            .glassSurface(CircleShape)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DriveIcon(DriveGlyph.MY_LOCATION, contentDescription = null, tint = c.warning, size = 18.dp)
        Text(
            text = stringResource(R.string.perm_map_pill_location),
            style = DriveTheme.typography.labelLarge,
            color = c.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(c.accent)
                .driveFocusable(
                    CircleShape,
                    onClickLabel = stringResource(R.string.perm_action_grant),
                    onClick = onRequestLocation,
                )
                .padding(horizontal = 14.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.perm_action_grant),
                style = DriveTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}
