package com.driveos.core.projection.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.driveos.core.designsystem.component.AccentDot
import com.driveos.core.designsystem.component.DriveButton
import com.driveos.core.designsystem.component.DriveButtonStyle
import com.driveos.core.designsystem.component.DriveText
import com.driveos.core.designsystem.component.HairlineDivider
import com.driveos.core.designsystem.component.SectionHeader
import com.driveos.core.designsystem.focus.driveFocusable
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.ProjectionConfig
import com.driveos.core.model.ProjectionSessionState
import com.driveos.core.model.ProjectionTransport
import com.driveos.core.model.VideoCodec
import com.driveos.core.projection.R
import com.driveos.core.projection.capture.ProjectionCaptureMode
import com.driveos.core.projection.capture.ProjectionInputCapability
import com.driveos.core.projection.session.ProjectionControllerImpl
import com.driveos.core.projection.transport.ProjectionPeer
import com.driveos.core.projection.transport.ProjectionPorts
import com.driveos.core.projection.transport.TransportAvailability
import kotlinx.coroutines.launch

/**
 * Phone-side (SOURCE) Mode B projection control screen.
 *
 * Allows selecting transport (USB AOA, Wi-Fi TCP + NSD discovery / manual host, Wi-Fi Direct, ADB),
 * choosing B1 Virtual Display (default) vs B2 MediaProjection opt-in mirror, and viewing live stats.
 */
