package com.driveos.core.map.gl

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.driveos.core.map.DriveMapState
import com.driveos.core.map.MapDimens
import com.driveos.core.map.settings.MapEndpoints
import com.driveos.core.map.settings.SharedPrefsMapServiceSettings
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Route
import kotlinx.coroutines.delay
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Probes whether MapLibre GL (which requires GLES 3.0 and native JNI libraries) can initialize cleanly in this
 * process. Returns false on GLES 2.0-only head units or JVM/Robolectric test hosts, allowing automatic fallback to
 * the Lite Canvas renderer (ADR-009).
 */
internal object MapLibreSupport {
    private const val GLES_3_0 = 0x30000

    @Volatile
    private var cachedSupported: Boolean? = null

    fun isAvailable(context: Context): Boolean {
        cachedSupported?.let { return it }
        val result = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val glEs = am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0
            if (glEs < GLES_3_0) return@runCatching false
            MapLibre.getInstance(context.applicationContext)
            true
        }.getOrDefault(false)
        cachedSupported = result
        return result
    }
}

/**
 * MapLibre GL full renderer hosted via [AndroidView] in TextureView mode (`textureMode = true`):
 * - TextureView composites cleanly in exact Compose z-order without SurfaceView hole-punching, and is NEVER
 *   wrapped in Compose `GraphicsLayer.record` (`glassBackdropSource`) so GPU frames always reach the display.
 * - Loads DriveOS-owned dark (`style_dark.json`) or day (`style_day.json`) style JSON with OpenFreeMap tiles & glyphs.
 * - Draws route casing (`#0F2A66`, 13 dp) + accent fill (`9 dp`, round caps/joins) and updates accent dynamically
 *   without reloading the style.
 * - Smooth follow-vehicle heading-up camera (`FOLLOW_ZOOM = 16`, adaptive anchor) with clean initial city overview
 *   before the first GPS lock arrives.
 * - Automatically falls back to [com.driveos.core.map.lite.LiteMapRenderer] if the GL surface/style fails to render
 *   a frame within [RENDER_WATCHDOG_MS].
 */
