package com.driveos.core.designsystem.glass

import android.graphics.Bitmap
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.driveos.core.designsystem.theme.DriveColors
import com.driveos.core.designsystem.theme.DriveDimens
import com.driveos.core.designsystem.theme.LocalDriveDimens
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.PerformanceTier
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Frosted-glass rendering tiers (ADR-007). Chosen by [resolveGlassTier]; never per-frame full-screen blur.
 *
 * | Tier | When | Rendering |
 * |---|---|---|
 * | [BLUR] | API 31+, `PerformanceTier.FULL`, user blur on, policy blur on, not Lite | Backdrop = the map region behind the panel taken from a **downsampled (÷4), cached** snapshot (refreshed ≤ 10 Hz and only after the map actually redrew), pre-blurred with a tiny CPU stack blur and smoothed by a `RenderEffect` blur on a panel-sized layer; spec tint `rgba(20,23,28,0.74)` + 1dp border + soft shadow. |
 * | [CACHED_BLUR] | API 26–30, or `BALANCED` tier (thermal MODERATE) | Same cached snapshot, ÷8 and refreshed ≤ 2 Hz, CPU stack blur only (no RenderEffect). |
 * | [TRANSLUCENT] | Lite Mode, low RAM, battery saver, thermal ≥ SEVERE, user toggle off | No backdrop; tuned translucent fill `rgba(20,23,28,0.90)` + border. |
 *
 * When a blur tier is selected but no backdrop snapshot is available (e.g. MapLibre on a `SurfaceView`, which
 * cannot be captured by a Compose graphics layer, unless :core:map pushes `MapLibreMap.snapshot` bitmaps into
 * [GlassBackdropState.update]) panels use an intermediate fill (0.86 alpha) so text keeps its contrast.
 */
enum class GlassTier { BLUR, CACHED_BLUR, TRANSLUCENT }

/** Pure tier selection (unit-tested). */
fun resolveGlassTier(
    sdkInt: Int,
    policy: PerformancePolicy,
    userBlurEnabled: Boolean,
    liteMode: Boolean,
): GlassTier = when {
    liteMode || !userBlurEnabled || !policy.blurEnabled || policy.tier == PerformanceTier.LITE -> GlassTier.TRANSLUCENT
    sdkInt >= 31 && policy.tier == PerformanceTier.FULL -> GlassTier.BLUR
    else -> GlassTier.CACHED_BLUR
}

/**
 * Resolved glass appearance for the current tier/colors.
 *
 * @property fill tint used when a backdrop is drawn (spec 0.74 alpha).
 * @property fillNoBackdrop tint when no backdrop snapshot exists (tuned higher alpha).
 * @property downsample backdrop downsampling factor for this tier.
 * @property refreshIntervalMs minimum time between backdrop snapshots.
 */
@Immutable
data class GlassStyle(
    val tier: GlassTier,
    val fill: Color,
    val fillNoBackdrop: Color,
    val border: Color,
    val borderWidth: Dp,
    val shadowElevation: Dp,
    val shadowColor: Color,
    val blurRadius: Dp,
    val downsample: Int,
    val refreshIntervalMs: Long,
)

fun glassStyleFor(tier: GlassTier, colors: DriveColors, dimens: DriveDimens): GlassStyle = when (tier) {
    GlassTier.BLUR -> GlassStyle(
        tier, colors.glassFill, colors.glassFill.copy(alpha = 0.86f), colors.glassBorder, dimens.glassBorder,
        dimens.glassElevation, colors.glassShadow, blurRadius = 24.dp, downsample = 4, refreshIntervalMs = 100L,
    )
    GlassTier.CACHED_BLUR -> GlassStyle(
        tier, colors.glassFill, colors.glassFill.copy(alpha = 0.86f), colors.glassBorder, dimens.glassBorder,
        dimens.glassElevation, colors.glassShadow, blurRadius = 24.dp, downsample = 8, refreshIntervalMs = 500L,
    )
    GlassTier.TRANSLUCENT -> GlassStyle(
        tier, colors.glassFillLite, colors.glassFillLite, colors.glassBorder, dimens.glassBorder,
        dimens.glassElevation / 2, colors.glassShadow, blurRadius = 0.dp, downsample = 1, refreshIntervalMs = Long.MAX_VALUE,
    )
}

