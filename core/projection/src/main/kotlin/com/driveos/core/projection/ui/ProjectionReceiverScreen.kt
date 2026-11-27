package com.driveos.core.projection.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.driveos.core.designsystem.component.AccentDot
import com.driveos.core.designsystem.component.DriveButton
import com.driveos.core.designsystem.component.DriveButtonStyle
import com.driveos.core.designsystem.component.DriveText
import com.driveos.core.designsystem.component.SectionHeader
import com.driveos.core.designsystem.focus.driveFocusable
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.KeyAction
import com.driveos.core.model.ProjectionInputEvent
import com.driveos.core.model.ProjectionSessionState
import com.driveos.core.model.ProjectionTransport
import com.driveos.core.model.TouchAction
import com.driveos.core.projection.R
import com.driveos.core.projection.capture.TouchCoordinateMapper
import com.driveos.core.projection.session.ProjectionReceiverImpl
import com.driveos.core.projection.transport.TransportAvailability
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class LocalTouchRipple(val id: Long, val x: Float, val y: Float, val createdAtMs: Long)

/**
 * Head-unit-side (SINK) Mode B projection receiver screen.
 *
 * Renders the decoded H.264/HEVC stream into a full-bleed `SurfaceView`, captures multi-touch,
 * steering-wheel/hardware keys, and rotary scroll events back to the phone with immediate local
 * touch feedback (ADR-015), and shows a toggleable live telemetry overlay.
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
fun ProjectionReceiverScreen(
    receiver: ProjectionReceiverImpl,
    modifier: Modifier = Modifier,
) {
    val state by receiver.state.collectAsState()
    val stats by receiver.stats.collectAsState()
    val statusMessage by receiver.statusMessage.collectAsState()
    val latencyEstimate by receiver.latencyEstimate.collectAsState()
    val pairingPin by receiver.pairingPin.collectAsState()

    var selectedTransport by remember { mutableStateOf(ProjectionTransport.TCP_WIFI) }
    var showStatsOverlay by remember { mutableStateOf(true) }
    val ripples = remember { mutableStateListOf<LocalTouchRipple>() }
    val scope = rememberCoroutineScope()

    val isStreaming = state is ProjectionSessionState.Streaming
    val isConnecting = state is ProjectionSessionState.Connecting
    val streamConfig = (state as? ProjectionSessionState.Streaming)?.config
    val colors = DriveTheme.colors
    val typography = DriveTheme.typography
    val dimens = DriveTheme.dimens

    // Expire local touch feedback rings after 260 ms.
    LaunchedEffect(ripples.size) {
        if (ripples.isNotEmpty()) {
            delay(280L)
            val cutoff = System.currentTimeMillis() - 260L
            ripples.removeAll { it.createdAtMs < cutoff }
        }
    }

    DisposableEffect(Unit) {
        onDispose { receiver.attachSurface(null) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.mapBackground)
            .focusable()
            .onKeyEvent { keyEvent ->
                if (!isStreaming) return@onKeyEvent false
                val action = when (keyEvent.type) {
                    KeyEventType.KeyDown -> KeyAction.DOWN
                    KeyEventType.KeyUp -> KeyAction.UP
                    else -> return@onKeyEvent false
                }
                val native = keyEvent.nativeKeyEvent
                receiver.sendInput(
                    ProjectionInputEvent.Key(
                        keyCode = native.keyCode,
                        action = action,
                        metaState = native.metaState,
                        timestampMs = System.currentTimeMillis(),
                    ),
                )
            }
            .onRotaryScrollEvent { rotary ->
                if (!isStreaming) return@onRotaryScrollEvent false
                val delta = rotary.verticalScrollPixels.roundToInt().let { if (it == 0) 1 else it }
                receiver.sendInput(
                    ProjectionInputEvent.Rotary(
                        delta = delta,
                        timestampMs = System.currentTimeMillis(),
                    ),
                )
            },
    ) {
        // Full-bleed video output SurfaceView + touch back-channel capture.
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(
                        object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                receiver.attachSurface(holder.surface)
                            }

                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                val dpi = ctx.resources.displayMetrics.densityDpi
                                val hz = runCatching { display?.refreshRate ?: 60f }.getOrDefault(60f)
                                receiver.updateDisplayMetrics(width, height, dpi, hz)
                                receiver.attachSurface(holder.surface)
                            }

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                receiver.attachSurface(null)
                            }
                        },
                    )
                    setOnTouchListener { view, motion ->
                        if (receiver.state.value !is ProjectionSessionState.Streaming) return@setOnTouchListener false
                        val cfg = (receiver.state.value as? ProjectionSessionState.Streaming)?.config
                        val rect = TouchCoordinateMapper.fitVideoRect(
                            viewW = view.width.toFloat(),
                            viewH = view.height.toFloat(),
                            videoW = cfg?.width ?: view.width,
                            videoH = cfg?.height ?: view.height,
                        )
                        val actionMasked = motion.actionMasked
                        val nowMs = System.currentTimeMillis()
                        when (actionMasked) {
                            MotionEvent.ACTION_DOWN,
                            MotionEvent.ACTION_POINTER_DOWN,
                            MotionEvent.ACTION_UP,
                            MotionEvent.ACTION_POINTER_UP,
                            -> {
                                val idx = motion.actionIndex
                                val id = motion.getPointerId(idx)
                                val x = motion.getX(idx)
                                val y = motion.getY(idx)
                                if (actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                                    ripples.add(LocalTouchRipple(nowMs + id, x, y, nowMs))
                                }
                                val norm = TouchCoordinateMapper.viewToNormalized(x, y, rect) ?: return@setOnTouchListener true
                                val touchAction = when (actionMasked) {
                                    MotionEvent.ACTION_DOWN -> TouchAction.DOWN
                                    MotionEvent.ACTION_POINTER_DOWN -> TouchAction.POINTER_DOWN
                                    MotionEvent.ACTION_UP -> TouchAction.UP
                                    else -> TouchAction.POINTER_UP
                                }
                                receiver.sendInput(ProjectionInputEvent.Touch(touchAction, id, norm.first, norm.second, nowMs))
                            }
                            MotionEvent.ACTION_MOVE -> {
                                for (i in 0 until motion.pointerCount) {
                                    val id = motion.getPointerId(i)
                                    val norm = TouchCoordinateMapper.viewToNormalized(motion.getX(i), motion.getY(i), rect) ?: continue
                                    receiver.sendInput(ProjectionInputEvent.Touch(TouchAction.MOVE, id, norm.first, norm.second, nowMs))
                                }
                            }
                            MotionEvent.ACTION_CANCEL -> {
                                receiver.sendInput(ProjectionInputEvent.Touch(TouchAction.CANCEL, 0, 0f, 0f, nowMs))
                            }
                        }
                        true
                    }
                }
            },
        )

        // Immediate local touch ripple overlay (reduces perceived latency per FEASIBILITY §6).
        if (isStreaming && ripples.isNotEmpty()) {
            val accent = colors.accent
            Canvas(Modifier.fillMaxSize()) {
                ripples.forEach { r ->
                    drawCircle(
                        color = accent.copy(alpha = 0.35f),
                        radius = 28.dp.toPx(),
                        center = Offset(r.x, r.y),
                        style = Stroke(width = 3.dp.toPx()),
                    )
                }
            }
        }

        // Streaming controls + stats HUD
        if (isStreaming) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(20.dp)
                    .widthIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DriveButton(
                        text = if (showStatsOverlay) {
                            stringResource(R.string.projection_receiver_hide_stats)
                        } else {
                            stringResource(R.string.projection_receiver_show_stats)
                        },
                        style = DriveButtonStyle.SECONDARY,
                        onClick = { showStatsOverlay = !showStatsOverlay },
                    )
                    DriveButton(
                        text = stringResource(R.string.projection_receiver_disconnect),
                        style = DriveButtonStyle.DANGER,
                        onClick = { scope.launch { receiver.stop() } },
                    )
                }
                if (showStatsOverlay) {
                    ProjectionStatsOverlay(
                        stats = stats,
                        config = streamConfig,
                        latencyEstimate = latencyEstimate,
                        latencyLabel = stringResource(R.string.projection_stat_decode),
                    )
                }
            }
        } else {
            // Setup / connection card when not streaming
            GlassPanel(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AccentDot(color = if (isConnecting) colors.accent else colors.textMuted, size = 10.dp)
                        DriveText(stringResource(R.string.projection_receiver_title), style = typography.title)
                    }
                    DriveText(statusMessage, style = typography.label, color = colors.textSecondary, maxLines = 2)

                    SectionHeader(stringResource(R.string.projection_receiver_transport_header))
                    ProjectionTransport.entries.forEach { transport ->
                        val avail = receiver.transportAvailability(transport)
                        val picked = selectedTransport == transport
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(dimens.buttonShape)
                                .background(if (picked) colors.activePill else colors.glassFill.copy(alpha = 0f))
                                .driveFocusable(dimens.buttonShape, enabled = !isConnecting) {
                                    selectedTransport = transport
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                DriveText(transportLabel(transport), style = typography.labelLarge)
                                DriveText(
                                    text = when (avail) {
                                        TransportAvailability.Available -> transportHint(transport)
                                        is TransportAvailability.Unavailable -> avail.reason
                                    },
                                    style = typography.labelSmall,
                                    color = if (avail is TransportAvailability.Available) colors.textMuted else colors.warning,
                                    maxLines = 2,
                                )
                            }
                            if (picked) AccentDot()
                        }
                    }

                    SectionHeader(stringResource(R.string.projection_encryption_header))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            DriveText(
                                text = if (pairingPin != null) {
                                    stringResource(
                                        R.string.projection_receiver_pin_display,
                                        pairingPin!!.chunked(3).joinToString(" "),
                                    )
                                } else {
                                    stringResource(R.string.projection_receiver_unencrypted)
                                },
                                style = typography.labelLarge,
                                color = if (pairingPin != null) colors.success else colors.textSecondary,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DriveButton(
                                text = if (pairingPin == null) {
                                    stringResource(R.string.projection_receiver_generate_pin)
                                } else {
                                    stringResource(R.string.projection_receiver_new_pin)
                                },
                                style = DriveButtonStyle.SECONDARY,
                                enabled = !isConnecting,
                                onClick = { receiver.generatePairingPin() },
                            )
                            if (pairingPin != null) {
                                DriveButton(
                                    text = stringResource(R.string.projection_receiver_clear),
                                    style = DriveButtonStyle.SECONDARY,
                                    enabled = !isConnecting,
                                    onClick = { receiver.setPairingPin(null) },
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!isConnecting) {
                            DriveButton(
                                text = stringResource(R.string.projection_receiver_listen),
                                style = DriveButtonStyle.PRIMARY,
                                onClick = { scope.launch { receiver.start(selectedTransport) } },
                            )
                        } else {
                            DriveButton(
                                text = stringResource(R.string.projection_receiver_cancel),
                                style = DriveButtonStyle.DANGER,
                                onClick = { scope.launch { receiver.stop() } },
                            )
                        }
                    }
                }
            }
        }
    }
}
