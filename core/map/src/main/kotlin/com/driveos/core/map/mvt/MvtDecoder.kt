package com.driveos.core.map.mvt

/**
 * Mapbox Vector Tile v2 decoder (https://github.com/mapbox/vector-tile-spec/tree/master/2.1).
 *
 * ```
 * Tile    { repeated Layer layers = 3; }
 * Layer   { required uint32 version = 15; required string name = 1; repeated Feature features = 2;
 *           repeated string keys = 3; repeated Value values = 4; optional uint32 extent = 5 [default 4096]; }
 * Feature { optional uint64 id = 1; repeated uint32 tags = 2 [packed]; optional GeomType type = 3;
 *           repeated uint32 geometry = 4 [packed]; }
 * Value   { string_value = 1; float_value = 2; double_value = 3; int_value = 4; uint_value = 5;
 *           sint_value = 6; bool_value = 7; }
 * ```
 *
 * Geometry is decoded eagerly into tile-coordinate parts (`IntArray` of interleaved x,y). Properties stay as
 * tag indices and are resolved on demand via [VectorTileFeature.property] (OpenMapTiles features carry dozens of
 * `name:xx` tags we never read).
 */
internal object MvtDecoder {
    private const val TILE_LAYERS = 3

    private const val LAYER_NAME = 1
    private const val LAYER_FEATURES = 2
    private const val LAYER_KEYS = 3
    private const val LAYER_VALUES = 4
    private const val LAYER_EXTENT = 5
    private const val LAYER_VERSION = 15

    private const val FEATURE_ID = 1
    private const val FEATURE_TAGS = 2
    private const val FEATURE_TYPE = 3
    private const val FEATURE_GEOMETRY = 4

    const val CMD_MOVE_TO = 1
    const val CMD_LINE_TO = 2
    const val CMD_CLOSE_PATH = 7

    /**
     * @param layerFilter when non-null, only layers with these names are decoded; others are skipped without
     *   parsing their features.
     */
    fun decode(bytes: ByteArray, layerFilter: Set<String>? = null): VectorTile {
        val reader = ProtoReader(bytes)
        val layers = LinkedHashMap<String, VectorTileLayer>()
        while (reader.hasMore) {
            val tag = reader.readTag()
            if (tag ushr 3 == TILE_LAYERS && tag and 7 == ProtoReader.WIRE_LENGTH_DELIMITED) {
                val layer = decodeLayer(reader.readMessage(), layerFilter) ?: continue
                layers[layer.name] = layer
            } else {
                reader.skip(tag and 7)
            }
        }
        return VectorTile(layers)
    }

    private fun decodeLayer(r: ProtoReader, filter: Set<String>?): VectorTileLayer? {
        // Field order is not guaranteed: collect raw feature windows first, decode once keys/values are known.
        var name: String? = null
        var version = 1
        var extent = 4096
        val keys = ArrayList<String>()
        val values = ArrayList<Any?>()
        val featureReaders = ArrayList<ProtoReader>()
        while (r.hasMore) {
            val tag = r.readTag()
            val wire = tag and 7
            when (tag ushr 3) {
                LAYER_NAME -> {
                    name = r.readString()
                    if (filter != null && name !in filter) return null
                }
                LAYER_FEATURES -> featureReaders += r.readMessage()
                LAYER_KEYS -> keys += r.readString()
                LAYER_VALUES -> values += decodeValue(r.readMessage())
                LAYER_EXTENT -> extent = r.readVarint().toInt()
                LAYER_VERSION -> version = r.readVarint().toInt()
                else -> r.skip(wire)
            }
        }
        val layerName = name ?: throw MvtFormatException("layer without name")
        if (extent <= 0) throw MvtFormatException("layer $layerName has invalid extent $extent")
        val features = ArrayList<VectorTileFeature>(featureReaders.size)
        val scratch = IntBuffer(256)
        val tagBuf = IntBuffer(32)
        for (fr in featureReaders) {
            features += decodeFeature(fr, keys, values, scratch, tagBuf)
        }
        return VectorTileLayer(layerName, version, extent, keys, values, features)
    }

    private fun decodeValue(r: ProtoReader): Any? {
        var value: Any? = null
        while (r.hasMore) {
            val tag = r.readTag()
            value = when (tag ushr 3) {
                1 -> r.readString()
                2 -> r.readFloat()
                3 -> r.readDouble()
                4 -> r.readVarint()
                5 -> r.readVarint()
                6 -> r.readSVarint()
                7 -> r.readVarint() != 0L
                else -> { r.skip(tag and 7); value }
            }
        }
        return value
    }

