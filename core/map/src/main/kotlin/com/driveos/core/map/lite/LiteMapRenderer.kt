package com.driveos.core.map.lite

import android.graphics.Paint as AndroidPaint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.driveos.core.map.DriveMapState
import com.driveos.core.map.MapCameraAction
import com.driveos.core.map.MapCameraMode
import com.driveos.core.map.MapDimens
import com.driveos.core.map.MapPalette
import com.driveos.core.map.geo.AngleMath
import com.driveos.core.map.geo.TileId
import com.driveos.core.map.geo.WebMercator
import com.driveos.core.map.gl.MapDrivingMotionController
import com.driveos.core.map.tiles.LocalMapTileSource
import com.driveos.core.map.tiles.OpenFreeMapTileSource
import com.driveos.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Low-overhead interactive Compose Canvas map renderer (ADR-009):
 * - Renders OpenMapTiles MVT vector tiles (water, parks, buildings, cased minor/mid/major roads, plus crisp
 *   haloed city/district/water/street/POI labels) from [LocalMapTileSource] or [OpenFreeMapTileSource.shared].
 * - Draws a 3-layer glowing route ribbon (soft halo + `#0F2A66` casing + accent core), destination teardrop pin,
 *   dropped pin, and smoothly heading-interpolated vehicle chevron puck.
 * - Supports pan, pinch-zoom, long-press pin drops, and [MapCameraMode] / [MapCameraAction] commands.
 */
