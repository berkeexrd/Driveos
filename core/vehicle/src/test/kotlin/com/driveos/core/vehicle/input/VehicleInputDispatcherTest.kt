package com.driveos.core.vehicle.input

import android.view.KeyEvent
import com.driveos.core.model.MediaAccessState
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.MediaSourceInfo
import com.driveos.core.model.MediaState
import com.driveos.core.model.VehicleInputAction
import com.driveos.core.model.VoiceAssistant
import com.driveos.core.model.VoiceAssistantState
import com.google.common.truth.Truth.assertThat
import dagger.Lazy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VehicleInputDispatcherTest {
    @Test
    fun `maps steering wheel media voice call dpad and rotary events`() {
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN))
            .isEqualTo(VehicleInputAction.MediaPlayPause)
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN))
            .isEqualTo(VehicleInputAction.MediaNext)
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.ACTION_DOWN))
            .isEqualTo(VehicleInputAction.MediaPrevious)
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.ACTION_DOWN))
            .isEqualTo(VehicleInputAction.Voice)
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_CALL, KeyEvent.ACTION_DOWN))
            .isEqualTo(VehicleInputAction.CallAnswer)
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_ENDCALL, KeyEvent.ACTION_DOWN))
            .isEqualTo(VehicleInputAction.CallEnd)
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN, repeatCount = 2))
            .isEqualTo(VehicleInputAction.FocusRight)
        // Non-directional repeats and ACTION_UP are ignored
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, repeatCount = 1))
            .isNull()
        assertThat(VehicleKeyEventMapper.mapKeyCode(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_UP))
            .isNull()

        assertThat(VehicleKeyEventMapper.mapRotaryScroll(1.0f)).isEqualTo(VehicleInputAction.Rotary(1))
        assertThat(VehicleKeyEventMapper.mapRotaryScroll(-2.0f)).isEqualTo(VehicleInputAction.Rotary(-2))
        assertThat(VehicleKeyEventMapper.mapRotaryScroll(0f)).isNull()
    }

    @Test
    fun `routes media and voice actions to repositories and broadcasts to collectors`() = runTest {
        val sentCommands = mutableListOf<MediaCommand>()
        var voiceTriggered = 0
        val fakeMedia = object : MediaRepository {
            override val state: StateFlow<MediaState> = MutableStateFlow(MediaState.Empty)
            override val accessState: StateFlow<MediaAccessState> = MutableStateFlow(MediaAccessState.GRANTED)
            override val sources: StateFlow<List<MediaSourceInfo>> = MutableStateFlow(emptyList())
            override suspend fun send(command: MediaCommand): Boolean {
                sentCommands += command
                return true
            }
            override suspend fun selectSource(packageName: String) = Unit
            override fun refreshAccess() = Unit
        }
        val fakeVoice = object : VoiceAssistant {
            override val state: StateFlow<VoiceAssistantState> = MutableStateFlow(VoiceAssistantState.Idle)
            override suspend fun trigger(): Boolean {
                voiceTriggered++
                return true
            }
        }
        val dispatcher = VehicleInputDispatcherImpl(
            mediaRepository = Lazy { fakeMedia },
            voiceAssistant = Lazy { fakeVoice },
            scope = this,
        )
        val received = mutableListOf<VehicleInputAction>()
        val collectJob = launch { dispatcher.actions.collect { received += it } }
        advanceUntilIdle()

        assertThat(dispatcher.dispatch(VehicleInputAction.MediaPlayPause)).isTrue()
        assertThat(dispatcher.dispatch(VehicleInputAction.MediaNext)).isTrue()
        assertThat(dispatcher.dispatch(VehicleInputAction.Voice)).isTrue()
        assertThat(dispatcher.dispatch(VehicleInputAction.Rotary(1))).isTrue()
        advanceUntilIdle()

        assertThat(sentCommands).containsExactly(MediaCommand.TogglePlayPause, MediaCommand.Next).inOrder()
        assertThat(voiceTriggered).isEqualTo(1)
        assertThat(received).containsExactly(
            VehicleInputAction.MediaPlayPause,
            VehicleInputAction.MediaNext,
            VehicleInputAction.Voice,
            VehicleInputAction.Rotary(1),
        ).inOrder()
        collectJob.cancel()
    }
}