val LocalGlassStyle = staticCompositionLocalOf<GlassStyle> {
    glassStyleFor(GlassTier.TRANSLUCENT, com.driveos.core.designsystem.theme.nightColors(), com.driveos.core.designsystem.theme.driveDimens())
}

/**
 * Cached, downsampled (and already blurred) snapshot of whatever is behind the glass panels (the map).
 * Produced by [glassBackdropSource] or pushed by the map module via [update]; consumed by [glassSurface].
 */
@Stable
class GlassBackdropState {
    /** Downsampled, blurred backdrop or null when unavailable. */
    var snapshot: ImageBitmap? by mutableStateOf(null)
        private set

    /** Bounds (root coordinates, px) the snapshot covers. */
    var boundsInRoot: Rect by mutableStateOf(Rect.Zero)
        private set

    internal var contentDirty = true

    /**
     * Pushes a new backdrop. [bitmap] may be full or reduced resolution; it is scaled to cover [bounds].
     * Callers should already have downsampled it; it is blurred here with [StackBlur] when [blurRadiusPx] > 0.
     */
    fun update(bitmap: ImageBitmap, bounds: Rect) {
        snapshot = bitmap
        boundsInRoot = bounds
    }

    fun clear() {
        snapshot = null
    }
}

val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdropState?> { null }

/**
 * Captures the content of the modified composable (the map canvas) into a downsampled, blurred cache at most
 * every [GlassStyle.refreshIntervalMs] and only after the content actually redrew. No-op for TRANSLUCENT.
 * Works for Compose-drawn content (Lite Canvas renderer, TextureView-backed maps); see [GlassTier] for SurfaceView.
 */
fun Modifier.glassBackdropSource(state: GlassBackdropState, style: GlassStyle): Modifier = composed {
    if (style.tier == GlassTier.TRANSLUCENT) {
        LaunchedEffect(Unit) { state.clear() }
        return@composed this
    }
    val layer = rememberGraphicsLayer()
    var bounds by remember { mutableStateOf(Rect.Zero) }
    LaunchedEffect(layer, style.refreshIntervalMs, style.downsample) {
        while (true) {
            delay(style.refreshIntervalMs)
            if (!state.contentDirty || layer.size == IntSize.Zero) continue
            state.contentDirty = false
            val captured = runCatching { layer.toImageBitmap() }.getOrNull() ?: continue
            val processed = withContext(Dispatchers.Default) {
                downsampleAndBlur(captured.asAndroidBitmap(), style.downsample, radius = 3)
            }
            state.update(processed.asImageBitmap(), bounds)
        }
    }
    this
        .onGloballyPositioned { bounds = it.boundsInRoot() }
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            state.contentDirty = true
            drawLayer(layer)
        }
}

internal fun downsampleAndBlur(source: Bitmap, factor: Int, radius: Int): Bitmap {
    val sw = (source.width / factor).coerceAtLeast(1)
    val sh = (source.height / factor).coerceAtLeast(1)
    val soft = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
    val small = Bitmap.createScaledBitmap(soft, sw, sh, true).let {
        if (it.isMutable && it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, true)
    }
    val pixels = IntArray(sw * sh)
    small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
    StackBlur.blur(pixels, sw, sh, radius)
    small.setPixels(pixels, 0, sw, 0, 0, sw, sh)
    return small
}

private fun DrawScope.drawBackdropRegion(backdrop: GlassBackdropState, originInRoot: Offset) {
    val img = backdrop.snapshot ?: return
    val b = backdrop.boundsInRoot
    if (b.width <= 0f || b.height <= 0f) return
    val sx = img.width / b.width
    val sy = img.height / b.height
    val left = ((originInRoot.x - b.left) * sx)
    val top = ((originInRoot.y - b.top) * sy)
    val srcW = (size.width * sx).roundToInt().coerceAtLeast(1)
    val srcH = (size.height * sy).roundToInt().coerceAtLeast(1)
    val srcX = left.roundToInt().coerceIn(0, (img.width - 1).coerceAtLeast(0))
    val srcY = top.roundToInt().coerceIn(0, (img.height - 1).coerceAtLeast(0))
    val w = srcW.coerceAtMost(img.width - srcX)
    val h = srcH.coerceAtMost(img.height - srcY)
    if (w <= 0 || h <= 0) return
    drawImage(
        image = img,
        srcOffset = IntOffset(srcX, srcY),
        srcSize = IntSize(w, h),
        dstOffset = IntOffset.Zero,
        dstSize = IntSize((w / sx).roundToInt(), (h / sy).roundToInt()),
        filterQuality = FilterQuality.Low,
    )
}