@Composable
internal fun MapLibreMapRenderer(
    state: DriveMapState,
    modifier: Modifier = Modifier,
    onMapReady: () -> Unit = {},
    onFallbackToLite: () -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val lifecycleOwner = LocalLifecycleOwner.current
    val tileJsonUrl = remember(context) {
        runCatching { SharedPrefsMapServiceSettings(context.applicationContext).endpoints.value.tileJsonUrl }
            .getOrDefault(MapEndpoints.DEFAULT_TILEJSON_URL)
    }

    var mapView by remember { mutableStateOf<MapView?>(null) }
    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<Style?>(null) }
    var loadedNight by remember { mutableStateOf<Boolean?>(null) }
    var renderedAnyFrame by remember { mutableStateOf(false) }
    var hasSnappedToLocation by remember { mutableStateOf(false) }

    // Watchdog: if MapLibre fails to load style or render even 1 frame on an incompatible GPU/driver, fall back to Lite.
    LaunchedEffect(mapView, loadedStyle, renderedAnyFrame) {
        if (mapView == null) return@LaunchedEffect
        if (loadedStyle != null && renderedAnyFrame) return@LaunchedEffect
        delay(RENDER_WATCHDOG_MS)
        if (loadedStyle == null || !renderedAnyFrame) {
            onFallbackToLite()
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val mv = mapView
        if (mv == null) {
            onDispose { }
        } else {
            var isStarted = false
            var isResumed = false
            val syncTo = { target: Lifecycle.State ->
                if (target.isAtLeast(Lifecycle.State.STARTED) && !isStarted) {
                    runCatching { mv.onStart() }
                    isStarted = true
                }
                if (target.isAtLeast(Lifecycle.State.RESUMED) && !isResumed) {
                    runCatching { mv.onResume() }
                    isResumed = true
                }
            }
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> if (!isStarted) {
                        runCatching { mv.onStart() }
                        isStarted = true
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        if (!isStarted) {
                            runCatching { mv.onStart() }
                            isStarted = true
                        }
                        if (!isResumed) {
                            runCatching { mv.onResume() }
                            isResumed = true
                        }
                    }
                    Lifecycle.Event.ON_PAUSE -> if (isResumed) {
                        runCatching { mv.onPause() }
                        isResumed = false
                    }
                    Lifecycle.Event.ON_STOP -> {
                        if (isResumed) {
                            runCatching { mv.onPause() }
                            isResumed = false
                        }
                        if (isStarted) {
                            runCatching { mv.onStop() }
                            isStarted = false
                        }
                    }
                    Lifecycle.Event.ON_DESTROY -> runCatching { mv.onDestroy() }
                    else -> Unit
                }
            }
            // Catch up immediately because AndroidView mounts while the Activity is already RESUMED.
            syncTo(lifecycleOwner.lifecycle.currentState)
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                if (isResumed) runCatching { mv.onPause() }
                if (isStarted) runCatching { mv.onStop() }
                runCatching { mv.onDestroy() }
            }
        }
    }

    // Apply FPS cap whenever policy changes.
    LaunchedEffect(mapView, state.maxFps) {
        mapView?.let { mv ->
            runCatching { mv.setMaximumFps(state.maxFps.coerceIn(1, 120)) }
        }
    }

    // Reload style only when day/night switches (accent changes update layer property in-place).
    LaunchedEffect(mapLibreMap, state.isNight, tileJsonUrl) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (loadedNight == state.isNight && loadedStyle != null) return@LaunchedEffect
        val styleJson = loadStyleJson(context, state.isNight, tileJsonUrl)
        if (styleJson == null) {
            onFallbackToLite()
            return@LaunchedEffect
        }
        map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            installOverlayLayers(style, state.accentArgb, density)
            loadedStyle = style
            loadedNight = state.isNight
            updateRouteLayer(style, state.route, state.accentArgb)
            updateVehicleLayer(style, state.vehicle?.location, state.vehicle?.headingDeg, state.accentArgb, density)
            if (!hasSnappedToLocation && state.vehicle?.location == null && state.route == null) {
                map.moveCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(LatLng(DEFAULT_INITIAL_LAT, DEFAULT_INITIAL_LON))
                            .zoom(DEFAULT_INITIAL_ZOOM)
                            .build(),
                    ),
                )
            }
            onMapReady()
        }
    }

    // Update accent color, route geometry, and vehicle marker in-place (no style reload).
    LaunchedEffect(loadedStyle, state.route, state.vehicle, state.accentArgb) {
        val style = loadedStyle ?: return@LaunchedEffect
        updateRouteLayer(style, state.route, state.accentArgb)
        updateVehicleLayer(style, state.vehicle?.location, state.vehicle?.headingDeg, state.accentArgb, density)
    }

    // Smooth camera tracking.
    LaunchedEffect(
        mapLibreMap,
        loadedStyle,
        state.vehicle,
        state.route,
        state.followVehicle,
        state.anchorXFraction,
        state.anchorYFraction,
    ) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val mv = mapView ?: return@LaunchedEffect
        if (state.vehicle?.location != null || state.route != null) {
            val instant = !hasSnappedToLocation
            hasSnappedToLocation = true
            updateCamera(
                map = map,
                mapView = mv,
                vehicle = state.vehicle?.location,
                headingDeg = state.vehicle?.headingDeg,
                route = state.route,
                followVehicle = state.followVehicle,
                anchorXFraction = state.anchorXFraction,
                anchorYFraction = state.anchorYFraction,
                density = density,
                instant = instant,
            )
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            runCatching {
                MapLibre.getInstance(ctx.applicationContext)
                val options = MapLibreMapOptions.createFromAttributes(ctx).apply {
                    textureMode(true)
                    camera(
                        CameraPosition.Builder()
                            .target(LatLng(DEFAULT_INITIAL_LAT, DEFAULT_INITIAL_LON))
                            .zoom(DEFAULT_INITIAL_ZOOM)
                            .build(),
                    )
                }
                MapView(ctx, options).also { mv ->
                    mv.layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    mv.onCreate(null)
                    mv.setMaximumFps(state.maxFps.coerceIn(1, 120))
                    mv.addOnDidFinishRenderingFrameListener { _, _, _ ->
                        renderedAnyFrame = true
                    }
                    mv.addOnDidFailLoadingMapListener {
                        if (loadedStyle == null) onFallbackToLite()
                    }
                    mv.getMapAsync { map ->
                        map.uiSettings.apply {
                            isAttributionEnabled = true
                            isLogoEnabled = false
                            isCompassEnabled = false
                        }
                        // Ensure MapLibreMap.onStart() runs if MapView.onStart() already fired before getMapAsync.
                        val lifeState = lifecycleOwner.lifecycle.currentState
                        if (lifeState.isAtLeast(Lifecycle.State.STARTED)) {
                            runCatching { mv.onStart() }
                        }
                        if (lifeState.isAtLeast(Lifecycle.State.RESUMED)) {
                            runCatching { mv.onResume() }
                        }
                        mapLibreMap = map
                    }
                    mapView = mv
                }
            }.getOrElse {
                onFallbackToLite()
                android.view.View(ctx)
            }
        },
    )
}

