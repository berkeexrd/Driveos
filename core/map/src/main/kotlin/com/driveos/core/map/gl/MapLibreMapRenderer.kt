package com.driveos.core.map.gl

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import com.driveos.core.map.settings.CameraViewPreset
import com.driveos.core.map.settings.MapDetailLevel
import com.driveos.core.map.settings.MapEndpoints
import com.driveos.core.map.settings.MapStylePreset
import com.driveos.core.map.settings.SharedPrefsMapServiceSettings
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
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
import org.maplibre.android.style.sources.GeoJsonOptions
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
 * Cached native MapLibre source and layer handles for a loaded [Style] so per-frame puck and route updates never
 * perform repeated string-keyed style lookups or recreate bitmaps.
 */
private class StyleOverlayHandles(
    val style: Style,
    val altRouteSource: GeoJsonSource?,
    val traveledRouteSource: GeoJsonSource?,
    val routeSource: GeoJsonSource?,
    val nextTurnSource: GeoJsonSource?,
    val destinationSource: GeoJsonSource?,
    val droppedPinSource: GeoJsonSource?,
    val vehicleSource: GeoJsonSource?,
    val vehicleLayer: SymbolLayer?,
    val traveledRouteLayer: LineLayer?,
    val routeGlowLayer: LineLayer?,
    val routeLineLayer: LineLayer?,
) {
    var lastVehicleVisible: Boolean? = null
    var lastVehicleHeadingDeg: Float = Float.NaN
    var lastGeoJsonPuckUpdateMs: Long = 0L
    var lastAppliedAccentArgb: Int? = null
}

