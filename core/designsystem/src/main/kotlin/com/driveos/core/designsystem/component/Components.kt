package com.driveos.core.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.driveos.core.designsystem.R
import com.driveos.core.designsystem.focus.driveFocusable
import com.driveos.core.designsystem.glass.glassSurface
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.icon.glyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.Gear
import com.driveos.core.model.ManeuverType

/** 1dp hairline separator in the theme's hairline color. */
@Composable
fun HairlineDivider(modifier: Modifier = Modifier, vertical: Boolean = false) {
    val color = DriveTheme.colors.hairline
    if (vertical) {
        Box(modifier.width(DriveTheme.dimens.hairline).background(color))
    } else {
        Box(modifier.fillMaxWidth().height(DriveTheme.dimens.hairline).background(color))
    }
}

/** Small accent status dot. */
@Composable
fun AccentDot(modifier: Modifier = Modifier, color: Color = DriveTheme.colors.accent, size: Dp = 8.dp) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/** Top-center pill: digital clock + ambient outside temperature (null = hidden, never invented). */
@Composable
fun StatusPill(
    clock: String,
    temperature: String?,
    modifier: Modifier = Modifier,
) {
    val c = DriveTheme.colors
    val t = DriveTheme.typography
    Row(
        modifier
            .glassSurface(CircleShape)
            .heightIn(min = 44.dp)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(clock, style = t.clock, color = c.textPrimary, maxLines = 1)
        if (temperature != null) {
            Box(Modifier.size(4.dp).clip(CircleShape).background(c.textMuted))
            Text(temperature, style = t.clock, color = c.textSecondary, maxLines = 1)
        }
    }
}

/** "Where to?" search trigger (opens the navigation search; keyboard lockouts are enforced by the screen). */
@Composable
fun SearchTrigger(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.ds_where_to),
    enabled: Boolean = true,
) {
    val c = DriveTheme.colors
    val d = DriveTheme.dimens
    Row(
        modifier
            .glassSurface(d.chipShape)
            .driveFocusable(d.chipShape, enabled = enabled, onClick = onClick)
            .heightIn(min = d.minTouchTarget)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DriveIcon(DriveGlyph.SEARCH, contentDescription = null, tint = c.textSecondary)
        Text(label, style = DriveTheme.typography.labelLarge, color = c.textSecondary, maxLines = 1)
    }
}

/** Home/Work quick chip with live ETA ("12 min"; null ETA shows "—"). One tap starts navigation. */
@Composable
fun QuickChip(
    glyph: DriveGlyph,
    label: String,
    eta: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = DriveTheme.colors
    val d = DriveTheme.dimens
    val navigateLabel = stringResource(R.string.ds_navigate_to_desc, label)
    Row(
        modifier
            .glassSurface(d.chipShape)
            .driveFocusable(d.chipShape, enabled = enabled, onClick = onClick, onClickLabel = navigateLabel)
            .heightIn(min = if (compact) 44.dp else d.minTouchTarget)
            .padding(horizontal = if (compact) 14.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
    ) {
        DriveIcon(glyph, contentDescription = null, tint = c.textPrimary, size = if (compact) 18.dp else 22.dp)
        Text(
            label,
            style = if (compact) DriveTheme.typography.label else DriveTheme.typography.labelLarge,
            color = c.textPrimary,
            maxLines = 1,
        )
        if (eta != null) {
            Text(eta, style = DriveTheme.typography.labelSmall, color = c.accent, maxLines = 1)
        } else if (!compact) {
            Text("—", style = DriveTheme.typography.labelSmall, color = c.textMuted, maxLines = 1)
        }
    }
}

/** Current speed (104sp Light) + unit; overspeed tints the digits (amber → red per [overspeedSeverity]). */
@Composable
fun SpeedReadout(
    speed: String,
    unit: String,
    modifier: Modifier = Modifier,
    overspeed: Boolean = false,
    compact: Boolean = false,
) {
    val c = DriveTheme.colors
    val t = DriveTheme.typography
    val color by animateColorAsState(
        if (overspeed) c.overspeed else c.textPrimary,
        DriveTheme.motion.spec(200),
        label = "speedColor",
    )
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = "$speed $unit" }) {
        Text(speed, style = if (compact) t.speedCompact else t.speed, color = color, maxLines = 1)
        Text(unit, style = t.labelSmall, color = c.textMuted, maxLines = 1)
    }
}

/**
 * Regulatory speed-limit sign: crisp white disc, red ring, black numerals. [limit] null renders nothing (no
 * guessing). [pulsing] (overspeed) scales the sign subtly; disabled when motion is OFF.
 */
