package com.driveos.core.adaptive

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.RoundedCorner
import android.view.View
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import androidx.window.layout.WindowMetricsCalculator
import com.driveos.core.model.LayoutMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Safe-drawing insets (system bars, display cutout, IME) plus rounded-corner padding, in dp (start/end aware). */
@Immutable
data class SafeInsets(
    val start: Dp = 0.dp,
    val top: Dp = 0.dp,
    val end: Dp = 0.dp,
    val bottom: Dp = 0.dp,
    /** Extra padding so content clears rounded display corners (API 31+ `RoundedCorner`, 0 otherwise). */
    val roundedCorner: Dp = 0.dp,
) {
    companion object {
        val Zero = SafeInsets()
    }
}

/**
 * Everything the dashboard needs to lay itself out. Immutable; recomputed only when the window size, posture or
 * insets change. Insets never influence the [mode] (ADR-005 T3).
 */
@Immutable
data class AdaptiveLayoutInfo(
    val resolution: LayoutResolution,
    val widthDp: Float,
    val heightDp: Float,
    val widthSizeClass: WindowWidthSizeClass,
    val heightSizeClass: WindowHeightSizeClass,
    val posture: Posture,
    val safeInsets: SafeInsets,
) {
    val mode: LayoutMode get() = resolution.mode
    val composition: LayoutComposition get() = resolution.composition
    val variant: LayoutVariant get() = resolution.variant
    val collapseSecondary: Boolean get() = resolution.collapseSecondary
    val mapFraction: Float get() = resolution.mapFraction
    val hingeSplit: Boolean get() = resolution.variant == LayoutVariant.HINGE_SPLIT
    val twoPane: Boolean get() = resolution.variant == LayoutVariant.TWO_PANE
    val hinge: Posture.Hinge? get() = posture as? Posture.Hinge
    val size: DpSize get() = DpSize(widthDp.dp, heightDp.dp)

    companion object {
        /** Builds info for a window size (pure; used by tests, previews and Mode B/D surfaces — ADR-005 T5). */
        @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
        fun forSize(
            widthDp: Float,
            heightDp: Float,
            posture: Posture = Posture.Normal,
            safeInsets: SafeInsets = SafeInsets.Zero,
        ): AdaptiveLayoutInfo {
            val sizeClass = WindowSizeClass.calculateFromSize(DpSize(widthDp.dp, heightDp.dp))
            return AdaptiveLayoutInfo(
                resolution = LayoutModeResolver.resolve(widthDp, heightDp, posture),
                widthDp = widthDp,
                heightDp = heightDp,
                widthSizeClass = sizeClass.widthSizeClass,
                heightSizeClass = sizeClass.heightSizeClass,
                posture = posture,
                safeInsets = safeInsets,
            )
        }
    }
}

/**
 * Adaptive info for an explicit window size (e.g. the dashboard root's constraints, a Mode B virtual display or
 * a screenshot test). Posture and insets are read from the current window.
 */
@Composable
fun rememberAdaptiveLayoutInfo(
    widthDp: Dp,
    heightDp: Dp,
    posture: Posture = rememberPosture(),
    safeInsets: SafeInsets = rememberSafeInsets(),
): AdaptiveLayoutInfo = remember(widthDp, heightDp, posture, safeInsets) {
    AdaptiveLayoutInfo.forSize(widthDp.value, heightDp.value, posture, safeInsets)
}

/**
 * Adaptive info for the current **window** (not the display — split-screen/freeform get the right mode, ADR-004)
 * via `WindowMetricsCalculator`; recomputed on every configuration change (Activity is never recreated).
 */
@Composable
fun rememberAdaptiveLayoutInfo(): AdaptiveLayoutInfo {
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val size = remember(configuration, density) {
        val activity = context.findActivity()
        if (activity != null) {
            runCatching {
                val bounds = WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(activity).bounds
                DpSize((bounds.width() / density).dp, (bounds.height() / density).dp)
            }.getOrNull()
        } else {
            null
        } ?: DpSize(configuration.screenWidthDp.dp, configuration.screenHeightDp.dp)
    }
    return rememberAdaptiveLayoutInfo(size.width, size.height)
}