private const val DEFAULT_INITIAL_LAT = 41.0151
private const val DEFAULT_INITIAL_LON = 28.9795
private const val DEFAULT_INITIAL_ZOOM = 12.5
private const val RENDER_WATCHDOG_MS = 5_000L

private const val ROUTE_SOURCE_ID = "driveos-route-source"
private const val ROUTE_CASING_LAYER_ID = "driveos-route-casing"
private const val ROUTE_LINE_LAYER_ID = "driveos-route-line"
private const val VEHICLE_SOURCE_ID = "driveos-vehicle-source"
private const val VEHICLE_LAYER_ID = "driveos-vehicle-layer"
private const val VEHICLE_ICON_ID = "driveos-vehicle-chevron"
private const val ROUTE_CASING_COLOR = 0xFF0F2A66.toInt()

private fun loadStyleJson(context: Context, isNight: Boolean, tileJsonUrl: String): String? = runCatching {
    val asset = if (isNight) "map/style_dark.json" else "map/style_day.json"
    val raw = context.assets.open(asset).bufferedReader().use { it.readText() }
    raw.replace(MapEndpoints.DEFAULT_TILEJSON_URL, tileJsonUrl)
}.getOrNull()

private fun installOverlayLayers(style: Style, accentArgb: Int, density: Float) {
    if (style.getSource(ROUTE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID))
    }
    if (style.getLayer(ROUTE_CASING_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ROUTE_CASING_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(ROUTE_CASING_COLOR),
                PropertyFactory.lineWidth(MapDimens.ROUTE_CASING_DP),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }
    if (style.getLayer(ROUTE_LINE_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ROUTE_LINE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(accentArgb),
                PropertyFactory.lineWidth(MapDimens.ROUTE_LINE_DP),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }
    if (style.getSource(VEHICLE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(VEHICLE_SOURCE_ID))
    }
    style.addImage(VEHICLE_ICON_ID, createChevronBitmap(accentArgb, density))
    if (style.getLayer(VEHICLE_LAYER_ID) == null) {
        style.addLayer(
            SymbolLayer(VEHICLE_LAYER_ID, VEHICLE_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(VEHICLE_ICON_ID),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            ),
        )
    }
}

private fun updateRouteLayer(style: Style, route: Route?, accentArgb: Int) {
    val lineLayer = style.getLayerAs<LineLayer>(ROUTE_LINE_LAYER_ID)
    lineLayer?.setProperties(PropertyFactory.lineColor(accentArgb))
    val source = style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID) ?: return
    val pts = route?.geometry
    if (pts.isNullOrEmpty() || pts.size < 2) {
        source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    } else {
        source.setGeoJson(
            Feature.fromGeometry(
                LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon, it.lat) }),
            ),
        )
    }
}

private fun updateVehicleLayer(
    style: Style,
    location: GeoPoint?,
    headingDeg: Float?,
    accentArgb: Int,
    density: Float,
) {
    style.addImage(VEHICLE_ICON_ID, createChevronBitmap(accentArgb, density))
    val source = style.getSourceAs<GeoJsonSource>(VEHICLE_SOURCE_ID) ?: return
    if (location == null) {
        source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        style.getLayerAs<SymbolLayer>(VEHICLE_LAYER_ID)?.setProperties(PropertyFactory.visibility(Property.NONE))
    } else {
        source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(location.lon, location.lat)))
        style.getLayerAs<SymbolLayer>(VEHICLE_LAYER_ID)?.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.iconRotate(headingDeg ?: 0f),
        )
    }
}

