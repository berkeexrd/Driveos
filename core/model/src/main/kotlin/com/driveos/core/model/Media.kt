package com.driveos.core.model

import androidx.compose.runtime.Immutable

/** Playback status of the controlled media session. */
enum class PlaybackStatus { NONE, STOPPED, PAUSED, PLAYING, BUFFERING, ERROR }

/**
 * Metadata of the current item.
 * @property artworkKey opaque key to fetch artwork via [MediaArtworkProvider] (changes when artwork changes);
 *   null when the session exposes no artwork.
 */
@Immutable
data class MediaTrack(
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val artworkKey: String?,
)

/** An app with an active media session (selectable source). */
@Immutable
data class MediaSourceInfo(val packageName: String, val label: String)

/**
 * Universal media controller state (from NotificationListenerService + MediaSessionManager).
 *
 * Position semantics: [positionMs] was sampled at [positionUpdatedElapsedMs] (`SystemClock.elapsedRealtime`);
 * use [estimatedPositionMs] for a live progress bar without per-frame flow emissions.
 */
@Immutable
data class MediaState(
    val source: MediaSourceInfo?,
    val track: MediaTrack?,
    val status: PlaybackStatus,
    val positionMs: Long,
    val positionUpdatedElapsedMs: Long,
    val playbackSpeed: Float,
    val canPlayPause: Boolean,
    val canSkipNext: Boolean,
    val canSkipPrevious: Boolean,
    val canSeek: Boolean,
) {
    val isPlaying: Boolean get() = status == PlaybackStatus.PLAYING

    fun estimatedPositionMs(nowElapsedMs: Long): Long {
        if (!isPlaying) return positionMs
        val p = positionMs + ((nowElapsedMs - positionUpdatedElapsedMs) * playbackSpeed).toLong()
        val d = track?.durationMs
        return if (d != null && d > 0) p.coerceIn(0, d) else p.coerceAtLeast(0)
    }

    companion object {
        val Empty = MediaState(null, null, PlaybackStatus.NONE, 0L, 0L, 1f, false, false, false, false)
    }
}

/** Commands sent to the active media session. */
sealed interface MediaCommand {
    data object Play : MediaCommand
    data object Pause : MediaCommand
    data object TogglePlayPause : MediaCommand
    data object Next : MediaCommand
    data object Previous : MediaCommand
    data class SeekTo(val positionMs: Long) : MediaCommand
}

/** Whether DriveOS may read other apps' media sessions (Notification Listener access). */
enum class MediaAccessState { GRANTED, NOT_GRANTED }