/**
 * Interactive 3D MapLibre GL renderer hosted via [AndroidView] in TextureView mode (`textureMode = true`):
 * - Uses a zero-recomposition VSync (`withFrameNanos`) [MapDrivingMotionController] that moves the 3D camera
 *   (`moveCamera`) and vehicle chevron puck in exact 1-to-1 frame lockstep at the display's native 60/90/120 Hz.
 * - Never calls `style.addImage()` during driving frames (icons/colors update only on style load or theme change).
 * - Disables `crossSourceCollisions` so moving the vehicle chevron never forces map-wide street/POI label
 *   collision recalculations on every frame.
 * - Only engages MapLibre's GL-thread `setMaximumFps` sleep throttle when thermally/battery capped below 60 FPS,
 *   letting hardware EGL VSync drive full 60/90/120 FPS without sleep timer-slack frame skips.
 * - Partitions and throttles GeoJSON route updates on [Dispatchers.Default] so the main thread stays clean.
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
    var puckOverlayView by remember { mutableStateOf<VehiclePuckOverlayView?>(null) }
    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var overlayHandles by remember { mutableStateOf<StyleOverlayHandles?>(null) }
    var loadedStyleAsset by remember { mutableStateOf<String?>(null) }
    var renderedAnyFrame by remember { mutableStateOf(false) }
    var lastHandledCommandId by remember { mutableLongStateOf(-1L) }

    val motionController = remember { MapDrivingMotionController() }
    val motionWakeChannel = remember { Channel<Unit>(Channel.CONFLATED) }

    // Remembered remaining-route throttling state (never triggers recomposition).
    val routeTrimState = remember {
        object {
            var lastRouteIdentity: Route? = null
            var lastTrimUptimeMs: Long = 0L
        }
    }

    val targetStyleAsset = resolveStyleAsset(state.mapStyle, state.isNight)
    val rawVehicleLocation = state.snappedLocation ?: state.vehicle?.location
    val rawHeadingDeg = state.snappedBearingDeg ?: state.vehicle?.headingDeg
    val drivingSpeedKph = state.drivingSpeedKph ?: state.vehicle?.speedKph ?: 0f

    val latestCameraViewPreset by rememberUpdatedState(state.cameraViewPreset)

    // Push latest motion targets synchronously with ZERO Compose state writes or extra recompositions.
    SideEffect {
        val woke = motionController.updateInputs(
            location = rawVehicleLocation,
            headingDeg = rawHeadingDeg,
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

    // Unified native-VSync (60/90/120 Hz) driving motion loop: updates camera + vehicle chevron in lockstep
    // and suspends at 0% CPU whenever stationary or in FREE/OVERVIEW mode with a stationary puck.
    LaunchedEffect(mapLibreMap, mapView, overlayHandles, puckOverlayView) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val mv = mapView ?: return@LaunchedEffect
        val handles = overlayHandles ?: return@LaunchedEffect
        val puckOverlay = puckOverlayView

        motionController.invalidateRenderedPuck()
        motionController.invalidateRenderedCamera()
        motionWakeChannel.trySend(Unit)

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

                    if (motionController.pendingSeedFromMap) {
                        map.cancelTransitions()
                        val cur = map.cameraPosition
                        val curTarget = cur.target
                        motionController.seedCameraFromMap(
                            lat = curTarget?.latitude ?: DEFAULT_INITIAL_LAT,
                            lon = curTarget?.longitude ?: DEFAULT_INITIAL_LON,
                            bearingDeg = cur.bearing,
                            zoom = cur.zoom,
                            tilt = cur.tilt,
                            smoothCatchup = true,
                        )
                    }

                    val frame = motionController.step(dtSec)

                    // Move camera FIRST so map.projection reflects the exact frame transform for the puck overlay.
                    if (frame.updateCamera) {
                        applyFollowCameraFrame(map, mv, frame, latestCameraViewPreset)
                    }

                    val useOverlayPuck = puckOverlay != null && frame.hasPuck && frame.isCameraLockedToPuck
                    if (useOverlayPuck) {
                        // Hide MapLibre GeoJSON puck during locked driving so 60 Hz setGeoJson() never clogs
                        // MapLibre's background geojson-vt worker pool on embedded car head units.
                        hideGeoJsonVehiclePuck(handles)
                        updateLockedPuckOverlay(
                            overlay = puckOverlay!!,
                            map = map,
                            mapView = mv,
                            frame = frame,
                            preset = latestCameraViewPreset,
                        )
                    } else {
                        puckOverlay?.hide()
                        if (frame.updatePuck || handles.lastVehicleVisible != frame.hasPuck) {
                            applyVehiclePuckFrame(
                                handles = handles,
                                frame = frame,
                                forceImmediate = handles.lastVehicleVisible != frame.hasPuck || !frame.needsMoreFrames,
                            )
                        }
                    }

                    // Drain any coalesced wake signal that arrived while this frame was running.
                    val extraWake = motionWakeChannel.tryReceive().isSuccess
                    frame.needsMoreFrames || extraWake
                }
            }
        }
    }

    // Watchdog: if MapLibre fails to load style or render even 1 frame on an incompatible GPU/driver, fall back to Lite.
    LaunchedEffect(mapView, overlayHandles, renderedAnyFrame) {
        if (mapView == null) return@LaunchedEffect
        if (overlayHandles != null && renderedAnyFrame) return@LaunchedEffect
        delay(RENDER_WATCHDOG_MS)
        if (overlayHandles == null || !renderedAnyFrame) {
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
            val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    motionController.invalidateRenderedCamera()
                    motionWakeChannel.trySend(Unit)
                }
            }
            mv.addOnLayoutChangeListener(layoutListener)
            syncTo(lifecycleOwner.lifecycle.currentState)
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                mv.removeOnLayoutChangeListener(layoutListener)
                lifecycleOwner.lifecycle.removeObserver(observer)
                if (isResumed) runCatching { mv.onPause() }
                if (isStarted) runCatching { mv.onStop() }
                runCatching { mv.onDestroy() }
            }
        }
    }

    // Only engage MapLibre's GL-thread sleep throttle when capped to <= 30 FPS (severe thermal/power-save).
    // Passing Int.MAX_VALUE above 30 FPS disables MapRenderer's Thread.sleep() so hardware EGL VSync drives
    // native 60/90/120 Hz cleanly without 45-vs-60 Hz beat-judder or timer-slack frame drops.
    LaunchedEffect(mapView, state.maxFps) {
        mapView?.let { mv ->
            val effectiveMaxFps = if (state.maxFps > 30) Int.MAX_VALUE else state.maxFps.coerceIn(1, 30)
            runCatching { mv.setMaximumFps(effectiveMaxFps) }
        }
    }

    // Reload style immediately whenever mapStyle preset or day/night changes (read asset on Dispatchers.IO).
    LaunchedEffect(mapLibreMap, targetStyleAsset, tileJsonUrl) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (loadedStyleAsset == targetStyleAsset && overlayHandles != null) return@LaunchedEffect
        val styleJson = withContext(Dispatchers.IO) {
            loadStyleJson(context, targetStyleAsset, tileJsonUrl)
        }
        if (styleJson == null) {
            onFallbackToLite()
            return@LaunchedEffect
        }
        map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            val handles = installOverlayLayers(style, state.accentArgb, density)
            applyMapDetailVisibility(style, state.mapDetailLevel, state.show3dBuildings)
            loadedStyleAsset = targetStyleAsset
            routeTrimState.lastRouteIdentity = null
            routeTrimState.lastTrimUptimeMs = 0L
            overlayHandles = handles
            if (rawVehicleLocation == null && state.route == null) {
                map.moveCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(LatLng(DEFAULT_INITIAL_LAT, DEFAULT_INITIAL_LON))
                            .zoom(DEFAULT_INITIAL_ZOOM)
                            .tilt(if (state.cameraMode == MapCameraMode.FOLLOW_3D) 48.0 else 0.0)
                            .build(),
                    ),
                )
            }
            motionController.invalidateRenderedPuck()
            motionWakeChannel.trySend(Unit)
            onMapReady()
        }
    }

    // Live map detail & 3D buildings toggle (zero style reload).
    LaunchedEffect(overlayHandles, state.mapDetailLevel, state.show3dBuildings) {
        val handles = overlayHandles ?: return@LaunchedEffect
        if (!handles.style.isFullyLoaded) return@LaunchedEffect
        applyMapDetailVisibility(handles.style, state.mapDetailLevel, state.show3dBuildings)
    }

    // 1. Update tinted icons & route accent colors ONLY when the loaded style or accent color actually changes.
    LaunchedEffect(overlayHandles, puckOverlayView, state.accentArgb) {
        val handles = overlayHandles ?: return@LaunchedEffect
        if (handles.lastAppliedAccentArgb == state.accentArgb) {
            puckOverlayView?.ensureAccent(state.accentArgb, density)
            return@LaunchedEffect
        }
        val (chevronBmp, pinBmp, turnBmp) = withContext(Dispatchers.Default) {
            Triple(
                createChevronBitmap(state.accentArgb, density),
                createPinBitmap(state.accentArgb, density),
                createTurnNodeBitmap(state.accentArgb, density),
            )
        }
        puckOverlayView?.setChevronBitmap(chevronBmp, state.accentArgb)
        if (!handles.style.isFullyLoaded) return@LaunchedEffect
        handles.style.addImage(VEHICLE_ICON_ID, chevronBmp)
        handles.style.addImage(DESTINATION_ICON_ID, pinBmp)
        handles.style.addImage(NEXT_TURN_ICON_ID, turnBmp)
        handles.traveledRouteLayer?.setProperties(PropertyFactory.lineColor(state.accentArgb))
        handles.routeGlowLayer?.setProperties(PropertyFactory.lineColor(state.accentArgb))
        handles.routeLineLayer?.setProperties(PropertyFactory.lineColor(state.accentArgb))
        handles.lastAppliedAccentArgb = state.accentArgb
    }

    // 2. Alternative routes (uploaded once per route calculation, serialized off the main thread).
    LaunchedEffect(overlayHandles, state.alternativeRoutes) {
        val handles = overlayHandles ?: return@LaunchedEffect
        val altSource = handles.altRouteSource ?: return@LaunchedEffect
        val collection = withContext(Dispatchers.Default) {
            val features = state.alternativeRoutes.mapIndexedNotNull { idx, alt ->
                if (alt.geometry.size < 2) {
                    null
                } else {
                    Feature.fromGeometry(LineString.fromLngLats(alt.geometry.map { Point.fromLngLat(it.lon, it.lat) })).apply {
                        addNumberProperty(ALT_ROUTE_INDEX_PROP, idx)
                    }
                }
            }
            FeatureCollection.fromFeatures(features)
        }
        if (!handles.style.isFullyLoaded) return@LaunchedEffect
        altSource.setGeoJson(collection)
    }

    // 3. Full route (faded traveled trail) & destination pin (uploaded ONCE per route!).
    LaunchedEffect(overlayHandles, state.route) {
        val handles = overlayHandles ?: return@LaunchedEffect
        if (!handles.style.isFullyLoaded) return@LaunchedEffect
        val route = state.route
        val fullPts = route?.geometry
        if (fullPts.isNullOrEmpty() || fullPts.size < 2) {
            routeTrimState.lastRouteIdentity = null
            routeTrimState.lastTrimUptimeMs = 0L
            handles.traveledRouteSource?.setGeoJson(EMPTY_COLLECTION)
            handles.routeSource?.setGeoJson(EMPTY_COLLECTION)
            handles.destinationSource?.setGeoJson(EMPTY_COLLECTION)
        } else {
            val (fullLineFeature, destFeature) = withContext(Dispatchers.Default) {
                val lngLats = fullPts.map { Point.fromLngLat(it.lon, it.lat) }
                val line = Feature.fromGeometry(LineString.fromLngLats(lngLats))
                val end = fullPts.last()
                val dest = Feature.fromGeometry(Point.fromLngLat(end.lon, end.lat))
                line to dest
            }
            if (!handles.style.isFullyLoaded) return@LaunchedEffect
            handles.traveledRouteSource?.setGeoJson(fullLineFeature)
            handles.destinationSource?.setGeoJson(destFeature)
            // Immediately draw full route before trimmed geometry arrives.
            if (routeTrimState.lastRouteIdentity !== route) {
                handles.routeSource?.setGeoJson(fullLineFeature)
                routeTrimState.lastRouteIdentity = route
                routeTrimState.lastTrimUptimeMs = 0L
            }
        }
    }

    // 4. Remaining route trimming (throttled to <= ~1.3 Hz and built on Dispatchers.Default so MapLibre's
    // GeoJSON vector-tile worker never saturates during driving).
    LaunchedEffect(overlayHandles, state.route, state.remainingRouteGeometry) {
        val handles = overlayHandles ?: return@LaunchedEffect
        val route = state.route ?: return@LaunchedEffect
        val activePts = state.remainingRouteGeometry?.takeIf { it.size >= 2 } ?: route.geometry
        if (activePts.size < 2) return@LaunchedEffect

        val nowMs = SystemClock.uptimeMillis()
        val isFreshRoute = routeTrimState.lastRouteIdentity !== route || routeTrimState.lastTrimUptimeMs == 0L
        if (!isFreshRoute && nowMs - routeTrimState.lastTrimUptimeMs < ROUTE_TRIM_MIN_INTERVAL_MS) {
            return@LaunchedEffect
        }
        val feature = withContext(Dispatchers.Default) {
            Feature.fromGeometry(LineString.fromLngLats(activePts.map { Point.fromLngLat(it.lon, it.lat) }))
        }
        if (!handles.style.isFullyLoaded) return@LaunchedEffect
        handles.routeSource?.setGeoJson(feature)
        routeTrimState.lastRouteIdentity = route
        routeTrimState.lastTrimUptimeMs = SystemClock.uptimeMillis()
    }

    // 5. On-map next-turn highlight node (only updates when the upcoming maneuver actually changes).
    LaunchedEffect(overlayHandles, state.route, state.nextManeuverLocation) {
        val handles = overlayHandles ?: return@LaunchedEffect
        if (!handles.style.isFullyLoaded) return@LaunchedEffect
        val turnSource = handles.nextTurnSource ?: return@LaunchedEffect
        val loc = state.nextManeuverLocation
        if (loc != null && state.route != null) {
            turnSource.setGeoJson(Feature.fromGeometry(Point.fromLngLat(loc.lon, loc.lat)))
        } else {
            turnSource.setGeoJson(EMPTY_COLLECTION)
        }
    }

    // 6. Dropped pin (only updates when the user drops or clears a pin).
    LaunchedEffect(overlayHandles, state.droppedPin) {
        val handles = overlayHandles ?: return@LaunchedEffect
        if (!handles.style.isFullyLoaded) return@LaunchedEffect
        val pinSource = handles.droppedPinSource ?: return@LaunchedEffect
        val pin = state.droppedPin
        if (pin == null) {
            pinSource.setGeoJson(EMPTY_COLLECTION)
        } else {
            pinSource.setGeoJson(Feature.fromGeometry(Point.fromLngLat(pin.lon, pin.lat)))
        }
    }

    // 7. Full-route OVERVIEW bounds fitting (runs ONLY on entering OVERVIEW or route/margin changes, NEVER per GPS tick!).
    LaunchedEffect(mapLibreMap, overlayHandles, state.cameraMode, state.route, state.safeMargins) {
        if (state.cameraMode != MapCameraMode.OVERVIEW) return@LaunchedEffect
        val map = mapLibreMap ?: return@LaunchedEffect
        val mv = mapView ?: return@LaunchedEffect
        applyOverviewCamera(
            map = map,
            mapView = mv,
            route = state.route,
            vehicle = rawVehicleLocation,
            safeMargins = state.safeMargins,
            density = density,
        )
    }

    // 8. One-shot camera commands (Zoom +/-, Recenter, FocusPoint).
    LaunchedEffect(mapLibreMap, state.cameraCommand) {
        val cmd = state.cameraCommand ?: return@LaunchedEffect
        if (cmd.id == lastHandledCommandId) return@LaunchedEffect
        val map = mapLibreMap ?: return@LaunchedEffect
        lastHandledCommandId = cmd.id
        when (val action = cmd.action) {
            MapCameraAction.ZoomIn -> {
                if (motionController.currentCameraMode == MapCameraMode.FOLLOW_3D ||
                    motionController.currentCameraMode == MapCameraMode.FOLLOW_2D
                ) {
                    motionController.adjustFollowZoom(1.0)
                    motionWakeChannel.trySend(Unit)
                } else {
                    val nextZoom = (map.cameraPosition.zoom + 1.0).coerceAtMost(18.5)
                    map.easeCamera(CameraUpdateFactory.zoomTo(nextZoom), 260)
                }
            }
            MapCameraAction.ZoomOut -> {
                if (motionController.currentCameraMode == MapCameraMode.FOLLOW_3D ||
                    motionController.currentCameraMode == MapCameraMode.FOLLOW_2D
                ) {
                    motionController.adjustFollowZoom(-1.0)
                    motionWakeChannel.trySend(Unit)
                } else {
                    val nextZoom = (map.cameraPosition.zoom - 1.0).coerceAtLeast(2.5)
                    map.easeCamera(CameraUpdateFactory.zoomTo(nextZoom), 260)
                }
            }
            MapCameraAction.Recenter -> {
                val targetMode = if (state.cameraMode == MapCameraMode.FOLLOW_2D) {
                    MapCameraMode.FOLLOW_2D
                } else {
                    MapCameraMode.FOLLOW_3D
                }
                if (rawVehicleLocation != null) {
                    motionController.requestRecenter(targetMode)
                    motionWakeChannel.trySend(Unit)
                } else {
                    val pos = CameraPosition.Builder()
                        .target(LatLng(DEFAULT_INITIAL_LAT, DEFAULT_INITIAL_LON))
                        .zoom(DEFAULT_INITIAL_ZOOM)
                        .bearing(0.0)
                        .tilt(if (targetMode == MapCameraMode.FOLLOW_3D) 35.0 else 0.0)
                        .build()
                    map.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 450)
                }
            }
            is MapCameraAction.FocusPoint -> {
                val pos = CameraPosition.Builder()
                    .target(LatLng(action.point.lat, action.point.lon))
                    .zoom(action.zoom)
                    .tilt(0.0)
                    .bearing(0.0)
                    .build()
                map.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 450)
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            runCatching {
                MapLibre.getInstance(ctx.applicationContext)
                val options = MapLibreMapOptions.createFromAttributes(ctx).apply {
                    textureMode(true)
                    // Prevent moving the vehicle puck from triggering map-wide street/POI label collision passes every frame.
                    crossSourceCollisions(false)
                    // Prefetch 1 adjacent zoom ring ahead of the car without overloading 4 GB head-unit memory/CPU.
                    setPrefetchZoomDelta(1)
                    camera(
                        CameraPosition.Builder()
                            .target(LatLng(DEFAULT_INITIAL_LAT, DEFAULT_INITIAL_LON))
                            .zoom(DEFAULT_INITIAL_ZOOM)
                            .tilt(35.0)
                            .build(),
                    )
                }
                val container = FrameLayout(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
                val mv = MapView(ctx, options).also { mv ->
                    mv.layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    mv.onCreate(null)
                    val initialFps = if (state.maxFps > 30) Int.MAX_VALUE else state.maxFps.coerceIn(1, 30)
                    mv.setMaximumFps(initialFps)
                    lateinit var firstFrameListener: MapView.OnDidFinishRenderingFrameListener
                    firstFrameListener = MapView.OnDidFinishRenderingFrameListener { _, _, _ ->
                        renderedAnyFrame = true
                        mv.removeOnDidFinishRenderingFrameListener(firstFrameListener)
                    }
                    mv.addOnDidFinishRenderingFrameListener(firstFrameListener)
                    mv.getMapAsync { map ->
                        runCatching { map.setMaxPitchPreference(65.0) }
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
                                // Yield immediately on the touch frame and wake the VSync loop to hand off puck rendering.
                                motionController.onUserGestureImmediate()
                                motionWakeChannel.trySend(Unit)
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
                val overlay = VehiclePuckOverlayView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    ensureAccent(state.accentArgb, density)
                }
                puckOverlayView = overlay
                container.addView(mv)
                container.addView(overlay)
                container
            }.getOrElse {
                onFallbackToLite()
                View(ctx)
            }
        },
    )
}

private const val DEFAULT_INITIAL_LAT = 41.0151
private const val DEFAULT_INITIAL_LON = 28.9795
private const val DEFAULT_INITIAL_ZOOM = 14.2
private const val RENDER_WATCHDOG_MS = 12_000L
private const val ROUTE_TRIM_MIN_INTERVAL_MS = 2_500L
private const val VEHICLE_GEOJSON_MIN_INTERVAL_MS = 50L

private val EMPTY_COLLECTION: FeatureCollection = FeatureCollection.fromFeatures(emptyList())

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
private const val ROUTE_ARROWS_LAYER_ID = "driveos-route-arrows"
private const val ROUTE_ARROW_ICON_ID = "driveos-route-arrow-chevron"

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

private fun lightweightPointSourceOptions(): GeoJsonOptions =
    GeoJsonOptions().withMaxZoom(16).withBuffer(0).withTolerance(0f)

private fun routeLineSourceOptions(): GeoJsonOptions =
    GeoJsonOptions().withMaxZoom(15).withBuffer(32).withTolerance(0.5f)

internal const val ONEWAY_ARROWS_LAYER_ID = "road-oneway-arrows"

internal val PREFERRED_ROUTE_LABEL_ANCHORS: List<String> = listOf(
    "water-label-sea",
    "water-label-point",
    "water-label",
    "water-label-line",
    "waterway-label",
    "housenumber-label",
    "road-label-major",
    "road-label-minor",
    "highway-shield",
    "highway-shield-motorway",
)

internal val STANDARD_DETAIL_LAYER_IDS: List<String> = listOf(
    "poi-major",
    "poi-dam-ferry",
    "mountain-peak-label",
    "aerodrome-label",
    "housenumber-label",
    ONEWAY_ARROWS_LAYER_ID,
    "road-label-minor",
    "waterway-label",
    "ferry-label",
    "building-2d",
    "landuse-residential",
    "landuse-commercial",
    "landuse-campus",
    "landuse-sport",
    "park-outline",
)

/** Finds the lowest label/symbol layer in the loaded map style so route lines render underneath all water, road & place names. */
private fun findFirstLabelLayerId(style: Style): String? {
    for (id in PREFERRED_ROUTE_LABEL_ANCHORS) {
        if (style.getLayer(id) != null) return id
    }
    return style.layers.firstOrNull { it is SymbolLayer && it.id != ONEWAY_ARROWS_LAYER_ID }?.id
}

