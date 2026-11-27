package com.driveos.core.map.lite

import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import com.driveos.core.map.mvt.GeomType
import com.driveos.core.map.mvt.MvtDecoder
import com.driveos.core.map.mvt.VectorTile
import com.driveos.core.map.mvt.VectorTileFeature
import com.driveos.core.map.mvt.VectorTileLayer

/** Drawable layer groups of the Lite renderer, in paint order. */
internal enum class LiteLayer { WATER, PARK, BUILDING, ROAD_MINOR, ROAD_MID, ROAD_MAJOR }

/**
 * One decoded tile converted to Compose [Path]s in tile coordinates (`0..extent`). Immutable after build, so it
 * can be built on a background thread and drawn on the main thread.
 */
internal class TileGeometry(
    val extent: Int,
    private val paths: Map<LiteLayer, Path>,
    val featureCount: Int,
) {
    operator fun get(layer: LiteLayer): Path? = paths[layer]

    companion object {
        val Empty = TileGeometry(4096, emptyMap(), 0)
    }
}

/** OpenMapTiles schema → Lite layer mapping (https://openmaptiles.org/schema/). */
internal object TileGeometryBuilder {
    /** Only these source layers are decoded; labels/POIs/boundaries are skipped entirely. */
    val SOURCE_LAYERS: Set<String> = setOf("water", "park", "landcover", "building", "transportation")

    private val MAJOR = setOf("motorway", "trunk", "primary")
    private val MID = setOf("secondary", "tertiary")
    private val MINOR = setOf("minor", "service", "raceway", "busway")
    private val PARK_LANDCOVER = setOf("grass", "wood")

    fun build(bytes: ByteArray): TileGeometry {
        if (bytes.isEmpty()) return TileGeometry.Empty
        return build(MvtDecoder.decode(bytes, SOURCE_LAYERS))
    }

    fun build(tile: VectorTile): TileGeometry {
        val builders = HashMap<LiteLayer, Path>()
        var extent = 4096
        var count = 0
        fun path(layer: LiteLayer) = builders.getOrPut(layer) { Path().apply { fillType = PathFillType.NonZero } }

        fun addLayer(source: VectorTileLayer?, classify: (VectorTileFeature) -> LiteLayer?) {
            source ?: return
            extent = source.extent
            for (f in source.features) {
                val target = classify(f) ?: continue
                when {
                    f.type == GeomType.POLYGON && target.isFill -> appendPolygon(path(target), f.geometry)
                    f.type == GeomType.LINESTRING && !target.isFill -> appendLines(path(target), f.geometry)
                    else -> continue
                }
                count++
            }
        }

        addLayer(tile["water"]) { LiteLayer.WATER }
        addLayer(tile["landcover"]) { f ->
            if ((f.property("class") as? String) in PARK_LANDCOVER) LiteLayer.PARK else null
        }
        addLayer(tile["park"]) { LiteLayer.PARK }
        addLayer(tile["building"]) { LiteLayer.BUILDING }
        addLayer(tile["transportation"]) { f ->
            if (f.property("brunnel") == "tunnel") return@addLayer null
            when (f.property("class") as? String) {
                in MAJOR -> LiteLayer.ROAD_MAJOR
                in MID -> LiteLayer.ROAD_MID
                in MINOR -> LiteLayer.ROAD_MINOR
                else -> null
            }
        }
        return TileGeometry(extent, builders, count)
    }

    private val LiteLayer.isFill: Boolean
        get() = this == LiteLayer.WATER || this == LiteLayer.PARK || this == LiteLayer.BUILDING

    private fun appendPolygon(path: Path, rings: List<IntArray>) {
        // MVT rings keep their winding (exterior positive area, holes negative) so NonZero fill cuts holes.
        for (ring in rings) {
            if (ring.size < 6) continue
            path.moveTo(ring[0].toFloat(), ring[1].toFloat())
            var i = 2
            while (i < ring.size) {
                path.lineTo(ring[i].toFloat(), ring[i + 1].toFloat())
                i += 2
            }
            path.close()
        }
    }

    private fun appendLines(path: Path, lines: List<IntArray>) {
        for (line in lines) {
            if (line.size < 4) continue
            path.moveTo(line[0].toFloat(), line[1].toFloat())
            var i = 2
            while (i < line.size) {
                path.lineTo(line[i].toFloat(), line[i + 1].toFloat())
                i += 2
            }
        }
    }
}

/** Bounded, thread-safe LRU of decoded tile geometry (by count; a z14 city tile is ~1–3 MB of paths). */
internal class TileGeometryCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val map = object : LinkedHashMap<String, TileGeometry>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TileGeometry>?): Boolean =
            size > maxEntries
    }

    @Synchronized
    fun get(key: String): TileGeometry? = map[key]

    @Synchronized
    fun put(key: String, value: TileGeometry) {
        map[key] = value
    }

    @Synchronized
    fun contains(key: String): Boolean = map.containsKey(key)

    @get:Synchronized
    val size: Int get() = map.size

    companion object {
        const val DEFAULT_MAX_ENTRIES = 32

        /** Process-wide cache shared by every Lite map instance. */
        val shared = TileGeometryCache()

        fun key(sourceId: String, z: Int, x: Int, y: Int) = "$sourceId|$z/$x/$y"
    }
}