    private fun decodeFeature(
        r: ProtoReader,
        keys: List<String>,
        values: List<Any?>,
        geom: IntBuffer,
        tags: IntBuffer,
    ): VectorTileFeature {
        var id: Long? = null
        var type = GeomType.UNKNOWN
        geom.clear()
        tags.clear()
        while (r.hasMore) {
            val tag = r.readTag()
            val wire = tag and 7
            when (tag ushr 3) {
                FEATURE_ID -> id = r.readVarint()
                FEATURE_TAGS ->
                    if (wire == ProtoReader.WIRE_LENGTH_DELIMITED) r.readPackedVarints(tags) else tags.add(r.readVarint().toInt())
                FEATURE_TYPE -> type = GeomType.fromWire(r.readVarint().toInt())
                FEATURE_GEOMETRY ->
                    if (wire == ProtoReader.WIRE_LENGTH_DELIMITED) r.readPackedVarints(geom) else geom.add(r.readVarint().toInt())
                else -> r.skip(wire)
            }
        }
        if (tags.size % 2 != 0) throw MvtFormatException("odd tag count ${tags.size}")
        for (i in 0 until tags.size) {
            val idx = tags[i]
            val bound = if (i % 2 == 0) keys.size else values.size
            if (idx < 0 || idx >= bound) throw MvtFormatException("tag index $idx out of range $bound")
        }
        return VectorTileFeature(id, type, tags.toIntArray(), decodeGeometry(geom, type), keys, values)
    }

    /**
     * Decodes the command stream into parts. Polygon rings are returned closed implicitly (ClosePath ends a
     * ring); line strings are separate parts per MoveTo; points are a single part with all points.
     */
    fun decodeGeometry(cmds: IntBuffer, type: GeomType): List<IntArray> {
        val parts = ArrayList<IntArray>()
        val current = IntBuffer(64)
        var x = 0
        var y = 0
        var i = 0
        while (i < cmds.size) {
            val cmdInt = cmds[i++]
            val id = cmdInt and 0x7
            val count = cmdInt ushr 3
            when (id) {
                CMD_MOVE_TO -> {
                    if (type != GeomType.POINT && current.size > 0) {
                        parts += current.toIntArray()
                        current.clear()
                    }
                    if (i + 2 * count > cmds.size) throw MvtFormatException("truncated MoveTo")
                    repeat(count) {
                        x += ProtoReader.zigZagDecode(cmds[i++])
                        y += ProtoReader.zigZagDecode(cmds[i++])
                        current.add(x)
                        current.add(y)
                    }
                }
                CMD_LINE_TO -> {
                    if (current.size == 0) throw MvtFormatException("LineTo without MoveTo")
                    if (i + 2 * count > cmds.size) throw MvtFormatException("truncated LineTo")
                    repeat(count) {
                        x += ProtoReader.zigZagDecode(cmds[i++])
                        y += ProtoReader.zigZagDecode(cmds[i++])
                        current.add(x)
                        current.add(y)
                    }
                }
                CMD_CLOSE_PATH -> {
                    if (current.size > 0) {
                        parts += current.toIntArray()
                        current.clear()
                    }
                }
                else -> throw MvtFormatException("unknown geometry command $id")
            }
        }
        if (current.size > 0) parts += current.toIntArray()
        return parts
    }
}

internal enum class GeomType {
    UNKNOWN, POINT, LINESTRING, POLYGON;

    companion object {
        fun fromWire(v: Int): GeomType = when (v) {
            1 -> POINT
            2 -> LINESTRING
            3 -> POLYGON
            else -> UNKNOWN
        }
    }
}

internal class VectorTile(val layers: Map<String, VectorTileLayer>) {
    operator fun get(name: String): VectorTileLayer? = layers[name]
}

internal class VectorTileLayer(
    val name: String,
    val version: Int,
    val extent: Int,
    val keys: List<String>,
    val values: List<Any?>,
    val features: List<VectorTileFeature>,
)

/**
 * @property geometry parts in tile coordinates (`0..extent`, may exceed slightly for buffers), interleaved x,y.
 */
internal class VectorTileFeature(
    val id: Long?,
    val type: GeomType,
    private val tags: IntArray,
    val geometry: List<IntArray>,
    private val keys: List<String>,
    private val values: List<Any?>,
) {
    fun property(key: String): Any? {
        var i = 0
        while (i < tags.size) {
            if (keys[tags[i]] == key) return values[tags[i + 1]]
            i += 2
        }
        return null
    }

    fun properties(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>(tags.size / 2)
        var i = 0
        while (i < tags.size) {
            m[keys[tags[i]]] = values[tags[i + 1]]
            i += 2
        }
        return m
    }
}
