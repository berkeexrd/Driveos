package com.driveos.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.driveos.core.designsystem.R
import com.driveos.core.designsystem.focus.driveFocusRing
import com.driveos.core.designsystem.focus.driveFocusable
import com.driveos.core.designsystem.glass.glassSurface
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.DockDestination

/** Glyph for a dock destination. */
fun DockDestination.glyph(): DriveGlyph = when (this) {
    DockDestination.NAVIGATION -> DriveGlyph.NAVIGATION
    DockDestination.MEDIA -> DriveGlyph.MEDIA
    DockDestination.PHONE -> DriveGlyph.PHONE
    DockDestination.VEHICLE -> DriveGlyph.VEHICLE
    DockDestination.CAMERA -> DriveGlyph.CAMERA
    DockDestination.APPS -> DriveGlyph.APPS
    DockDestination.SETTINGS -> DriveGlyph.SETTINGS
}

/** Default English label for a dock destination (non-Composable callers). */
fun DockDestination.label(): String = when (this) {
    DockDestination.NAVIGATION -> "Navigation"
    DockDestination.MEDIA -> "Media"
    DockDestination.PHONE -> "Phone"
    DockDestination.VEHICLE -> "Vehicle"
    DockDestination.CAMERA -> "Camera"
    DockDestination.APPS -> "Apps"
    DockDestination.SETTINGS -> "Settings"
}

/** Localized label for a dock destination in Compose UI. */
@Composable
fun DockDestination.localizedDockLabel(): String = when (this) {
    DockDestination.NAVIGATION -> stringResource(R.string.ds_dock_navigation)
    DockDestination.MEDIA -> stringResource(R.string.ds_dock_media)
    DockDestination.PHONE -> stringResource(R.string.ds_dock_phone)
    DockDestination.VEHICLE -> stringResource(R.string.ds_dock_vehicle)
    DockDestination.CAMERA -> stringResource(R.string.ds_dock_camera)
    DockDestination.APPS -> stringResource(R.string.ds_dock_apps)
    DockDestination.SETTINGS -> stringResource(R.string.ds_dock_settings)
}

/**
 * Bottom dock: the 7 destinations, each >= 76dp touch target, active one highlighted with a 12 % white pill.
 *
 * @param selected highlighted destination, or null when the dashboard home (map) is showing.
 * @param showLabels labels under icons (hidden in compact layouts to keep 76dp targets on 800dp-wide screens).
 * @param onLongPress long-press hook (A-026: dock long-press fires the voice trigger).
 */
@Composable
fun Dock(
    selected: DockDestination?,
    onSelect: (DockDestination) -> Unit,
    modifier: Modifier = Modifier,
    destinations: List<DockDestination> = DockDestination.entries,
    showLabels: Boolean = true,
    onLongPress: (() -> Unit)? = null,
    itemMinHeight: androidx.compose.ui.unit.Dp = DriveTheme.dimens.dockTarget,
    distributeEvenly: Boolean = false,
) {
    val c = DriveTheme.colors
    val d = DriveTheme.dimens
    val itemShape = RoundedCornerShape(d.dockRadius - 6.dp)
    Row(
        modifier
            .glassSurface(d.dockShape)
            .padding(6.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        destinations.forEach { dest ->
            val isActive = dest == selected
            val destLabel = dest.localizedDockLabel()
            val itemMod = if (distributeEvenly) {
                Modifier
                    .weight(1f)
                    .heightIn(min = itemMinHeight)
            } else {
                Modifier.defaultMinSize(minWidth = d.dockTarget, minHeight = itemMinHeight)
            }
            Column(
                itemMod
                    .clip(itemShape)
                    .background(if (isActive) c.activePill else Color.Transparent)
                    .semantics { this.selected = isActive }
                    .driveFocusable(
                        itemShape,
                        role = Role.Tab,
                        onClickLabel = destLabel,
                        onLongClick = onLongPress,
                        onClick = { onSelect(dest) },
                    )
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                DriveIcon(
                    dest.glyph(),
                    contentDescription = if (showLabels) null else destLabel,
                    tint = if (isActive) c.textPrimary else c.textSecondary,
                    size = if (distributeEvenly) 24.dp else d.dockIconSize,
                )
                if (showLabels) {
                    Text(
                        destLabel,
                        style = DriveTheme.typography.labelSmall,
                        color = if (isActive) c.textPrimary else c.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp).widthIn(max = d.dockTarget + 8.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .padding(top = if (showLabels) 3.dp else 5.dp)
                        .size(width = 18.dp, height = 3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (isActive) c.accent else Color.Transparent),
                )
            }
        }
    }
}

/** Settings row with a switch; the whole row is the focus/click target (rotary friendly). */
@Composable
fun DriveSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
) {
    val c = DriveTheme.colors
    val shape = DriveTheme.dimens.buttonShape
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = DriveTheme.dimens.minTouchTarget)
            .clip(shape)
            .driveFocusable(shape, enabled = enabled, role = Role.Switch, onClick = { onCheckedChange(!checked) })
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = DriveTheme.typography.labelLarge, color = if (enabled) c.textPrimary else c.textMuted)
            if (supporting != null) Text(supporting, style = DriveTheme.typography.labelSmall, color = c.textMuted, maxLines = 2)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = c.accent,
                checkedThumbColor = c.onAccent,
                uncheckedTrackColor = c.activePill,
                uncheckedThumbColor = c.textMuted,
                uncheckedBorderColor = c.hairline,
            ),
        )
    }
}

/** Single-choice segmented control (each option a >= 56dp focus target). */
@Composable
fun <T> SegmentedChoice(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = DriveTheme.colors
    val shape = DriveTheme.dimens.buttonShape
    Row(
        modifier
            .clip(shape)
            .background(c.activePill.copy(alpha = c.activePill.alpha * 0.6f))
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val isSel = option == selected
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .background(if (isSel) c.accent else Color.Transparent)
                    .semantics { this.selected = isSel }
                    .driveFocusable(shape, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(option) })
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label(option), style = DriveTheme.typography.labelSmall, color = if (isSel) c.onAccent else c.textSecondary, maxLines = 1)
            }
        }
    }
}

/** Accent swatch used by the theme engine's color picker. */
@Composable
fun ColorSwatch(
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = DriveTheme.colors
    Box(
        modifier
            .size(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(if (selected) c.textPrimary else Color.Transparent)
            .driveFocusable(RoundedCornerShape(26.dp), enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(if (selected) 3.dp else 0.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(23.dp)).background(color))
    }
}
