package com.driveos.feature.carapp

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.util.Log
import android.view.Surface
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.NavigationState
import com.driveos.core.model.VehicleState
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Renders the DriveOS dark map canvas, real OpenMapTiles MVT vector layers (water, parks, buildings,
 * minor/major roads when [CarAppDependencies.mapVectorProvider] supplies geometry, with graceful
 * fallback to the subtle dark vector grid), active route polyline (`9dp` `#4C8DFF` over `#0F2A66` casing),
 * and directional vehicle chevron directly onto the Car App Library host [SurfaceContainer.surface].
 *
 * Uses the DriveOS dark automotive map palette and respects `visibleArea`/`stableArea`,
 * pan/zoom gestures, and [PerformanceMonitor.policy] frame-rate caps.
 */
class CarMapSurfaceRenderer(
    private val deps: CarAppDependencies,
    private val scope: CoroutineScope,
    private val accentColor: Int = DEFAULT_ACCENT_COLOR,
) : SurfaceCallback {

    @Volatile
    private var container: SurfaceContainer? = null

    @Volatile
    private var visibleArea: Rect? = null

    @Volatile
    private var stableArea: Rect? = null

    @Volatile
    private var panOffsetX: Float = 0f

    @Volatile
    private var panOffsetY: Float = 0f

    @Volatile
    private var zoomScale: Float = 1f

    @Volatile
    private var latestNav: NavigationState = deps.navigationRepository.state.value

    @Volatile
    private var latestVehicle: VehicleState = deps.vehicleRepository.vehicleState.value

    @Volatile
    internal var latestVectors: CarMapVectorLayer? = null
        private set

    @Volatile
    private var minFrameIntervalMs: Long = 16L

    private var lastDrawMs: Long = 0L
    private var observerJob: Job? = null
    private var vectorLoadJob: Job? = null
    private var lastVectorQueryKey: String? = null

    private val bgPaint = Paint().apply {
        color = COLOR_BG
        style = Paint.Style.FILL
    }
    private val waterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_WATER
        style = Paint.Style.FILL
    }
    private val parkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_PARK
        style = Paint.Style.FILL
    }
    private val buildingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_BUILDING
        style = Paint.Style.FILL
    }
    private val minorRoadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_MINOR_ROADS
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val majorRoadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_MAJOR_ROADS
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val routeCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_ROUTE_CASING
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val routeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        container = surfaceContainer
        startObserving()
        requestVectorsIfNeeded(surfaceContainer.width, surfaceContainer.height)
        renderNow(force = true)
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = Rect(visibleArea)
        renderNow(force = true)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        this.stableArea = Rect(stableArea)
        renderNow(force = true)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        observerJob?.cancel()
        observerJob = null
        vectorLoadJob?.cancel()
        vectorLoadJob = null
        if (container === surfaceContainer) {
            container = null
        }
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        panOffsetX = (panOffsetX - distanceX).coerceIn(-600f, 600f)
        panOffsetY = (panOffsetY - distanceY).coerceIn(-600f, 600f)
        renderNow(force = false)
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        panOffsetX = (panOffsetX + velocityX * 0.05f).coerceIn(-600f, 600f)
        panOffsetY = (panOffsetY + velocityY * 0.05f).coerceIn(-600f, 600f)
        renderNow(force = false)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (scaleFactor > 0f) {
            zoomScale = (zoomScale * scaleFactor).coerceIn(0.4f, 4.0f)
            renderNow(force = false)
        }
    }

    fun zoomIn() {
        zoomScale = (zoomScale * 1.25f).coerceIn(0.4f, 4.0f)
        renderNow(force = true)
    }

    fun zoomOut() {
        zoomScale = (zoomScale / 1.25f).coerceIn(0.4f, 4.0f)
        renderNow(force = true)
    }

    fun recenter() {
        panOffsetX = 0f
        panOffsetY = 0f
        zoomScale = 1f
        renderNow(force = true)
    }

    fun onConfigurationChanged() {
        container?.let { requestVectorsIfNeeded(it.width, it.height) }
        renderNow(force = true)
    }

    private fun startObserving() {
        if (observerJob?.isActive == true) return
        observerJob = scope.launch {
            combine(
                deps.navigationRepository.state,
                deps.vehicleRepository.vehicleState,
                deps.performanceMonitor.policy,
            ) { nav, vehicle, policy ->
                Triple(nav, vehicle, policy.mapMaxFps)
            }.collect { (nav, vehicle, maxFps) ->
                latestNav = nav
                latestVehicle = vehicle
                minFrameIntervalMs = (1_000L / maxFps.coerceIn(10, 120))
                container?.let { requestVectorsIfNeeded(it.width, it.height) }
                renderNow(force = false)
            }
        }
    }

    /** Triggers asynchronous vector tile loading from [CarAppDependencies.mapVectorProvider]. */
    internal fun requestVectorsIfNeeded(widthPx: Int, heightPx: Int) {
        val provider = deps.mapVectorProvider ?: return
        if (widthPx <= 0 || heightPx <= 0) return
        val center = resolveCenterPoint() ?: return
        val bearing = latestVehicle.headingDeg ?: 0f
        // Quantize to ~11 m / 2° so minor GPS jitter doesn't thrash tile projection.
        val key = "${(center.lat * 10_000).roundToInt()},${(center.lon * 10_000).roundToInt()},${widthPx}x${heightPx},${(bearing / 2f).roundToInt()}"
        if (key == lastVectorQueryKey) return
        lastVectorQueryKey = key

        vectorLoadJob?.cancel()
        vectorLoadJob = scope.launch {
            val loaded = runCatching {
                provider.loadViewportVectors(center, widthPx, heightPx, bearing)
            }.getOrNull()
            latestVectors = loaded?.takeUnless { it.isEmpty }
            renderNow(force = true)
        }
    }

    internal fun setVectorLayerForTest(layer: CarMapVectorLayer?) {
        latestVectors = layer?.takeUnless { it.isEmpty }
    }

    private fun resolveCenterPoint(): GeoPoint? =
        latestVehicle.location ?: (latestNav as? NavigationState.Active)?.route?.geometry?.firstOrNull()

    fun renderNow(force: Boolean = false) {
        val sc = container ?: return
        val surface = sc.surface ?: return
        if (!surface.isValid || sc.width <= 0 || sc.height <= 0) return
        val now = System.currentTimeMillis()
        if (!force && now - lastDrawMs < minFrameIntervalMs) return
        lastDrawMs = now

        val canvas = lockCanvasCompat(surface) ?: return
        try {
            drawMapFrame(canvas, sc.width, sc.height, sc.dpi.coerceAtLeast(120))
        } finally {
            runCatching { surface.unlockCanvasAndPost(canvas) }
        }
    }

    /** Pure canvas drawing helper (also callable directly from unit tests with a Bitmap/spy Canvas). */
    internal fun drawMapFrame(canvas: Canvas, width: Int, height: Int, dpi: Int) {
        val density = dpi / 160f
        val area = stableArea?.takeIf { !it.isEmpty }
            ?: visibleArea?.takeIf { !it.isEmpty }
            ?: Rect(0, 0, width, height)

        // 1. Dark map canvas background (#0C0F13)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val cx = area.exactCenterX() + panOffsetX
        val cy = area.exactCenterY() + area.height() * 0.12f + panOffsetY

        // 2. Real MVT vector layers (water, parks, buildings, roads) or subtle dark grid fallback
        val vectors = latestVectors
        if (vectors != null && !vectors.isEmpty) {
            drawVectorLayer(canvas, vectors, area, density)
        } else {
            drawFallbackGrid(canvas, width, height, cx, cy, density)
        }

        // 3. Active route polyline (9dp accent over darker casing, rounded caps/joins)
        val nav = latestNav
        val vehicle = latestVehicle
        if (nav is NavigationState.Active && nav.route.geometry.size >= 2) {
            val anchor = vehicle.location ?: nav.route.geometry.first()
            val metersPerPx = (3.0 / zoomScale).coerceAtLeast(0.5)
            val path = Path()
            nav.route.geometry.forEachIndexed { index, pt ->
                val (px, py) = projectRelative(anchor, pt, cx, cy, metersPerPx, density)
                if (index == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            val strokePx = 9f * density
            routeCasingPaint.strokeWidth = strokePx + 4f * density
            routeStrokePaint.strokeWidth = strokePx
            canvas.drawPath(path, routeCasingPaint)
            canvas.drawPath(path, routeStrokePaint)
        }

        // 4. Vehicle chevron with soft radial accent halo rotated to headingDeg
        val haloRadius = 32f * density
        haloPaint.shader = RadialGradient(
            cx,
            cy,
            haloRadius,
            intArrayOf(
                Color.argb(140, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, haloRadius, haloPaint)

        val heading = if (vectors != null && !vectors.isEmpty) 0f else (vehicle.headingDeg ?: 0f)
        val size = 14f * density
        canvas.save()
        canvas.rotate(heading, cx, cy)
        val chevron = Path().apply {
            moveTo(cx, cy - size)
            lineTo(cx + size * 0.78f, cy + size * 0.85f)
            lineTo(cx, cy + size * 0.42f)
            lineTo(cx - size * 0.78f, cy + size * 0.85f)
            close()
        }
        canvas.drawPath(chevron, chevronPaint)
        canvas.restore()
    }

    private fun drawVectorLayer(
        canvas: Canvas,
        vectors: CarMapVectorLayer,
        area: Rect,
        density: Float,
    ) {
        minorRoadPaint.strokeWidth = 1.8f * density
        majorRoadPaint.strokeWidth = 3.8f * density

        canvas.save()
        if (panOffsetX != 0f || panOffsetY != 0f || zoomScale != 1f) {
            val pivotX = area.exactCenterX()
            val pivotY = area.exactCenterY()
            canvas.translate(panOffsetX, panOffsetY)
            canvas.scale(zoomScale, zoomScale, pivotX, pivotY)
        }

        drawPolygons(canvas, vectors.waterPolygons, waterPaint)
        drawPolygons(canvas, vectors.parkPolygons, parkPaint)
        drawPolygons(canvas, vectors.buildingPolygons, buildingPaint)
        drawPolylines(canvas, vectors.minorRoads, minorRoadPaint)
        drawPolylines(canvas, vectors.majorRoads, majorRoadPaint)

        canvas.restore()
    }

    private fun drawPolygons(
        canvas: Canvas,
        polygons: List<List<Pair<Float, Float>>>,
        paint: Paint,
    ) {
        if (polygons.isEmpty()) return
        val path = Path()
        var hasGeometry = false
        for (ring in polygons) {
            if (ring.size < 3) continue
            path.moveTo(ring[0].first, ring[0].second)
            for (i in 1 until ring.size) {
                path.lineTo(ring[i].first, ring[i].second)
            }
            path.close()
            hasGeometry = true
        }
        if (hasGeometry) {
            canvas.drawPath(path, paint)
        }
    }

    private fun drawPolylines(
        canvas: Canvas,
        polylines: List<List<Pair<Float, Float>>>,
        paint: Paint,
    ) {
        if (polylines.isEmpty()) return
        val path = Path()
        var hasGeometry = false
        for (line in polylines) {
            if (line.size < 2) continue
            path.moveTo(line[0].first, line[0].second)
            for (i in 1 until line.size) {
                path.lineTo(line[i].first, line[i].second)
            }
            hasGeometry = true
        }
        if (hasGeometry) {
            canvas.drawPath(path, paint)
        }
    }

    private fun drawFallbackGrid(
        canvas: Canvas,
        width: Int,
        height: Int,
        cx: Float,
        cy: Float,
        density: Float,
    ) {
        val minorStep = max(24f, 48f * density * zoomScale)
        minorRoadPaint.strokeWidth = 1.5f * density
        majorRoadPaint.strokeWidth = 3f * density
        val majorEvery = 4

        val startCol = ((-cx) / minorStep).toInt() - 1
        val endCol = ((width - cx) / minorStep).toInt() + 1
        for (col in startCol..endCol) {
            val x = cx + col * minorStep
            canvas.drawLine(x, 0f, x, height.toFloat(), if (col % majorEvery == 0) majorRoadPaint else minorRoadPaint)
        }
        val startRow = ((-cy) / minorStep).toInt() - 1
        val endRow = ((height - cy) / minorStep).toInt() + 1
        for (row in startRow..endRow) {
            val y = cy + row * minorStep
            canvas.drawLine(0f, y, width.toFloat(), y, if (row % majorEvery == 0) majorRoadPaint else minorRoadPaint)
        }
    }

    private fun projectRelative(
        origin: GeoPoint,
        target: GeoPoint,
        cx: Float,
        cy: Float,
        metersPerPx: Double,
        density: Float,
    ): Pair<Float, Float> {
        val dLatMeters = (target.lat - origin.lat) * 111_320.0
        val dLonMeters = (target.lon - origin.lon) * 111_320.0 * cos(Math.toRadians(origin.lat))
        val scale = density / metersPerPx
        val x = cx + (dLonMeters * scale).toFloat()
        val y = cy - (dLatMeters * scale).toFloat()
        return min(max(x, -10_000f), 10_000f) to min(max(y, -10_000f), 10_000f)
    }

    private fun lockCanvasCompat(surface: Surface): Canvas? = try {
        surface.lockHardwareCanvas()
    } catch (e: Throwable) {
        runCatching { surface.lockCanvas(null) }
            .onFailure { Log.w(TAG, "Surface lockCanvas failed: ${it.message}") }
            .getOrNull()
    }

    companion object {
        private const val TAG = "DriveOsCarMapSurface"
        const val COLOR_BG = 0xFF0C0F13.toInt()
        const val COLOR_WATER = 0xFF0A1420.toInt()
        const val COLOR_PARK = 0xFF0F1814.toInt()
        const val COLOR_BUILDING = 0xFF12161B.toInt()
        const val COLOR_MINOR_ROADS = 0xFF1A1F26.toInt()
        const val COLOR_MAJOR_ROADS = 0xFF232933.toInt()
        const val COLOR_ROUTE_CASING = 0xFF0F2A66.toInt()
        const val DEFAULT_ACCENT_COLOR = 0xFF4C8DFF.toInt()
    }
}
