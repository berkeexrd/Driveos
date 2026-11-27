package com.driveos.core.map.lite

import android.content.Context
import androidx.compose.runtime.Immutable
import com.driveos.core.map.MapDimens
import com.driveos.core.map.geo.WebMercator
import com.driveos.core.map.mvt.GeomType
import com.driveos.core.map.mvt.MvtDecoder
import com.driveos.core.map.mvt.VectorTile
import com.driveos.core.map.mvt.VectorTileLayer
import com.driveos.core.map.tiles.AssetFixtureTileSource
import com.driveos.core.map.tiles.OpenFreeMapTileSource
import com.driveos.core.map.tiles.TileSource
import com.driveos.core.model.GeoPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Screen-space vector geometry projected from decoded OpenMapTiles MVT tiles.
 * Consumed by Mode D Car App surface adapters (`:automotive` / `:app`).
 */
@Immutable
data class ProjectedViewportVectors(
    val waterPolygons: List<List<Pair<Float, Float>>> = emptyList(),
    val parkPolygons: List<List<Pair<Float, Float>>> = emptyList(),
    val buildingPolygons: List<List<Pair<Float, Float>>> = emptyList(),
    val minorRoads: List<List<Pair<Float, Float>>> = emptyList(),
    val majorRoads: List<List<Pair<Float, Float>>> = emptyList(),
) {
    val isEmpty: Boolean
        get() = waterPolygons.isEmpty() &&
            parkPolygons.isEmpty() &&
            buildingPolygons.isEmpty() &&
            minorRoads.isEmpty() &&
            majorRoads.isEmpty()
}

/**
 * Projects real OpenMapTiles MVT vector tiles around a [GeoPoint] into viewport screen coordinates
 * using [LiteCamera] + [MvtDecoder] + [OpenFreeMapTileSource] (with [AssetFixtureTileSource] offline fallback).
 */