@Composable
internal fun LiteMapRenderer(
    state: DriveMapState,
    modifier: Modifier = Modifier,
    onMapReady: () -> Unit = {},
    onUserGesture: () -> Unit = {},
    onMapLongClick: (GeoPoint) -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val palette = MapPalette.of(state.isNight, state.mapStyle)
    val accentColor = Color(state.accentArgb)
    val tileSource = LocalMapTileSource.current ?: remember(context) { OpenFreeMapTileSource.shared(context) }
    val latestOnUserGesture by rememberUpdatedState(onUserGesture)
    val latestOnMapLongClick by rememberUpdatedState(onMapLongClick)

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var tileRevision by remember { mutableIntStateOf(0) }
    var readyNotified by remember { mutableStateOf(false) }

    // Free-pan state (used when user drags/zooms the Lite map).
    var freeCenterX by remember { mutableDoubleStateOf(Double.NaN) }
    var freeCenterY by remember { mutableDoubleStateOf(Double.NaN) }
    var freeZoom by remember { mutableDoubleStateOf(MapDimens.FOLLOW_ZOOM) }
    var zoomOffset by remember { mutableDoubleStateOf(0.0) }
    var lastHandledCommandId by remember { mutableLongStateOf(-1L) }

    val rawVehicleLoc = state.snappedLocation ?: state.vehicle?.location
    val rawHeading = state.snappedBearingDeg ?: state.vehicle?.headingDeg
    val drivingSpeedKph = state.drivingSpeedKph ?: state.vehicle?.speedKph ?: 0f

    val motionController = remember { MapDrivingMotionController() }
    val motionWakeChannel = remember { Channel<Unit>(Channel.CONFLATED) }
    var smoothLoc by remember { mutableStateOf(rawVehicleLoc) }
    var smoothHeadingState by remember { mutableFloatStateOf(AngleMath.normalize(rawHeading ?: 0f)) }

    SideEffect {
        val woke = motionController.updateInputs(
            location = rawVehicleLoc,
            headingDeg = rawHeading,
            speedKph = drivingSpeedKph,
            distanceToNextManeuverMeters = state.distanceToNextManeuverMeters,
            hasRoute = state.route != null,
            cameraMode = state.cameraMode,
            anchorXFraction = state.anchorXFraction,
            anchorYFraction = state.anchorYFraction,
            nowNanos = System.nanoTime(),
            cameraViewPreset = state.cameraViewPreset,
            routeGeometry = state.route?.geometry,
            routeTraveledMeters = state.routeTraveledMeters,
            isOffRoute = state.isOffRoute,
        )
        if (woke) {
            motionWakeChannel.trySend(Unit)
        }
    }

    LaunchedEffect(motionController) {
        while (isActive) {
            motionWakeChannel.receive()
            var lastFrameNanos = 0L
            var keepRunning = true
            while (isActive && keepRunning) {
                keepRunning = withFrameNanos { frameTimeNanos ->
                    val dtSec = if (lastFrameNanos == 0L) {
                        0.0
                    } else {
                        ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).coerceIn(0.0, 0.05)
                    }
                    lastFrameNanos = frameTimeNanos
                    val frame = motionController.step(dtSec)
                    if (frame.updatePuck) {
                        smoothLoc = if (frame.hasPuck) GeoPoint(frame.puckLat, frame.puckLon) else null
                        smoothHeadingState = frame.puckHeadingDeg
                    }
                    val extraWake = motionWakeChannel.tryReceive().isSuccess
                    frame.needsMoreFrames || extraWake
                }
            }
        }
    }

    val smoothHeading = smoothHeadingState
    val activeVehicleLoc = if (rawVehicleLoc == null) null else (smoothLoc ?: rawVehicleLoc)
    val effectiveLocation = activeVehicleLoc
        ?: if (state.route == null) GeoPoint(41.0151, 28.9795) else null

    // Handle one-shot zoom/recenter/focus commands.
    LaunchedEffect(state.cameraCommand) {
        val cmd = state.cameraCommand ?: return@LaunchedEffect
        if (cmd.id == lastHandledCommandId) return@LaunchedEffect
        lastHandledCommandId = cmd.id
        when (val action = cmd.action) {
            MapCameraAction.ZoomIn -> {
                if (state.cameraMode == MapCameraMode.FREE && !freeCenterX.isNaN()) {
                    freeZoom = (freeZoom + 0.9).coerceIn(2.5, 17.5)
                } else {
                    zoomOffset = (zoomOffset + 0.9).coerceIn(-6.0, 2.0)
                }
            }
            MapCameraAction.ZoomOut -> {
                if (state.cameraMode == MapCameraMode.FREE && !freeCenterX.isNaN()) {
                    freeZoom = (freeZoom - 0.9).coerceIn(2.5, 17.5)
                } else {
                    zoomOffset = (zoomOffset - 0.9).coerceIn(-6.0, 2.0)
                }
            }
            MapCameraAction.Recenter -> {
                zoomOffset = 0.0
                freeCenterX = Double.NaN
                freeCenterY = Double.NaN
            }
            is MapCameraAction.FocusPoint -> {
                freeCenterX = WebMercator.x(action.point.lon)
                freeCenterY = WebMercator.y(action.point.lat)
                freeZoom = action.zoom.coerceIn(2.5, 17.5)
            }
        }
    }

    // Reset free offsets whenever returning to a tracked mode.
    LaunchedEffect(state.cameraMode) {
        if (state.cameraMode != MapCameraMode.FREE) {
            freeCenterX = Double.NaN
            freeCenterY = Double.NaN
            if (state.cameraMode == MapCameraMode.OVERVIEW) zoomOffset = 0.0
        }
    }

    val followActive = (state.cameraMode == MapCameraMode.FOLLOW_3D || state.cameraMode == MapCameraMode.FOLLOW_2D) &&
        activeVehicleLoc != null
    val effectiveBearing = if (state.cameraMode == MapCameraMode.FOLLOW_3D) smoothHeading else 0f

    val camera = remember(
        viewportSize,
        density,
        effectiveLocation,
        effectiveBearing,
        state.route?.geometry,
        state.cameraMode,
        followActive,
        state.anchorXFraction,
        state.anchorYFraction,
        freeCenterX,
        freeCenterY,
        freeZoom,
        zoomOffset,
    ) {
        val w = viewportSize.width.toFloat()
        val h = viewportSize.height.toFloat()
        if (w <= 0f || h <= 0f) {
            null
        } else if (state.cameraMode == MapCameraMode.FREE && !freeCenterX.isNaN() && !freeCenterY.isNaN()) {
            LiteCamera(
                centerX = freeCenterX,
                centerY = freeCenterY,
                zoom = freeZoom,
                bearingDeg = 0f,
                anchorX = w / 2f,
                anchorY = h / 2f,
                tileSizePx = WebMercator.TILE_SIZE * density.toDouble(),
            )
        } else {
            val base = LiteCamera.compute(
                viewW = w,
                viewH = h,
                density = density,
                vehicle = effectiveLocation,
                headingDeg = effectiveBearing,
                route = state.route?.geometry,
                follow = followActive,
                anchorXFraction = state.anchorXFraction,
                anchorYFraction = state.anchorYFraction,
            )
            base?.copy(zoom = (base.zoom + zoomOffset).coerceIn(2.5, 17.5))
        }
    }

    val latestCamera by rememberUpdatedState(camera)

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
            .onSizeChanged { viewportSize = it }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val cam = latestCamera ?: return@detectTransformGestures
                    if (pan == Offset.Zero && zoom == 1f) return@detectTransformGestures
                    if (freeCenterX.isNaN() || freeCenterY.isNaN()) {
                        freeCenterX = cam.centerX
                        freeCenterY = cam.centerY
                        freeZoom = cam.zoom
                    }
                    val ws = cam.worldSizePx
                    val rad = cam.bearingDeg * PI / 180.0
                    val dxWorld = (pan.x * cos(rad) - pan.y * sin(rad)) / ws
                    val dyWorld = (pan.x * sin(rad) + pan.y * cos(rad)) / ws
                    freeCenterX = (freeCenterX - dxWorld).coerceIn(0.0, 1.0)
                    freeCenterY = (freeCenterY - dyWorld).coerceIn(0.0, 1.0)
                    if (zoom != 1f) {
                        freeZoom = (freeZoom + log2(zoom.toDouble())).coerceIn(2.5, 17.5)
                    }
                    latestOnUserGesture()
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onLongPress = { offset ->
                        val cam = latestCamera ?: return@detectTapGestures
                        val geo = unproject(cam, offset.x, offset.y)
                        latestOnMapLongClick(geo)
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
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

            drawTileLabels(
                camera = cam,
                tiles = visibleTiles,
                sourceId = tileSource.id,
                palette = palette,
                accentColor = accentColor,
                density = density,
            )

            // Alternative routes underneath primary route
            state.alternativeRoutes.forEach { alt ->
                if (alt.geometry.size >= 2) {
                    drawAlternativeRoute(camera = cam, points = alt.geometry, density = density)
                }
            }

            state.route?.geometry?.takeIf { it.size >= 2 }?.let { fullPoints ->
                val remainingPts = state.remainingRouteGeometry?.takeIf { it.size >= 2 }
                if (remainingPts != null) {
                    drawTraveledRoute(camera = cam, points = fullPoints, accentColor = accentColor, density = density)
                }
                drawRoute(
                    camera = cam,
                    points = remainingPts ?: fullPoints,
                    casingColor = palette.routeCasing,
                    accentColor = accentColor,
                    density = density,
                )
                state.nextManeuverLocation?.let { turnLoc ->
                    val (tx, ty) = cam.project(turnLoc.lat, turnLoc.lon)
                    drawTurnNode(Offset(tx, ty), palette.routeCasing, accentColor, density)
                }
                val dest = fullPoints.last()
                val (dx, dy) = cam.project(dest.lat, dest.lon)
                drawMapPin(Offset(dx, dy), accentColor, density)
            }

            state.droppedPin?.let { pin ->
                val (px, py) = cam.project(pin.lat, pin.lon)
                drawMapPin(Offset(px, py), Color(0xFFFF6B4A), density)
            }

            activeVehicleLoc?.let { loc ->
                val (vx, vy) = cam.project(loc.lat, loc.lon)
                val chevronAngle = if (state.cameraMode == MapCameraMode.FOLLOW_3D) 0f else smoothHeading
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

        BasicText(
            text = MapDimens.ATTRIBUTION,
            style = TextStyle(
                color = palette.label.copy(alpha = 0.72f),
                fontSize = 10.sp,
            ),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private fun unproject(camera: LiteCamera, sx: Float, sy: Float): GeoPoint {
    val rx = (sx - camera.anchorX).toDouble()
    val ry = (sy - camera.anchorY).toDouble()
    val r = camera.bearingDeg * PI / 180.0
    val dx = rx * cos(r) - ry * sin(r)
    val dy = rx * sin(r) + ry * cos(r)
    val ws = camera.worldSizePx
    val mx = (camera.centerX + dx / ws).coerceIn(0.0, 1.0)
    val my = (camera.centerY + dy / ws).coerceIn(0.0, 1.0)
    val lon = mx * 360.0 - 180.0
    val n = PI - 2.0 * PI * my
    val lat = kotlin.math.atan(kotlin.math.sinh(n)) * 180.0 / PI
    return GeoPoint(lat, lon)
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
    val minorStrokeWidth = 2.4f * density
    val midCasingWidth = 6.2f * density
    val midStrokeWidth = 4.2f * density
    val majorCasingWidth = 9.0f * density
    val majorStrokeWidth = 6.4f * density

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
                geom[LiteLayer.PARK]?.let { drawPath(it, color = palette.park, style = Fill) }
                geom[LiteLayer.WATER]?.let { drawPath(it, color = palette.water, style = Fill) }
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
                        color = palette.roadCasing,
                        style = Stroke(width = midCasingWidth / scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    drawPath(
                        it,
                        color = palette.midRoad,
                        style = Stroke(width = midStrokeWidth / scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
                geom[LiteLayer.ROAD_MAJOR]?.let {
                    drawPath(
                        it,
                        color = palette.roadCasing,
                        style = Stroke(width = majorCasingWidth / scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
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

private data class ProjectedLabel(
    val label: TileLabel,
    val sx: Float,
    val sy: Float,
)

private data class LabelStyle(
    val textSizePx: Float,
    val typeface: Typeface,
    val colorArgb: Int,
    val haloWidth: Float,
)

private fun DrawScope.drawTileLabels(
    camera: LiteCamera,
    tiles: List<TileId>,
    sourceId: String,
    palette: MapPalette,
    accentColor: Color,
    density: Float,
) {
    if (tiles.isEmpty()) return
    val tz = tiles.first().z
    val n = 1 shl tz
    val tilePx = (camera.tileSizePx * 2.0.pow(camera.zoom - tz)).toFloat()
    val ws = camera.worldSizePx
    val rad = -camera.bearingDeg * PI / 180.0
    val cosR = cos(rad).toFloat()
    val sinR = sin(rad).toFloat()
    val padEdge = 28f * density
    val maxW = size.width - padEdge
    val maxH = size.height - padEdge

    val candidates = ArrayList<ProjectedLabel>(96)
    for (tile in tiles) {
        val geom = TileGeometryCache.shared.get(TileGeometryCache.key(sourceId, tile.z, tile.x, tile.y))
            ?: continue
        if (geom.labels.isEmpty()) continue
        val originX = ((tile.x.toDouble() / n - camera.centerX) * ws).toFloat()
        val originY = ((tile.y.toDouble() / n - camera.centerY) * ws).toFloat()
        val scale = tilePx / geom.extent.toFloat()
        if (scale <= 0f) continue

        for (lbl in geom.labels) {
            val dx = originX + lbl.x * scale
            val dy = originY + lbl.y * scale
            val sx = camera.anchorX + dx * cosR - dy * sinR
            val sy = camera.anchorY + dx * sinR + dy * cosR
            if (sx < padEdge || sx > maxW || sy < padEdge || sy > maxH) continue
            candidates += ProjectedLabel(lbl, sx, sy)
        }
    }
    if (candidates.isEmpty()) return

    candidates.sortWith(compareBy<ProjectedLabel> { it.label.kind.priority }.thenBy { it.label.rank })

    val haloPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeJoin = AndroidPaint.Join.ROUND
        textAlign = AndroidPaint.Align.CENTER
        color = palette.labelHalo.toArgb()
    }
    val fillPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
        textAlign = AndroidPaint.Align.CENTER
    }
    val dotPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
        color = accentColor.toArgb()
    }
    val dotRimPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeWidth = 1.4f * density
        color = palette.labelHalo.toArgb()
    }

    val placed = ArrayList<RectF>(32)
    val seenText = HashSet<String>(32)
    val canvas = drawContext.canvas.nativeCanvas
    val boxPadX = 10f * density
    val boxPadY = 6f * density

    for (item in candidates) {
        if (placed.size >= 28) break
        val text = item.label.text
        if (!seenText.add(text)) continue

        val (textSizePx, typeface, colorArgb, haloWidth) = when (item.label.kind) {
            TileLabelKind.CITY -> LabelStyle(15.5f * density, Typeface.DEFAULT_BOLD, palette.labelMajor.toArgb(), 4.2f * density)
            TileLabelKind.DISTRICT -> LabelStyle(13.0f * density, Typeface.DEFAULT_BOLD, palette.labelMajor.copy(alpha = 0.92f).toArgb(), 3.6f * density)
            TileLabelKind.WATER -> LabelStyle(12.0f * density, Typeface.create(Typeface.DEFAULT, Typeface.ITALIC), palette.labelWater.toArgb(), 3.0f * density)
            TileLabelKind.ROAD -> LabelStyle(11.0f * density, Typeface.DEFAULT, palette.label.toArgb(), 3.0f * density)
            TileLabelKind.POI -> LabelStyle(10.5f * density, Typeface.DEFAULT, palette.label.copy(alpha = 0.92f).toArgb(), 2.8f * density)
        }

        fillPaint.textSize = textSizePx
        fillPaint.typeface = typeface
        fillPaint.color = colorArgb
        haloPaint.textSize = textSizePx
        haloPaint.typeface = typeface
        haloPaint.strokeWidth = haloWidth

        val halfW = fillPaint.measureText(text) * 0.5f + boxPadX
        val halfH = textSizePx * 0.65f + boxPadY
        val rect = RectF(item.sx - halfW, item.sy - halfH, item.sx + halfW, item.sy + halfH)

        var collides = false
        for (existing in placed) {
            if (RectF.intersects(existing, rect)) {
                collides = true
                break
            }
        }
        if (collides) continue
        placed += rect

        val textY = if (item.label.kind == TileLabelKind.POI) {
            val dotR = 3.2f * density
            canvas.drawCircle(item.sx, item.sy - textSizePx * 0.65f, dotR, dotPaint)
            canvas.drawCircle(item.sx, item.sy - textSizePx * 0.65f, dotR, dotRimPaint)
            item.sy + textSizePx * 0.35f
        } else {
            item.sy + textSizePx * 0.35f
        }
        canvas.drawText(text, item.sx, textY, haloPaint)
        canvas.drawText(text, item.sx, textY, fillPaint)
    }
}

private fun DrawScope.drawAlternativeRoute(
    camera: LiteCamera,
    points: List<GeoPoint>,
    density: Float,
) {
    val path = Path()
    points.forEachIndexed { idx, p ->
        val (sx, sy) = camera.project(p.lat, p.lon)
        if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
    }
    drawPath(
        path = path,
        color = Color(0xAA33445E),
        style = Stroke(
            width = (MapDimens.ROUTE_CASING_DP - 1.5f) * density,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
    drawPath(
        path = path,
        color = Color(0xBF7B95B8),
        style = Stroke(
            width = (MapDimens.ROUTE_LINE_DP - 1.5f) * density,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}

private fun DrawScope.drawTraveledRoute(
    camera: LiteCamera,
    points: List<GeoPoint>,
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
        color = accentColor.copy(alpha = 0.24f),
        style = Stroke(
            width = MapDimens.ROUTE_LINE_DP * density,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}

private fun DrawScope.drawTurnNode(
    center: Offset,
    casingColor: Color,
    accentColor: Color,
    density: Float,
) {
    drawCircle(color = accentColor.copy(alpha = 0.30f), radius = 14f * density, center = center)
    drawCircle(color = casingColor, radius = 8.5f * density, center = center)
    drawCircle(color = Color.White, radius = 6.2f * density, center = center)
    drawCircle(color = accentColor, radius = 3.2f * density, center = center)
}

private fun DrawScope.drawRoute(
    camera: LiteCamera,
    points: List<GeoPoint>,
    casingColor: Color,
    accentColor: Color,
    density: Float,
) {
    val path = Path()
    points.forEachIndexed { idx, p ->
        val (sx, sy) = camera.project(p.lat, p.lon)
        if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
    }
    // Outer soft accent glow
    drawPath(
        path = path,
        color = accentColor.copy(alpha = 0.22f),
        style = Stroke(
            width = (MapDimens.ROUTE_CASING_DP + 7f) * density,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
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

private fun DrawScope.drawMapPin(tip: Offset, pinColor: Color, density: Float) {
    val r = 10f * density
    val cy = tip.y - r * 2.15f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(pinColor.copy(alpha = 0.35f), Color.Transparent),
            center = Offset(tip.x, cy),
            radius = r * 2.2f,
        ),
        radius = r * 2.2f,
        center = Offset(tip.x, cy),
    )
    val pinPath = Path().apply {
        moveTo(tip.x - r * 0.78f, cy + r * 0.55f)
        lineTo(tip.x, tip.y)
        lineTo(tip.x + r * 0.78f, cy + r * 0.55f)
        close()
    }
    drawPath(pinPath, color = pinColor, style = Fill)
    drawCircle(color = Color.White, radius = r + 2f * density, center = Offset(tip.x, cy))
    drawCircle(color = pinColor, radius = r, center = Offset(tip.x, cy))
    drawCircle(color = Color.White, radius = r * 0.36f, center = Offset(tip.x, cy))
}

private fun DrawScope.drawVehicleChevron(
    center: Offset,
    rotationDeg: Float,
    accentColor: Color,
    chevronColor: Color,
    outlineColor: Color,
    density: Float,
) {
    val haloRadius = 32f * density
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(accentColor.copy(alpha = 0.45f), accentColor.copy(alpha = 0.14f), Color.Transparent),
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
