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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.driveos.core.map.DriveMapState
import com.driveos.core.map.MapCameraAction
import com.driveos.core.map.MapCameraMode
import com.driveos.core.map.MapDimens
import com.driveos.core.map.MapSafeMargins
import com.driveos.core.map.geo.AngleMath
import com.driveos.core.map.geo.GeoMath
import com.driveos.core.map.settings.MapEndpoints
import com.driveos.core.map.settings.MapStylePreset
import com.driveos.core.map.settings.SharedPrefsMapServiceSettings
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Route
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
 * Speed-adaptive and turn-approach driving camera zoom & 3D tilt (Google Maps / Apple Maps style):
 * zooms in sharply on approaching intersections and opens up the 3D horizon at highway speeds.
 */
internal fun computeDrivingCameraZoomAndTilt(
    speedKph: Float,
    distanceToNextManeuverMeters: Double?,
    is3d: Boolean,
): Pair<Double, Double> {
    val baseZoom: Double
    val baseTilt: Double
    when {
        distanceToNextManeuverMeters != null && distanceToNextManeuverMeters <= 160.0 -> {
            baseZoom = 17.3
            baseTilt = 48.0
        }
        distanceToNextManeuverMeters != null && distanceToNextManeuverMeters <= 340.0 -> {
            baseZoom = 16.8
            baseTilt = 46.0
        }
        speedKph >= 95f -> {
            baseZoom = 14.7
            baseTilt = 55.0
        }
        speedKph >= 65f -> {
            baseZoom = 15.4
            baseTilt = 52.0
        }
        speedKph >= 35f -> {
            baseZoom = 16.2
            baseTilt = 48.0
        }
        else -> {
            baseZoom = 16.6
            baseTilt = 44.0
        }
    }
    return if (is3d) {
        baseZoom to baseTilt
    } else {
        (baseZoom - 0.5).coerceAtLeast(13.5) to 0.0
    }
}

/**
 * Interactive 3D MapLibre GL renderer hosted via [AndroidView] in TextureView mode (`textureMode = true`):
 * - TextureView composites cleanly in exact Compose z-order without SurfaceView hole-punching, and is NEVER
 *   wrapped in Compose `GraphicsLayer.record` (`glassBackdropSource`) so GPU frames always reach the display.
 * - Loads DriveOS-owned 3D styles (`style_dark.json`, `style_day.json`, `style_satellite.json`) with 3D buildings,
 *   OpenFreeMap POI sprites, highway shields, Turkish labels, and real satellite imagery in Hybrid mode.
 * - Renders clickable alternative routes, faded traveled trail + bright glowing trimmed remaining route,
 *   an on-map next-turn highlight node, destination & dropped pins, and a 60 FPS interpolated vehicle chevron puck.
 * - Dynamically adapts camera zoom & 3D pitch to driving speed and turn proximity while respecting [MapCameraMode.FREE].
 */
