package com.driveos.core.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.driveos.core.designsystem.component.AccentDot
import com.driveos.core.designsystem.component.DriveText
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.CameraFeedConfig
import com.driveos.core.model.CameraFeedState
import com.driveos.core.model.CameraFeedType
import kotlin.math.abs

private const val CAMERA_PREVIEW_TAG = "DriveCameraPreview"

/**
 * Live camera preview surface for USB UVC external Camera2 (`LENS_FACING_EXTERNAL`), rear dashcam
 * (`LENS_FACING_BACK`), and IP/RTSP Media3 ExoPlayer feeds, with optional reverse parking guidelines overlay.
 *
 * Never renders fabricated video: when [feedState] is [CameraFeedState.LockedWhileMoving] or
 * [CameraFeedState.Unavailable], displays an honest DriveOS glass status card.
 */
@Composable
fun DriveCameraPreview(
    feed: CameraFeedConfig,
    feedState: CameraFeedState,
    onStateChanged: (CameraFeedState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DriveTheme.colors
    val currentOnStateChanged by rememberUpdatedState(onStateChanged)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.mapBackground),
        contentAlignment = Alignment.Center,
    ) {
        when (feedState) {
            is CameraFeedState.LockedWhileMoving -> {
                CameraStatusCard(
                    title = stringResource(R.string.camera_preview_locked_title),
                    message = feedState.reason,
                    indicatorColor = colors.warning,
                )
            }

            is CameraFeedState.Unavailable -> {
                CameraStatusCard(
                    title = stringResource(R.string.camera_preview_unavailable_title),
                    message = feedState.reason,
                    indicatorColor = colors.overspeed,
                )
            }

            CameraFeedState.Idle,
            CameraFeedState.Connecting,
            is CameraFeedState.Streaming,
            -> {
                when (feed.type) {
                    CameraFeedType.USB_UVC_EXTERNAL,
                    CameraFeedType.DEVICE_BACK,
                    -> Camera2SurfacePreview(
                        feed = feed,
                        onStateChanged = { currentOnStateChanged(it) },
                        modifier = Modifier.fillMaxSize(),
                    )

                    CameraFeedType.IP_RTSP -> RtspMedia3Preview(
                        feed = feed,
                        onStateChanged = { currentOnStateChanged(it) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (feed.showGuidelines) {
                    ReverseGuidelinesOverlay(modifier = Modifier.fillMaxSize())
                }

                if (feedState is CameraFeedState.Connecting) {
                    GlassPanel(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 16.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AccentDot(color = colors.accent, size = 8.dp)
                            DriveText(
                                text = stringResource(R.string.camera_preview_connecting, feed.label),
                                style = DriveTheme.typography.label,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraStatusCard(
    title: String,
    message: String,
    indicatorColor: Color,
    modifier: Modifier = Modifier,
) {
    val typography = DriveTheme.typography
    val colors = DriveTheme.colors
    GlassPanel(
        modifier = modifier
            .padding(24.dp)
            .widthIn(max = 520.dp),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AccentDot(color = indicatorColor, size = 10.dp)
                DriveText(text = title, style = typography.heading, maxLines = 2)
            }
            DriveText(
                text = message,
                style = typography.label,
                color = colors.textSecondary,
                maxLines = 4,
            )
        }
    }
}

@Composable
private fun Camera2SurfacePreview(
    feed: CameraFeedConfig,
    onStateChanged: (CameraFeedState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val cameraId = feed.cameraId
    val hasPermission = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.CAMERA,
    ) == PackageManager.PERMISSION_GRANTED

    if (cameraId.isNullOrBlank()) {
        val noIdMsg = stringResource(R.string.camera_preview_no_device_id, feed.label)
        LaunchedEffect(feed.id, noIdMsg) {
            onStateChanged(CameraFeedState.Unavailable(noIdMsg))
        }
        CameraStatusCard(
            title = stringResource(R.string.camera_preview_unavailable_title),
            message = noIdMsg,
            indicatorColor = DriveTheme.colors.overspeed,
        )
        return
    }

    if (!hasPermission) {
        val permReqMsg = stringResource(R.string.camera_preview_permission_required, feed.label)
        LaunchedEffect(feed.id, permReqMsg) {
            onStateChanged(CameraFeedState.Unavailable(permReqMsg))
        }
        CameraStatusCard(
            title = stringResource(R.string.camera_preview_permission_title),
            message = stringResource(R.string.camera_preview_permission_grant, feed.label),
            indicatorColor = DriveTheme.colors.warning,
        )
        return
    }

    val currentOnStateChanged by rememberUpdatedState(onStateChanged)
    val controller = remember(feed.id, cameraId) {
        Camera2PreviewController(
            context = context.applicationContext,
            cameraId = cameraId,
            label = feed.label,
            onStateChanged = { currentOnStateChanged(it) },
        )
    }

    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                keepScreenOn = true
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        controller.open(surface)
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        controller.release()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
            }
        },
        update = { view ->
            val st = view.surfaceTexture
            if (view.isAvailable && st != null) {
                controller.openIfIdle(st)
            }
        },
    )
}

/** Manages a single Camera2 device + capture session on a dedicated background [HandlerThread]. */
private class Camera2PreviewController(
    private val context: Context,
    private val cameraId: String,
    private val label: String,
    private val onStateChanged: (CameraFeedState) -> Unit,
) {
    private val lock = Any()
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var previewSize: Size = Size(1280, 720)
    private var opened = false
    private var released = false

    fun openIfIdle(surfaceTexture: SurfaceTexture) {
        synchronized(lock) {
            if (opened || released) return
        }
        open(surfaceTexture)
    }

    @SuppressLint("MissingPermission")
    fun open(surfaceTexture: SurfaceTexture) {
        synchronized(lock) {
            if (released || opened) return
            opened = true
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onStateChanged(CameraFeedState.Unavailable(context.getString(R.string.camera_preview_permission_not_granted, label)))
            return
        }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            onStateChanged(CameraFeedState.Unavailable(context.getString(R.string.camera_preview_manager_unavailable)))
            return
        }

        onStateChanged(CameraFeedState.Connecting)
        val thread = HandlerThread("DriveOsCamera2-$cameraId").apply { start() }
        val bgHandler = Handler(thread.looper)
        synchronized(lock) {
            if (released) {
                thread.quitSafely()
                return
            }
            handlerThread = thread
            handler = bgHandler
        }

        previewSize = selectPreviewSize(manager, cameraId)
        surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val surface = Surface(surfaceTexture)
        synchronized(lock) {
            previewSurface = surface
        }

        try {
            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        synchronized(lock) {
                            if (released) {
                                runCatching { camera.close() }
                                return
                            }
                            cameraDevice = camera
                        }
                        startCaptureSession(camera, surface, bgHandler)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        Log.w(CAMERA_PREVIEW_TAG, "Camera $cameraId disconnected")
                        runCatching { camera.close() }
                        synchronized(lock) { cameraDevice = null }
                        onStateChanged(CameraFeedState.Unavailable(context.getString(R.string.camera_preview_disconnected, label)))
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        Log.e(CAMERA_PREVIEW_TAG, "Camera $cameraId error code=$error")
                        runCatching { camera.close() }
                        synchronized(lock) { cameraDevice = null }
                        onStateChanged(CameraFeedState.Unavailable(context.getString(R.string.camera_preview_error_code, label, error)))
                    }
                },
                bgHandler,
            )
        } catch (e: CameraAccessException) {
            Log.w(CAMERA_PREVIEW_TAG, "openCamera failed for $cameraId: ${e.message}")
            onStateChanged(
                CameraFeedState.Unavailable(
                    context.getString(
                        R.string.camera_preview_open_failed,
                        label,
                        e.message ?: context.getString(R.string.camera_preview_access_error),
                    ),
                ),
            )
            release()
        } catch (e: SecurityException) {
            Log.w(CAMERA_PREVIEW_TAG, "openCamera permission error for $cameraId: ${e.message}")
            onStateChanged(CameraFeedState.Unavailable(context.getString(R.string.camera_preview_permission_denied, label)))
            release()
        } catch (e: IllegalArgumentException) {
            Log.w(CAMERA_PREVIEW_TAG, "Invalid camera ID $cameraId: ${e.message}")
            onStateChanged(CameraFeedState.Unavailable(context.getString(R.string.camera_preview_detached, label)))
            release()
        }
    }

    private fun startCaptureSession(camera: CameraDevice, surface: Surface, bgHandler: Handler) {
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                synchronized(lock) {
                    if (released) {
                        runCatching { session.close() }
                        return
                    }
                    captureSession = session
                }
                try {
                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(surface)
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    }.build()
                    session.setRepeatingRequest(request, null, bgHandler)
                    onStateChanged(
                        CameraFeedState.Streaming(
                            width = previewSize.width,
                            height = previewSize.height,
                            fps = 30f,
                        ),
                    )
                } catch (e: CameraAccessException) {
                    onStateChanged(
                        CameraFeedState.Unavailable(
                            context.getString(
                                R.string.camera_preview_stream_failed,
                                e.message ?: context.getString(R.string.camera_preview_access_error),
                            ),
                        ),
                    )
                } catch (e: IllegalStateException) {
                    onStateChanged(CameraFeedState.Unavailable(context.getString(R.string.camera_preview_session_closed)))
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                onStateChanged(
                    CameraFeedState.Unavailable(context.getString(R.string.camera_preview_session_config_failed, label)),
                )
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val config = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOf(OutputConfiguration(surface)),
                    { runnable -> bgHandler.post(runnable) },
                    callback,
                )
                camera.createCaptureSession(config)
            } else {
                @Suppress("DEPRECATION")
                camera.createCaptureSession(listOf(surface), callback, bgHandler)
            }
        } catch (e: CameraAccessException) {
            onStateChanged(
                CameraFeedState.Unavailable(
                    context.getString(
                        R.string.camera_preview_session_error,
                        e.message ?: context.getString(R.string.camera_preview_access_error),
                    ),
                ),
            )
        } catch (e: IllegalStateException) {
            onStateChanged(CameraFeedState.Unavailable(context.getString(R.string.camera_preview_closed_before_start)))
        }
    }

    fun release() {
        val session: CameraCaptureSession?
        val device: CameraDevice?
        val surface: Surface?
        val thread: HandlerThread?
        synchronized(lock) {
            released = true
            session = captureSession
            device = cameraDevice
            surface = previewSurface
            thread = handlerThread
            captureSession = null
            cameraDevice = null
            previewSurface = null
            handlerThread = null
            handler = null
        }
        runCatching { session?.stopRepeating() }
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { surface?.release() }
        runCatching { thread?.quitSafely() }
    }

    private fun selectPreviewSize(manager: CameraManager, id: String): Size {
        val sizes = runCatching {
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(SurfaceTexture::class.java)
        }.getOrNull()
        if (sizes.isNullOrEmpty()) return Size(1280, 720)
        val targetPixels = 1280 * 720
        return sizes.minByOrNull { abs(it.width * it.height - targetPixels) } ?: sizes.first()
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun RtspMedia3Preview(
    feed: CameraFeedConfig,
    onStateChanged: (CameraFeedState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val currentOnStateChanged by rememberUpdatedState(onStateChanged)
    val validation = remember(feed.rtspUrl) { RtspUrlValidator.validate(feed.rtspUrl.orEmpty()) }

    if (validation is RtspUrlValidator.ValidationResult.Invalid) {
        LaunchedEffect(feed.id, feed.rtspUrl) {
            currentOnStateChanged(CameraFeedState.Unavailable(validation.reason))
        }
        CameraStatusCard(
            title = stringResource(R.string.camera_preview_rtsp_invalid_title),
            message = validation.reason,
            indicatorColor = DriveTheme.colors.overspeed,
        )
        return
    }

    val validUrl = (validation as RtspUrlValidator.ValidationResult.Valid).normalizedUrl
    val exoPlayer = remember(feed.id, validUrl) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 250,
                /* maxBufferMs = */ 1000,
                /* bufferForPlaybackMs = */ 150,
                /* bufferForPlaybackAfterRebufferMs = */ 250,
            )
            .build()

        ExoPlayer.Builder(context.applicationContext)
            .setLoadControl(loadControl)
            .build()
            .apply {
                val mediaSource = RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .createMediaSource(MediaItem.fromUri(validUrl))
                setMediaSource(mediaSource)
                playWhenReady = true
                prepare()
            }
    }

    DisposableEffect(exoPlayer) {
        currentOnStateChanged(CameraFeedState.Connecting)
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> currentOnStateChanged(CameraFeedState.Connecting)
                    Player.STATE_READY -> {
                        val size = exoPlayer.videoSize
                        val fps = exoPlayer.videoFormat?.frameRate?.takeIf { it > 0f } ?: 0f
                        currentOnStateChanged(
                            CameraFeedState.Streaming(
                                width = size.width,
                                height = size.height,
                                fps = fps,
                            ),
                        )
                    }

                    Player.STATE_ENDED -> currentOnStateChanged(
                        CameraFeedState.Unavailable(
                            context.getString(R.string.camera_preview_rtsp_ended, validation.maskedUrl),
                        ),
                    )

                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0 && exoPlayer.playbackState == Player.STATE_READY) {
                    val fps = exoPlayer.videoFormat?.frameRate?.takeIf { it > 0f } ?: 0f
                    currentOnStateChanged(
                        CameraFeedState.Streaming(
                            width = videoSize.width,
                            height = videoSize.height,
                            fps = fps,
                        ),
                    )
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(CAMERA_PREVIEW_TAG, "RTSP error on ${validation.maskedUrl}: ${error.errorCodeName}")
                currentOnStateChanged(
                    CameraFeedState.Unavailable(
                        context.getString(
                            R.string.camera_preview_rtsp_failed,
                            error.errorCodeName,
                            validation.maskedUrl,
                        ),
                    ),
                )
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                keepScreenOn = true
                player = exoPlayer
            }
        },
        update = { playerView ->
            if (playerView.player !== exoPlayer) {
                playerView.player = exoPlayer
            }
        },
    )
}

