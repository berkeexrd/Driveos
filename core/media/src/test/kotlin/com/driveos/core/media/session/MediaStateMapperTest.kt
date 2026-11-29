package com.driveos.core.media.session

import android.media.session.PlaybackState
import com.driveos.core.model.MediaSourceInfo
import com.driveos.core.model.PlaybackStatus
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MediaStateMapperTest {
    @Test
    fun `maps playback states and capabilities including legacy zero-actions fallback`() {
        assertThat(MediaStateMapper.status(PlaybackState.STATE_PLAYING)).isEqualTo(PlaybackStatus.PLAYING)
        assertThat(MediaStateMapper.status(PlaybackState.STATE_BUFFERING)).isEqualTo(PlaybackStatus.BUFFERING)
        assertThat(MediaStateMapper.status(PlaybackState.STATE_PAUSED)).isEqualTo(PlaybackStatus.PAUSED)
        assertThat(MediaStateMapper.status(PlaybackState.STATE_ERROR)).isEqualTo(PlaybackStatus.ERROR)

        val legacy = MediaStateMapper.capabilities(
            PlaybackSnapshot(PlaybackState.STATE_PAUSED, actions = 0L, positionMs = 1000, lastPositionUpdateElapsedMs = 10, speed = 0f),
        )
        assertThat(legacy.canPlayPause).isTrue()
        assertThat(legacy.canSkipNext).isFalse()

        val full = MediaStateMapper.capabilities(
            PlaybackSnapshot(
                state = PlaybackState.STATE_PLAYING,
                actions = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SEEK_TO,
                positionMs = 15_000L,
                lastPositionUpdateElapsedMs = 500L,
                speed = 1f,
            ),
        )
        assertThat(full.canPlayPause).isTrue()
        assertThat(full.canSkipNext).isTrue()
        assertThat(full.canSkipPrevious).isFalse()
        assertThat(full.canSeek).isTrue()
    }

    @Test
    fun `maps metadata fallbacks and artwork key`() {
        val source = MediaSourceInfo("com.spotify.music", "Spotify")
        val meta = MetadataSnapshot(
            displayTitle = "Night Drive",
            albumArtist = "Kavinsky",
            album = "OutRun",
            durationMs = 240_000L,
            artworkToken = "bmp-42",
        )
        val key = MediaStateMapper.artworkKey(source.packageName, meta)
        assertThat(key).isNotNull()

        val state = MediaStateMapper.map(
            source = source,
            metadata = meta,
            playback = PlaybackSnapshot(PlaybackState.STATE_PLAYING, PlaybackState.ACTION_PLAY_PAUSE, 30_000L, 1_000L, 0f),
            artworkKey = key,
            nowElapsedMs = 2_000L,
        )
        assertThat(state.track?.title).isEqualTo("Night Drive")
        assertThat(state.track?.artist).isEqualTo("Kavinsky")
        assertThat(state.track?.artworkKey).isEqualTo(key)
        assertThat(state.playbackSpeed).isEqualTo(1f) // zero speed while PLAYING normalizes to 1f
        assertThat(state.estimatedPositionMs(2_000L)).isEqualTo(31_000L)
    }

    @Test
    fun `generates lookup artwork key even when MediaMetadata omits embedded art`() {
        val meta = MetadataSnapshot(
            title = "Kuzu Kuzu (Official Video)",
            artist = "Tarkan",
            artworkToken = null,
        )
        val key0 = MediaStateMapper.artworkKey("com.bt.music", meta, notifRevision = 0L)
        val key1 = MediaStateMapper.artworkKey("com.bt.music", meta, notifRevision = 1L)
        assertThat(key0).isNotNull()
        assertThat(key1).isNotEqualTo(key0)

        val cleaned = com.driveos.core.media.artwork.MediaArtworkProviderImpl.cleanQueryPart(meta.title)
        assertThat(cleaned).isEqualTo("Kuzu Kuzu")

        val extracted = com.driveos.core.media.artwork.MediaArtworkProviderImpl.extractItunesArtworkUrl(
            """{"resultCount":1,"results":[{"artworkUrl100":"https:\/\/is1-ssl.mzstatic.com\/image\/thumb\/100x100bb.jpg"}]}""",
        )
        assertThat(extracted).isEqualTo("https://is1-ssl.mzstatic.com/image/thumb/100x100bb.jpg")
    }
}
