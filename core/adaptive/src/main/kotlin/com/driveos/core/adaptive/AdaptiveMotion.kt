package com.driveos.core.adaptive

import androidx.compose.animation.core.DeferredTargetAnimation
import androidx.compose.animation.core.ExperimentalAnimatableApi
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.layout.approachLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import com.driveos.core.designsystem.theme.DriveMotion
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.LayoutMode

/**
 * Root container for 60 FPS layout-mode transitions (ADR-006). Wrapping the dashboard in a single
 * [LookaheadScope] lets keyed panels (`InfoPanel`, `MiniPlayer`, `Dock`, `StatusPill`, `SearchBar`)
 * smoothly animate their position and size via [adaptiveAnimateBounds] when the window rotates, resizes,
 * or changes foldable posture without destroying the underlying map view.
 */
@Composable
fun AdaptiveTransitionContainer(
    content: @Composable LookaheadScope.() -> Unit,
) {
    LookaheadScope {
        content()
    }
}

/**
 * Lookahead-driven size and placement transition (`approachLayout` + `DeferredTargetAnimation`) respecting
 * the active [DriveMotion] (`AnimationIntensity.scale * PerformancePolicy.animationScale`). When motion is
 * disabled (`OFF`), transitions snap instantaneously with zero intermediate frames.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalAnimatableApi::class)
fun Modifier.adaptiveAnimateBounds(
    lookaheadScope: LookaheadScope,
    baseDurationMs: Int = 320,
    motionOverride: DriveMotion? = null,
): Modifier = composed {
    val motion = motionOverride ?: DriveTheme.motion
    if (!motion.enabled) return@composed this

    val scope = rememberCoroutineScope()
    val sizeAnim = remember { DeferredTargetAnimation(IntSize.VectorConverter) }
    val offsetAnim = remember { DeferredTargetAnimation(IntOffset.VectorConverter) }
    val sizeSpec = remember(motion, baseDurationMs) { adaptiveAnimationSpec<IntSize>(motion, baseDurationMs) }
    val offsetSpec = remember(motion, baseDurationMs) { adaptiveAnimationSpec<IntOffset>(motion, baseDurationMs) }

    this.approachLayout(
        isMeasurementApproachInProgress = { lookaheadSize ->
            sizeAnim.updateTarget(lookaheadSize, scope, sizeSpec)
            !sizeAnim.isIdle
        },
        isPlacementApproachInProgress = { coordinates ->
            val target = with(lookaheadScope) {
                lookaheadScopeCoordinates.localLookaheadPositionOf(coordinates).round()
            }
            offsetAnim.updateTarget(target, scope, offsetSpec)
            !offsetAnim.isIdle
        },
    ) { measurable, _ ->
        val animatedSize = sizeAnim.updateTarget(lookaheadSize, scope, sizeSpec)
        val placeable = measurable.measure(
            Constraints.fixed(
                animatedSize.width.coerceAtLeast(0),
                animatedSize.height.coerceAtLeast(0),
            ),
        )
        layout(placeable.width, placeable.height) {
            val coords = coordinates
            if (coords != null) {
                val target = with(lookaheadScope) {
                    lookaheadScopeCoordinates.localLookaheadPositionOf(coords).round()
                }
                val current = with(lookaheadScope) {
                    lookaheadScopeCoordinates.localPositionOf(coords, androidx.compose.ui.geometry.Offset.Zero).round()
                }
                val animatedOffset = offsetAnim.updateTarget(target, scope, offsetSpec)
                val delta = animatedOffset - current
                placeable.place(delta.x, delta.y)
            } else {
                placeable.place(0, 0)
            }
        }
    }
}

/** Pure helper building a [FiniteAnimationSpec] that respects [DriveMotion] (OFF = [snap]). */
fun <T> adaptiveAnimationSpec(
    motion: DriveMotion,
    baseDurationMs: Int = 320,
): FiniteAnimationSpec<T> = if (!motion.enabled) {
    snap()
} else {
    tween(
        durationMillis = motion.durationMs(baseDurationMs).coerceAtLeast(1),
        easing = FastOutSlowInEasing,
    )
}

/**
 * Tracks the last distinct [LayoutMode] (ADR-005 T4: callers collect mode changes with `distinctUntilChanged`
 * semantics so drag-resizing only triggers mode-level reactions when the mode actually changes).
 */
@Composable
fun rememberDistinctLayoutMode(
    info: AdaptiveLayoutInfo,
    onModeChanged: (LayoutMode) -> Unit = {},
): LayoutMode {
    var current by remember { mutableStateOf(info.mode) }
    LaunchedEffect(info.mode) {
        if (current != info.mode) {
            current = info.mode
            onModeChanged(info.mode)
        }
    }
    return current
}