/**
 * Crisp translucent trapezoidal reverse parking guidelines with Red (danger), Amber (caution),
 * and Green (safe) distance zones rendered over the live camera preview.
 */
@Composable
private fun ReverseGuidelinesOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val strokePx = 4.dp.toPx()
        val tickStrokePx = 3.dp.toPx()
        val centerDash = PathEffect.dashPathEffect(floatArrayOf(12.dp.toPx(), 10.dp.toPx()))

        // Trapezoid geometry: wide at bumper (bottom), converging toward horizon (top ~42% height).
        val bottomY = h * 0.96f
        val topY = h * 0.42f
        val bottomLeftX = w * 0.14f
        val bottomRightX = w * 0.86f
        val topLeftX = w * 0.34f
        val topRightX = w * 0.66f

        fun leftAt(t: Float): Offset = Offset(
            x = bottomLeftX + (topLeftX - bottomLeftX) * t,
            y = bottomY + (topY - bottomY) * t,
        )

        fun rightAt(t: Float): Offset = Offset(
            x = bottomRightX + (topRightX - bottomRightX) * t,
            y = bottomY + (topY - bottomY) * t,
        )

        val redColor = Color(0xD9F05252)
        val amberColor = Color(0xD9F5B546)
        val greenColor = Color(0xCC34D399)
        val centerLineColor = Color(0x66FFFFFF)

        // Subtle dashed centerline for vehicle alignment
        drawLine(
            color = centerLineColor,
            start = Offset(w * 0.5f, bottomY),
            end = Offset(w * 0.5f, topY),
            strokeWidth = 2.dp.toPx(),
            pathEffect = centerDash,
            cap = StrokeCap.Round,
        )

        // Zone boundaries (t = 0 at bumper -> 1 at far horizon)
        val tRedEnd = 0.28f
        val tAmberEnd = 0.64f
        val tGreenEnd = 1.00f

        // Red danger zone (nearest bumper)
        drawZoneSegment(leftAt(0f), leftAt(tRedEnd), rightAt(0f), rightAt(tRedEnd), redColor, strokePx, tickStrokePx)
        // Amber caution zone (mid)
        drawZoneSegment(leftAt(tRedEnd), leftAt(tAmberEnd), rightAt(tRedEnd), rightAt(tAmberEnd), amberColor, strokePx, tickStrokePx)
        // Green safe zone (far)
        drawZoneSegment(leftAt(tAmberEnd), leftAt(tGreenEnd), rightAt(tAmberEnd), rightAt(tGreenEnd), greenColor, strokePx, tickStrokePx)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawZoneSegment(
    leftStart: Offset,
    leftEnd: Offset,
    rightStart: Offset,
    rightEnd: Offset,
    color: Color,
    strokeWidth: Float,
    tickStrokeWidth: Float,
) {
    // Left and right converging rails
    drawLine(color = color, start = leftStart, end = leftEnd, strokeWidth = strokeWidth, cap = StrokeCap.Round)
    drawLine(color = color, start = rightStart, end = rightEnd, strokeWidth = strokeWidth, cap = StrokeCap.Round)

    // Inward horizontal distance ticks at the upper boundary of each zone
    val span = rightEnd.x - leftEnd.x
    val tickLen = span * 0.22f
    drawLine(
        color = color,
        start = leftEnd,
        end = Offset(leftEnd.x + tickLen, leftEnd.y),
        strokeWidth = tickStrokeWidth,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = color,
        start = rightEnd,
        end = Offset(rightEnd.x - tickLen, rightEnd.y),
        strokeWidth = tickStrokeWidth,
        cap = StrokeCap.Round,
    )
}
