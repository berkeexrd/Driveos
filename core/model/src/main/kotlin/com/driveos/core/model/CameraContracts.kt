package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

/** Transport / hardware source backing a reverse or dashcam feed. */
enum class CameraFeedType {
    /** External USB UVC camera exposed through Camera2 (`LENS_FACING_EXTERNAL`). */
    USB_UVC_EXTERNAL,
    /** Network IP / Wi-Fi dashcam or reverse camera stream (RTSP over TCP/UDP). */
    IP_RTSP,
    /** Device integrated rear camera (useful on dash-mounted phones as a dashcam). */
    DEVICE_BACK,
}

/**
 * Configuration of a single camera feed.
 *
 * @property isReverseCamera Reverse cameras bypass the MOVING video lockout (safety-exempt per COMPLIANCE.md).
 */
@Immutable
data class CameraFeedConfig(
    val id: String,
    val label: String,
    val type: CameraFeedType,
    val cameraId: String? = null,
    val rtspUrl: String? = null,
    val isReverseCamera: Boolean = false,
    val showGuidelines: Boolean = isReverseCamera,
)

/** Live playback/hardware state of the selected camera feed. */
@Immutable
sealed interface CameraFeedState {
    data object Idle : CameraFeedState
    data object Connecting : CameraFeedState
    data class Streaming(val width: Int = 0, val height: Int = 0, val fps: Float = 0f) : CameraFeedState
    data class LockedWhileMoving(val reason: String) : CameraFeedState
    data class Unavailable(val reason: String) : CameraFeedState
}

/**
 * Manages USB UVC external Camera2 devices and IP/RTSP dashcam/reverse streams.
 *
 * - Enforces driving-state video lockouts: non-reverse dashcam feeds emit [CameraFeedState.LockedWhileMoving]
 *   while moving; reverse cameras remain active and auto-trigger when [Gear.R] is reported.
 * - Reports honest [CameraFeedState.Unavailable] when no camera is connected or permission is missing.
 */
interface CameraRepository {
    val availableFeeds: StateFlow<List<CameraFeedConfig>>
    val activeFeed: StateFlow<CameraFeedConfig?>
    val feedState: StateFlow<CameraFeedState>
    val reverseAutoTriggered: StateFlow<Boolean>

    fun selectFeed(feedId: String?)
    fun addOrUpdateRtspFeed(label: String, rtspUrl: String, isReverseCamera: Boolean): Result<CameraFeedConfig>
    fun removeRtspFeed(feedId: String)
    fun toggleGuidelines()
    fun refreshCameras()
    fun reportStreamState(state: CameraFeedState)
}
