package com.driveos.core.media.session

import com.driveos.core.model.PlaybackStatus
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ControllerSelectorTest {
    @Test
    fun `returns null on empty list`() {
        assertThat(ControllerSelector.select(emptyList(), null)).isNull()
    }

    @Test
    fun `prefers PLAYING over BUFFERING over PAUSED and breaks ties by recency then order`() {
        val pausedRecent = SessionCandidate(0, "com.a", PlaybackStatus.PAUSED, lastActiveElapsedMs = 5000, order = 0)
        val buffering = SessionCandidate(1, "com.b", PlaybackStatus.BUFFERING, lastActiveElapsedMs = 2000, order = 1)
        val playingOld = SessionCandidate(2, "com.c", PlaybackStatus.PLAYING, lastActiveElapsedMs = 1000, order = 2)
        val playingNew = SessionCandidate(3, "com.d", PlaybackStatus.PLAYING, lastActiveElapsedMs = 3000, order = 3)

        assertThat(ControllerSelector.select(listOf(pausedRecent, buffering, playingOld, playingNew), null))
            .isEqualTo(playingNew)
        assertThat(ControllerSelector.select(listOf(pausedRecent, buffering), null))
            .isEqualTo(buffering)
    }

    @Test
    fun `pinned package wins while active and falls back when absent`() {
        val spotify = SessionCandidate(0, "com.spotify.music", PlaybackStatus.PAUSED, lastActiveElapsedMs = 1000, order = 1)
        val yt = SessionCandidate(1, "com.google.android.apps.youtube.music", PlaybackStatus.PLAYING, lastActiveElapsedMs = 2000, order = 0)

        assertThat(ControllerSelector.select(listOf(spotify, yt), pinnedPackage = "com.spotify.music"))
            .isEqualTo(spotify)
        assertThat(ControllerSelector.select(listOf(spotify, yt), pinnedPackage = "com.gone.app"))
            .isEqualTo(yt)
    }
}