@Composable
internal fun MapLibreMapRenderer(
    state: DriveMapState,
    modifier: Modifier = Modifier,
    onMapReady: () -> Unit = {},
    onFallbackToLite: () -> Unit = {},
    onUserGesture: () -> Unit = {},
    onMapLongClick: (GeoPoint) -> Unit = {},
    onSelectAlternativeRoute: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnUserGesture by rememberUpdatedState(onUserGesture)
    val latestOnMapLongClick by rememberUpdatedState(onMapLongClick)
    val latestOnSelectAlternativeRoute by rememberUpdatedState(onSelectAlternativeRoute)
    val tileJsonUrl = remember(context) {
        runCatching { SharedPrefsMapServiceSettings(context.applicationContext).endpoints.value.tileJsonUrl }
            .getOrDefault(MapEndpoints.DEFAULT_TILEJSON_URL)
    }

    var mapView by remember { mutableStateOf<MapView?>(null) }
    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<Style?>(null) }
    var loadedStyleAsset by remember { mutableStateOf<String?>(null) }
    var renderedAnyFrame by remember { mutableStateOf(false) }
    var hasSnappedToLocation by remember { mutableStateOf(false) }
    var lastHandledCommandId by remember { mutableLongStateOf(-1L) }

    val targetStyleAsset = resolveStyleAsset(state.mapStyle, state.isNight)
    val rawVehicleLocation = state.snappedLocation ?: state.vehicle?.location
    val rawHeadingDeg = state.snappedBearingDeg ?: state.vehicle?.headingDeg
    val drivingSpeedKph = state.drivingSpeedKph ?: state.vehicle?.speedKph ?: 0f

    // 60 FPS smooth Double-precision puck gliding + shortest-arc heading animation.
    var prevPuckLoc by remember { mutableStateOf(rawVehicleLocation) }
    var currPuckLoc by remember { mutableStateOf(rawVehicleLocation) }
    val puckFraction = remember { Animatable(1f) }
    val headingAnim = remember { Animatable(rawHeadingDeg ?: 0f) }

    LaunchedEffect(rawVehicleLocation, rawHeadingDeg) {
        val nextLoc = rawVehicleLocation
        val nextHeading = rawHeadingDeg
        if (nextLoc != null) {
            val existing = currPuckLoc
            if (existing == null || GeoMath.haversineMeters(existing, nextLoc) > 350.0) {
                prevPuckLoc = nextLoc
                currPuckLoc = nextLoc
                puckFraction.snapTo(1f)
            } else if (existing != nextLoc) {
                val frac = puckFraction.value.toDouble()
                val currentInterp = prevPuckLoc?.let { p ->
                    GeoPoint(
                        lat = p.lat + (existing.lat - p.lat) * frac,
                        lon = p.lon + (existing.lon - p.lon) * frac,
                    )
                } ?: existing
                prevPuckLoc = currentInterp
                currPuckLoc = nextLoc
                puckFraction.snapTo(0f)
                launch {
                    puckFraction.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = PUCK_INTERP_MS, easing = LinearEasing),
                    )
                }
            }
        } else {
            prevPuckLoc = null
            currPuckLoc = null
        }

        if (nextHeading != null) {
            val unwrapped = AngleMath.unwrappedTarget(headingAnim.value, nextHeading)
            launch {
                headingAnim.animateTo(
                    targetValue = unwrapped,
                    animationSpec = tween(durationMillis = MapDimens.HEADING_ANIMATION_MS, easing = LinearEasing),
                )
            }
        }
    }

    val animatedLocation: GeoPoint? = run {
        val a = prevPuckLoc
        val b = currPuckLoc
        if (a != null && b != null) {
            val t = puckFraction.value.toDouble()
            GeoPoint(
                lat = a.lat + (b.lat - a.lat) * t,
                lon = a.lon + (b.lon - a.lon) * t,
            )
        } else {
            rawVehicleLocation
        }
    }
    val animatedHeading: Float? = if (rawHeadingDeg != null) AngleMath.normalize(headingAnim.value) else null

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

    LaunchedEffect(mapView, state.maxFps) {
        mapView?.let { mv ->
            runCatching { mv.setMaximumFps(state.maxFps.coerceIn(1, 120)) }
        }
    }

    // Reload style immediately whenever mapStyle preset or day/night changes (accent/route/pin updates happen in-place).
    LaunchedEffect(mapLibreMap, targetStyleAsset, tileJsonUrl) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (loadedStyleAsset == targetStyleAsset && loadedStyle != null) return@LaunchedEffect
        val styleJson = loadStyleJson(context, targetStyleAsset, tileJsonUrl)
        if (styleJson == null) {
            onFallbackToLite()
            return@LaunchedEffect
        }
        map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            installOverlayLayers(style, state.accentArgb, density)
            loadedStyle = style
            loadedStyleAsset = targetStyleAsset
            updateRouteAndDestination(
                style = style,
                route = state.route,
                remainingGeometry = state.remainingRouteGeometry,
                alternativeRoutes = state.alternativeRoutes,
                nextManeuverLocation = state.nextManeuverLocation,
                accentArgb = state.accentArgb,
                density = density,
            )
            updateDroppedPinLayer(style, state.droppedPin)
            updateVehicleLayer(style, animatedLocation, animatedHeading, state.accentArgb, density)
            if (!hasSnappedToLocation && rawVehicleLocation == null && state.route == null) {
                map.moveCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(LatLng(DEFAULT_INITIAL_LAT, DEFAULT_INITIAL_LON))
                            .zoom(DEFAULT_INITIAL_ZOOM)
                            .tilt(if (state.cameraMode == MapCameraMode.FOLLOW_3D) 35.0 else 0.0)
                            .build(),
                    ),
                )
            }
            onMapReady()
        }
    }

    // Update accent color, routes, alternatives, next-turn marker, and dropped pin in-place.
    LaunchedEffect(
        loadedStyle,
        state.route,
        state.remainingRouteGeometry,
        state.alternativeRoutes,
        state.nextManeuverLocation,
        state.accentArgb,
        state.droppedPin,
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        updateRouteAndDestination(
            style = style,
            route = state.route,
            remainingGeometry = state.remainingRouteGeometry,
            alternativeRoutes = state.alternativeRoutes,
            nextManeuverLocation = state.nextManeuverLocation,
            accentArgb = state.accentArgb,
            density = density,
        )
        updateDroppedPinLayer(style, state.droppedPin)
    }

    // Update vehicle puck on every smooth interpolated frame.
    LaunchedEffect(loadedStyle, animatedLocation, animatedHeading, state.accentArgb) {
        val style = loadedStyle ?: return@LaunchedEffect
        updateVehicleLayer(style, animatedLocation, animatedHeading, state.accentArgb, density)
    }

    // Execute one-shot camera commands (Zoom +/-, Recenter, FocusPoint) immediately.
    LaunchedEffect(mapLibreMap, state.cameraCommand) {
        val cmd = state.cameraCommand ?: return@LaunchedEffect
        if (cmd.id == lastHandledCommandId) return@LaunchedEffect
        val map = mapLibreMap ?: return@LaunchedEffect
        val mv = mapView ?: return@LaunchedEffect
        lastHandledCommandId = cmd.id
        when (val action = cmd.action) {
            MapCameraAction.ZoomIn -> {
                val nextZoom = (map.cameraPosition.zoom + 1.0).coerceAtMost(18.5)
                map.animateCamera(CameraUpdateFactory.zoomTo(nextZoom), 280)
            }
            MapCameraAction.ZoomOut -> {
                val nextZoom = (map.cameraPosition.zoom - 1.0).coerceAtLeast(2.5)
                map.animateCamera(CameraUpdateFactory.zoomTo(nextZoom), 280)
            }
            MapCameraAction.Recenter -> {
                val target = rawVehicleLocation ?: GeoPoint(DEFAULT_INITIAL_LAT, DEFAULT_INITIAL_LON)
                val targetMode = if (state.cameraMode == MapCameraMode.FOLLOW_2D) MapCameraMode.FOLLOW_2D else MapCameraMode.FOLLOW_3D
                applyTrackedCamera(
                    map = map,
                    mapView = mv,
                    mode = targetMode,
                    vehicle = target,
                    headingDeg = rawHeadingDeg,
                    speedKph = drivingSpeedKph,
                    distanceToNextManeuverMeters = state.distanceToNextManeuverMeters,
                    route = state.route,
                    anchorXFraction = state.anchorXFraction,
                    anchorYFraction = state.anchorYFraction,
                    safeMargins = state.safeMargins,
                    density = density,
                    instant = false,
                )
            }
            is MapCameraAction.FocusPoint -> {
                val pos = CameraPosition.Builder()
                    .target(LatLng(action.point.lat, action.point.lon))
                    .zoom(action.zoom)
                    .tilt(0.0)
                    .bearing(0.0)
                    .build()
                map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 550)
            }
        }
    }

    // Automatic speed- & turn-adaptive camera tracking (respects MapCameraMode.FREE so user panning is NEVER hijacked).
    LaunchedEffect(
        mapLibreMap,
        loadedStyle,
        rawVehicleLocation,
        rawHeadingDeg,
        drivingSpeedKph,
        state.distanceToNextManeuverMeters,
        state.route,
        state.cameraMode,
        state.anchorXFraction,
        state.anchorYFraction,
        state.safeMargins,
    ) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val mv = mapView ?: return@LaunchedEffect
        if (state.cameraMode == MapCameraMode.FREE) return@LaunchedEffect
        if (rawVehicleLocation != null || state.route != null) {
            val instant = !hasSnappedToLocation
            hasSnappedToLocation = true
            applyTrackedCamera(
                map = map,
                mapView = mv,
                mode = state.cameraMode,
                vehicle = rawVehicleLocation,
                headingDeg = rawHeadingDeg,
                speedKph = drivingSpeedKph,
                distanceToNextManeuverMeters = state.distanceToNextManeuverMeters,
                route = state.route,
                anchorXFraction = state.anchorXFraction,
                anchorYFraction = state.anchorYFraction,
                safeMargins = state.safeMargins,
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
                            .tilt(35.0)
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
                    mv.getMapAsync { map ->
                        map.uiSettings.apply {
                            isAttributionEnabled = true
                            isLogoEnabled = false
                            isCompassEnabled = false
                            isScrollGesturesEnabled = true
                            isZoomGesturesEnabled = true
                            isRotateGesturesEnabled = true
                            isTiltGesturesEnabled = true
                            isDoubleTapGesturesEnabled = true
                            isQuickZoomGesturesEnabled = true
                        }
                        map.addOnCameraMoveStartedListener { reason ->
                            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                                latestOnUserGesture()
                            }
                        }
                        map.addOnMapClickListener { latLng ->
                            val screenPt = map.projection.toScreenLocation(latLng)
                            val hits = map.queryRenderedFeatures(screenPt, ALT_ROUTE_LINE_LAYER_ID, ALT_ROUTE_CASING_LAYER_ID)
                            val altIdx = hits.firstOrNull()?.getNumberProperty(ALT_ROUTE_INDEX_PROP)?.toInt()
                            if (altIdx != null) {
                                latestOnSelectAlternativeRoute(altIdx)
                                true
                            } else {
                                false
                            }
                        }
                        map.addOnMapLongClickListener { latLng ->
                            latestOnMapLongClick(GeoPoint(latLng.latitude, latLng.longitude))
                            true
                        }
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
private const val DEFAULT_INITIAL_ZOOM = 14.2
private const val RENDER_WATCHDOG_MS = 12_000L
private const val PUCK_INTERP_MS = 220

private const val ALT_ROUTE_SOURCE_ID = "driveos-alt-route-source"
private const val ALT_ROUTE_CASING_LAYER_ID = "driveos-alt-route-casing"
private const val ALT_ROUTE_LINE_LAYER_ID = "driveos-alt-route-line"
private const val ALT_ROUTE_INDEX_PROP = "altIndex"

private const val TRAVELED_ROUTE_SOURCE_ID = "driveos-traveled-route-source"
private const val TRAVELED_ROUTE_LAYER_ID = "driveos-traveled-route-line"

private const val ROUTE_SOURCE_ID = "driveos-route-source"
private const val ROUTE_GLOW_LAYER_ID = "driveos-route-glow"
private const val ROUTE_CASING_LAYER_ID = "driveos-route-casing"
private const val ROUTE_LINE_LAYER_ID = "driveos-route-line"

private const val NEXT_TURN_SOURCE_ID = "driveos-next-turn-source"
private const val NEXT_TURN_LAYER_ID = "driveos-next-turn-layer"
private const val NEXT_TURN_ICON_ID = "driveos-next-turn-node"

private const val DESTINATION_SOURCE_ID = "driveos-destination-source"
private const val DESTINATION_LAYER_ID = "driveos-destination-layer"
private const val DESTINATION_ICON_ID = "driveos-destination-pin"

private const val DROPPED_PIN_SOURCE_ID = "driveos-dropped-pin-source"
private const val DROPPED_PIN_LAYER_ID = "driveos-dropped-pin-layer"
private const val DROPPED_PIN_ICON_ID = "driveos-dropped-pin"

private const val VEHICLE_SOURCE_ID = "driveos-vehicle-source"
private const val VEHICLE_LAYER_ID = "driveos-vehicle-layer"
private const val VEHICLE_ICON_ID = "driveos-vehicle-chevron"

private const val ALT_ROUTE_CASING_COLOR = 0xFF33445E.toInt()
private const val ALT_ROUTE_LINE_COLOR = 0xFF7B95B8.toInt()
private const val ROUTE_CASING_COLOR = 0xFF0F2A66.toInt()
private const val DROPPED_PIN_COLOR = 0xFFFF6B4A.toInt()

private fun resolveStyleAsset(style: MapStylePreset, isNight: Boolean): String = when (style) {
    MapStylePreset.AUTO -> if (isNight) "map/style_dark.json" else "map/style_day.json"
    MapStylePreset.BRIGHT -> "map/style_day.json"
    MapStylePreset.DARK -> "map/style_dark.json"
    MapStylePreset.SATELLITE -> "map/style_satellite.json"
}

private fun loadStyleJson(context: Context, asset: String, tileJsonUrl: String): String? = runCatching {
    val raw = context.assets.open(asset).bufferedReader().use { it.readText() }
    raw.replace(MapEndpoints.DEFAULT_TILEJSON_URL, tileJsonUrl)
}.getOrNull()

private fun installOverlayLayers(style: Style, accentArgb: Int, density: Float) {
    // 1. Alternative routes underneath the primary route
    if (style.getSource(ALT_ROUTE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ALT_ROUTE_SOURCE_ID))
    }
    if (style.getLayer(ALT_ROUTE_CASING_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ALT_ROUTE_CASING_LAYER_ID, ALT_ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(ALT_ROUTE_CASING_COLOR),
                PropertyFactory.lineOpacity(0.65f),
                PropertyFactory.lineWidth(MapDimens.ROUTE_CASING_DP - 1.5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }
    if (style.getLayer(ALT_ROUTE_LINE_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ALT_ROUTE_LINE_LAYER_ID, ALT_ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(ALT_ROUTE_LINE_COLOR),
                PropertyFactory.lineOpacity(0.75f),
                PropertyFactory.lineWidth(MapDimens.ROUTE_LINE_DP - 1.5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }

    // 2. Subtle traveled route trail behind vehicle
    if (style.getSource(TRAVELED_ROUTE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(TRAVELED_ROUTE_SOURCE_ID))
    }
    if (style.getLayer(TRAVELED_ROUTE_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(TRAVELED_ROUTE_LAYER_ID, TRAVELED_ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(accentArgb),
                PropertyFactory.lineOpacity(0.24f),
                PropertyFactory.lineWidth(MapDimens.ROUTE_LINE_DP),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }

    // 3. Glowing remaining route ahead
    if (style.getSource(ROUTE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID))
    }
    if (style.getLayer(ROUTE_GLOW_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ROUTE_GLOW_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(accentArgb),
                PropertyFactory.lineOpacity(0.26f),
                PropertyFactory.lineWidth(MapDimens.ROUTE_CASING_DP + 8f),
                PropertyFactory.lineBlur(5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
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

    // 4. On-map next-turn highlight node
    if (style.getSource(NEXT_TURN_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(NEXT_TURN_SOURCE_ID))
    }
    style.addImage(NEXT_TURN_ICON_ID, createTurnNodeBitmap(accentArgb, density))
    if (style.getLayer(NEXT_TURN_LAYER_ID) == null) {
        style.addLayer(
            SymbolLayer(NEXT_TURN_LAYER_ID, NEXT_TURN_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(NEXT_TURN_ICON_ID),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
    }

    // 5. Destination pin
    if (style.getSource(DESTINATION_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(DESTINATION_SOURCE_ID))
    }
    style.addImage(DESTINATION_ICON_ID, createPinBitmap(accentArgb, density))
    if (style.getLayer(DESTINATION_LAYER_ID) == null) {
        style.addLayer(
            SymbolLayer(DESTINATION_LAYER_ID, DESTINATION_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(DESTINATION_ICON_ID),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
    }

    // 6. Dropped pin
    if (style.getSource(DROPPED_PIN_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(DROPPED_PIN_SOURCE_ID))
    }
    style.addImage(DROPPED_PIN_ICON_ID, createPinBitmap(DROPPED_PIN_COLOR, density))
    if (style.getLayer(DROPPED_PIN_LAYER_ID) == null) {
        style.addLayer(
            SymbolLayer(DROPPED_PIN_LAYER_ID, DROPPED_PIN_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(DROPPED_PIN_ICON_ID),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
    }

    // 7. Vehicle chevron puck on top of all route layers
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

private fun updateRouteAndDestination(
    style: Style,
    route: Route?,
    remainingGeometry: List<GeoPoint>?,
    alternativeRoutes: List<Route>,
    nextManeuverLocation: GeoPoint?,
    accentArgb: Int,
    density: Float,
) {
    style.getLayerAs<LineLayer>(TRAVELED_ROUTE_LAYER_ID)?.setProperties(PropertyFactory.lineColor(accentArgb))
    style.getLayerAs<LineLayer>(ROUTE_GLOW_LAYER_ID)?.setProperties(PropertyFactory.lineColor(accentArgb))
    style.getLayerAs<LineLayer>(ROUTE_LINE_LAYER_ID)?.setProperties(PropertyFactory.lineColor(accentArgb))
    style.addImage(DESTINATION_ICON_ID, createPinBitmap(accentArgb, density))
    style.addImage(NEXT_TURN_ICON_ID, createTurnNodeBitmap(accentArgb, density))

    val altSource = style.getSourceAs<GeoJsonSource>(ALT_ROUTE_SOURCE_ID)
    val altFeatures = alternativeRoutes.mapIndexedNotNull { idx, alt ->
        if (alt.geometry.size < 2) {
            null
        } else {
            Feature.fromGeometry(LineString.fromLngLats(alt.geometry.map { Point.fromLngLat(it.lon, it.lat) })).apply {
                addNumberProperty(ALT_ROUTE_INDEX_PROP, idx)
            }
        }
    }
    altSource?.setGeoJson(FeatureCollection.fromFeatures(altFeatures))

    val traveledSource = style.getSourceAs<GeoJsonSource>(TRAVELED_ROUTE_SOURCE_ID)
    val routeSource = style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
    val destSource = style.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE_ID)
    val fullPts = route?.geometry
    if (fullPts.isNullOrEmpty() || fullPts.size < 2) {
        traveledSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        routeSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        destSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    } else {
        val activePts = remainingGeometry?.takeIf { it.size >= 2 } ?: fullPts
        if (remainingGeometry != null && remainingGeometry.size >= 2) {
            traveledSource?.setGeoJson(
                Feature.fromGeometry(LineString.fromLngLats(fullPts.map { Point.fromLngLat(it.lon, it.lat) })),
            )
        } else {
            traveledSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        }
        routeSource?.setGeoJson(
            Feature.fromGeometry(LineString.fromLngLats(activePts.map { Point.fromLngLat(it.lon, it.lat) })),
        )
        val end = fullPts.last()
        destSource?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(end.lon, end.lat)))
    }

    val turnSource = style.getSourceAs<GeoJsonSource>(NEXT_TURN_SOURCE_ID)
    if (nextManeuverLocation != null && route != null) {
        turnSource?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(nextManeuverLocation.lon, nextManeuverLocation.lat)))
    } else {
        turnSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }
}

private fun updateDroppedPinLayer(style: Style, droppedPin: GeoPoint?) {
    val source = style.getSourceAs<GeoJsonSource>(DROPPED_PIN_SOURCE_ID) ?: return
    if (droppedPin == null) {
        source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    } else {
        source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(droppedPin.lon, droppedPin.lat)))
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

private fun applyTrackedCamera(
    map: MapLibreMap,
    mapView: MapView,
    mode: MapCameraMode,
    vehicle: GeoPoint?,
    headingDeg: Float?,
    speedKph: Float,
    distanceToNextManeuverMeters: Double?,
    route: Route?,
    anchorXFraction: Float,
    anchorYFraction: Float,
    safeMargins: MapSafeMargins,
    density: Float,
    instant: Boolean,
) {
    val w = mapView.width.coerceAtLeast(0)
    val h = mapView.height.coerceAtLeast(0)

    if ((mode == MapCameraMode.FOLLOW_3D || mode == MapCameraMode.FOLLOW_2D) && vehicle != null) {
        val leftPad = (w * (anchorXFraction - 0.5f) * 2f).coerceAtLeast(0f).toDouble()
        val rightPad = (w * (0.5f - anchorXFraction) * 2f).coerceAtLeast(0f).toDouble()
        val topPad = (h * (anchorYFraction - 0.5f) * 2f).coerceAtLeast(0f).toDouble()
        val bottomPad = (h * (0.5f - anchorYFraction) * 2f).coerceAtLeast(0f).toDouble()
        val is3d = mode == MapCameraMode.FOLLOW_3D
        val (targetZoom, targetTilt) = computeDrivingCameraZoomAndTilt(
            speedKph = speedKph,
            distanceToNextManeuverMeters = if (route != null) distanceToNextManeuverMeters else null,
            is3d = is3d,
        )
        val pos = CameraPosition.Builder()
            .target(LatLng(vehicle.lat, vehicle.lon))
            .zoom(targetZoom)
            .bearing(if (is3d) (headingDeg ?: 0f).toDouble() else 0.0)
            .tilt(targetTilt)
            .padding(leftPad, topPad, rightPad, bottomPad)
            .build()
        val update = CameraUpdateFactory.newCameraPosition(pos)
        if (instant) map.moveCamera(update) else map.animateCamera(update, MapDimens.CAMERA_ANIMATION_MS)
        return
    }

    val pts = route?.geometry.orEmpty()
    if (pts.size >= 2) {
        val builder = LatLngBounds.Builder()
        pts.forEach { builder.include(LatLng(it.lat, it.lon)) }
        vehicle?.let { builder.include(LatLng(it.lat, it.lon)) }
        val basePad = (36f * density).toInt()
        val padL = (w * safeMargins.leftFraction).toInt().coerceAtLeast(basePad)
        val padT = (h * safeMargins.topFraction).toInt().coerceAtLeast(basePad)
        val padR = (w * safeMargins.rightFraction).toInt().coerceAtLeast(basePad)
        val padB = (h * safeMargins.bottomFraction).toInt().coerceAtLeast(basePad)
        runCatching {
            val update = CameraUpdateFactory.newLatLngBounds(builder.build(), 0.0, 0.0, padL, padT, padR, padB)
            if (instant) map.moveCamera(update) else map.animateCamera(update, MapDimens.CAMERA_ANIMATION_MS)
        }
    } else if (vehicle != null) {
        val pos = CameraPosition.Builder()
            .target(LatLng(vehicle.lat, vehicle.lon))
            .zoom(MapDimens.FOLLOW_ZOOM - 0.5)
            .bearing(0.0)
            .tilt(0.0)
            .build()
        val update = CameraUpdateFactory.newCameraPosition(pos)
        if (instant) map.moveCamera(update) else map.animateCamera(update, MapDimens.CAMERA_ANIMATION_MS)
    }
}

/** Generates a crisp glowing white maneuver node highlight placed directly on the upcoming intersection. */
private fun createTurnNodeBitmap(accentArgb: Int, density: Float): Bitmap {
    val sizePx = (30f * density).toInt().coerceIn(32, 96)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = sizePx / 2f
    val cy = sizePx / 2f
    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val rgb = accentArgb and 0x00FFFFFF
        shader = RadialGradient(
            cx,
            cy,
            sizePx * 0.5f,
            intArrayOf(0x99000000.toInt() or rgb, 0x00000000),
            floatArrayOf(0.25f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawCircle(cx, cy, sizePx * 0.5f, haloPaint)

    val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ROUTE_CASING_COLOR
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, sizePx * 0.28f, outerPaint)

    val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, sizePx * 0.21f, ringPaint)

    val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentArgb
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, sizePx * 0.11f, corePaint)
    return bmp
}

/** Generates a crisp automotive teardrop pin bitmap (anchored at bottom tip). */
private fun createPinBitmap(colorArgb: Int, density: Float): Bitmap {
    val w = (40f * density).toInt().coerceIn(48, 128)
    val h = (50f * density).toInt().coerceIn(60, 160)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = w / 2f
    val r = w * 0.34f
    val cy = r + 4f * density

    // Soft ground shadow ellipse
    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55000000
        style = Paint.Style.FILL
    }
    canvas.drawOval(cx - r * 0.55f, h - 5f * density, cx + r * 0.55f, h - 1f * density, shadowPaint)

    // Teardrop silhouette
    val pinPath = Path().apply {
        addCircle(cx, cy, r, Path.Direction.CW)
        moveTo(cx - r * 0.78f, cy + r * 0.55f)
        lineTo(cx, h - 3f * density)
        lineTo(cx + r * 0.78f, cy + r * 0.55f)
        close()
    }
    val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeJoin = Paint.Join.ROUND
    }
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorArgb
        style = Paint.Style.FILL
    }
    canvas.drawPath(pinPath, fillPaint)
    canvas.drawPath(pinPath, rimPaint)

    // Inner bright dot
    val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, r * 0.36f, innerPaint)
    return bmp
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
            intArrayOf(0x78000000 or rgb, 0x26000000 or rgb, 0x00000000),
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
