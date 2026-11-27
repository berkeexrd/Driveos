package com.driveos.core.vehicle.speedlimit

import com.driveos.core.vehicle.util.GeoMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sinh
import kotlin.math.tan
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** An OSM highway way with full geometry (lat/lon pairs). */
class RoadWay(
    val id: Long,
    val tags: Map<String, String>,
    /** Interleaved lat, lon. */
    val coords: DoubleArray,
) {
    val pointCount: Int get() = coords.size / 2

    /** 1 = oneway in drawing direction, -1 = oneway against it, 0 = both directions. */
    val oneway: Int
        get() = when (tags["oneway"]) {
            "yes", "true", "1" -> 1
            "-1", "reverse" -> -1
            "no", "false", "0" -> 0
            else -> if (tags["junction"] == "roundabout" || tags["highway"] == "motorway") 1 else 0
        }
}

/** Overpass `out tags geom` JSON → [RoadWay]s. */
object OverpassParser {
    @Serializable
    private data class Response(val elements: List<Element> = emptyList())

    @Serializable
    private data class Element(
        val type: String,
        val id: Long,
        val tags: Map<String, String> = emptyMap(),
        val geometry: List<LatLon?> = emptyList(),
    )

    @Serializable
    private data class LatLon(val lat: Double, val lon: Double)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(body: String): List<RoadWay> {
        val response = json.decodeFromString(Response.serializer(), body)
        return response.elements.asSequence()
            .filter { it.type == "way" && it.tags.containsKey("highway") }
            .mapNotNull { el ->
                val pts = el.geometry.filterNotNull()
                if (pts.size < 2) return@mapNotNull null
                val arr = DoubleArray(pts.size * 2)
                pts.forEachIndexed { i, p ->
                    arr[2 * i] = p.lat
                    arr[2 * i + 1] = p.lon
                }
                RoadWay(el.id, el.tags, arr)
            }
            .toList()
    }

    /** Overpass QL for drivable highways inside a bbox (south, west, north, east). */
    fun query(south: Double, west: Double, north: Double, east: Double): String {
        val bbox = String.format(java.util.Locale.ROOT, "%.6f,%.6f,%.6f,%.6f", south, west, north, east)
        return "[out:json][timeout:15];" +
            "way[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|" +
            "living_street|service|road|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)$\"]" +
            "($bbox);out tags geom;"
    }
}

/** Web-mercator tile key used to cache Overpass responses spatially. */
data class SpeedTileKey(val z: Int, val x: Int, val y: Int) {
    val west: Double get() = x / n * 360.0 - 180.0
    val east: Double get() = (x + 1) / n * 360.0 - 180.0
    val north: Double get() = latOf(y)
    val south: Double get() = latOf(y + 1)

    private val n: Double get() = (1 shl z).toDouble()

    private fun latOf(ty: Int): Double = GeoMath.toDeg(atan(sinh(PI * (1 - 2.0 * ty / n))))

    companion object {
        const val ZOOM = 15

        fun of(lat: Double, lon: Double, z: Int = ZOOM): SpeedTileKey {
            val n = (1 shl z).toDouble()
            val x = floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, (1 shl z) - 1)
            val latRad = GeoMath.toRad(lat.coerceIn(-85.05112878, 85.05112878))
            val y = floor((1.0 - ln(tan(latRad) + 1.0 / kotlin.math.cos(latRad)) / PI) / 2.0 * n).toInt()
                .coerceIn(0, (1 shl z) - 1)
            return SpeedTileKey(z, x, y)
        }
    }
}

/** Result of matching a position to a way. [forward] is null when the travel direction is unknown. */
data class WayMatch(val way: RoadWay, val distanceM: Double, val forward: Boolean?) {
    /** Direction-aware limit (maxspeed:forward/backward), falling back to maxspeed. Null = unknown. */
    fun limitKph(): Int? {
        val directional = when (forward) {
            true -> way.tags["maxspeed:forward"]
            false -> way.tags["maxspeed:backward"]
            null -> null
        }
        return MaxSpeedParser.parseKph(directional) ?: MaxSpeedParser.parseKph(way.tags["maxspeed"])
    }
}

/**
 * Map matching for the speed-limit lookup: nearest way segment with a heading-alignment penalty. If the best
 * candidate has no `maxspeed`, the result is that way (→ unknown limit) rather than a neighbouring tagged way.
 */
object WayMatcher {
    fun match(
        ways: Collection<RoadWay>,
        lat: Double,
        lon: Double,
        headingDeg: Float?,
        speedKph: Float?,
        accuracyM: Float?,
    ): WayMatch? {
        val maxDist = ((accuracyM ?: 15f) * 1.5).coerceIn(20.0, 45.0)
        val useHeading = headingDeg != null && (speedKph ?: 0f) >= 8f
        var best: WayMatch? = null
        var bestScore = Double.MAX_VALUE
        for (way in ways) {
            val c = way.coords
            for (i in 0 until way.pointCount - 1) {
                val aLat = c[2 * i]
                val aLon = c[2 * i + 1]
                val bLat = c[2 * i + 2]
                val bLon = c[2 * i + 3]
                val (d, _) = GeoMath.pointToSegment(lat, lon, aLat, aLon, bLat, bLon)
                if (d > maxDist) continue
                var score = d
                var forward: Boolean? = null
                if (useHeading) {
                    val segBearing = GeoMath.bearingDeg(aLat, aLon, bLat, bLon)
                    val fwdDiff = abs(GeoMath.angleDiff(segBearing, headingDeg!!.toDouble()))
                    val bwdDiff = 180.0 - fwdDiff
                    forward = fwdDiff <= bwdDiff
                    val diff = when (way.oneway) {
                        1 -> fwdDiff.also { forward = true }
                        -1 -> bwdDiff.also { forward = false }
                        else -> min(fwdDiff, bwdDiff)
                    }
                    score += diff / 90.0 * 20.0
                    if (way.oneway != 0 && diff > 100.0) score += 60.0
                }
                if (way.tags["highway"] == "service") score += 10.0
                if (score < bestScore) {
                    bestScore = score
                    best = WayMatch(way, d, forward)
                }
            }
        }
        return best
    }
}