/** Hosts [content] with adaptive info computed from the host's own constraints (the dashboard root). */
@Composable
fun AdaptiveLayoutHost(
    modifier: Modifier = Modifier,
    content: @Composable (AdaptiveLayoutInfo) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val info = rememberAdaptiveLayoutInfo(maxWidth, maxHeight)
        content(info)
    }
}

/** Observes the foldable posture of the hosting Activity (Normal when not an Activity / no fold). */
@Composable
fun rememberPosture(): Posture {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    var posture by remember(context, density) { mutableStateOf<Posture>(Posture.Normal) }
    LaunchedEffect(context, density) {
        val activity = context.findActivity() ?: return@LaunchedEffect
        try {
            WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity)
                .map { postureFrom(it, density) }
                .distinctUntilChanged()
                .catch { emit(Posture.Normal) }
                .collect { posture = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            posture = Posture.Normal
        }
    }
    return posture
}

/** Maps WindowManager info to [Posture] (ADR-005 P1–P3; non-separating FLAT folds are ignored). */
fun postureFrom(info: WindowLayoutInfo, density: Float): Posture {
    val fold = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull() ?: return Posture.Normal
    val halfOpened = fold.state == FoldingFeature.State.HALF_OPENED
    if (!halfOpened && !fold.isSeparating) return Posture.Normal
    val horizontal = fold.orientation == FoldingFeature.Orientation.HORIZONTAL
    val b = fold.bounds
    return if (horizontal) {
        Posture.Hinge(true, halfOpened, b.top / density, b.bottom / density)
    } else {
        Posture.Hinge(false, halfOpened, b.left / density, b.right / density)
    }
}

/**
 * Safe-drawing insets in dp (status/navigation bars, display cutout, IME) + rounded-corner padding on API 31+
 * (`radius × (1 − sin 45°)` so a corner-aligned rectangle clears the curve).
 */
@Composable
fun rememberSafeInsets(): SafeInsets {
    val padding = WindowInsets.safeDrawing.asPaddingValues()
    val dir = LocalLayoutDirection.current
    val view = LocalView.current
    val density = LocalDensity.current.density
    val start = padding.calculateStartPadding(dir)
    val end = padding.calculateEndPadding(dir)
    val top = padding.calculateTopPadding()
    val bottom = padding.calculateBottomPadding()
    return remember(start, end, top, bottom, dir, view, density) {
        SafeInsets(start, top, end, bottom, roundedCornerPadding(view, density))
    }
}

private fun roundedCornerPadding(view: View, density: Float): Dp {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0.dp
    val insets = view.rootWindowInsets ?: return 0.dp
    val maxRadius = listOf(
        RoundedCorner.POSITION_TOP_LEFT,
        RoundedCorner.POSITION_TOP_RIGHT,
        RoundedCorner.POSITION_BOTTOM_LEFT,
        RoundedCorner.POSITION_BOTTOM_RIGHT,
    ).maxOf { insets.getRoundedCorner(it)?.radius ?: 0 }
    return (maxRadius * (1f - 0.7071f) / density).dp
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Effective content padding: max(outer margin, inset + rounded-corner padding) per edge. */
fun SafeInsets.contentPadding(margin: Dp, layoutDirection: LayoutDirection = LayoutDirection.Ltr): EdgePadding {
    fun m(inset: Dp) = maxOf(margin, inset + roundedCorner)
    return EdgePadding(start = m(start), top = m(top), end = m(end), bottom = m(bottom))
}

/** Resolved per-edge padding (dp). */
@Immutable
data class EdgePadding(val start: Dp, val top: Dp, val end: Dp, val bottom: Dp)
