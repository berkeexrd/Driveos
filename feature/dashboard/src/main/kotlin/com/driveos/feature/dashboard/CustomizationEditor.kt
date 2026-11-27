package com.driveos.feature.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.driveos.core.designsystem.component.DriveButton
import com.driveos.core.designsystem.component.DriveButtonStyle
import com.driveos.core.designsystem.component.DriveIcon
import com.driveos.core.designsystem.component.DriveIconButton
import com.driveos.core.designsystem.component.HairlineDivider
import com.driveos.core.designsystem.component.SectionHeader
import com.driveos.core.designsystem.component.SegmentedChoice
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.WidgetArrangement

/**
 * Per-layout-mode drag-and-drop Customization Editor:
 * - Touch long-press drag reorder (`detectDragGesturesAfterLongPress`)
 * - Rotary/D-pad accessible Move Up / Move Down buttons (`DriveIconButton` with `driveFocusable`)
 * - Show / Hide toggles (essential widgets locked)
 * - Reset to Default button
 * - Live miniature zone preview of the selected [LayoutMode]
 */
@Composable
internal fun CustomizationEditorOverlay(
    uiState: DashboardUiState,
    onEvent: (DashboardEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val mode = uiState.overlay.customizingMode
    val arrangement = uiState.arrangementFor(mode)
    val editable = uiState.uxRestrictions.settingsEditingAllowed

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        GlassPanel(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 960.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DriveIcon(DriveGlyph.LAYOUT, contentDescription = null, tint = c.accent, size = 28.dp)
                        Text(stringResource(R.string.custom_title), style = DriveTheme.typography.title, color = c.textPrimary)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DriveButton(
                            text = stringResource(R.string.custom_reset_default),
                            glyph = DriveGlyph.RESET,
                            style = DriveButtonStyle.SECONDARY,
                            enabled = editable,
                            onClick = { onEvent(DashboardEvent.ResetArrangement(mode)) },
                        )
                        DriveButton(
                            text = stringResource(R.string.custom_done),
                            glyph = DriveGlyph.CHECK,
                            style = DriveButtonStyle.PRIMARY,
                            onClick = { onEvent(DashboardEvent.CloseCustomization) },
                        )
                    }
                }

                // Layout mode selector
                SegmentedChoice(
                    options = LayoutMode.entries,
                    selected = mode,
                    label = { it.localizedLabel() },
                    onSelect = { onEvent(DashboardEvent.SelectCustomizationMode(it)) },
                )

                // Live miniature preview
                MiniatureLayoutPreview(
                    mode = mode,
                    arrangement = arrangement,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(116.dp),
                )

                HairlineDivider()

                // Reorderable visible widgets + hidden widgets list
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SectionHeader(stringResource(R.string.custom_visible_widgets_header))

                    val visibleList = arrangement.orderedVisibleWidgets
                    val rowHeightPx = with(LocalDensity.current) { 74.dp.toPx() }
                    var draggingIndex by remember(mode) { mutableIntStateOf(-1) }
                    var dragOffsetY by remember(mode) { mutableFloatStateOf(0f) }

                    visibleList.forEachIndexed { index, widget ->
                        val isDragging = draggingIndex == index
                        val widgetLabel = widget.localizedLabel()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    scaleX = if (isDragging) 1.02f else 1f
                                    scaleY = if (isDragging) 1.02f else 1f
                                }
                                .clip(DriveTheme.dimens.buttonShape)
                                .background(if (isDragging) c.accent.copy(alpha = 0.22f) else c.activePill)
                                .pointerInput(mode, index, visibleList.size, editable) {
                                    if (!editable) return@pointerInput
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            draggingIndex = index
                                            dragOffsetY = 0f
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            dragOffsetY += dragAmount.y
                                        },
                                        onDragEnd = {
                                            val steps = (dragOffsetY / rowHeightPx).toInt()
                                            if (steps != 0) {
                                                val target = (index + steps).coerceIn(0, visibleList.lastIndex)
                                                if (target != index) {
                                                    onEvent(DashboardEvent.MoveWidget(mode, index, target))
                                                }
                                            }
                                            draggingIndex = -1
                                            dragOffsetY = 0f
                                        },
                                        onDragCancel = {
                                            draggingIndex = -1
                                            dragOffsetY = 0f
                                        },
                                    )
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            DriveIcon(
                                DriveGlyph.DRAG_HANDLE,
                                contentDescription = stringResource(R.string.custom_drag_handle_desc),
                                tint = c.textMuted,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(widgetLabel, style = DriveTheme.typography.labelLarge, color = c.textPrimary)
                                Text(
                                    if (widget.isEssential) {
                                        stringResource(R.string.custom_essential_always_visible)
                                    } else {
                                        stringResource(R.string.custom_priority_rank, index + 1)
                                    },
                                    style = DriveTheme.typography.labelSmall,
                                    color = if (widget.isEssential) c.accent else c.textMuted,
                                )
                            }
                            DriveIconButton(
                                glyph = DriveGlyph.ARROW_UP,
                                contentDescription = stringResource(R.string.custom_move_up_desc, widgetLabel),
                                enabled = editable && index > 0,
                                onClick = { onEvent(DashboardEvent.MoveWidget(mode, index, index - 1)) },
                                size = 48.dp,
                            )
                            DriveIconButton(
                                glyph = DriveGlyph.ARROW_DOWN,
                                contentDescription = stringResource(R.string.custom_move_down_desc, widgetLabel),
                                enabled = editable && index < visibleList.lastIndex,
                                onClick = { onEvent(DashboardEvent.MoveWidget(mode, index, index + 1)) },
                                size = 48.dp,
                            )
                            DriveIconButton(
                                glyph = DriveGlyph.EYE_OFF,
                                contentDescription = stringResource(R.string.custom_hide_desc, widgetLabel),
                                enabled = editable && !widget.isEssential,
                                onClick = { onEvent(DashboardEvent.ToggleWidgetVisibility(mode, widget, visible = false)) },
                                size = 48.dp,
                            )
                        }
                    }

                    if (arrangement.hidden.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        SectionHeader(stringResource(R.string.custom_hidden_widgets_header))
                        arrangement.hidden.sortedBy { it.ordinal }.forEach { widget ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(DriveTheme.dimens.buttonShape)
                                    .background(c.activePill.copy(alpha = 0.5f))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(widget.localizedLabel(), style = DriveTheme.typography.labelLarge, color = c.textSecondary)
                                DriveButton(
                                    text = stringResource(R.string.custom_show),
                                    glyph = DriveGlyph.EYE,
                                    style = DriveButtonStyle.SECONDARY,
                                    enabled = editable,
                                    onClick = { onEvent(DashboardEvent.ToggleWidgetVisibility(mode, widget, visible = true)) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniatureLayoutPreview(
    mode: LayoutMode,
    arrangement: WidgetArrangement,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(c.mapBackground)
            .border(1.dp, c.glassBorder, RoundedCornerShape(16.dp))
            .padding(10.dp),
    ) {
        when (mode) {
            LayoutMode.ULTRA_WIDE -> {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PreviewZoneBox(stringResource(R.string.custom_preview_info), Modifier.width(84.dp).fillMaxHeight(), active = true)
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                                PreviewZoneBox(stringResource(R.string.custom_preview_clock), Modifier.width(64.dp).height(22.dp))
                            }
                            if (arrangement.isVisible(DashboardWidget.SEARCH_BAR)) {
                                PreviewZoneBox(stringResource(R.string.custom_preview_search), Modifier.width(80.dp).height(22.dp))
                            }
                        }
                        PreviewZoneBox(
                            stringResource(R.string.custom_preview_dock),
                            Modifier.fillMaxWidth(0.75f).height(24.dp).align(Alignment.CenterHorizontally),
                            active = true,
                        )
                    }
                    Column(Modifier.width(96.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val rightWidgets = arrangement.orderedVisibleWidgets.filter {
                            it == DashboardWidget.MEDIA_PLAYER || it == DashboardWidget.QUICK_CALLS || it == DashboardWidget.MESSAGES
                        }.take(3)
                        rightWidgets.forEach { w ->
                            PreviewZoneBox(w.localizedShortLabel(), Modifier.fillMaxWidth().weight(1f))
                        }
                    }
                }
            }
            LayoutMode.PORTRAIT, LayoutMode.SQUARE_FALLBACK -> {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth().weight(0.55f)) {
                        if (arrangement.isVisible(DashboardWidget.SEARCH_BAR)) {
                            PreviewZoneBox(
                                stringResource(R.string.custom_preview_search_clock),
                                Modifier.fillMaxWidth().height(20.dp).align(Alignment.TopCenter),
                            )
                        }
                        Text(
                            stringResource(R.string.custom_preview_map),
                            style = DriveTheme.typography.labelSmall,
                            color = c.textMuted,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    Row(Modifier.fillMaxWidth().weight(0.25f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PreviewZoneBox(stringResource(R.string.custom_preview_info), Modifier.weight(1f).fillMaxHeight(), active = true)
                        if (arrangement.isVisible(DashboardWidget.MEDIA_PLAYER)) {
                            PreviewZoneBox(stringResource(R.string.custom_preview_media), Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                    PreviewZoneBox(stringResource(R.string.custom_preview_dock), Modifier.fillMaxWidth().height(20.dp), active = true)
                }
            }
            LayoutMode.COMPACT_LANDSCAPE -> {
                Box(Modifier.fillMaxSize()) {
                    PreviewZoneBox(
                        stringResource(R.string.custom_preview_compact_info),
                        Modifier.width(100.dp).height(58.dp).align(Alignment.TopStart),
                        active = true,
                    )
                    if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                        PreviewZoneBox(stringResource(R.string.custom_preview_clock), Modifier.width(64.dp).height(22.dp).align(Alignment.TopEnd))
                    }
                    PreviewZoneBox(
                        stringResource(R.string.custom_preview_dock),
                        Modifier.fillMaxWidth(0.7f).height(22.dp).align(Alignment.BottomCenter),
                        active = true,
                    )
                }
            }
            LayoutMode.STANDARD_LANDSCAPE -> {
                Box(Modifier.fillMaxSize()) {
                    PreviewZoneBox(
                        stringResource(R.string.custom_preview_info_panel),
                        Modifier.width(96.dp).fillMaxHeight(0.72f).align(Alignment.TopStart),
                        active = true,
                    )
                    if (arrangement.isVisible(DashboardWidget.STATUS_PILL)) {
                        PreviewZoneBox(stringResource(R.string.custom_preview_clock), Modifier.width(64.dp).height(22.dp).align(Alignment.TopCenter))
                    }
                    if (arrangement.isVisible(DashboardWidget.SEARCH_BAR)) {
                        PreviewZoneBox(stringResource(R.string.dashboard_where_to), Modifier.width(96.dp).height(22.dp).align(Alignment.TopEnd))
                    }
                    PreviewZoneBox(
                        stringResource(R.string.custom_preview_dock),
                        Modifier.width(160.dp).height(22.dp).align(Alignment.BottomCenter),
                        active = true,
                    )
                    if (arrangement.isVisible(DashboardWidget.MEDIA_PLAYER)) {
                        PreviewZoneBox(
                            stringResource(R.string.custom_preview_mini_player),
                            Modifier.width(96.dp).height(28.dp).align(Alignment.BottomEnd),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewZoneBox(label: String, modifier: Modifier = Modifier, active: Boolean = false) {
    val c = DriveTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) c.accent.copy(alpha = 0.25f) else c.activePill)
            .border(1.dp, if (active) c.accent else c.glassBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = DriveTheme.typography.labelSmall, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
