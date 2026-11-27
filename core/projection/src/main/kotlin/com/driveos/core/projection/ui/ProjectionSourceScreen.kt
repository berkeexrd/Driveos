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
        DriveText("Mode B · Project to Head Unit", style = typography.title)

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
                            text = "Start Projection",
                            style = DriveButtonStyle.PRIMARY,
                            onClick = {
                                if (selectedTransport == ProjectionTransport.TCP_WIFI && manualHost.isNotBlank()) {
                                    val port = manualPort.toIntOrNull() ?: ProjectionPorts.TCP_SINK
                                    controller.selectPeer(
                                        ProjectionPeer(
                                            name = "Manual ($manualHost)",
                                            host = manualHost.trim(),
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
                            text = "Stop Projection",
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
                latencyLabel = "Encode",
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
                    SectionHeader("Link Encryption (Optional)")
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
                    label = { Text("6-Digit Pairing PIN") },
                    placeholder = { Text("Leave blank for unencrypted LAN") },
                    singleLine = true,
                    enabled = !isActive,
                    modifier = Modifier.fillMaxWidth(),
                )
                DriveText(
                    text = when {
                        pairingPin != null -> "Authenticated AES-256-GCM active for PIN $pairingPin."
                        pinInput.isNotEmpty() -> "Enter all 6 digits shown on the head unit."
                        else -> "Optional: enter the 6-digit PIN from the receiver to encrypt the link."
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
                SectionHeader("Capture Pipeline")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DriveButton(
                        text = "B1 · DriveOS UI",
                        style = if (captureMode == ProjectionCaptureMode.VIRTUAL_DISPLAY_B1) DriveButtonStyle.PRIMARY else DriveButtonStyle.SECONDARY,
                        enabled = !isActive,
                        onClick = { controller.setCaptureMode(ProjectionCaptureMode.VIRTUAL_DISPLAY_B1) },
                        modifier = Modifier.weight(1f),
                    )
                    DriveButton(
                        text = "B2 · Screen Mirror",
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
                SectionHeader("Transport")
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
                    SectionHeader("Discovered Receivers")
                    if (peers.isEmpty()) {
                        DriveText(
                            text = "Searching for DriveOS head units (_driveos._tcp)…",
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
                        DriveText("Manual IP fallback", style = typography.labelSmall, color = colors.textSecondary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedTextField(
                                value = manualHost,
                                onValueChange = { manualHost = it },
                                label = { Text("Head Unit IP") },
                                singleLine = true,
                                enabled = !isActive,
                                modifier = Modifier.weight(2f),
                            )
                            OutlinedTextField(
                                value = manualPort,
                                onValueChange = { manualPort = it },
                                label = { Text("Port") },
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

internal fun transportLabel(transport: ProjectionTransport): String = when (transport) {
    ProjectionTransport.USB_AOA -> "USB Cable (AOA 1.0/2.0)"
    ProjectionTransport.TCP_WIFI -> "Wi-Fi / Hotspot (TCP + NSD)"
    ProjectionTransport.WIFI_DIRECT -> "Wi-Fi Direct (P2P)"
    ProjectionTransport.ADB_SOCKET -> "ADB Reverse Socket (Dev)"
}

internal fun transportHint(transport: ProjectionTransport): String = when (transport) {
    ProjectionTransport.USB_AOA -> "Lowest latency (< 80 ms target), no Wi-Fi required"
    ProjectionTransport.TCP_WIFI -> "Auto-discovers receivers on the same LAN or phone hotspot"
    ProjectionTransport.WIFI_DIRECT -> "Direct peer-to-peer wireless link without a router"
    ProjectionTransport.ADB_SOCKET -> "Developer loopback on port ${ProjectionPorts.ADB}"
}

internal fun stateSummary(state: ProjectionSessionState): String = when (state) {
    ProjectionSessionState.Idle -> "Idle · ready to project"
    is ProjectionSessionState.Connecting -> "Connecting via ${transportLabel(state.transport)}…"
    ProjectionSessionState.AwaitingPermission -> "Awaiting screen-capture consent for B2 mirror"
    is ProjectionSessionState.Streaming -> "Streaming to ${state.peerName ?: "Head Unit"} (${state.config.width}×${state.config.height})"
    is ProjectionSessionState.Error -> "Error: ${state.message}"
    is ProjectionSessionState.Unavailable -> "Unavailable: ${state.reason}"
}