@Composable
fun SpeedLimitSign(
    limit: Int?,
    modifier: Modifier = Modifier,
    size: Dp = DriveTheme.dimens.speedSignSize,
    pulsing: Boolean = false,
) {
    if (limit == null) return
    val c = DriveTheme.colors
    val motion = DriveTheme.motion
    val limitDesc = stringResource(R.string.ds_speed_limit_desc, limit)
    val scale = if (pulsing && motion.enabled) {
        val transition = rememberInfiniteTransition(label = "signPulse")
        val s by transition.animateFloat(
            initialValue = 1f,
            targetValue = 1.12f,
            animationSpec = infiniteRepeatable(tween(motion.durationMs(520).coerceAtLeast(1)), RepeatMode.Reverse),
            label = "signPulseScale",
        )
        s
    } else {
        1f
    }
    val measurer = rememberTextMeasurer()
    val baseStyle = DriveTheme.typography.signNumerals
    Canvas(
        modifier
            .size(size)
            .scale(scale)
            .semantics { contentDescription = limitDesc },
    ) {
        val r = this.size.minDimension / 2f
        val ring = r * 0.2f
        drawCircle(c.speedSignDisc, radius = r)
        drawCircle(c.speedSignRing, radius = r - ring / 2f, style = Stroke(ring))
        val text = limit.toString()
        val fontPx = (r * if (text.length >= 3) 0.72f else 0.9f)
        val style = baseStyle.copy(color = c.speedSignNumerals, fontSize = (fontPx / density / fontScale).sp)
        val layout = measurer.measure(text, style)
        drawText(
            layout,
            topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f),
        )
    }
}

/** `P R N D` row. Active gear highlighted; [inferred] gears are drawn in secondary emphasis; UNKNOWN = none. */
@Composable
fun GearSelector(
    active: Gear,
    modifier: Modifier = Modifier,
    inferred: Boolean = false,
) {
    val c = DriveTheme.colors
    val t = DriveTheme.typography
    val gearStateDesc = if (active == Gear.UNKNOWN) {
        stringResource(R.string.ds_gear_unavailable)
    } else {
        stringResource(R.string.ds_gear_active, active.name)
    }
    Row(
        modifier.semantics(mergeDescendants = true) {
            stateDescription = gearStateDesc
        },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(Gear.P, Gear.R, Gear.N, Gear.D).forEach { g ->
            val isActive = g == active
            Box(
                Modifier
                    .size(width = 40.dp, height = 36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isActive) c.activePill else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    g.name,
                    style = t.labelLarge,
                    color = when {
                        isActive && !inferred -> c.accent
                        isActive -> c.textPrimary
                        else -> c.textMuted
                    },
                )
            }
        }
    }
}