/**
 * Applies the DriveOS frosted-glass surface: soft shadow, clip to [shape], cached blurred backdrop (tier
 * permitting), tint and the 1dp hairline border. See [GlassTier] for the tier strategy.
 */
fun Modifier.glassSurface(
    shape: Shape,
    style: GlassStyle? = null,
    elevated: Boolean = true,
): Modifier = glassSurfaceInternal(shape, style, elevated, drawBackdrop = true)

private fun Modifier.glassSurfaceInternal(
    shape: Shape,
    style: GlassStyle?,
    elevated: Boolean,
    drawBackdrop: Boolean,
): Modifier = composed {
    val s = style ?: LocalGlassStyle.current
    val backdrop = LocalGlassBackdrop.current
    val useBackdrop = drawBackdrop && s.tier != GlassTier.TRANSLUCENT && backdrop != null
    val backdropBehind = !drawBackdrop && backdrop?.snapshot != null
    var origin by remember { mutableStateOf(Offset.Zero) }
    this
        .then(
            if (elevated && s.shadowElevation > 0.dp) {
                Modifier.shadow(s.shadowElevation, shape, clip = false, ambientColor = s.shadowColor, spotColor = s.shadowColor)
            } else {
                Modifier
            },
        )
        .then(if (useBackdrop) Modifier.onGloballyPositioned { origin = it.positionInRoot() } else Modifier)
        .clip(shape)
        .drawBehind {
            val hasImage = useBackdrop && backdrop?.snapshot != null
            if (hasImage) drawBackdropRegion(backdrop!!, origin)
            drawRect(if (hasImage || backdropBehind) s.fill else s.fillNoBackdrop)
            val sheenAlpha = if (s.border.red > 0.5f) 0.06f else 0.22f
            drawRect(
                brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = sheenAlpha),
                        Color.Transparent,
                    ),
                    startY = 0f,
                    endY = size.height * 0.45f,
                ),
            )
        }
        .border(
            width = s.borderWidth,
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(
                    s.border.copy(alpha = (s.border.alpha * 2.2f).coerceAtMost(0.48f)),
                    s.border,
                    s.border.copy(alpha = (s.border.alpha * 0.55f).coerceAtLeast(0.03f)),
                ),
            ),
            shape = shape,
        )
}

/**
 * Floating glass panel container. On the [GlassTier.BLUR] tier an extra panel-sized `RenderEffect` blur layer
 * smooths the upscaled cached backdrop (GPU cost bounded by the panel area, re-rendered only when the cached
 * snapshot changes).
 */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = LocalDriveDimens.current.panelShape,
    style: GlassStyle = LocalGlassStyle.current,
    content: @Composable BoxScope.() -> Unit,
) {
    val backdrop = LocalGlassBackdrop.current
    if (style.tier == GlassTier.BLUR && backdrop?.snapshot != null) {
        Box(
            modifier.shadow(style.shadowElevation, shape, clip = false, ambientColor = style.shadowColor, spotColor = style.shadowColor),
        ) {
            var origin by remember { mutableStateOf(Offset.Zero) }
            Spacer(
                Modifier
                    .matchParentSize()
                    .onGloballyPositioned { origin = it.positionInRoot() }
                    .graphicsLayer {
                        val r = style.blurRadius.toPx() / 2f
                        renderEffect = BlurEffect(r, r, TileMode.Clamp)
                        this.shape = shape
                        clip = true
                    }
                    .drawBehind { drawBackdropRegion(backdrop, origin) },
            )
            Box(Modifier.matchParentSize().glassSurfaceInternal(shape, style, elevated = false, drawBackdrop = false))
            content()
        }
    } else {
        Box(modifier.glassSurface(shape, style), content = content)
    }
}
