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

/** Priority categories for vector tile text labels rendered by the Lite Canvas fallback. */
internal enum class TileLabelKind(val priority: Int) {
    CITY(0),
    DISTRICT(1),
    WATER(2),
    ROAD(3),
    POI(4),
}

/** Single decoded text label in tile coordinates (`0..extent`). */
internal data class TileLabel(
    val text: String,
    val x: Float,
    val y: Float,
    val kind: TileLabelKind,
    val rank: Int,
)

/**
 * One decoded tile converted to Compose [Path]s and prioritized [TileLabel]s in tile coordinates (`0..extent`).
 * Immutable after build, so it can be built on a background thread and drawn on the main thread.
 */
internal class TileGeometry(
    val extent: Int,
    private val paths: Map<LiteLayer, Path>,
    val featureCount: Int,
    val labels: List<TileLabel> = emptyList(),
) {
    operator fun get(layer: LiteLayer): Path? = paths[layer]

    companion object {
        val Empty = TileGeometry(4096, emptyMap(), 0, emptyList())
    }
}

/** OpenMapTiles schema → Lite layer + label mapping (https://openmaptiles.org/schema/). */
internal object TileGeometryBuilder {
    /** Vector layers decoded for both geometry and readable Turkish-first cartographic labels. */
    val SOURCE_LAYERS: Set<String> = setOf(
        "water",
        "park",
        "landcover",
        "building",
        "transportation",
        "place",
        "water_name",
        "transportation_name",
        "poi",
    )

    private val MAJOR = setOf("motorway", "trunk", "primary")
    private val MID = setOf("secondary", "tertiary")
    private val MINOR = setOf("minor", "service", "raceway", "busway")
    private val PARK_LANDCOVER = setOf("grass", "wood")
    private val CITY_CLASSES = setOf("country", "state", "city", "town", "village")
    private val DISTRICT_CLASSES = setOf("quarter", "borough", "suburb", "neighbourhood", "hamlet", "island")

    fun build(bytes: ByteArray): TileGeometry {
        if (bytes.isEmpty()) return TileGeometry.Empty
        return build(MvtDecoder.decode(bytes, SOURCE_LAYERS))
    }

    fun build(tile: VectorTile): TileGeometry {
        val builders = HashMap<LiteLayer, Path>()
        val labels = ArrayList<TileLabel>(48)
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

        extractPlaceLabels(tile["place"], labels)
        extractWaterLabels(tile["water_name"], labels)
        extractRoadLabels(tile["transportation_name"], labels)
        extractPoiLabels(tile["poi"], labels)

        labels.sortWith(compareBy<TileLabel> { it.kind.priority }.thenBy { it.rank })
        return TileGeometry(extent, builders, count, labels)
    }

    private fun extractPlaceLabels(layer: VectorTileLayer?, out: MutableList<TileLabel>) {
        layer ?: return
        for (f in layer.features) {
            if (f.type != GeomType.POINT) continue
            val pt = firstPoint(f.geometry) ?: continue
            val text = preferredName(f) ?: continue
            val cls = f.property("class") as? String ?: continue
            val kind = when (cls) {
                in CITY_CLASSES -> TileLabelKind.CITY
                in DISTRICT_CLASSES -> TileLabelKind.DISTRICT
                else -> continue
            }
            val rank = (f.property("rank") as? Number)?.toInt() ?: 10
            out += TileLabel(text = text, x = pt.first, y = pt.second, kind = kind, rank = rank)
        }
    }

    private fun extractWaterLabels(layer: VectorTileLayer?, out: MutableList<TileLabel>) {
        layer ?: return
        val seen = HashSet<String>()
        for (f in layer.features) {
            val pt = when (f.type) {
                GeomType.POINT -> firstPoint(f.geometry)
                GeomType.LINESTRING -> midpointOfLongestLine(f.geometry)
                else -> null
            } ?: continue
            val text = preferredName(f) ?: continue
            if (!seen.add(text)) continue
            out += TileLabel(text = text, x = pt.first, y = pt.second, kind = TileLabelKind.WATER, rank = 5)
        }
    }

    private fun extractRoadLabels(layer: VectorTileLayer?, out: MutableList<TileLabel>) {
        layer ?: return
        val seen = HashSet<String>()
        for (f in layer.features) {
            if (f.type != GeomType.LINESTRING) continue
            val text = preferredName(f) ?: continue
            if (text.length < 3 || !seen.add(text)) continue
            val pt = midpointOfLongestLine(f.geometry) ?: continue
            val roadClass = f.property("class") as? String
            val rank = when (roadClass) {
                "motorway" -> 1
                "trunk" -> 2
                "primary" -> 3
                "secondary" -> 4
                "tertiary" -> 5
                else -> 8
            }
            out += TileLabel(text = text, x = pt.first, y = pt.second, kind = TileLabelKind.ROAD, rank = rank)
            if (seen.size >= 28) break
        }
    }

    private fun extractPoiLabels(layer: VectorTileLayer?, out: MutableList<TileLabel>) {
        layer ?: return
        val seen = HashSet<String>()
        for (f in layer.features) {
            if (f.type != GeomType.POINT) continue
            val rank = (f.property("rank") as? Number)?.toInt() ?: 50
            if (rank > 16) continue
            val text = preferredName(f) ?: continue
            if (text.length < 3 || !seen.add(text)) continue
            val pt = firstPoint(f.geometry) ?: continue
            out += TileLabel(text = text, x = pt.first, y = pt.second, kind = TileLabelKind.POI, rank = rank)
            if (seen.size >= 18) break
        }
    }

    private fun preferredName(f: VectorTileFeature): String? {
        val candidates = arrayOf(
            f.property("name:tr") as? String,
            f.property("name") as? String,
            f.property("name:latin") as? String,
        )
        for (raw in candidates) {
            val cleaned = raw?.trim()
            if (!cleaned.isNullOrEmpty() && cleaned.length <= 36) return cleaned
        }
        return null
    }

    private fun firstPoint(parts: List<IntArray>): Pair<Float, Float>? {
        val first = parts.firstOrNull() ?: return null
        if (first.size < 2) return null
        return first[0].toFloat() to first[1].toFloat()
    }

    private fun midpointOfLongestLine(lines: List<IntArray>): Pair<Float, Float>? {
        var best: IntArray? = null
        var bestLen = -1
        for (line in lines) {
            if (line.size >= 4 && line.size > bestLen) {
                best = line
                bestLen = line.size
            }
        }
        val chosen = best ?: return null
        val vertexCount = chosen.size / 2
        val midIdx = (vertexCount / 2) * 2
        return chosen[midIdx].toFloat() to chosen[midIdx + 1].toFloat()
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
