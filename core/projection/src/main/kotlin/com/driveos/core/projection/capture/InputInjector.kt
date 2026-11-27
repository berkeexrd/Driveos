package com.driveos.core.projection.capture

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.driveos.core.model.KeyAction
import com.driveos.core.model.ProjectionInputEvent
import com.driveos.core.model.TouchAction

/**
 * Pure letterbox-aware coordinate mapper between sink view pixels and normalized `0..1` video coordinates (ADR-015).
 */
object TouchCoordinateMapper {
    data class VideoRect(val left: Float, val top: Float, val width: Float, val height: Float)

    /** Computes the aspect-fitted video rect centered inside a view of [viewW]×[viewH]. */
    fun fitVideoRect(viewW: Float, viewH: Float, videoW: Int, videoH: Int): VideoRect {
        if (viewW <= 0f || viewH <= 0f) return VideoRect(0f, 0f, 0f, 0f)
        if (videoW <= 0 || videoH <= 0) return VideoRect(0f, 0f, viewW, viewH)
        val viewAspect = viewW / viewH
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        return if (videoAspect > viewAspect) {
            val h = viewW / videoAspect
            VideoRect(0f, (viewH - h) / 2f, viewW, h)
        } else {
            val w = viewH * videoAspect
            VideoRect((viewW - w) / 2f, 0f, w, viewH)
        }
    }

    /** Maps a sink touch point in view px to normalized `0..1` inside [rect], or null if outside. */
    fun viewToNormalized(xPx: Float, yPx: Float, rect: VideoRect, clampOutside: Boolean = true): Pair<Float, Float>? {
        if (rect.width <= 0f || rect.height <= 0f) return null
        val nx = (xPx - rect.left) / rect.width
        val ny = (yPx - rect.top) / rect.height
        if (!clampOutside && (nx < 0f || nx > 1f || ny < 0f || ny > 1f)) return null
        return nx.coerceIn(0f, 1f) to ny.coerceIn(0f, 1f)
    }

    /** Maps normalized `0..1` coordinates to source virtual display pixels. */
    fun normalizedToSource(xNorm: Float, yNorm: Float, displayW: Int, displayH: Int): Pair<Float, Float> {
        val x = xNorm.coerceIn(0f, 1f) * displayW.coerceAtLeast(1)
        val y = yNorm.coerceIn(0f, 1f) * displayH.coerceAtLeast(1)
        return x to y
    }
}

/**
 * Injects back-channel [ProjectionInputEvent]s directly into the B1 `Presentation`'s `Window.decorView` (ADR-015).
 * No root or `INJECT_EVENTS` permission is required because the window belongs to our own process.
 *
 * Must be called on the main thread.
 */
class PresentationInputInjector {
    private data class PointerPos(var x: Float, var y: Float)

    private val activePointers = LinkedHashMap<Int, PointerPos>()
    private var downTimeMs: Long = 0L

    fun reset() {
        activePointers.clear()
        downTimeMs = 0L
    }

    /** Dispatches [event] into [decorView] sized [displayW]×[displayH]. Returns true if consumed. */
    fun inject(decorView: View, displayW: Int, displayH: Int, event: ProjectionInputEvent): Boolean = when (event) {
        is ProjectionInputEvent.Touch -> injectTouch(decorView, displayW, displayH, event)
        is ProjectionInputEvent.Key -> injectKey(decorView, event)
        is ProjectionInputEvent.Rotary -> injectRotary(decorView, event)
    }

