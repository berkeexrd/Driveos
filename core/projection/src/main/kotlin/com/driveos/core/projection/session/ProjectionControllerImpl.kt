package com.driveos.core.projection.session

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.ProjectionConfig
import com.driveos.core.model.ProjectionController
import com.driveos.core.model.ProjectionInputEvent
import com.driveos.core.model.ProjectionRole
import com.driveos.core.model.ProjectionSessionState
import com.driveos.core.model.ProjectionStats
import com.driveos.core.model.ProjectionTransport
import com.driveos.core.model.VideoCodec
import com.driveos.core.projection.abr.AbrDecision
import com.driveos.core.projection.abr.AdaptiveBitrateController
import com.driveos.core.projection.abr.EncodedUnit
import com.driveos.core.projection.abr.LatencyBudgetModel
import com.driveos.core.projection.abr.LatencyEstimate
import com.driveos.core.projection.abr.LatencyInputs
import com.driveos.core.projection.abr.LinkSample
import com.driveos.core.projection.abr.SendQueue
import com.driveos.core.projection.capture.B1VirtualDisplayCapture
import com.driveos.core.projection.capture.B2MediaProjectionCapture
import com.driveos.core.projection.capture.DefaultProjectionContentProvider
import com.driveos.core.projection.capture.MediaProjectionConsent
import com.driveos.core.projection.capture.ProjectionCapture
import com.driveos.core.projection.capture.ProjectionCaptureMode
import com.driveos.core.projection.capture.ProjectionContentProvider
import com.driveos.core.projection.capture.ProjectionInputCapability
import com.driveos.core.projection.codec.CodecSelector
import com.driveos.core.projection.codec.VideoEncoder
import com.driveos.core.projection.crypto.EncryptedProjectionLink
import com.driveos.core.projection.protocol.ByeReason
import com.driveos.core.projection.protocol.Capabilities
import com.driveos.core.projection.protocol.Feedback
import com.driveos.core.projection.protocol.IdrReason
import com.driveos.core.projection.protocol.InputKind
import com.driveos.core.projection.protocol.SourceStats
import com.driveos.core.projection.protocol.StreamConfig
import com.driveos.core.projection.protocol.StreamNegotiator
import com.driveos.core.projection.service.ProjectionSourceService
import com.driveos.core.projection.transport.AoaAccessoryTransport
import com.driveos.core.projection.transport.NsdProjectionDiscovery
import com.driveos.core.projection.transport.ProjectionLink
import com.driveos.core.projection.transport.ProjectionPeer
import com.driveos.core.projection.transport.ProjectionPorts
import com.driveos.core.projection.transport.TcpServer
import com.driveos.core.projection.transport.TransportAvailability
import com.driveos.core.projection.transport.WifiDirectTransport
import com.driveos.core.projection.transport.connectTcp
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.net.InetAddress
import java.util.Optional
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Source-side (phone) Mode B projection controller (ADR-013 / ADR-014 / ADR-015).
 *
 * - Default B1 capture: private `VirtualDisplay` + `Presentation` hosting [ProjectionContentProvider]
 *   with direct rootless Touch/Key/Rotary back-channel injection.
 * - Opt-in B2 capture: `MediaProjection` screen mirror with honest [ProjectionInputCapability.InputUnavailable].
 * - Integrates [AdaptiveBitrateController], latency-bounded [SendQueue], [LatencyBudgetModel],
 *   [PerformanceMonitor] thermal state, and [ProjectionSourceService].
 */
