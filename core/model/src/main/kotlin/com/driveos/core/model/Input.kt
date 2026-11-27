package com.driveos.core.model

/**
 * Semantic vehicle input actions, decoupled from the physical source (touch, steering-wheel `KeyEvent`,
 * rotary `onRotaryScrollEvent`, D-pad/joystick, projection back-channel).
 *
 * Producers map raw events to actions (mapping lives in :core:vehicle); consumers (dashboard,
 * media, comms) react via [VehicleInputDispatcher].
 */
sealed interface VehicleInputAction {
    data object FocusNext : VehicleInputAction
    data object FocusPrevious : VehicleInputAction
    data object FocusUp : VehicleInputAction
    data object FocusDown : VehicleInputAction
    data object FocusLeft : VehicleInputAction
    data object FocusRight : VehicleInputAction
    data object Select : VehicleInputAction
    data object Back : VehicleInputAction

    /** Rotary detents; positive = clockwise (moves focus forward). */
    data class Rotary(val delta: Int) : VehicleInputAction

    data object MediaPlayPause : VehicleInputAction
    data object MediaNext : VehicleInputAction
    data object MediaPrevious : VehicleInputAction
    data object Voice : VehicleInputAction
    data object NavHome : VehicleInputAction
    data object CallAnswer : VehicleInputAction
    data object CallEnd : VehicleInputAction
}
