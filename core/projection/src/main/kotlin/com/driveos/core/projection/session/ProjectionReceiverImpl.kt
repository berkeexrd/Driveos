package com.driveos.core.projection.session

import android.content.Context
import android.os.Build
import android.util.Log
import android.view.Surface
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.ProjectionInputEvent
import com.driveos.core.model.ProjectionReceiver
import com.driveos.core.model.ProjectionRole
import com.driveos.core.model.ProjectionSessionState
import com.driveos.core.model.ProjectionStats
import com.driveos.core.model.ProjectionTransport
import com.driveos.core.model.VideoCodec
import com.driveos.core.projection.R
import com.driveos.core.projection.abr.LatencyBudgetModel
import com.driveos.core.projection.abr.LatencyEstimate
import com.driveos.core.projection.abr.LatencyInputs
import com.driveos.core.projection.codec.CodecSelector
import com.driveos.core.projection.codec.VideoDecoder
import com.driveos.core.projection.crypto.EncryptedProjectionLink
import com.driveos.core.projection.crypto.PairingPinCrypto
import com.driveos.core.projection.protocol.ByeReason
import com.driveos.core.projection.protocol.Capabilities
import com.driveos.core.projection.protocol.Feedback
import com.driveos.core.projection.protocol.IdrReason
import com.driveos.core.projection.protocol.InputKind
import com.driveos.core.projection.protocol.SourceStats
import com.driveos.core.projection.protocol.StreamConfig
import com.driveos.core.projection.transport.AoaHostTransport
import com.driveos.core.projection.transport.NsdProjectionDiscovery
import com.driveos.core.projection.transport.ProjectionLink
import com.driveos.core.projection.transport.ProjectionPorts
import com.driveos.core.projection.transport.TcpServer
import com.driveos.core.projection.transport.TransportAvailability
import com.driveos.core.projection.transport.WifiDirectTransport
import com.driveos.core.projection.transport.connectTcp
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Sink-side (head unit) Mode B projection receiver (ADR-013 / ADR-015).
 *
 * Accepts a transport link (USB AOA host, Wi-Fi TCP + NSD advertisement, Wi-Fi Direct group owner,
 * or ADB loopback socket), negotiates the stream, decodes H.264/HEVC directly onto the attached
 * [Surface] via hardware [VideoDecoder], sends Touch/Key/Rotary back-channel input, and publishes
 * live [ProjectionStats] + [LatencyEstimate].
 */
