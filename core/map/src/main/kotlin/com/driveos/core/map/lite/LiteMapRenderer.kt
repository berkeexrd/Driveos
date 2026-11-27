package com.driveos.core.map.lite

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.driveos.core.map.DriveMapState
import com.driveos.core.map.MapDimens
import com.driveos.core.map.MapPalette
import com.driveos.core.map.geo.AngleMath
import com.driveos.core.map.geo.TileId
import com.driveos.core.map.tiles.LocalMapTileSource
import com.driveos.core.map.tiles.OpenFreeMapTileSource
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Low-overhead Compose Canvas map renderer (ADR-009):
 * - Renders OpenMapTiles MVT vector tiles (water, parks, buildings, minor/mid/major roads) from
 *   [LocalMapTileSource] (fixture injection for tests/offline) or [OpenFreeMapTileSource.shared].
 * - Draws route casing (`#0F2A66`, 13 dp) + accent stroke (9 dp, round caps/joins) and a smoothly
 *   heading-interpolated vehicle chevron with soft radial accent halo.
 * - Keeps OSM attribution visible at all times.
 */
@Composable
internal fun LiteMapRenderer(
    state: DriveMapState,
    modifier: Modifier = Modifier,
    onMapReady: () -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val palette = MapPalette.of(state.isNight)
    val accentColor = Color(state.accentArgb)
    val tileSource = LocalMapTileSource.current ?: remember(context) { OpenFreeMapTileSource.shared(context) }

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var tileRevision by remember { mutableIntStateOf(0) }
    var readyNotified by remember { mutableStateOf(false) }

    // Smooth shortest-arc heading interpolation so the chevron / map bearing never jumps across 0°/360°.
    val headingAnim = remember { Animatable(state.vehicle?.headingDeg ?: 0f) }
    val targetHeading = state.vehicle?.headingDeg
    LaunchedEffect(targetHeading) {
        if (targetHeading != null) {
            val unwrapped = AngleMath.unwrappedTarget(headingAnim.value, targetHeading)
            headingAnim.animateTo(
                targetValue = unwrapped,
                animationSpec = tween(durationMillis = MapDimens.HEADING_ANIMATION_MS, easing = FastOutSlowInEasing),
            )
        }
    }

    val smoothHeading = AngleMath.normalize(headingAnim.value)
    val effectiveLocation = state.vehicle?.location
        ?: if (state.route == null) com.driveos.core.model.GeoPoint(41.0151, 28.9795) else null
    val camera = remember(
        viewportSize,
        density,
        effectiveLocation,
        smoothHeading,
        state.route?.geometry,
        state.followVehicle,
        state.anchorXFraction,
        state.anchorYFraction,
    ) {
        LiteCamera.compute(
            viewW = viewportSize.width.toFloat(),
            viewH = viewportSize.height.toFloat(),
            density = density,
            vehicle = effectiveLocation,
            headingDeg = smoothHeading,
            route = state.route?.geometry,
            follow = state.followVehicle && state.vehicle?.location != null,
            anchorXFraction = state.anchorXFraction,
            anchorYFraction = state.anchorYFraction,
        )
    }

    val visibleTiles: List<TileId> = remember(camera, viewportSize, tileSource.maxZoom) {
        if (camera == null) {
            emptyList()
        } else {
            camera.visibleTiles(viewportSize.width.toFloat(), viewportSize.height.toFloat(), tileSource.maxZoom)
        }
    }

    LaunchedEffect(tileSource.id, visibleTiles) {
        if (visibleTiles.isEmpty()) return@LaunchedEffect
        val missing = visibleTiles.filter { t ->
            !TileGeometryCache.shared.contains(TileGeometryCache.key(tileSource.id, t.z, t.x, t.y))
        }
        if (missing.isEmpty()) return@LaunchedEffect
        var decodedAny = false
        coroutineScope {
            missing.map { t ->
                async(Dispatchers.Default) {
                    val bytes = tileSource.loadTile(t.z, t.x, t.y) ?: return@async false
                    val geom = withContext(Dispatchers.Default) { TileGeometryBuilder.build(bytes) }
                    TileGeometryCache.shared.put(TileGeometryCache.key(tileSource.id, t.z, t.x, t.y), geom)
                    true
                }
            }.awaitAll().forEach { if (it) decodedAny = true }
        }
        if (decodedAny) tileRevision++
    }

    LaunchedEffect(Unit) {
        if (!readyNotified) {
            readyNotified = true
            onMapReady()
        }
    }

    Box(
        modifier = modifier
            .background(palette.background)
            .onSizeChanged { viewportSize = it },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Read tileRevision so Canvas redraws as soon as tiles finish decoding.
            @Suppress("UNUSED_VARIABLE")
            val rev = tileRevision
            drawRect(color = palette.background)
            val cam = camera ?: return@Canvas

            drawVectorTiles(
                camera = cam,
                tiles = visibleTiles,
                sourceId = tileSource.id,
                palette = palette,
                density = density,
            )

            state.route?.geometry?.takeIf { it.size >= 2 }?.let { routePoints ->
                drawRoute(
                    camera = cam,
                    points = routePoints,
                    casingColor = palette.routeCasing,
                    accentColor = accentColor,
                    density = density,
                )
            }

            state.vehicle?.location?.let { loc ->
                val (vx, vy) = cam.project(loc.lat, loc.lon)
                val chevronAngle = if (state.followVehicle) 0f else smoothHeading
                drawVehicleChevron(
                    center = Offset(vx, vy),
                    rotationDeg = chevronAngle,
                    accentColor = accentColor,
                    chevronColor = palette.chevron,
                    outlineColor = palette.chevronOutline,
                    density = density,
                )
            }
        }

        // OSM / OpenFreeMap / OpenMapTiles attribution (always visible per ADR-009 & COMPLIANCE §3).
        BasicText(
            text = MapDimens.ATTRIBUTION,
            style = TextStyle(
                color = palette.label.copy(alpha = 0.78f),
                fontSize = 10.sp,
            ),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private fun DrawScope.drawVectorTiles(
    camera: LiteCamera,
    tiles: List<TileId>,
    sourceId: String,
    palette: MapPalette,
    density: Float,
) {
    if (tiles.isEmpty()) return
    val tz = tiles.first().z
    val n = 1 shl tz
    val tilePx = (camera.tileSizePx * 2.0.pow(camera.zoom - tz)).toFloat()
    val ws = camera.worldSizePx
    val minorStrokeWidth = (2.2f * density)
    val midStrokeWidth = (3.8f * density)
    val majorStrokeWidth = (6.0f * density)

    withTransform({
        translate(left = camera.anchorX, top = camera.anchorY)
        rotate(degrees = -camera.bearingDeg, pivot = Offset.Zero)
    }) {
        for (tile in tiles) {
            val geom = TileGeometryCache.shared.get(TileGeometryCache.key(sourceId, tile.z, tile.x, tile.y))
                ?: continue
            if (geom.featureCount == 0) continue

            val originX = ((tile.x.toDouble() / n - camera.centerX) * ws).toFloat()
            val originY = ((tile.y.toDouble() / n - camera.centerY) * ws).toFloat()
            val scale = tilePx / geom.extent.toFloat()
            if (scale <= 0f) continue

            withTransform({
                translate(left = originX, top = originY)
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
            }) {
                geom[LiteLayer.WATER]?.let { drawPath(it, color = palette.water, style = Fill) }
                geom[LiteLayer.PARK]?.let { drawPath(it, color = palette.park, style = Fill) }
                geom[LiteLayer.BUILDING]?.let { drawPath(it, color = palette.building, style = Fill) }
                geom[LiteLayer.ROAD_MINOR]?.let {
                    drawPath(
                        it,
                        color = palette.minorRoad,
                        style = Stroke(width = minorStrokeWidth / scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
                geom[LiteLayer.ROAD_MID]?.let {
                    drawPath(
                        it,
                        color = palette.majorRoad.copy(alpha = 0.85f),
                        style = Stroke(width = midStrokeWidth / scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
                geom[LiteLayer.ROAD_MAJOR]?.let {
                    drawPath(
                        it,
                        color = palette.majorRoad,
                        style = Stroke(width = majorStrokeWidth / scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawRoute(
    camera: LiteCamera,
    points: List<com.driveos.core.model.GeoPoint>,
    casingColor: Color,
    accentColor: Color,
    density: Float,
) {
    val path = Path()
    points.forEachIndexed { idx, p ->
        val (sx, sy) = camera.project(p.lat, p.lon)
        if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
    }
    drawPath(
        path = path,
        color = casingColor,
        style = Stroke(
            width = MapDimens.ROUTE_CASING_DP * density,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
    drawPath(
        path = path,
        color = accentColor,
        style = Stroke(
            width = MapDimens.ROUTE_LINE_DP * density,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}

private fun DrawScope.drawVehicleChevron(
    center: Offset,
    rotationDeg: Float,
    accentColor: Color,
    chevronColor: Color,
    outlineColor: Color,
    density: Float,
) {
    val haloRadius = 30f * density
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(accentColor.copy(alpha = 0.42f), accentColor.copy(alpha = 0.14f), Color.Transparent),
            center = center,
            radius = haloRadius,
        ),
        radius = haloRadius,
        center = center,
    )

    val size = 14f * density
    val chevron = Path().apply {
        moveTo(center.x, center.y - size * 1.15f)
        lineTo(center.x + size * 0.88f, center.y + size * 0.85f)
        lineTo(center.x, center.y + size * 0.42f)
        lineTo(center.x - size * 0.88f, center.y + size * 0.85f)
        close()
    }
    rotate(degrees = rotationDeg, pivot = center) {
        drawPath(
            path = chevron,
            color = outlineColor,
            style = Stroke(width = 2.5f * density, join = StrokeJoin.Round),
        )
        drawPath(path = chevron, color = chevronColor, style = Fill)
    }
}