@Singleton
class MvtViewportProjector(
    private val primarySource: TileSource,
    private val fallbackSource: TileSource? = null,
    private val zoom: Double = MapDimens.FOLLOW_ZOOM,
    private val density: Float = 1f,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        primarySource = OpenFreeMapTileSource.shared(context.applicationContext),
        fallbackSource = AssetFixtureTileSource(context.applicationContext),
        zoom = MapDimens.FOLLOW_ZOOM,
        density = context.resources.displayMetrics.density.coerceAtLeast(1f),
    )

    private val decodedCache = object : LinkedHashMap<String, VectorTile>(CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VectorTile>?): Boolean =
            size > CACHE_ENTRIES
    }

    /**
     * Loads and projects all visible vector layers for the given viewport, returning `null` when
     * no tile data is available from either the primary or fallback source.
     */
    suspend fun projectViewport(
        center: GeoPoint,
        widthPx: Int,
        heightPx: Int,
        bearingDeg: Float,
    ): ProjectedViewportVectors? {
        if (widthPx <= 0 || heightPx <= 0) return null

        val tileSizePx = WebMercator.TILE_SIZE * density
        val camera = LiteCamera(
            centerX = WebMercator.x(center.lon),
            centerY = WebMercator.y(center.lat),
            zoom = zoom,
            bearingDeg = bearingDeg,
            anchorX = widthPx / 2f,
            anchorY = heightPx * 0.62f,
            tileSizePx = tileSizePx,
        )

        val maxTileZoom = primarySource.maxZoom.coerceAtLeast(fallbackSource?.maxZoom ?: 0)
        val tiles = camera.visibleTiles(widthPx.toFloat(), heightPx.toFloat(), maxTileZoom)
        if (tiles.isEmpty()) return null

        val water = ArrayList<List<Pair<Float, Float>>>()
        val parks = ArrayList<List<Pair<Float, Float>>>()
        val buildings = ArrayList<List<Pair<Float, Float>>>()
        val minorRoads = ArrayList<List<Pair<Float, Float>>>()
        val majorRoads = ArrayList<List<Pair<Float, Float>>>()

        val ws = camera.worldSizePx
        val rad = -camera.bearingDeg * PI / 180.0
        val cosR = cos(rad)
        val sinR = sin(rad)
        val minX = -CLIP_MARGIN_PX
        val minY = -CLIP_MARGIN_PX
        val maxX = widthPx + CLIP_MARGIN_PX
        val maxY = heightPx + CLIP_MARGIN_PX

        for (tile in tiles) {
            val decoded = loadDecodedTile(tile.z, tile.x, tile.y) ?: continue
            val n = 1 shl tile.z
            val tilePx = camera.tileSizePx * 2.0.pow(camera.zoom - tile.z)
            val originX = (tile.x.toDouble() / n - camera.centerX) * ws
            val originY = (tile.y.toDouble() / n - camera.centerY) * ws

            fun projectParts(
                layer: VectorTileLayer,
                parts: List<IntArray>,
                minCoords: Int,
                out: MutableList<List<Pair<Float, Float>>>,
            ) {
                val scale = tilePx / layer.extent.toDouble()
                for (coords in parts) {
                    if (coords.size < minCoords) continue
                    val pts = ArrayList<Pair<Float, Float>>(coords.size / 2)
                    var anyVisible = false
                    var i = 0
                    while (i < coords.size) {
                        val dx = originX + coords[i] * scale
                        val dy = originY + coords[i + 1] * scale
                        val sx = (camera.anchorX + dx * cosR - dy * sinR).toFloat()
                        val sy = (camera.anchorY + dx * sinR + dy * cosR).toFloat()
                        if (!anyVisible && sx in minX..maxX && sy in minY..maxY) {
                            anyVisible = true
                        }
                        pts += sx to sy
                        i += 2
                    }
                    if (anyVisible) out += pts
                }
            }

            decoded["water"]?.let { layer ->
                for (f in layer.features) {
                    if (f.type == GeomType.POLYGON) projectParts(layer, f.geometry, 6, water)
                }
            }
            decoded["landcover"]?.let { layer ->
                for (f in layer.features) {
                    if (f.type == GeomType.POLYGON && (f.property("class") as? String) in PARK_LANDCOVER) {
                        projectParts(layer, f.geometry, 6, parks)
                    }
                }
            }
            decoded["park"]?.let { layer ->
                for (f in layer.features) {
                    if (f.type == GeomType.POLYGON) projectParts(layer, f.geometry, 6, parks)
                }
            }
            decoded["building"]?.let { layer ->
                for (f in layer.features) {
                    if (f.type == GeomType.POLYGON) projectParts(layer, f.geometry, 6, buildings)
                }
            }
            decoded["transportation"]?.let { layer ->
                for (f in layer.features) {
                    if (f.type != GeomType.LINESTRING) continue
                    if (f.property("brunnel") == "tunnel") continue
                    when (f.property("class") as? String) {
                        in MAJOR_ROADS -> projectParts(layer, f.geometry, 4, majorRoads)
                        in MINOR_ROADS -> projectParts(layer, f.geometry, 4, minorRoads)
                    }
                }
            }
        }

        val result = ProjectedViewportVectors(
            waterPolygons = water,
            parkPolygons = parks,
            buildingPolygons = buildings,
            minorRoads = minorRoads,
            majorRoads = majorRoads,
        )
        return result.takeUnless { it.isEmpty }
    }

    private suspend fun loadDecodedTile(z: Int, x: Int, y: Int): VectorTile? {
        val primaryKey = "${primarySource.id}|$z/$x/$y"
        synchronized(decodedCache) { decodedCache[primaryKey] }?.let { return it }

        val primaryBytes = primarySource.loadTile(z, x, y)?.takeIf { it.isNotEmpty() }
        if (primaryBytes != null) {
            val decoded = withContext(Dispatchers.Default) {
                runCatching { MvtDecoder.decode(primaryBytes, TileGeometryBuilder.SOURCE_LAYERS) }.getOrNull()
            } ?: return null
            synchronized(decodedCache) { decodedCache[primaryKey] = decoded }
            return decoded
        }

        val fallback = fallbackSource ?: return null
        val fallbackKey = "${fallback.id}|$z/$x/$y"
        synchronized(decodedCache) { decodedCache[fallbackKey] }?.let { return it }

        val fallbackBytes = fallback.loadTile(z, x, y)?.takeIf { it.isNotEmpty() } ?: return null
        val decoded = withContext(Dispatchers.Default) {
            runCatching { MvtDecoder.decode(fallbackBytes, TileGeometryBuilder.SOURCE_LAYERS) }.getOrNull()
        } ?: return null
        synchronized(decodedCache) { decodedCache[fallbackKey] = decoded }
        return decoded
    }

    companion object {
        private const val CACHE_ENTRIES = 24
        private const val CLIP_MARGIN_PX = 160f
        private val MAJOR_ROADS = setOf("motorway", "trunk", "primary", "secondary", "tertiary")
        private val MINOR_ROADS = setOf("minor", "service", "raceway", "busway")
        private val PARK_LANDCOVER = setOf("grass", "wood")
    }
}