/** Next-turn: vector arrow + distance (40sp) + street name (single line, ellipsized). */
@Composable
fun NextTurnCard(
    maneuver: ManeuverType,
    distance: String,
    distanceUnit: String,
    street: String?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val c = DriveTheme.colors
    val t = DriveTheme.typography
    Row(
        modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier
                .size(if (compact) 48.dp else 60.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(c.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            DriveIcon(maneuver.glyph(), contentDescription = maneuver.name.lowercase().replace('_', ' '), tint = c.accent, size = if (compact) 32.dp else 40.dp)
        }
        Column(Modifier.weight(1f, fill = false)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(distance, style = if (compact) t.eta else t.turnDistance, color = c.textPrimary, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Text(distanceUnit, style = t.labelSmall, color = c.textMuted, modifier = Modifier.padding(bottom = 6.dp))
            }
            if (street != null) {
                Text(street, style = t.labelLarge, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** ETA: minutes (26sp Medium) · distance · arrival clock. */
@Composable
fun EtaBlock(
    minutes: String,
    distance: String,
    arrival: String,
    modifier: Modifier = Modifier,
    distanceUnit: String = "km",
) {
    val c = DriveTheme.colors
    val t = DriveTheme.typography
    Row(
        modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Text(minutes, style = t.eta, color = c.textPrimary, maxLines = 1)
            Text(stringResource(R.string.ds_eta_min), style = t.labelSmall, color = c.textMuted)
        }
        Column {
            Text(distance, style = t.eta, color = c.textSecondary, maxLines = 1)
            Text(distanceUnit, style = t.labelSmall, color = c.textMuted)
        }
        Column {
            Text(arrival, style = t.eta, color = c.textSecondary, maxLines = 1)
            Text(stringResource(R.string.ds_eta_arrival), style = t.labelSmall, color = c.textMuted)
        }
    }
}

/** Footer "Adaptive performance · 36°C" with accent (or warning) dot. */
@Composable
fun ThermalFooter(
    text: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
) {
    val c = DriveTheme.colors
    Row(
        modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AccentDot(color = if (warning) c.warning else c.accent)
        Text(text, style = DriveTheme.typography.labelSmall, color = c.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Artwork square with a neutral fallback glyph when the session exposes no artwork. */
@Composable
fun Artwork(
    artwork: ImageBitmap?,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
) {
    val c = DriveTheme.colors
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(c.activePill),
        contentAlignment = Alignment.Center,
    ) {
        if (artwork != null) {
            Image(
                artwork,
                contentDescription = stringResource(R.string.ds_album_artwork),
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
            )
        } else {
            DriveIcon(DriveGlyph.MEDIA, contentDescription = null, tint = c.textMuted, size = size * 0.45f)
        }
    }
}

/** Large circular play/pause (accent fill). */
@Composable
fun PlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = DriveTheme.dimens.playButtonSize,
    enabled: Boolean = true,
) {
    val c = DriveTheme.colors
    val actionLabel = stringResource(if (isPlaying) R.string.ds_pause else R.string.ds_play)
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (enabled) c.accent else c.activePill)
            .driveFocusable(CircleShape, enabled = enabled, onClick = onClick, onClickLabel = actionLabel),
        contentAlignment = Alignment.Center,
    ) {
        DriveIcon(
            if (isPlaying) DriveGlyph.PAUSE else DriveGlyph.PLAY,
            contentDescription = actionLabel,
            tint = if (enabled) c.onAccent else c.textMuted,
            size = size * 0.46f,
        )
    }
}

/** Mini media player: artwork, title, artist, large circular play/pause. Tapping the body opens Media. */
@Composable
fun MiniPlayer(
    title: String,
    artist: String?,
    artwork: ImageBitmap?,
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    onNext: (() -> Unit)? = null,
    controlsEnabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = DriveTheme.colors
    val d = DriveTheme.dimens
    val openMediaLabel = stringResource(R.string.ds_open_media)
    val nextTrackDesc = stringResource(R.string.ds_next_track)
    Row(
        modifier
            .glassSurface(d.panelShape)
            .padding(if (compact) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
    ) {
        Row(
            Modifier
                .weight(1f)
                .driveFocusable(RoundedCornerShape(14.dp), onClick = onOpen, onClickLabel = openMediaLabel),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
        ) {
            Artwork(artwork, size = if (compact) 44.dp else 56.dp)
            Column(Modifier.weight(1f)) {
                Text(title, style = DriveTheme.typography.labelLarge, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (artist != null) {
                    Text(artist, style = if (compact) DriveTheme.typography.labelSmall else DriveTheme.typography.label, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (onNext != null) {
            DriveIconButton(
                DriveGlyph.NEXT,
                contentDescription = nextTrackDesc,
                onClick = onNext,
                enabled = controlsEnabled,
                size = if (compact) 44.dp else d.minTouchTarget,
            )
        }
        PlayPauseButton(
            isPlaying = isPlaying,
            onClick = onPlayPause,
            size = if (compact) 46.dp else d.playButtonSize,
            enabled = controlsEnabled,
        )
    }
}

/** Visual weights for [DriveButton]. */
enum class DriveButtonStyle { PRIMARY, SECONDARY, GHOST, DANGER }

/** Text button with optional leading glyph; min 56dp tall (A-025). */
@Composable
fun DriveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    glyph: DriveGlyph? = null,
    style: DriveButtonStyle = DriveButtonStyle.SECONDARY,
    enabled: Boolean = true,
) {
    val c = DriveTheme.colors
    val d = DriveTheme.dimens
    val (bg, fg) = when (style) {
        DriveButtonStyle.PRIMARY -> c.accent to c.onAccent
        DriveButtonStyle.SECONDARY -> c.activePill to c.textPrimary
        DriveButtonStyle.GHOST -> Color.Transparent to c.textPrimary
        DriveButtonStyle.DANGER -> c.overspeed.copy(alpha = 0.18f) to c.overspeed
    }
    Row(
        modifier
            .defaultMinSize(minHeight = d.minTouchTarget)
            .clip(d.buttonShape)
            .background(if (enabled) bg else c.activePill.copy(alpha = 0.06f))
            .driveFocusable(d.buttonShape, enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (enabled) fg else c.textMuted
        if (glyph != null) DriveIcon(glyph, contentDescription = null, tint = tint, size = 22.dp)
        Text(text, style = DriveTheme.typography.labelLarge, color = tint, maxLines = 1, textAlign = TextAlign.Center)
    }
}

/** Square icon button (min 56dp). */
@Composable
fun DriveIconButton(
    glyph: DriveGlyph,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = DriveTheme.dimens.minTouchTarget,
    enabled: Boolean = true,
    filled: Boolean = false,
    tint: Color = DriveTheme.colors.textPrimary,
) {
    val c = DriveTheme.colors
    val shape = DriveTheme.dimens.buttonShape
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(if (filled) c.activePill else Color.Transparent)
            .driveFocusable(shape, enabled = enabled, onClick = onClick, onClickLabel = contentDescription),
        contentAlignment = Alignment.Center,
    ) {
        DriveIcon(glyph, contentDescription = contentDescription, tint = if (enabled) tint else c.textMuted)
    }
}

/** Section title used in dock destination screens. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            style = DriveTheme.typography.heading,
            color = DriveTheme.colors.textSecondary,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        trailing()
    }
}

/** Convenience text with theme defaults (avoids repeating color/style lookups in feature code). */
@Composable
fun DriveText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = DriveTheme.typography.label,
    color: Color = DriveTheme.colors.textPrimary,
    maxLines: Int = 1,
    textAlign: TextAlign? = null,
) {
    Text(text, modifier = modifier, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis, textAlign = textAlign)
}

/** Constrains content to the spec's ultra-wide zone width so panels never stretch. */
fun Modifier.zoneWidth(max: Dp): Modifier = this.widthIn(max = max)