@Composable
fun ProjectionSourceScreen(
    controller: ProjectionControllerImpl,
    onRequestMediaProjectionConsent: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val stats by controller.stats.collectAsState()
    val captureMode by controller.captureMode.collectAsState()
    val inputCapability by controller.inputCapability.collectAsState()
    val peers by controller.discoveredPeers.collectAsState()
    val selectedPeer by controller.selectedPeer.collectAsState()
    val latencyEstimate by controller.latencyEstimate.collectAsState()
    val pairingPin by controller.pairingPin.collectAsState()
    val context = LocalContext.current

    var selectedTransport by remember { mutableStateOf(ProjectionTransport.TCP_WIFI) }
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(ProjectionPorts.TCP_SINK.toString()) }
    var pinInput by remember(pairingPin) { mutableStateOf(pairingPin.orEmpty()) }
    val scope = rememberCoroutineScope()

    DisposableEffect(selectedTransport) {
        if (selectedTransport == ProjectionTransport.TCP_WIFI || selectedTransport == ProjectionTransport.WIFI_DIRECT) {
            controller.startDiscovery(selectedTransport)
        }
        onDispose { controller.stopDiscovery() }
    }

    val isActive = state is ProjectionSessionState.Connecting || state is ProjectionSessionState.Streaming
    val colors = DriveTheme.colors
    val typography = DriveTheme.typography
    val dimens = DriveTheme.dimens

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.mapBackground)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        DriveText(stringResource(R.string.projection_source_title), style = typography.title)

        // Live state + telemetry
        GlassPanel(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val dotColor = when (state) {
                        is ProjectionSessionState.Streaming -> colors.success
                        is ProjectionSessionState.Connecting -> colors.accent
                        is ProjectionSessionState.Error,
                        is ProjectionSessionState.Unavailable,
                        is ProjectionSessionState.AwaitingPermission,
                        -> colors.warning
                        ProjectionSessionState.Idle -> colors.textMuted
                    }
                    AccentDot(color = dotColor, size = 10.dp)
                    DriveText(stateSummary(state), style = typography.heading, maxLines = 2)
                }

                val cap = inputCapability
                if (cap is ProjectionInputCapability.InputUnavailable) {
                    DriveText(
                        text = cap.reason,
                        style = typography.labelSmall,
                        color = colors.warning,
                        maxLines = 3,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!isActive) {
                        DriveButton(
                            text = stringResource(R.string.projection_start),
                            style = DriveButtonStyle.PRIMARY,
                            onClick = {
                                if (selectedTransport == ProjectionTransport.TCP_WIFI && manualHost.isNotBlank()) {
                                    val port = manualPort.toIntOrNull() ?: ProjectionPorts.TCP_SINK
                                    val hostTrimmed = manualHost.trim()
                                    controller.selectPeer(
                                        ProjectionPeer(
                                            name = context.getString(R.string.projection_manual_peer, hostTrimmed),
                                            host = hostTrimmed,
                                            port = port,
                                            transport = ProjectionTransport.TCP_WIFI,
                                        ),
                                    )
                                }
                                val codecs = controller.supportedCodecs()
                                val preferredCodec = if (VideoCodec.H264 in codecs) VideoCodec.H264 else codecs.firstOrNull() ?: VideoCodec.H264
                                scope.launch {
                                    val result = controller.start(
                                        config = ProjectionConfig(
                                            width = 1280,
                                            height = 720,
                                            fps = 60,
                                            bitrateBps = 6_000_000,
                                            codec = preferredCodec,
                                        ),
                                        transport = selectedTransport,
                                    )
                                    if (result.isFailure && controller.state.value is ProjectionSessionState.AwaitingPermission) {
                                        onRequestMediaProjectionConsent()
                                    }
                                }
                            },
                        )
                    } else {
                        DriveButton(
                            text = stringResource(R.string.projection_stop),
                            style = DriveButtonStyle.DANGER,
                            onClick = { scope.launch { controller.stop() } },
                        )
                    }
                }
            }
        }

        if (state is ProjectionSessionState.Streaming) {
            ProjectionStatsOverlay(
                stats = stats,
                config = (state as ProjectionSessionState.Streaming).config,
                latencyEstimate = latencyEstimate,
                modifier = Modifier.fillMaxWidth(),
                latencyLabel = stringResource(R.string.projection_stat_encode),
            )
        }

        // Optional AES-256-GCM link encryption (6-digit pairing PIN)
        GlassPanel(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(stringResource(R.string.projection_encryption_header))
                    if (pairingPin != null) {
                        DriveText(
                            text = "AES-256-GCM",
                            style = typography.labelSmall,
                            color = colors.success,
                        )
                    }
                }
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { raw ->
                        val digits = raw.filter(Char::isDigit).take(6)
                        pinInput = digits
                        controller.setPairingPin(digits.takeIf { it.length == 6 })
                    },
                    label = { Text(stringResource(R.string.projection_pin_label)) },
                    placeholder = { Text(stringResource(R.string.projection_pin_placeholder)) },
                    singleLine = true,
                    enabled = !isActive,
                    modifier = Modifier.fillMaxWidth(),
                )
                DriveText(
                    text = when {
                        pairingPin != null -> stringResource(R.string.projection_pin_active, pairingPin!!)
                        pinInput.isNotEmpty() -> stringResource(R.string.projection_pin_incomplete)
                        else -> stringResource(R.string.projection_pin_optional)
                    },
                    style = typography.labelSmall,
                    color = if (pairingPin != null) colors.success else colors.textMuted,
                    maxLines = 2,
                )
            }
        }

        // Capture mode picker (B1 vs B2)
        GlassPanel(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SectionHeader(stringResource(R.string.projection_capture_header))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DriveButton(
                        text = stringResource(R.string.projection_capture_b1),
                        style = if (captureMode == ProjectionCaptureMode.VIRTUAL_DISPLAY_B1) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                        enabled = !isActive,
                        onClick = { controller.setCaptureMode(ProjectionCaptureMode.VIRTUAL_DISPLAY_B1) },
                        modifier = Modifier.weight(1f),
                    )
                    DriveButton(
                        text = stringResource(R.string.projection_capture_b2),
                        style = if (captureMode == ProjectionCaptureMode.MEDIA_PROJECTION_B2) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                        enabled = !isActive,
                        onClick = {
                            controller.setCaptureMode(ProjectionCaptureMode.MEDIA_PROJECTION_B2)
                            onRequestMediaProjectionConsent()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Transport picker
        GlassPanel(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SectionHeader(stringResource(R.string.projection_transport_header))
                ProjectionTransport.entries.forEach { transport ->
                    val avail = controller.transportAvailability(transport)
                    val isSelected = selectedTransport == transport
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(dimens.buttonShape)
                            .background(if (isSelected) colors.activePill else colors.glassFill.copy(alpha = 0f))
                            .driveFocusable(dimens.buttonShape, enabled = !isActive) {
                                selectedTransport = transport
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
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
                        if (isSelected) AccentDot()
                    }
                }
            }
        }

        // NSD / Wi-Fi Direct discovered receivers + manual host
        if (selectedTransport == ProjectionTransport.TCP_WIFI || selectedTransport == ProjectionTransport.WIFI_DIRECT) {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SectionHeader(stringResource(R.string.projection_discovered_header))
                    if (peers.isEmpty()) {
                        DriveText(
                            text = stringResource(R.string.projection_searching_receivers),
                            style = typography.label,
                            color = colors.textMuted,
                        )
                    } else {
                        peers.forEach { peer ->
                            val picked = selectedPeer == peer
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(dimens.buttonShape)
                                    .background(if (picked) colors.activePill else colors.glassFill.copy(alpha = 0f))
                                    .driveFocusable(dimens.buttonShape, enabled = !isActive) {
                                        controller.selectPeer(peer)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column {
                                    DriveText(peer.name, style = typography.labelLarge)
                                    DriveText("${peer.host}:${peer.port}", style = typography.labelSmall, color = colors.textMuted)
                                }
                                if (picked) AccentDot()
                            }
                        }
                    }

                    if (selectedTransport == ProjectionTransport.TCP_WIFI) {
                        HairlineDivider()
                        DriveText(
                            stringResource(R.string.projection_manual_ip_fallback),
                            style = typography.labelSmall,
                            color = colors.textSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedTextField(
                                value = manualHost,
                                onValueChange = { manualHost = it },
                                label = { Text(stringResource(R.string.projection_head_unit_ip)) },
                                singleLine = true,
                                enabled = !isActive,
                                modifier = Modifier.weight(2f),
                            )
                            OutlinedTextField(
                                value = manualPort,
                                onValueChange = { manualPort = it },
                                label = { Text(stringResource(R.string.projection_port)) },
                                singleLine = true,
                                enabled = !isActive,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
internal fun transportLabel(transport: ProjectionTransport): String = when (transport) {
    ProjectionTransport.USB_AOA -> stringResource(R.string.projection_transport_usb_aoa)
    ProjectionTransport.TCP_WIFI -> stringResource(R.string.projection_transport_tcp_wifi)
    ProjectionTransport.WIFI_DIRECT -> stringResource(R.string.projection_transport_wifi_direct)
    ProjectionTransport.ADB_SOCKET -> stringResource(R.string.projection_transport_adb)
}

@Composable
internal fun transportHint(transport: ProjectionTransport): String = when (transport) {
    ProjectionTransport.USB_AOA -> stringResource(R.string.projection_hint_usb_aoa)
    ProjectionTransport.TCP_WIFI -> stringResource(R.string.projection_hint_tcp_wifi)
    ProjectionTransport.WIFI_DIRECT -> stringResource(R.string.projection_hint_wifi_direct)
    ProjectionTransport.ADB_SOCKET -> stringResource(R.string.projection_hint_adb, ProjectionPorts.ADB)
}

@Composable
internal fun stateSummary(state: ProjectionSessionState): String = when (state) {
    ProjectionSessionState.Idle -> stringResource(R.string.projection_state_idle)
    is ProjectionSessionState.Connecting -> stringResource(R.string.projection_state_connecting, transportLabel(state.transport))
    ProjectionSessionState.AwaitingPermission -> stringResource(R.string.projection_state_awaiting_permission)
    is ProjectionSessionState.Streaming -> stringResource(
        R.string.projection_state_streaming,
        state.peerName ?: stringResource(R.string.projection_default_head_unit),
        state.config.width,
        state.config.height,
    )
    is ProjectionSessionState.Error -> stringResource(R.string.projection_state_error, state.message)
    is ProjectionSessionState.Unavailable -> stringResource(R.string.projection_state_unavailable, state.reason)
}