    private fun injectTouch(
        decorView: View,
        displayW: Int,
        displayH: Int,
        event: ProjectionInputEvent.Touch,
    ): Boolean {
        val (px, py) = TouchCoordinateMapper.normalizedToSource(event.xNorm, event.yNorm, displayW, displayH)
        val now = SystemClock.uptimeMillis()

        when (event.action) {
            TouchAction.DOWN -> {
                activePointers.clear()
                downTimeMs = now
                activePointers[event.pointerId] = PointerPos(px, py)
            }
            TouchAction.POINTER_DOWN -> {
                if (activePointers.isEmpty()) downTimeMs = now
                activePointers[event.pointerId] = PointerPos(px, py)
            }
            TouchAction.MOVE -> {
                val existing = activePointers[event.pointerId]
                if (existing != null) {
                    existing.x = px
                    existing.y = py
                } else {
                    if (activePointers.isEmpty()) downTimeMs = now
                    activePointers[event.pointerId] = PointerPos(px, py)
                }
            }
            TouchAction.POINTER_UP, TouchAction.UP, TouchAction.CANCEL -> {
                activePointers[event.pointerId] = PointerPos(px, py)
            }
        }

        if (activePointers.isEmpty()) return false
        val entries = activePointers.entries.toList()
        val pointerIndex = entries.indexOfFirst { it.key == event.pointerId }.coerceAtLeast(0)
        val androidAction = when (event.action) {
            TouchAction.DOWN -> MotionEvent.ACTION_DOWN
            TouchAction.MOVE -> MotionEvent.ACTION_MOVE
            TouchAction.UP -> MotionEvent.ACTION_UP
            TouchAction.CANCEL -> MotionEvent.ACTION_CANCEL
            TouchAction.POINTER_DOWN -> MotionEvent.ACTION_POINTER_DOWN or (pointerIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            TouchAction.POINTER_UP -> MotionEvent.ACTION_POINTER_UP or (pointerIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        }

        val props = Array(entries.size) { idx ->
            MotionEvent.PointerProperties().apply {
                id = entries[idx].key
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(entries.size) { idx ->
            MotionEvent.PointerCoords().apply {
                x = entries[idx].value.x
                y = entries[idx].value.y
                pressure = 1.0f
                size = 1.0f
            }
        }

        val motionEvent = MotionEvent.obtain(
            downTimeMs,
            now,
            androidAction,
            entries.size,
            props,
            coords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
        val handled = try {
            decorView.dispatchTouchEvent(motionEvent)
        } finally {
            motionEvent.recycle()
        }

        when (event.action) {
            TouchAction.POINTER_UP -> activePointers.remove(event.pointerId)
            TouchAction.UP, TouchAction.CANCEL -> activePointers.clear()
            else -> Unit
        }
        return handled
    }

    private fun injectKey(decorView: View, event: ProjectionInputEvent.Key): Boolean {
        val now = SystemClock.uptimeMillis()
        val action = when (event.action) {
            KeyAction.DOWN -> KeyEvent.ACTION_DOWN
            KeyAction.UP -> KeyEvent.ACTION_UP
        }
        val keyEvent = KeyEvent(now, now, action, event.keyCode, 0, event.metaState)
        return decorView.dispatchKeyEvent(keyEvent)
    }

    private fun injectRotary(decorView: View, event: ProjectionInputEvent.Rotary): Boolean {
        if (event.delta == 0) return false
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0 })
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                setAxisValue(MotionEvent.AXIS_SCROLL, event.delta.toFloat())
            },
        )
        val rotaryEvent = MotionEvent.obtain(
            now,
            now,
            MotionEvent.ACTION_SCROLL,
            1,
            props,
            coords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_ROTARY_ENCODER,
            0,
        )
        val handled = try {
            decorView.dispatchGenericMotionEvent(rotaryEvent)
        } finally {
            rotaryEvent.recycle()
        }
        if (handled) return true

        // Fallback: translate rotary detents into directional focus traversal keys.
        val keyCode = if (event.delta > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
        var anyHandled = false
        repeat(kotlin.math.abs(event.delta).coerceAtMost(8)) {
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
            val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
            if (decorView.dispatchKeyEvent(down) || decorView.dispatchKeyEvent(up)) {
                anyHandled = true
            }
        }
        return anyHandled
    }
}