private fun updateCamera(
    map: MapLibreMap,
    mapView: MapView,
    vehicle: GeoPoint?,
    headingDeg: Float?,
    route: Route?,
    followVehicle: Boolean,
    anchorXFraction: Float,
    anchorYFraction: Float,
    density: Float,
    instant: Boolean,
) {
    if (followVehicle && vehicle != null) {
        val w = mapView.width.coerceAtLeast(0)
        val h = mapView.height.coerceAtLeast(0)
        val leftPad = (w * (anchorXFraction - 0.5f) * 2f).coerceAtLeast(0f).toDouble()
        val rightPad = (w * (0.5f - anchorXFraction) * 2f).coerceAtLeast(0f).toDouble()
        val topPad = (h * (anchorYFraction - 0.5f) * 2f).coerceAtLeast(0f).toDouble()
        val bottomPad = (h * (0.5f - anchorYFraction) * 2f).coerceAtLeast(0f).toDouble()
        val pos = CameraPosition.Builder()
            .target(LatLng(vehicle.lat, vehicle.lon))
            .zoom(MapDimens.FOLLOW_ZOOM)
            .bearing((headingDeg ?: 0f).toDouble())
            .tilt(25.0)
            .padding(leftPad, topPad, rightPad, bottomPad)
            .build()
        val update = CameraUpdateFactory.newCameraPosition(pos)
        if (instant) {
            map.moveCamera(update)
        } else {
            map.animateCamera(update, MapDimens.CAMERA_ANIMATION_MS)
        }
        return
    }
    val pts = route?.geometry.orEmpty()
    if (pts.size >= 2) {
        val builder = LatLngBounds.Builder()
        pts.forEach { builder.include(LatLng(it.lat, it.lon)) }
        vehicle?.let { builder.include(LatLng(it.lat, it.lon)) }
        val pad = (48f * density).toInt()
        runCatching {
            val update = CameraUpdateFactory.newLatLngBounds(builder.build(), pad)
            if (instant) {
                map.moveCamera(update)
            } else {
                map.animateCamera(update, MapDimens.CAMERA_ANIMATION_MS)
            }
        }
    } else if (vehicle != null) {
        val pos = CameraPosition.Builder()
            .target(LatLng(vehicle.lat, vehicle.lon))
            .zoom(MapDimens.FOLLOW_ZOOM)
            .bearing(0.0)
            .tilt(0.0)
            .build()
        val update = CameraUpdateFactory.newCameraPosition(pos)
        if (instant) {
            map.moveCamera(update)
        } else {
            map.animateCamera(update, MapDimens.CAMERA_ANIMATION_MS)
        }
    }
}

/** Generates a crisp white directional chevron over a soft radial accent halo. */
private fun createChevronBitmap(accentArgb: Int, density: Float): Bitmap {
    val sizePx = (64f * density).toInt().coerceIn(48, 192)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = sizePx / 2f
    val cy = sizePx / 2f
    val r = sizePx * 0.48f

    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val rgb = accentArgb and 0x00FFFFFF
        shader = RadialGradient(
            cx,
            cy,
            r,
            intArrayOf(0x70000000 or rgb, 0x24000000 or rgb, 0x00000000),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawCircle(cx, cy, r, haloPaint)

    val s = sizePx * 0.22f
    val path = Path().apply {
        moveTo(cx, cy - s * 1.15f)
        lineTo(cx + s * 0.88f, cy + s * 0.85f)
        lineTo(cx, cy + s * 0.42f)
        lineTo(cx - s * 0.88f, cy + s * 0.85f)
        close()
    }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeJoin = Paint.Join.ROUND
        color = 0xAA0C0F13.toInt()
    }
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }
    canvas.drawPath(path, strokePaint)
    canvas.drawPath(path, fillPaint)
    return bmp
}