@Singleton
class ProjectionControllerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val performanceMonitor: PerformanceMonitor,
    optionalContentProvider: Optional<ProjectionContentProvider>,
    @ApplicationScope private val appScope: CoroutineScope,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
) : ProjectionController {

    private val contentProvider: ProjectionContentProvider =
        optionalContentProvider.orElse(DefaultProjectionContentProvider)

    private val aoaTransport = AoaAccessoryTransport(context)
    private val wifiDirect = WifiDirectTransport(context)
    private val nsd = NsdProjectionDiscovery(context)

    private val lifecycleMutex = Mutex()
    private val encoderLock = Any()

    private val _state = MutableStateFlow<ProjectionSessionState>(ProjectionSessionState.Idle)
    override val state: StateFlow<ProjectionSessionState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(ProjectionStats.Zero)
    override val stats: StateFlow<ProjectionStats> = _stats.asStateFlow()

    private val _inputEvents = MutableSharedFlow<ProjectionInputEvent>(extraBufferCapacity = 64)
    override val inputEvents: SharedFlow<ProjectionInputEvent> = _inputEvents.asSharedFlow()

    private val _captureMode = MutableStateFlow(ProjectionCaptureMode.VIRTUAL_DISPLAY_B1)
    val captureMode: StateFlow<ProjectionCaptureMode> = _captureMode.asStateFlow()

    private val _inputCapability = MutableStateFlow<ProjectionInputCapability>(ProjectionInputCapability.DirectWindow)
    val inputCapability: StateFlow<ProjectionInputCapability> = _inputCapability.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<List<ProjectionPeer>>(emptyList())
    val discoveredPeers: StateFlow<List<ProjectionPeer>> = _discoveredPeers.asStateFlow()

    private val _selectedPeer = MutableStateFlow<ProjectionPeer?>(null)
    val selectedPeer: StateFlow<ProjectionPeer?> = _selectedPeer.asStateFlow()

    private val _latencyEstimate = MutableStateFlow<LatencyEstimate?>(null)
    val latencyEstimate: StateFlow<LatencyEstimate?> = _latencyEstimate.asStateFlow()

    private val _pairingPin = MutableStateFlow<String?>(null)
    val pairingPin: StateFlow<String?> = _pairingPin.asStateFlow()

    @Volatile
    private var mediaProjectionConsent: MediaProjectionConsent? = null

    private var sessionJob: Job? = null
    private var discoveryJob: Job? = null
    private var activeServer: TcpServer? = null
    private var activeEndpoint: SourceEndpoint? = null
    private var activeEncoder: VideoEncoder? = null
    private var activeCapture: ProjectionCapture? = null
    private var activeSendQueue: SendQueue? = null
    private var activeAbr: AdaptiveBitrateController? = null

    @Volatile
    private var activeStreamConfig: StreamConfig? = null

    @Volatile
    private var activeTransport: ProjectionTransport? = null

    @Volatile
    private var activePeerName: String? = null

    init {
        appScope.launch {
            ProjectionSourceService.stopRequests.collect {
                stop()
            }
        }
    }

    /** Optional 6-digit pairing PIN enabling authenticated AES-256-GCM encryption on the next session. */
    fun setPairingPin(pin: String?) {
        _pairingPin.value = pin?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun setCaptureMode(mode: ProjectionCaptureMode) {
        _captureMode.value = mode
        _inputCapability.value = when (mode) {
            ProjectionCaptureMode.VIRTUAL_DISPLAY_B1 -> ProjectionInputCapability.DirectWindow
            ProjectionCaptureMode.MEDIA_PROJECTION_B2 -> ProjectionInputCapability.InputUnavailable(
                "B2 screen-mirror mode is display-only without AccessibilityService or AOA 2.0 HID.",
            )
        }
    }

    /** Stores the one-shot consent intent from `MediaProjectionManager.createScreenCaptureIntent()`. */
    fun provideMediaProjectionConsent(resultCode: Int, data: Intent) {
        mediaProjectionConsent = MediaProjectionConsent(resultCode, data)
    }

    fun selectPeer(peer: ProjectionPeer?) {
        _selectedPeer.value = peer
    }

    /** Starts discovering receivers on LAN (NSD) or Wi-Fi Direct. */
    fun startDiscovery(transport: ProjectionTransport) {
        discoveryJob?.cancel()
        discoveryJob = appScope.launch(ioDispatcher) {
            val flow = when (transport) {
                ProjectionTransport.TCP_WIFI -> nsd.discover()
                ProjectionTransport.WIFI_DIRECT -> wifiDirect.discover()
                else -> return@launch
            }
            flow.collect { peers ->
                _discoveredPeers.value = peers
                if (_selectedPeer.value == null && peers.isNotEmpty()) {
                    _selectedPeer.value = peers.first()
                }
            }
        }
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
    }

    override fun supportedTransports(): Set<ProjectionTransport> = buildSet {
        if (aoaTransport.availability() is TransportAvailability.Available) add(ProjectionTransport.USB_AOA)
        add(ProjectionTransport.TCP_WIFI)
        add(ProjectionTransport.ADB_SOCKET)
        if (wifiDirect.availability() is TransportAvailability.Available) add(ProjectionTransport.WIFI_DIRECT)
    }

    fun transportAvailability(transport: ProjectionTransport): TransportAvailability = when (transport) {
        ProjectionTransport.USB_AOA -> aoaTransport.availability()
        ProjectionTransport.WIFI_DIRECT -> wifiDirect.availability()
        ProjectionTransport.TCP_WIFI, ProjectionTransport.ADB_SOCKET -> TransportAvailability.Available
    }

    override fun supportedCodecs(): Set<VideoCodec> =
        CodecSelector.hardwareCodecs(CodecSelector.deviceCandidates(), encoder = true)

    override suspend fun start(config: ProjectionConfig, transport: ProjectionTransport): Result<Unit> =
        lifecycleMutex.withLock {
            val current = _state.value
            if (current is ProjectionSessionState.Connecting || current is ProjectionSessionState.Streaming) {
                return Result.success(Unit)
            }
            val avail = transportAvailability(transport)
            if (avail is TransportAvailability.Unavailable) {
                _state.value = ProjectionSessionState.Unavailable(avail.reason)
                return Result.failure(IllegalStateException(avail.reason))
            }
            val mode = _captureMode.value
            val consent = mediaProjectionConsent
            if (mode == ProjectionCaptureMode.MEDIA_PROJECTION_B2 && consent == null) {
                _state.value = ProjectionSessionState.AwaitingPermission
                return Result.failure(IllegalStateException("MediaProjection user consent required for B2 mode"))
            }

            _state.value = ProjectionSessionState.Connecting(transport)
            _stats.value = ProjectionStats.Zero
            activeTransport = transport
            ProjectionSourceService.start(context, mode, "Connecting via ${transport.name}…")

            sessionJob = appScope.launch(ioDispatcher) {
                runSession(config, transport, mode, consent)
            }
            Result.success(Unit)
        }

    override suspend fun stop() = lifecycleMutex.withLock {
        val job = sessionJob
        sessionJob = null
        job?.cancel()
        teardownResources(ByeReason.USER_STOPPED, "Stopped by user")
        ProjectionSourceService.stop(context)
        _state.value = ProjectionSessionState.Idle
        _stats.value = ProjectionStats.Zero
        _latencyEstimate.value = null
    }

    private suspend fun runSession(
        requested: ProjectionConfig,
        transport: ProjectionTransport,
        mode: ProjectionCaptureMode,
        consent: MediaProjectionConsent?,
    ) {
        try {
            val rawLink = openLink(transport)
            val pin = _pairingPin.value
            val link = if (pin != null) {
                EncryptedProjectionLink(rawLink, pin = pin, isInitiator = true).also { encrypted ->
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
            activePeerName = link.peerName

            val localCaps = buildLocalCapabilities(requested)
            val encodeLatencySumUs = AtomicLong(0L)
            val encodeLatencyCount = AtomicLong(0L)
            val framesEncodedWindow = AtomicLong(0L)
            val bytesSentLast = AtomicLong(0L)
            val lastFeedbackDropped = AtomicLong(0L)
            val latestReceiverDecodeMs = java.util.concurrent.atomic.AtomicReference<Double?>(null)
            val latestRttMs = java.util.concurrent.atomic.AtomicReference<Double?>(null)

            val sendQueue = SendQueue(
                latencyBudgetMs = 40L,
                nowMs = { System.nanoTime() / 1_000_000L },
                onKeyframeNeeded = { synchronized(encoderLock) { activeEncoder?.requestSyncFrame() } },
            )
            activeSendQueue = sendQueue

            lateinit var endpoint: SourceEndpoint
            val listener = object : SourceEndpoint.Listener {
                override fun onInput(event: ProjectionInputEvent) {
                    _inputEvents.tryEmit(event)
                    activeCapture?.injectInput(event)
                }

                override fun onFeedback(feedback: Feedback) {
                    val prev = lastFeedbackDropped.getAndSet(feedback.framesDropped)
                    val dropDelta = (feedback.framesDropped - prev).coerceAtLeast(0L)
                    if (feedback.meanDecodeLatencyUs > 0L) {
                        latestReceiverDecodeMs.set(feedback.meanDecodeLatencyUs / 1_000.0)
                    }
                    val abr = activeAbr ?: return
                    val nowMs = System.nanoTime() / 1_000_000L
                    val decision = abr.onSample(
                        LinkSample(
                            nowMs = nowMs,
                            rttMs = latestRttMs.get(),
                            sendQueueDelayMs = sendQueue.oldestAgeMs(),
                            droppedFramesDelta = dropDelta,
                            receiverQueueDepth = feedback.decoderQueueDepth,
                        ),
                    )
                    applyAbrDecision(decision, endpoint)
                }

                override fun onIdrRequested(reason: IdrReason) {
                    synchronized(encoderLock) { activeEncoder?.requestSyncFrame() }
                }

                override fun onDisplayConfig(widthPx: Int, heightPx: Int, densityDpi: Int) {
                    val currentCfg = activeStreamConfig ?: return
                    if (widthPx <= 0 || heightPx <= 0 || densityDpi <= 0) return
                    val peerCaps = endpoint.peerCapabilities ?: return
                    val updatedPeer = peerCaps.copy(
                        displayWidthPx = widthPx.coerceAtMost(0xFFFF),
                        displayHeightPx = heightPx.coerceAtMost(0xFFFF),
                        densityDpi = densityDpi.coerceAtMost(0xFFFF),
                    )
                    val negotiated = StreamNegotiator.negotiate(requested, localCaps, updatedPeer)
                    if (negotiated is StreamNegotiator.Result.Ok &&
                        (negotiated.config.width != currentCfg.width || negotiated.config.height != currentCfg.height)
                    ) {
                        reconfigurePipeline(negotiated.config, endpoint, sendQueue, encodeLatencySumUs, encodeLatencyCount, framesEncodedWindow)
                    }
                }

                override fun onRtt(rttUs: Long) {
                    latestRttMs.set(rttUs / 1_000.0)
                }

                override fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?) {
                    sessionJob?.cancel()
                    if (error != null && _state.value !is ProjectionSessionState.Idle) {
                        _state.value = ProjectionSessionState.Error(detail ?: error.message ?: "Link closed", recoverable = true)
                    } else if (_state.value is ProjectionSessionState.Streaming) {
                        _state.value = ProjectionSessionState.Idle
                    }
                }
            }

            endpoint = SourceEndpoint(ProtocolConnection(link), localCaps, listener)
            activeEndpoint = endpoint
            val sinkCaps = endpoint.handshake(HANDSHAKE_TIMEOUT_MS)
            val negotiated = StreamNegotiator.negotiate(requested, localCaps, sinkCaps)
            if (negotiated is StreamNegotiator.Result.Incompatible) {
                endpoint.close(ByeReason.INCOMPATIBLE, negotiated.reason)
                _state.value = ProjectionSessionState.Unavailable(negotiated.reason)
                return
            }
            val initialStream = (negotiated as StreamNegotiator.Result.Ok).config
            activeStreamConfig = initialStream

            val abr = AdaptiveBitrateController(
                displayWidth = if (sinkCaps.displayWidthPx > 0) sinkCaps.displayWidthPx else initialStream.width,
                displayHeight = if (sinkCaps.displayHeightPx > 0) sinkCaps.displayHeightPx else initialStream.height,
                displayDensityDpi = if (sinkCaps.densityDpi > 0) sinkCaps.densityDpi else initialStream.densityDpi,
                initialBitrateBps = initialStream.bitrateBps,
                maxFps = initialStream.fps,
                maxWidth = minOfPositive(localCaps.maxWidth, sinkCaps.maxWidth),
                maxHeight = minOfPositive(localCaps.maxHeight, sinkCaps.maxHeight),
                userPixelCap = requested.width.toLong() * requested.height,
            )
            activeAbr = abr

            // Start encoder + capture surface.
            val encoderListener = createEncoderListener(sendQueue, encodeLatencySumUs, encodeLatencyCount, framesEncodedWindow)
            val encoder = VideoEncoder(initialStream, encoderListener)
            val inputSurface = encoder.start()
            synchronized(encoderLock) { activeEncoder = encoder }

            val capture: ProjectionCapture = when (mode) {
                ProjectionCaptureMode.VIRTUAL_DISPLAY_B1 -> B1VirtualDisplayCapture(
                    context = context,
                    contentProvider = contentProvider,
                    initialWidth = initialStream.width,
                    initialHeight = initialStream.height,
                    initialDensityDpi = initialStream.densityDpi,
                    surface = inputSurface,
                )
                ProjectionCaptureMode.MEDIA_PROJECTION_B2 -> {
                    // Single-use token on API 34+: clear stored reference after consumption.
                    mediaProjectionConsent = null
                    B2MediaProjectionCapture(
                        context = context,
                        consent = requireNotNull(consent),
                        width = initialStream.width,
                        height = initialStream.height,
                        densityDpi = initialStream.densityDpi,
                        surface = inputSurface,
                        onProjectionStopped = { appScope.launch { stop() } },
                    )
                }
            }
            activeCapture = capture
            _inputCapability.value = capture.inputCapability

            endpoint.sendStreamConfig(initialStream)
            _state.value = ProjectionSessionState.Streaming(
                transport = transport,
                config = initialStream.toProjectionConfig(),
                peerName = sinkCaps.deviceName.ifBlank { link.peerName },
            )
            ProjectionSourceService.start(
                context,
                mode,
                "Streaming ${initialStream.width}×${initialStream.height} @ ${initialStream.fps} fps",
            )

            // Thermal observer coroutine -> feeds ABR thermal cap (ADR-017).
            val thermalJob = appScope.launch(ioDispatcher) {
                performanceMonitor.thermal.collect { snap ->
                    val decision = abr.onThermal(snap.level, snap.isPowerSave, System.nanoTime() / 1_000_000L)
                    applyAbrDecision(decision, endpoint)
                }
            }

            // Telemetry / ping / stats coroutine (~1 Hz).
            val statsJob = appScope.launch(ioDispatcher) {
                while (isActive && endpoint.isOpen) {
                    delay(1_000L)
                    endpoint.ping()
                    val encCount = encodeLatencyCount.getAndSet(0L)
                    val encSum = encodeLatencySumUs.getAndSet(0L)
                    val meanEncUs = if (encCount > 0L) encSum / encCount else 0L
                    val fps = framesEncodedWindow.getAndSet(0L).toFloat()
                    val totalSent = endpoint.bytesSent
                    val deltaBytes = (totalSent - bytesSentLast.getAndSet(totalSent)).coerceAtLeast(0L)
                    val actualBps = (deltaBytes * 8L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    val cfg = activeStreamConfig ?: initialStream
                    val enc = activeEncoder

                    endpoint.sendStats(
                        SourceStats(
                            encodeLatencyUs = meanEncUs,
                            sendQueueDelayUs = sendQueue.oldestAgeMs() * 1_000L,
                            bitrateBps = cfg.bitrateBps,
                            fps = fps.toInt().coerceIn(0, 255),
                            rungIndex = abr.rungIndex,
                        ),
                    )
                    _stats.value = ProjectionStats(
                        fps = fps,
                        bitrateBps = if (actualBps > 0) actualBps else cfg.bitrateBps,
                        encodeLatencyMs = meanEncUs / 1_000f,
                        rttMs = latestRttMs.get()?.toFloat(),
                        droppedFrames = sendQueue.droppedFrames + lastFeedbackDropped.get(),
                        skippedStaticFrames = enc?.skippedStaticFrames?.get() ?: 0L,
                    )
                    _latencyEstimate.value = LatencyBudgetModel.estimate(
                        LatencyInputs(
                            transport = transport,
                            sourceFps = cfg.fps,
                            receiverRefreshHz = 60f,
                            sourceEncodeMs = if (meanEncUs > 0L) meanEncUs / 1_000.0 else null,
                            rttMs = latestRttMs.get(),
                            decodeMs = latestReceiverDecodeMs.get(),
                        ),
                    )
                }
            }

            // Dedicated writer loop draining SendQueue into the wire protocol.
            try {
                while (endpoint.isOpen && sessionJob?.isActive != false) {
                    val unit = sendQueue.take(100L) ?: continue
                    val cfg = activeStreamConfig ?: initialStream
                    val ok = if (unit.isCodecConfig) {
                        endpoint.sendCodecConfig(cfg.codec, unit.data)
                    } else {
                        endpoint.sendFrame(unit.ptsUs, unit.isKeyframe, unit.data)
                    }
                    if (!ok) break
                }
            } finally {
                thermalJob.cancel()
                statsJob.cancel()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Projection source session ended: ${e.message}", e)
            _state.value = ProjectionSessionState.Error(e.message ?: "Projection failed", recoverable = true)
        } finally {
            teardownResources(ByeReason.USER_STOPPED, "Session ended")
            ProjectionSourceService.stop(context)
        }
    }

    private fun createEncoderListener(
        sendQueue: SendQueue,
        encodeLatencySumUs: AtomicLong,
        encodeLatencyCount: AtomicLong,
        framesEncodedWindow: AtomicLong,
    ) = object : VideoEncoder.Listener {
        override fun onCodecConfig(data: ByteArray) {
            sendQueue.offer(
                EncodedUnit(
                    data = data,
                    ptsUs = 0L,
                    isKeyframe = false,
                    isCodecConfig = true,
                    enqueuedAtMs = System.nanoTime() / 1_000_000L,
                ),
            )
        }

        override fun onEncodedFrame(data: ByteArray, ptsUs: Long, isKeyframe: Boolean, encodeLatencyUs: Long) {
            encodeLatencySumUs.addAndGet(encodeLatencyUs)
            encodeLatencyCount.incrementAndGet()
            framesEncodedWindow.incrementAndGet()
            sendQueue.offer(
                EncodedUnit(
                    data = data,
                    ptsUs = ptsUs,
                    isKeyframe = isKeyframe,
                    isCodecConfig = false,
                    enqueuedAtMs = System.nanoTime() / 1_000_000L,
                ),
            )
        }

        override fun onError(error: Throwable) {
            Log.e(TAG, "Encoder failure", error)
            _state.value = ProjectionSessionState.Error("Encoder error: ${error.message}", recoverable = true)
            sessionJob?.cancel()
        }
    }

    private fun applyAbrDecision(decision: AbrDecision, endpoint: SourceEndpoint) {
        val current = activeStreamConfig ?: return
        if (decision.resolutionChanged && (decision.width != current.width || decision.height != current.height || decision.fps != current.fps)) {
            val next = current.copy(
                width = decision.width,
                height = decision.height,
                densityDpi = decision.densityDpi,
                fps = decision.fps,
                bitrateBps = decision.bitrateBps,
            )
            val sq = activeSendQueue ?: return
            reconfigurePipeline(next, endpoint, sq, AtomicLong(), AtomicLong(), AtomicLong())
        } else if (decision.bitrateChanged) {
            val next = current.copy(bitrateBps = decision.bitrateBps)
            activeStreamConfig = next
            synchronized(encoderLock) { activeEncoder?.updateBitrate(decision.bitrateBps) }
            updateStreamingState(next)
        }
    }

    private fun reconfigurePipeline(
        next: StreamConfig,
        endpoint: SourceEndpoint,
        sendQueue: SendQueue,
        encodeLatencySumUs: AtomicLong,
        encodeLatencyCount: AtomicLong,
        framesEncodedWindow: AtomicLong,
    ) {
        synchronized(encoderLock) {
            val capture = activeCapture ?: return
            val oldEncoder = activeEncoder
            val newEncoder = VideoEncoder(
                next,
                createEncoderListener(sendQueue, encodeLatencySumUs, encodeLatencyCount, framesEncodedWindow),
            )
            val newSurface = runCatching { newEncoder.start() }.getOrElse {
                Log.w(TAG, "Failed to reconfigure encoder for ${next.width}x${next.height}: ${it.message}")
                runCatching { newEncoder.close() }
                return
            }
            capture.resize(next.width, next.height, next.densityDpi, newSurface)
            activeEncoder = newEncoder
            activeStreamConfig = next
            runCatching { oldEncoder?.close() }
            endpoint.sendStreamConfig(next)
            newEncoder.requestSyncFrame()
            updateStreamingState(next)
        }
    }

    private fun updateStreamingState(cfg: StreamConfig) {
        val t = activeTransport ?: return
        val cur = _state.value
        if (cur is ProjectionSessionState.Streaming) {
            _state.value = cur.copy(transport = t, config = cfg.toProjectionConfig())
        }
    }

    private suspend fun openLink(transport: ProjectionTransport): ProjectionLink = when (transport) {
        ProjectionTransport.USB_AOA -> aoaTransport.connect()
        ProjectionTransport.ADB_SOCKET -> {
            val server = TcpServer(ProjectionPorts.ADB, InetAddress.getLoopbackAddress()).bind()
            activeServer = server
            server.acceptOne(ProjectionTransport.ADB_SOCKET)
        }
        ProjectionTransport.TCP_WIFI -> {
            val peer = _selectedPeer.value ?: withTimeout(PEER_DISCOVERY_TIMEOUT_MS) {
                nsd.discover().first { it.isNotEmpty() }.first()
            }
            connectTcp(peer.host, peer.port, ProjectionTransport.TCP_WIFI)
        }
        ProjectionTransport.WIFI_DIRECT -> {
            val peer = _selectedPeer.value ?: withTimeout(PEER_DISCOVERY_TIMEOUT_MS) {
                wifiDirect.discover().first { it.isNotEmpty() }.first()
            }
            wifiDirect.connect(peer)
        }
    }

    private fun buildLocalCapabilities(requested: ProjectionConfig): Capabilities {
        val candidates = CodecSelector.deviceCandidates()
        val hwCodecs = CodecSelector.hardwareCodecs(candidates, encoder = true).ifEmpty { setOf(VideoCodec.H264) }
        val encoders = candidates.filter { it.isEncoder }
        val maxW = encoders.maxOfOrNull { it.maxWidth }?.coerceIn(0, 0xFFFF) ?: 1920
        val maxH = encoders.maxOfOrNull { it.maxHeight }?.coerceIn(0, 0xFFFF) ?: 1080
        val maxFps = encoders.maxOfOrNull { it.maxFps }?.coerceIn(1, 120) ?: 60
        val lowLatency = encoders.any { it.supportsLowLatency }
        val dm = context.resources.displayMetrics
        return Capabilities(
            role = ProjectionRole.SOURCE,
            codecs = hwCodecs,
            inputKinds = setOf(InputKind.TOUCH, InputKind.KEY, InputKind.ROTARY),
            lowLatency = lowLatency,
            maxWidth = maxW,
            maxHeight = maxH,
            displayWidthPx = dm.widthPixels.coerceIn(0, 0xFFFF),
            displayHeightPx = dm.heightPixels.coerceIn(0, 0xFFFF),
            densityDpi = dm.densityDpi.coerceIn(1, 0xFFFF),
            maxFps = maxOf(maxFps, requested.fps).coerceIn(1, 120),
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "DriveOS Source" },
        )
    }

    private fun teardownResources(reason: ByeReason, detail: String) {
        runCatching { activeSendQueue?.close() }
        activeSendQueue = null
        runCatching { activeCapture?.close() }
        activeCapture = null
        synchronized(encoderLock) {
            runCatching { activeEncoder?.close() }
            activeEncoder = null
        }
        runCatching { activeEndpoint?.close(reason, detail) }
        activeEndpoint = null
        runCatching { activeServer?.close() }
        activeServer = null
        activeAbr = null
        activeStreamConfig = null
    }

    private fun minOfPositive(a: Int, b: Int): Int = when {
        a <= 0 -> b
        b <= 0 -> a
        else -> minOf(a, b)
    }

    companion object {
        private const val TAG = "DriveOsProjController"
        private const val HANDSHAKE_TIMEOUT_MS = 10_000L
        private const val PEER_DISCOVERY_TIMEOUT_MS = 20_000L
    }
}

internal fun StreamConfig.toProjectionConfig(): ProjectionConfig = ProjectionConfig(
    width = width,
    height = height,
    densityDpi = densityDpi.coerceAtLeast(1),
    fps = fps.coerceIn(1, 120),
    bitrateBps = bitrateBps.coerceAtLeast(1),
    codec = codec,
    iFrameIntervalSec = iFrameIntervalSec.coerceAtLeast(1),
)