@Singleton
class ProjectionReceiverImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val appScope: CoroutineScope,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
) : ProjectionReceiver {

    private val aoaHost = AoaHostTransport(context)
    private val wifiDirect = WifiDirectTransport(context)
    private val nsd = NsdProjectionDiscovery(context)

    private val lifecycleMutex = Mutex()
    private val decoderLock = Any()

    private val _state = MutableStateFlow<ProjectionSessionState>(ProjectionSessionState.Idle)
    override val state: StateFlow<ProjectionSessionState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(ProjectionStats.Zero)
    override val stats: StateFlow<ProjectionStats> = _stats.asStateFlow()

    private val _statusMessage = MutableStateFlow(context.getString(R.string.projection_receiver_status_ready))
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _latencyEstimate = MutableStateFlow<LatencyEstimate?>(null)
    val latencyEstimate: StateFlow<LatencyEstimate?> = _latencyEstimate.asStateFlow()

    private val _pairingPin = MutableStateFlow<String?>(null)
    val pairingPin: StateFlow<String?> = _pairingPin.asStateFlow()

    private var sessionJob: Job? = null
    private var activeServer: TcpServer? = null
    private var activeAdvertisement: AutoCloseable? = null
    private var activeEndpoint: SinkEndpoint? = null
    private var activeDecoder: VideoDecoder? = null

    @Volatile
    private var attachedSurface: Surface? = null

    @Volatile
    private var currentStreamConfig: StreamConfig? = null

    @Volatile
    private var lastCodecConfig: ByteArray? = null

    @Volatile
    private var displayWidthPx: Int = context.resources.displayMetrics.widthPixels

    @Volatile
    private var displayHeightPx: Int = context.resources.displayMetrics.heightPixels

    @Volatile
    private var displayDensityDpi: Int = context.resources.displayMetrics.densityDpi

    @Volatile
    private var displayRefreshHz: Float = 60f

    @Volatile
    private var adbHost: String = "127.0.0.1"

    @Volatile
    private var adbPort: Int = ProjectionPorts.ADB

    fun setAdbTarget(host: String, port: Int = ProjectionPorts.ADB) {
        adbHost = host
        adbPort = port
    }

    /** Optional 6-digit pairing PIN enabling authenticated AES-256-GCM encryption on the next session. */
    fun setPairingPin(pin: String?) {
        _pairingPin.value = pin?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Generates and activates a fresh random 6-digit pairing PIN for AES-256-GCM encryption. */
    fun generatePairingPin(): String = PairingPinCrypto.generatePin().also { _pairingPin.value = it }

    fun transportAvailability(transport: ProjectionTransport): TransportAvailability = when (transport) {
        ProjectionTransport.USB_AOA -> aoaHost.availability()
        ProjectionTransport.WIFI_DIRECT -> wifiDirect.availability()
        ProjectionTransport.TCP_WIFI, ProjectionTransport.ADB_SOCKET -> TransportAvailability.Available
    }

    /** Updates sink display geometry (called when SurfaceView resizes/rotates). */
    fun updateDisplayMetrics(widthPx: Int, heightPx: Int, densityDpi: Int, refreshHz: Float = 60f) {
        if (widthPx <= 0 || heightPx <= 0 || densityDpi <= 0) return
        val changed = widthPx != displayWidthPx || heightPx != displayHeightPx || densityDpi != displayDensityDpi
        displayWidthPx = widthPx
        displayHeightPx = heightPx
        displayDensityDpi = densityDpi
        if (refreshHz > 1f) displayRefreshHz = refreshHz
        if (changed) {
            activeEndpoint?.sendDisplayConfig(
                widthPx.coerceAtMost(0xFFFF),
                heightPx.coerceAtMost(0xFFFF),
                densityDpi.coerceAtMost(0xFFFF),
            )
        }
    }

    override suspend fun start(transport: ProjectionTransport): Result<Unit> = lifecycleMutex.withLock {
        val current = _state.value
        if (current is ProjectionSessionState.Connecting || current is ProjectionSessionState.Streaming) {
            return Result.success(Unit)
        }
        val avail = transportAvailability(transport)
        if (avail is TransportAvailability.Unavailable) {
            _state.value = ProjectionSessionState.Unavailable(avail.reason)
            _statusMessage.value = avail.reason
            return Result.failure(IllegalStateException(avail.reason))
        }
        _state.value = ProjectionSessionState.Connecting(transport)
        _stats.value = ProjectionStats.Zero
        _statusMessage.value = when (transport) {
            ProjectionTransport.USB_AOA -> context.getString(R.string.projection_receiver_status_waiting_usb)
            ProjectionTransport.TCP_WIFI -> context.getString(R.string.projection_receiver_status_advertising_lan, ProjectionPorts.TCP_SINK)
            ProjectionTransport.WIFI_DIRECT -> context.getString(R.string.projection_receiver_status_wifi_direct)
            ProjectionTransport.ADB_SOCKET -> context.getString(R.string.projection_receiver_status_adb, adbHost, adbPort)
        }
        sessionJob = appScope.launch(ioDispatcher) {
            runSession(transport)
        }
        Result.success(Unit)
    }

    override fun attachSurface(surface: Surface?) {
        synchronized(decoderLock) {
            if (attachedSurface === surface) return
            attachedSurface = surface
            runCatching { activeDecoder?.close() }
            activeDecoder = null
            val cfg = currentStreamConfig
            val ep = activeEndpoint
            if (surface != null && surface.isValid && cfg != null && ep != null && ep.isOpen) {
                startDecoderLocked(cfg, surface, ep)
                ep.requestIdr(IdrReason.SURFACE_CHANGED)
            }
        }
    }

    override fun sendInput(event: ProjectionInputEvent): Boolean {
        if (_state.value !is ProjectionSessionState.Streaming) return false
        return activeEndpoint?.sendInput(event) == true
    }

    override suspend fun stop() = lifecycleMutex.withLock {
        val job = sessionJob
        sessionJob = null
        job?.cancel()
        teardownResources(ByeReason.USER_STOPPED, "Receiver stopped")
        _state.value = ProjectionSessionState.Idle
        _stats.value = ProjectionStats.Zero
        _latencyEstimate.value = null
        _statusMessage.value = context.getString(R.string.projection_receiver_status_stopped)
    }

    private suspend fun runSession(transport: ProjectionTransport) {
        try {
            val rawLink = acceptOrConnectLink(transport)
            val pin = _pairingPin.value
            val link = if (pin != null) {
                _statusMessage.value = context.getString(R.string.projection_receiver_status_auth_pin)
                EncryptedProjectionLink(rawLink, pin = pin, isInitiator = false).also { encrypted ->
                    try {
                        encrypted.performHandshake()
                    } catch (e: Throwable) {
                        runCatching { rawLink.close() }
                        throw e
                    }
                }
            } else {
                rawLink
            }
            val localCaps = buildLocalCapabilities()
            val framesReceivedTotal = AtomicLong(0L)
            val framesWindow = AtomicLong(0L)
            val lastBytes = AtomicLong(0L)
            val latestSourceStats = java.util.concurrent.atomic.AtomicReference<SourceStats?>(null)
            val latestRttMs = java.util.concurrent.atomic.AtomicReference<Double?>(null)
            val latestCaptureToArrivalMs = java.util.concurrent.atomic.AtomicReference<Double?>(null)

            lateinit var endpoint: SinkEndpoint
            val listener = object : SinkEndpoint.Listener {
                override fun onStreamConfig(config: StreamConfig) {
                    currentStreamConfig = config
                    val peerName = endpoint.peerCapabilities?.deviceName?.ifBlank { link.peerName } ?: link.peerName
                    _state.value = ProjectionSessionState.Streaming(
                        transport = transport,
                        config = config.toProjectionConfig(),
                        peerName = peerName,
                    )
                    _statusMessage.value = context.getString(
                        R.string.projection_receiver_status_receiving,
                        config.width,
                        config.height,
                        config.fps,
                    )
                    synchronized(decoderLock) {
                        val s = attachedSurface
                        if (s != null && s.isValid) {
                            startDecoderLocked(config, s, endpoint)
                        }
                    }
                }

                override fun onCodecConfig(codec: VideoCodec, data: ByteArray) {
                    lastCodecConfig = data
                    synchronized(decoderLock) {
                        activeDecoder?.submitCodecConfig(data)
                    }
                }

                override fun onFrame(ptsUs: Long, keyframe: Boolean, data: ByteArray, arrivalUs: Long) {
                    framesReceivedTotal.incrementAndGet()
                    framesWindow.incrementAndGet()
                    endpoint.clockSync.peerToLocalUs(ptsUs)?.let { localCaptureUs ->
                        val deltaMs = (arrivalUs - localCaptureUs) / 1_000.0
                        if (deltaMs in 0.0..500.0) {
                            latestCaptureToArrivalMs.set(deltaMs)
                        }
                    }
                    synchronized(decoderLock) {
                        activeDecoder?.submitFrame(data, ptsUs, keyframe)
                    }
                }

                override fun onSourceStats(stats: SourceStats) {
                    latestSourceStats.set(stats)
                }

                override fun onRtt(rttUs: Long) {
                    latestRttMs.set(rttUs / 1_000.0)
                }

                override fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?) {
                    sessionJob?.cancel()
                    if (error != null && _state.value !is ProjectionSessionState.Idle) {
                        val cause = detail ?: error.message ?: context.getString(R.string.projection_receiver_disconnect)
                        _state.value = ProjectionSessionState.Error(cause, recoverable = true)
                        _statusMessage.value = context.getString(R.string.projection_receiver_status_disconnected, cause)
                    } else if (_state.value is ProjectionSessionState.Streaming) {
                        _state.value = ProjectionSessionState.Idle
                        _statusMessage.value = context.getString(
                            R.string.projection_receiver_status_ended,
                            reason?.name ?: context.getString(R.string.projection_receiver_status_closed),
                        )
                    }
                }
            }

            endpoint = SinkEndpoint(ProtocolConnection(link), localCaps, listener)
            activeEndpoint = endpoint
            val sourceCaps = endpoint.handshake(HANDSHAKE_TIMEOUT_MS)
            _statusMessage.value = context.getString(
                R.string.projection_receiver_status_connected,
                sourceCaps.deviceName.ifBlank { link.peerName },
            )

            // Periodic feedback (500 ms) + ping / stats update (1 s).
            var tick = 0
            while (kotlin.coroutines.coroutineContext.isActive && endpoint.isOpen) {
                delay(FEEDBACK_INTERVAL_MS)
                tick++
                val decMetrics = synchronized(decoderLock) { activeDecoder?.metrics() }
                val totalBytes = endpoint.bytesReceived
                endpoint.sendFeedback(
                    Feedback(
                        windowMs = FEEDBACK_INTERVAL_MS.toInt(),
                        framesReceived = framesReceivedTotal.get(),
                        framesRendered = decMetrics?.framesRendered ?: 0L,
                        framesDropped = decMetrics?.framesDropped ?: 0L,
                        bytesReceived = totalBytes,
                        meanDecodeLatencyUs = decMetrics?.meanDecodeLatencyUs ?: 0L,
                        decoderQueueDepth = decMetrics?.queueDepth ?: 0,
                    ),
                )

                if (tick % 2 == 0) {
                    endpoint.ping()
                    val fps = framesWindow.getAndSet(0L).toFloat()
                    val deltaBytes = (totalBytes - lastBytes.getAndSet(totalBytes)).coerceAtLeast(0L)
                    val bps = (deltaBytes * 8L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    val src = latestSourceStats.get()
                    val cfg = currentStreamConfig
                    val decodeMs = decMetrics?.meanDecodeLatencyUs?.takeIf { it > 0L }?.let { it / 1_000.0 }
                    val encodeMs = src?.encodeLatencyUs?.takeIf { it > 0L }?.let { it / 1_000.0 }

                    _stats.value = ProjectionStats(
                        fps = fps,
                        bitrateBps = if (bps > 0) bps else cfg?.bitrateBps ?: 0,
                        encodeLatencyMs = (decodeMs ?: encodeMs ?: 0.0).toFloat(),
                        rttMs = latestRttMs.get()?.toFloat(),
                        droppedFrames = decMetrics?.framesDropped ?: 0L,
                    )
                    if (cfg != null) {
                        _latencyEstimate.value = LatencyBudgetModel.estimate(
                            LatencyInputs(
                                transport = transport,
                                sourceFps = cfg.fps,
                                receiverRefreshHz = displayRefreshHz,
                                captureToArrivalMs = latestCaptureToArrivalMs.get(),
                                sourceEncodeMs = encodeMs,
                                rttMs = latestRttMs.get(),
                                decodeMs = decodeMs,
                            ),
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Projection receiver session ended: ${e.message}", e)
            val errMsg = e.message ?: context.getString(R.string.projection_receiver_status_failed)
            _state.value = ProjectionSessionState.Error(errMsg, recoverable = true)
            _statusMessage.value = errMsg
        } finally {
            teardownResources(ByeReason.USER_STOPPED, "Receiver closed")
        }
    }

    private fun startDecoderLocked(config: StreamConfig, surface: Surface, endpoint: SinkEndpoint) {
        runCatching { activeDecoder?.close() }
        val decoder = VideoDecoder(
            config = config,
            surface = surface,
            onNeedIdr = { endpoint.requestIdr(IdrReason.FRAME_DROPPED) },
            onError = { err ->
                Log.e(TAG, "Decoder error", err)
                endpoint.requestIdr(IdrReason.CORRUPTION)
            },
        )
        runCatching {
            decoder.start(lastCodecConfig)
            activeDecoder = decoder
        }.onFailure { err ->
            Log.e(TAG, "Failed to start VideoDecoder: ${err.message}", err)
            runCatching { decoder.close() }
            _state.value = ProjectionSessionState.Error("Decoder init failed: ${err.message}", recoverable = true)
        }
    }

    private suspend fun acceptOrConnectLink(transport: ProjectionTransport): ProjectionLink = when (transport) {
        ProjectionTransport.USB_AOA -> aoaHost.connect { msg -> _statusMessage.value = msg }
        ProjectionTransport.TCP_WIFI -> {
            val server = TcpServer(ProjectionPorts.TCP_SINK).bind()
            activeServer = server
            val name = "DriveOS-${Build.MODEL}".take(32)
            activeAdvertisement = nsd.advertise(name, server.localPort)
            server.acceptOne(ProjectionTransport.TCP_WIFI)
        }
        ProjectionTransport.WIFI_DIRECT -> {
            val server = TcpServer(ProjectionPorts.TCP_SINK).bind()
            activeServer = server
            val name = "DriveOS-${Build.MODEL}".take(32)
            activeAdvertisement = wifiDirect.advertiseAsSink(name, server.localPort)
            _statusMessage.value = context.getString(R.string.projection_receiver_status_wifi_direct_ready, name)
            server.acceptOne(ProjectionTransport.WIFI_DIRECT)
        }
        ProjectionTransport.ADB_SOCKET -> connectTcp(adbHost, adbPort, ProjectionTransport.ADB_SOCKET)
    }

    private fun buildLocalCapabilities(): Capabilities {
        val candidates = CodecSelector.deviceCandidates()
        val hwCodecs = CodecSelector.hardwareCodecs(candidates, encoder = false).ifEmpty { setOf(VideoCodec.H264) }
        val decoders = candidates.filter { !it.isEncoder }
        val maxW = decoders.maxOfOrNull { it.maxWidth }?.coerceIn(0, 0xFFFF) ?: 1920
        val maxH = decoders.maxOfOrNull { it.maxHeight }?.coerceIn(0, 0xFFFF) ?: 1080
        val maxFps = decoders.maxOfOrNull { it.maxFps }?.coerceIn(1, 120) ?: 60
        val lowLatency = decoders.any { it.supportsLowLatency }
        return Capabilities(
            role = ProjectionRole.SINK,
            codecs = hwCodecs,
            inputKinds = setOf(InputKind.TOUCH, InputKind.KEY, InputKind.ROTARY),
            lowLatency = lowLatency,
            maxWidth = maxW,
            maxHeight = maxH,
            displayWidthPx = displayWidthPx.coerceIn(1, 0xFFFF),
            displayHeightPx = displayHeightPx.coerceIn(1, 0xFFFF),
            densityDpi = displayDensityDpi.coerceIn(1, 0xFFFF),
            maxFps = maxFps,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "DriveOS Head Unit" },
        )
    }

    private fun teardownResources(reason: ByeReason, detail: String) {
        synchronized(decoderLock) {
            runCatching { activeDecoder?.close() }
            activeDecoder = null
        }
        runCatching { activeEndpoint?.close(reason, detail) }
        activeEndpoint = null
        runCatching { activeAdvertisement?.close() }
        activeAdvertisement = null
        runCatching { activeServer?.close() }
        activeServer = null
        currentStreamConfig = null
        lastCodecConfig = null
    }

    companion object {
        private const val TAG = "DriveOsProjReceiver"
        private const val HANDSHAKE_TIMEOUT_MS = 10_000L
        private const val FEEDBACK_INTERVAL_MS = 500L
    }
}
