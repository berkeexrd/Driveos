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
import com.driveos.core.designsystem.component.zoneWidth
import com.driveos.core.designsystem.focus.driveFocusable
import com.driveos.core.designsystem.glass.GlassBackdropState
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.glass.LocalGlassBackdrop
import com.driveos.core.designsystem.glass.glassBackdropSource
import com.driveos.core.designsystem.glass.glassSurface
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.map.DriveMap
import com.driveos.core.map.DriveMapState
import com.driveos.core.model.DashboardWidget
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
                val (anchorX, anchorY) = when {
                    layoutInfo.hingeSplit || layoutInfo.composition == LayoutComposition.PORTRAIT -> {
                        val effectiveMapShare = if (layoutInfo.mode == com.driveos.core.model.LayoutMode.SQUARE_FALLBACK && layoutInfo.heightDp <= 760f) {
                            0.40f
                        } else {
                            layoutInfo.mapFraction.coerceIn(0.45f, 0.56f)
                        }
                        0.50f to (effectiveMapShare * 0.72f).coerceIn(0.24f, 0.40f)
                    }
                    layoutInfo.composition == LayoutComposition.COMPACT -> 0.62f to 0.64f
                    layoutInfo.composition == LayoutComposition.ULTRA_WIDE -> 0.50f to 0.66f
                    else -> 0.57f to 0.66f
                }
                val mapState = remember(
                    uiState.vehicle,
                    uiState.navigation,
                    uiState.theme.accentArgb,
                    uiState.isNight,
                    uiState.performancePolicy.mapMaxFps,
                    useLiteMapRenderer,
                    anchorX,
                    anchorY,
                ) {
                    DriveMapState(
                        vehicle = uiState.vehicle,
                        route = (uiState.navigation as? NavigationState.Active)?.route,
                        accentArgb = uiState.theme.accentArgb,
                        isNight = uiState.isNight,
                        followVehicle = true,
                        maxFps = uiState.performancePolicy.mapMaxFps,
                        useLiteRenderer = useLiteMapRenderer,
                        anchorXFraction = anchorX,
                        anchorYFraction = anchorY,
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
                    key("drive_map_canvas") {
                        DriveMap(
                            state = mapState,
                            modifier = Modifier.fillMaxSize(),
                            composeCanvasModifier = Modifier.glassBackdropSource(backdrop, glassStyle),
                        )
                    }

                    val arrangement = uiState.arrangementFor(layoutInfo.mode)
                    val margin = if (layoutInfo.composition == LayoutComposition.COMPACT) {
                        DriveTheme.dimens.compactOuterMargin
                    } else {
                        DriveTheme.dimens.outerMargin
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

                        // Overspeed visual alert banner (essential widget).
                        if (uiState.overspeedAlert.isOverspeed) {
                            OverspeedAlertBanner(
                                uiState = uiState,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 56.dp),
                            )
                        }

                        // Dock destination overlay modal (Navigation, Media, Phone, Vehicle, Camera, Apps, Settings).
                        val activeOverlay = uiState.overlay.activeDockOverlay
                        if (activeOverlay != null) {
                            DockOverlayContainer(
                                destination = activeOverlay,
                                uiState = uiState,
                                layoutInfo = layoutInfo,
                                onEvent = onEvent,
                                installedApps = installedApps,
                                onLaunchApp = onLaunchApp,
                                onOpenNotificationAccess = onOpenNotificationAccess,
                                onRequestExportProfiles = onRequestExportProfiles,
                                onRequestImportProfiles = onRequestImportProfiles,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(bottom = DriveTheme.dimens.dockTarget + 20.dp),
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
                                    .padding(bottom = DriveTheme.dimens.dockTarget + 20.dp)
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
        }

        // Zone 2 (Center): Open map view + top bar + centered dock (<= 720dp)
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
        // Start pane: map + status pill
        Box(Modifier.width(startPaneWidth).fillMaxHeight()) {
            if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                StatusPill(
                    clock = uiState.clockText,
                    temperature = uiState.outsideTempText,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }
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
 * Portrait (~58% top map, clamped 55–60%) + Square-Portrait (50% map) + Tabletop Hinge-Split (map above hinge).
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
    val hingeGap = if (layoutInfo.hingeSplit && layoutInfo.hinge != null) {
        (layoutInfo.hinge!!.hingeEndDp - layoutInfo.hinge!!.hingeStartDp).coerceAtLeast(12f).dp
    } else {
        10.dp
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
        // Top Map Zone (takes all remaining vertical height cleanly above the bottom sheet)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            Column(
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (arrangement.isVisible(DashboardWidget.SEARCH_BAR)) {
                        key("search_bar") {
                            SearchTrigger(
                                onClick = { onEvent(DashboardEvent.OpenSearch) },
                                label = if (layoutInfo.widthDp < 480f) {
                                    stringResource(R.string.dashboard_search_short)
                                } else {
                                    stringResource(R.string.dashboard_where_to)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .adaptiveAnimateBounds(lookaheadScope),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        DriveIconButton(
                            glyph = DriveGlyph.MIC,
                            contentDescription = stringResource(R.string.voice_trigger_desc),
                            onClick = { onEvent(DashboardEvent.TriggerVoice) },
                            filled = uiState.voiceState is VoiceAssistantState.Listening,
                            size = DriveTheme.dimens.minTouchTarget,
                            modifier = Modifier.glassSurface(CircleShape),
                        )
                    }
                    if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                        Spacer(Modifier.width(10.dp))
                        key("status_pill") {
                            StatusPill(
                                clock = uiState.clockText,
                                temperature = uiState.outsideTempText,
                                modifier = Modifier.adaptiveAnimateBounds(lookaheadScope),
                            )
                        }
                    }
                }
                if (arrangement.isVisible(DashboardWidget.QUICK_DESTINATIONS)) {
                    QuickChipsRow(uiState = uiState, onEvent = onEvent)
                }
            }
        }

        Spacer(Modifier.height(hingeGap))

        // Bottom Sheet Zone: natural height so Info Card + Mini Player + Dock never clip on any phone/square height
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            key("info_panel") {
                DashboardInfoPanel(
                    uiState = uiState,
                    compact = true,
                    horizontalSummary = true,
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
                        .align(Alignment.CenterHorizontally)
                        .adaptiveAnimateBounds(lookaheadScope),
                )
            }
        }
    }
}

/**
 * Spec Left Info Panel: Speed (104sp / 72sp compact) + SpeedLimitSign, Gear row (P R N D),
 * hairline divider, next-turn arrow + distance (40sp) + street, hairline divider, ETA block (26sp),
 * and footer "Adaptive performance · 36°C" with accent dot.
 */
@Composable
internal fun DashboardInfoPanel(
    uiState: DashboardUiState,
    compact: Boolean,
    modifier: Modifier = Modifier,
    horizontalSummary: Boolean = false,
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
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SpeedReadout(
                            speed = uiState.speedText,
                            unit = uiState.speedUnitLabel,
                            overspeed = uiState.overspeedAlert.isOverspeed,
                            compact = true,
                        )
                        SpeedLimitSign(
                            limit = uiState.displaySpeedLimit,
                            size = 48.dp,
                            pulsing = uiState.overspeedAlert.isOverspeed,
                        )
                    }
                    GearSelector(
                        active = uiState.vehicle.gear,
                        inferred = uiState.vehicle.gearInferred,
                    )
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

            if (activeNav != null) {
                HairlineDivider()
                val next = activeNav.nextManeuver
                if (horizontalSummary) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                        NextTurnCard(
                            maneuver = next.type,
                            distance = distVal,
                            distanceUnit = distUnit,
                            street = next.streetName ?: activeNav.destination.label,
                            compact = compact,
                        )
                    }
                    if (!compact) {
                        HairlineDivider()
                        val (remDist, remUnit) = DashboardFormatters.formatRouteDistance(
                            activeNav.remainingMeters,
                            uiState.units.speed,
                        )
                        EtaBlock(
                            minutes = DashboardFormatters.formatEtaMinutes(activeNav.etaSeconds),
                            distance = remDist,
                            arrival = DashboardFormatters.formatClock(
                                activeNav.arrivalEpochMs,
                                uiState.units.use24HourClock,
                            ),
                            distanceUnit = remUnit,
                        )
                    }
                }
            } else if (!compact) {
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

            ThermalFooter(
                text = uiState.localizedThermalFooterText(),
                warning = uiState.isThermalWarning,
            )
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
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QuickChip(
            glyph = DriveGlyph.HOME,
            label = stringResource(R.string.dashboard_home),
            eta = homeEta,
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
            onClick = {
                val dest = uiState.workDestination
                if (dest != null) {
                    onEvent(DashboardEvent.NavigateToDestination(dest))
                } else {
                    onEvent(DashboardEvent.SelectDock(DockDestination.NAVIGATION))
                }
            },
        )
    }
}

