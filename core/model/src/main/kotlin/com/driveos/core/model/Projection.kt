package com.driveos.core.model

import androidx.compose.runtime.Immutable

/** Mode B transport between phone (source) and head unit (sink). */
enum class ProjectionTransport {
    /** Android Open Accessory over USB (head unit acts as USB host/accessory). */
    USB_AOA,

    /** TCP over `adb forward/reverse` (developer setups). */
    ADB_SOCKET,

    /** Plain TCP over a shared Wi-Fi network / hotspot. */
    TCP_WIFI,

    /** Wi-Fi Direct (P2P) group, then TCP. */
    WIFI_DIRECT,
}

enum class VideoCodec(val mimeType: String) {
    H264("video/avc"),
    HEVC("video/hevc"),
}

/** Which side of the projection link this process plays. */
enum class ProjectionRole { SOURCE, SINK }

/**
 * Encoder/stream configuration. Sizes are *video* pixels (encoder surface), not UI px.
 * The adaptive controller may lower [bitrateBps]/[fps]/resolution at runtime; the current effective
 * values are reported via [ProjectionSessionState.Streaming.config].
 */
@Immutable
data class ProjectionConfig(
    val width: Int = 1280,
    val height: Int = 720,
    val densityDpi: Int = 160,
    val fps: Int = 30,
    val bitrateBps: Int = 4_000_000,
    val codec: VideoCodec = VideoCodec.H264,
    val iFrameIntervalSec: Int = 2,
) {
    init {
        require(width > 0 && height > 0) { "invalid size ${width}x$height" }
        require(width % 2 == 0 && height % 2 == 0) { "encoder sizes must be even: ${width}x$height" }
        require(fps in 1..120) { "fps out of range: $fps" }
        require(bitrateBps > 0) { "bitrate must be > 0" }
        require(densityDpi > 0) { "densityDpi must be > 0" }
    }
}

/** Projection session lifecycle (both roles). */
sealed interface ProjectionSessionState {
    data object Idle : ProjectionSessionState

    /** Waiting for the peer (listening socket / accessory attach / P2P group). */
    data class Connecting(val transport: ProjectionTransport) : ProjectionSessionState

    /** Source: waiting for MediaProjection user consent. */
    data object AwaitingPermission : ProjectionSessionState

    data class Streaming(
        val transport: ProjectionTransport,
        val config: ProjectionConfig,
        val peerName: String?,
    ) : ProjectionSessionState

    data class Error(val message: String, val recoverable: Boolean) : ProjectionSessionState

    /** Transport/codec not usable on this device (e.g. no USB accessory support, no HEVC encoder). */
    data class Unavailable(val reason: String) : ProjectionSessionState
}

enum class TouchAction { DOWN, MOVE, UP, CANCEL, POINTER_DOWN, POINTER_UP }

enum class KeyAction { DOWN, UP }

/**
 * Back-channel input from sink to source. Touch coordinates are normalized 0..1 relative to the
 * video frame so resolution changes never break mapping.
 */
sealed interface ProjectionInputEvent {
    val timestampMs: Long

    data class Touch(
        val action: TouchAction,
        val pointerId: Int,
        val xNorm: Float,
        val yNorm: Float,
        override val timestampMs: Long,
    ) : ProjectionInputEvent

    /** [keyCode] is an `android.view.KeyEvent.KEYCODE_*` value. */
    data class Key(
        val keyCode: Int,
        val action: KeyAction,
        val metaState: Int = 0,
        override val timestampMs: Long,
    ) : ProjectionInputEvent

    /** Rotary controller detents; positive = clockwise. */
    data class Rotary(val delta: Int, override val timestampMs: Long) : ProjectionInputEvent
}

/** Live link statistics (sampled ~1 Hz). */
@Immutable
data class ProjectionStats(
    val fps: Float,
    val bitrateBps: Int,
    val encodeLatencyMs: Float,
    val rttMs: Float?,
    val droppedFrames: Long,
    val skippedStaticFrames: Long = 0,
) {
    companion object {
        val Zero = ProjectionStats(0f, 0, 0f, null, 0L, 0L)
    }
}
