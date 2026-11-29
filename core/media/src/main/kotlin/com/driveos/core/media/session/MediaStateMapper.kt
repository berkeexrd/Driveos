package com.driveos.core.media.session

import android.media.session.PlaybackState
import com.driveos.core.model.MediaSourceInfo
import com.driveos.core.model.MediaState
import com.driveos.core.model.MediaTrack
import com.driveos.core.model.PlaybackStatus

/** Android-free copy of the [android.media.MediaMetadata] fields DriveOS uses. */
data class MetadataSnapshot(
    val title: String? = null,
    val displayTitle: String? = null,
    val artist: String? = null,
    val albumArtist: String? = null,
    val displaySubtitle: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    /** Identity of the artwork (bitmap generation id or URI); null when the item has no artwork. */
    val artworkToken: String? = null,
)

/** Android-free copy of [PlaybackState]. */
data class PlaybackSnapshot(
    val state: Int,
    val actions: Long,
    val positionMs: Long,
    /** `SystemClock.elapsedRealtime` when [positionMs] was sampled; <= 0 if unknown. */
    val lastPositionUpdateElapsedMs: Long,
    val speed: Float,
)

/** Pure mapping of session snapshots to the [MediaState] contract. */
object MediaStateMapper {

    private const val PLAY_PAUSE_MASK =
        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE

    fun status(state: Int): PlaybackStatus = when (state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        -> PlaybackStatus.PLAYING
        PlaybackState.STATE_PAUSED -> PlaybackStatus.PAUSED
        PlaybackState.STATE_STOPPED -> PlaybackStatus.STOPPED
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
        -> PlaybackStatus.BUFFERING
        PlaybackState.STATE_ERROR -> PlaybackStatus.ERROR
        else -> PlaybackStatus.NONE
    }

    data class Capabilities(
        val canPlayPause: Boolean,
        val canSkipNext: Boolean,
        val canSkipPrevious: Boolean,
        val canSeek: Boolean,
    )

    /**
     * Capabilities from the actions bitmask. Legacy players that publish a real state but `actions == 0` still
     * accept play/pause through TransportControls, so play/pause is assumed for them (skip/seek are not).
     */
    fun capabilities(playback: PlaybackSnapshot?): Capabilities {
        if (playback == null) return Capabilities(false, false, false, false)
        val a = playback.actions
        val legacyPlayPause = a == 0L && status(playback.state) != PlaybackStatus.NONE
        return Capabilities(
            canPlayPause = legacyPlayPause || (a and PLAY_PAUSE_MASK) != 0L,
            canSkipNext = (a and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L,
            canSkipPrevious = (a and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L,
            canSeek = (a and PlaybackState.ACTION_SEEK_TO) != 0L,
        )
    }

    /**
     * Track from metadata: title falls back to DISPLAY_TITLE then [fallbackTitle] (app label); artist falls back to
     * ALBUM_ARTIST then DISPLAY_SUBTITLE. Null when there is no metadata or no displayable field at all.
     */
    fun track(metadata: MetadataSnapshot?, artworkKey: String?, fallbackTitle: String?): MediaTrack? {
        if (metadata == null) return null
        val title = metadata.title.clean() ?: metadata.displayTitle.clean()
        val artist = metadata.artist.clean() ?: metadata.albumArtist.clean() ?: metadata.displaySubtitle.clean()
        val album = metadata.album.clean()
        if (title == null && artist == null && album == null) return null
        return MediaTrack(
            title = title ?: fallbackTitle.clean().orEmpty(),
            artist = artist,
            album = album,
            durationMs = metadata.durationMs?.takeIf { it > 0 },
            artworkKey = artworkKey,
        )
    }

    fun map(
        source: MediaSourceInfo,
        metadata: MetadataSnapshot?,
        playback: PlaybackSnapshot?,
        artworkKey: String?,
        nowElapsedMs: Long,
    ): MediaState {
        val status = playback?.let { status(it.state) } ?: PlaybackStatus.NONE
        val caps = capabilities(playback)
        val updated = playback?.lastPositionUpdateElapsedMs?.takeIf { it > 0 } ?: nowElapsedMs
        val speed = when {
            playback == null || playback.speed.isNaN() -> 1f
            playback.speed == 0f && status == PlaybackStatus.PLAYING -> 1f
            else -> playback.speed
        }
        return MediaState(
            source = source,
            track = track(metadata, artworkKey, source.label),
            status = status,
            positionMs = playback?.positionMs?.coerceAtLeast(0L) ?: 0L,
            positionUpdatedElapsedMs = updated,
            playbackSpeed = speed,
            canPlayPause = caps.canPlayPause,
            canSkipNext = caps.canSkipNext,
            canSkipPrevious = caps.canSkipPrevious,
            canSeek = caps.canSeek,
        )
    }

    /**
     * Opaque artwork key: changes whenever source, track, artwork token, or notification artwork revision changes.
     * Returns a non-null lookup key whenever track title/artist metadata is present so notification largeIcon and
     * online cover-art fallbacks still run for players (like Bluetooth AVRCP) that omit MediaMetadata artwork.
     */
    fun artworkKey(packageName: String, metadata: MetadataSnapshot?, notifRevision: Long = 0L): String? {
        if (metadata == null) return null
        val title = metadata.title.clean() ?: metadata.displayTitle.clean()
        val artist = metadata.artist.clean() ?: metadata.albumArtist.clean() ?: metadata.displaySubtitle.clean()
        val token = metadata.artworkToken ?: if (title != null || artist != null) "lookup:n$notifRevision" else return null
        return listOf(packageName, title.orEmpty(), artist.orEmpty(), metadata.album.clean().orEmpty(), token)
            .joinToString(separator = "|")
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
}