@Composable
private fun DashboardMiniPlayer(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
    showNextButton: Boolean = true,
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
    val isParked = uiState.uxRestrictions.settingsEditingAllowed

    val statusText = when (voiceState) {
        VoiceAssistantState.Idle -> return
        VoiceAssistantState.Listening -> stringResource(R.string.voice_listening)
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
                AccentDot(color = tint, size = 10.dp)
                DriveIcon(DriveGlyph.MIC, contentDescription = null, tint = tint, size = 22.dp)
                Text(
                    text = statusText,
                    style = DriveTheme.typography.labelLarge,
                    color = c.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                DriveButton(
                    text = stringResource(R.string.voice_stop),
                    glyph = DriveGlyph.CLOSE,
                    style = DriveButtonStyle.SECONDARY,
                    onClick = { onEvent(DashboardEvent.StopVoiceListening) },
                )
            }

            if (isParked && voiceState is VoiceAssistantState.Listening) {
                val cmdHome = stringResource(R.string.voice_cmd_navigate_home)
                val cmdPlay = stringResource(R.string.voice_cmd_play)
                val cmdRead = stringResource(R.string.voice_cmd_read_last_message)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(cmdHome, cmdPlay, cmdRead).forEach { cmd ->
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
 * Adaptive dock preserving >= 76dp touch targets across every resolution:
 * - Standard/Ultra-Wide: full 7 destinations centered.
 * - Narrow Portrait (< 580dp): horizontally scrollable glass dock so no target ever shrinks below 76dp.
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
                glyph = if (showOverflow) DriveGlyph.CHEVRON_LEFT else DriveGlyph.APPS,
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
        Box(
            modifier = modifier
                .clip(DriveTheme.dimens.dockShape)
                .horizontalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center,
        ) {
            Dock(
                selected = effectiveSelected,
                onSelect = onSelect,
                showLabels = false,
                onLongPress = onLongPress,
            )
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
