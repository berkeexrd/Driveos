package com.driveos.core.vehicle.input

import android.view.KeyEvent
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.VehicleInputAction
import com.driveos.core.model.VehicleInputDispatcher
import com.driveos.core.model.VoiceAssistant
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Pure translation of raw Android [KeyEvent]s and rotary scroll deltas into semantic [VehicleInputAction]s.
 * Supports standard steering-wheel media/voice/call keys, D-pad/joystick navigation, and rotary encoders (ADR-019).
 */
object VehicleKeyEventMapper {
    fun mapKeyCode(keyCode: Int, action: Int, repeatCount: Int = 0): VehicleInputAction? {
        if (action != KeyEvent.ACTION_DOWN) return null
        val isDirectional = keyCode in DIRECTIONAL_KEYS
        if (!isDirectional && repeatCount > 0) return null
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> VehicleInputAction.FocusUp
            KeyEvent.KEYCODE_DPAD_DOWN -> VehicleInputAction.FocusDown
            KeyEvent.KEYCODE_DPAD_LEFT -> VehicleInputAction.FocusLeft
            KeyEvent.KEYCODE_DPAD_RIGHT -> VehicleInputAction.FocusRight
            KeyEvent.KEYCODE_NAVIGATE_NEXT,
            KeyEvent.KEYCODE_TAB,
            -> VehicleInputAction.FocusNext
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS -> VehicleInputAction.FocusPrevious
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A,
            -> VehicleInputAction.Select
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_BUTTON_B,
            -> VehicleInputAction.Back
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK,
            -> VehicleInputAction.MediaPlayPause
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            -> VehicleInputAction.MediaNext
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            -> VehicleInputAction.MediaPrevious
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_ASSIST,
            KeyEvent.KEYCODE_SEARCH,
            -> VehicleInputAction.Voice
            KeyEvent.KEYCODE_HOME -> VehicleInputAction.NavHome
            KeyEvent.KEYCODE_CALL -> VehicleInputAction.CallAnswer
            KeyEvent.KEYCODE_ENDCALL -> VehicleInputAction.CallEnd
            else -> null
        }
    }

    /**
     * Converts a rotary scroll axis value (`MotionEvent.AXIS_SCROLL` / `AXIS_VSCROLL`) into discrete detents.
     * Positive delta = clockwise (forward focus).
     */
    fun mapRotaryScroll(scrollDelta: Float): VehicleInputAction.Rotary? {
        if (scrollDelta == 0f || scrollDelta.isNaN()) return null
        val detents = when {
            scrollDelta > 0f -> scrollDelta.roundToInt().coerceAtLeast(1)
            else -> scrollDelta.roundToInt().coerceAtMost(-1)
        }
        return VehicleInputAction.Rotary(detents)
    }

    private val DIRECTIONAL_KEYS = setOf(
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_NAVIGATE_NEXT,
        KeyEvent.KEYCODE_NAVIGATE_PREVIOUS,
        KeyEvent.KEYCODE_TAB,
    )
}

/**
 * Process-wide semantic input bus. Routes media actions directly to [MediaRepository] and voice triggers to
 * [VoiceAssistant] while broadcasting every action on [actions] for UI/feature observers.
 */
@Singleton
class VehicleInputDispatcherImpl @Inject constructor(
    private val mediaRepository: Lazy<MediaRepository>,
    private val voiceAssistant: Lazy<VoiceAssistant>,
    @ApplicationScope private val scope: CoroutineScope,
) : VehicleInputDispatcher {

    private val _actions = MutableSharedFlow<VehicleInputAction>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val actions: SharedFlow<VehicleInputAction> = _actions.asSharedFlow()

    override fun dispatch(action: VehicleInputAction): Boolean {
        val routed = routeGlobalAction(action)
        val hasCollectors = _actions.subscriptionCount.value > 0
        _actions.tryEmit(action)
        return routed || hasCollectors
    }

    /** Convenience helper for Activity `dispatchKeyEvent`. Returns true if mapped and handled. */
    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val mapped = VehicleKeyEventMapper.mapKeyCode(event.keyCode, event.action, event.repeatCount) ?: return false
        return dispatch(mapped)
    }

    /** Convenience helper for Activity `onGenericMotionEvent` rotary scroll (`AXIS_SCROLL`). */
    fun dispatchRotaryScroll(scrollDelta: Float): Boolean {
        val mapped = VehicleKeyEventMapper.mapRotaryScroll(scrollDelta) ?: return false
        return dispatch(mapped)
    }

    private fun routeGlobalAction(action: VehicleInputAction): Boolean = when (action) {
        VehicleInputAction.MediaPlayPause -> {
            scope.launch { runCatching { mediaRepository.get().send(MediaCommand.TogglePlayPause) } }
            true
        }
        VehicleInputAction.MediaNext -> {
            scope.launch { runCatching { mediaRepository.get().send(MediaCommand.Next) } }
            true
        }
        VehicleInputAction.MediaPrevious -> {
            scope.launch { runCatching { mediaRepository.get().send(MediaCommand.Previous) } }
            true
        }
        VehicleInputAction.Voice -> {
            scope.launch { runCatching { voiceAssistant.get().trigger() } }
            true
        }
        else -> false
    }
}