private fun applyMapDetailVisibility(
    style: Style,
    detailLevel: MapDetailLevel,
    show3dBuildings: Boolean,
) {
    if (!style.isFullyLoaded) return
    fun setVisible(layerId: String, visible: Boolean) {
        style.getLayer(layerId)?.setProperties(
            PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE),
        )
    }
    val notMinimal = detailLevel != MapDetailLevel.MINIMAL
    setVisible("poi-detail", detailLevel == MapDetailLevel.DETAILED)
    for (layerId in STANDARD_DETAIL_LAYER_IDS) {
        setVisible(layerId, notMinimal)
    }
    setVisible("building-3d", show3dBuildings && notMinimal)
}

private fun installOverlayLayers(style: Style, accentArgb: Int, density: Float): StyleOverlayHandles {
    val firstLabelLayerId = findFirstLabelLayerId(style)
    fun addRouteLayer(layer: org.maplibre.android.style.layers.Layer) {
        if (firstLabelLayerId != null) {
            style.addLayerBelow(layer, firstLabelLayerId)
        } else {
            style.addLayer(layer)
        }
    }

    // 1. Alternative routes underneath the primary route and underneath all road labels
    if (style.getSource(ALT_ROUTE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ALT_ROUTE_SOURCE_ID, routeLineSourceOptions()))
    }
    if (style.getLayer(ALT_ROUTE_CASING_LAYER_ID) == null) {
        addRouteLayer(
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
        addRouteLayer(
            LineLayer(ALT_ROUTE_LINE_LAYER_ID, ALT_ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(ALT_ROUTE_LINE_COLOR),
                PropertyFactory.lineOpacity(0.75f),
                PropertyFactory.lineWidth(MapDimens.ROUTE_LINE_DP - 1.5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }

    // 2. Subtle traveled route trail behind vehicle (underneath labels)
    if (style.getSource(TRAVELED_ROUTE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(TRAVELED_ROUTE_SOURCE_ID, routeLineSourceOptions()))
    }
    if (style.getLayer(TRAVELED_ROUTE_LAYER_ID) == null) {
        addRouteLayer(
            LineLayer(TRAVELED_ROUTE_LAYER_ID, TRAVELED_ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(accentArgb),
                PropertyFactory.lineOpacity(0.24f),
                PropertyFactory.lineWidth(MapDimens.ROUTE_LINE_DP),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }

    // 3. Glowing remaining route ahead + directional flow arrows (all strictly underneath road & street labels)
    if (style.getSource(ROUTE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID, routeLineSourceOptions()))
    }
    if (style.getLayer(ROUTE_GLOW_LAYER_ID) == null) {
        addRouteLayer(
            LineLayer(ROUTE_GLOW_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(accentArgb),
                PropertyFactory.lineOpacity(0.24f),
                PropertyFactory.lineWidth(MapDimens.ROUTE_CASING_DP + 5f),
                PropertyFactory.lineBlur(2.5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }
    if (style.getLayer(ROUTE_CASING_LAYER_ID) == null) {
        addRouteLayer(
            LineLayer(ROUTE_CASING_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(ROUTE_CASING_COLOR),
                PropertyFactory.lineWidth(MapDimens.ROUTE_CASING_DP),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }
    if (style.getLayer(ROUTE_LINE_LAYER_ID) == null) {
        addRouteLayer(
            LineLayer(ROUTE_LINE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(accentArgb),
                PropertyFactory.lineWidth(MapDimens.ROUTE_LINE_DP),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }
    style.addImage(ROUTE_ARROW_ICON_ID, createRouteArrowBitmap(density))
    if (style.getLayer(ROUTE_ARROWS_LAYER_ID) == null) {
        addRouteLayer(
            SymbolLayer(ROUTE_ARROWS_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(92f),
                PropertyFactory.iconImage(ROUTE_ARROW_ICON_ID),
                PropertyFactory.iconSize(0.75f),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
    }

    // 4. On-map next-turn highlight node (above labels so junctions & forks stand out clearly)
    if (style.getSource(NEXT_TURN_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(NEXT_TURN_SOURCE_ID, lightweightPointSourceOptions()))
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
        style.addSource(GeoJsonSource(DESTINATION_SOURCE_ID, lightweightPointSourceOptions()))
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
        style.addSource(GeoJsonSource(DROPPED_PIN_SOURCE_ID, lightweightPointSourceOptions()))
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

    // 7. Vehicle chevron puck on top of all route and label layers
    if (style.getSource(VEHICLE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(VEHICLE_SOURCE_ID, lightweightPointSourceOptions()))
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

    return StyleOverlayHandles(
        style = style,
        altRouteSource = style.getSourceAs(ALT_ROUTE_SOURCE_ID),
        traveledRouteSource = style.getSourceAs(TRAVELED_ROUTE_SOURCE_ID),
        routeSource = style.getSourceAs(ROUTE_SOURCE_ID),
        nextTurnSource = style.getSourceAs(NEXT_TURN_SOURCE_ID),
        destinationSource = style.getSourceAs(DESTINATION_SOURCE_ID),
        droppedPinSource = style.getSourceAs(DROPPED_PIN_SOURCE_ID),
        vehicleSource = style.getSourceAs(VEHICLE_SOURCE_ID),
        vehicleLayer = style.getLayerAs(VEHICLE_LAYER_ID),
        traveledRouteLayer = style.getLayerAs(TRAVELED_ROUTE_LAYER_ID),
        routeGlowLayer = style.getLayerAs(ROUTE_GLOW_LAYER_ID),
        routeLineLayer = style.getLayerAs(ROUTE_LINE_LAYER_ID),
    ).apply {
        lastAppliedAccentArgb = accentArgb
    }
}

private fun hideGeoJsonVehiclePuck(handles: StyleOverlayHandles) {
    if (!handles.style.isFullyLoaded) return
    if (handles.lastVehicleVisible != false) {
        handles.vehicleLayer?.setProperties(PropertyFactory.visibility(Property.NONE))
        handles.lastVehicleVisible = false
    }
}

private fun applyVehiclePuckFrame(
    handles: StyleOverlayHandles,
    frame: DrivingMotionFrame,
    forceImmediate: Boolean = false,
) {
    if (!handles.style.isFullyLoaded) return
    val source = handles.vehicleSource ?: return
    val layer = handles.vehicleLayer
    if (!frame.hasPuck) {
        source.setGeoJson(EMPTY_COLLECTION)
        if (handles.lastVehicleVisible != false) {
            layer?.setProperties(PropertyFactory.visibility(Property.NONE))
            handles.lastVehicleVisible = false
        }
    } else {
        val nowMs = SystemClock.uptimeMillis()
        if (forceImmediate || nowMs - handles.lastGeoJsonPuckUpdateMs >= VEHICLE_GEOJSON_MIN_INTERVAL_MS) {
            source.setGeoJson(Point.fromLngLat(frame.puckLon, frame.puckLat))
            handles.lastGeoJsonPuckUpdateMs = nowMs
        }
        val headingChanged = handles.lastVehicleHeadingDeg.isNaN() ||
            kotlin.math.abs(com.driveos.core.map.geo.AngleMath.shortestDelta(handles.lastVehicleHeadingDeg, frame.puckHeadingDeg)) > 0.12f
        if (handles.lastVehicleVisible != true) {
            layer?.setProperties(
                PropertyFactory.visibility(Property.VISIBLE),
                PropertyFactory.iconRotate(frame.puckHeadingDeg),
            )
            handles.lastVehicleVisible = true
            handles.lastVehicleHeadingDeg = frame.puckHeadingDeg
        } else if (headingChanged) {
            layer?.setProperties(PropertyFactory.iconRotate(frame.puckHeadingDeg))
            handles.lastVehicleHeadingDeg = frame.puckHeadingDeg
        }
    }
}

private fun resolveEffectiveAnchorY(
    mapView: MapView,
    frame: DrivingMotionFrame,
    preset: CameraViewPreset,
): Float {
    val w = mapView.width
    val h = mapView.height
    // In 3D cockpit driving on landscape head units, place the vehicle lower on screen so ~73% ahead shows forks & exits.
    return if (w > h && frame.camTilt >= 30.0) {
        when (preset) {
            CameraViewPreset.CLOSE_3D -> frame.anchorYFraction.coerceAtLeast(0.73f)
            CameraViewPreset.BALANCED_3D -> frame.anchorYFraction.coerceAtLeast(0.69f)
            CameraViewPreset.WIDE -> frame.anchorYFraction
        }
    } else {
        frame.anchorYFraction
    }
}

private fun updateLockedPuckOverlay(
    overlay: VehiclePuckOverlayView,
    map: MapLibreMap,
    mapView: MapView,
    frame: DrivingMotionFrame,
    preset: CameraViewPreset,
) {
    val w = mapView.width
    val h = mapView.height
    if (w <= 0 || h <= 0) return
    val effectiveAnchorY = resolveEffectiveAnchorY(mapView, frame, preset)
    val projected = runCatching {
        map.projection.toScreenLocation(LatLng(frame.puckLat, frame.puckLon))
    }.getOrNull()
    val px = if (projected != null && projected.x.isFinite() && projected.x in -w * 0.25f..w * 1.25f) {
        projected.x
    } else {
        w * frame.anchorXFraction
    }
    val py = if (projected != null && projected.y.isFinite() && projected.y in -h * 0.25f..h * 1.25f) {
        projected.y
    } else {
        h * effectiveAnchorY
    }
    val relHeadingDeg = com.driveos.core.map.geo.AngleMath.shortestDelta(
        frame.camBearingDeg.toFloat(),
        frame.puckHeadingDeg,
    )
    overlay.updatePose(px, py, relHeadingDeg)
}

/**
 * Zero-latency hardware-accelerated overlay view that draws the vehicle chevron during locked 3D/2D follow.
 * Eliminates 60 Hz MapLibre `GeoJsonSource.setGeoJson()` worker-thread contention and async tile stutter on
 * embedded Android head units while passing all touch gestures straight through to the underlying [MapView].
 */
private class VehiclePuckOverlayView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var chevronBitmap: Bitmap? = null
    private var bitmapAccentArgb: Int? = null
    private var shown = false
    private var screenX = 0f
    private var screenY = 0f
    private var rotationDeg = 0f

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun ensureAccent(accentArgb: Int, density: Float) {
        if (chevronBitmap != null && bitmapAccentArgb == accentArgb) return
        chevronBitmap = createChevronBitmap(accentArgb, density)
        bitmapAccentArgb = accentArgb
        if (shown) invalidate()
    }

    fun setChevronBitmap(bitmap: Bitmap, accentArgb: Int) {
        chevronBitmap = bitmap
        bitmapAccentArgb = accentArgb
        if (shown) invalidate()
    }

    fun updatePose(x: Float, y: Float, rotDeg: Float) {
        val changed = !shown ||
            kotlin.math.abs(x - screenX) > 0.2f ||
            kotlin.math.abs(y - screenY) > 0.2f ||
            kotlin.math.abs(rotDeg - rotationDeg) > 0.12f
        if (!changed) return
        shown = true
        screenX = x
        screenY = y
        rotationDeg = rotDeg
        invalidate()
    }

    fun hide() {
        if (!shown) return
        shown = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!shown) return
        val bmp = chevronBitmap ?: return
        canvas.save()
        canvas.translate(screenX, screenY)
        canvas.rotate(rotationDeg)
        canvas.drawBitmap(bmp, -bmp.width * 0.5f, -bmp.height * 0.5f, paint)
        canvas.restore()
    }
}

private fun applyFollowCameraFrame(
    map: MapLibreMap,
    mapView: MapView,
    frame: DrivingMotionFrame,
    preset: CameraViewPreset,
) {
    val w = mapView.width
    val h = mapView.height
    val effectiveAnchorY = resolveEffectiveAnchorY(mapView, frame, preset)
    val leftPad = if (w > 0) (w * (frame.anchorXFraction - 0.5f) * 2f).coerceAtLeast(0f).toDouble() else 0.0
    val rightPad = if (w > 0) (w * (0.5f - frame.anchorXFraction) * 2f).coerceAtLeast(0f).toDouble() else 0.0
    val topPad = if (h > 0) (h * (effectiveAnchorY - 0.5f) * 2f).coerceAtLeast(0f).toDouble() else 0.0
    val bottomPad = if (h > 0) (h * (0.5f - effectiveAnchorY) * 2f).coerceAtLeast(0f).toDouble() else 0.0
    val pos = CameraPosition.Builder()
        .target(LatLng(frame.camLat, frame.camLon))
        .zoom(frame.camZoom)
        .bearing(frame.camBearingDeg)
        .tilt(frame.camTilt)
        .padding(leftPad, topPad, rightPad, bottomPad)
        .build()
    map.moveCamera(CameraUpdateFactory.newCameraPosition(pos))
}

private fun applyOverviewCamera(
    map: MapLibreMap,
    mapView: MapView,
    route: Route?,
    vehicle: GeoPoint?,
    safeMargins: MapSafeMargins,
    density: Float,
) {
    val w = mapView.width.coerceAtLeast(0)
    val h = mapView.height.coerceAtLeast(0)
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
            map.easeCamera(update, 500)
        }
    } else if (vehicle != null) {
        val pos = CameraPosition.Builder()
            .target(LatLng(vehicle.lat, vehicle.lon))
            .zoom(MapDimens.FOLLOW_ZOOM - 0.5)
            .bearing(0.0)
            .tilt(0.0)
            .build()
        map.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 450)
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

/**
 * Generates a crisp forward-pointing chevron (`>` along +X) placed along the active route line
 * (`SYMBOL_PLACEMENT_LINE`) so fork and roundabout travel direction is unmistakable at a glance.
 */
private fun createRouteArrowBitmap(density: Float): Bitmap {
    val sizePx = (20f * density).toInt().coerceIn(20, 64)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = sizePx * 0.5f
    val cy = sizePx * 0.5f
    val halfW = sizePx * 0.24f
    val halfH = sizePx * 0.30f

    val path = Path().apply {
        moveTo(cx - halfW * 0.7f, cy - halfH)
        lineTo(cx + halfW, cy)
        lineTo(cx - halfW * 0.7f, cy + halfH)
    }
    val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0x660F2A66
    }
    val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xEEFFFFFF.toInt()
    }
    canvas.drawPath(path, casingPaint)
    canvas.drawPath(path, arrowPaint)
    return bmp
}
