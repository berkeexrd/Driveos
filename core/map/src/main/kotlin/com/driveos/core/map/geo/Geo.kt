package com.driveos.core.map.geo

import com.driveos.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Spherical Web-Mercator (EPSG:3857) helpers in *normalized* world coordinates: x and y are in `0..1`
 * (x grows east from -180°, y grows south from +85.0511°). Multiply by [worldSize] to get pixels at a
 * (fractional) zoom level. Doubles are used throughout: at z16 a world is 16.7 M px wide, beyond Float precision.
 */
internal object WebMercator {
    const val TILE_SIZE: Double = 256.0
    const val MAX_LATITUDE: Double = 85.05112878

    fun x(lon: Double): Double = (lon + 180.0) / 360.0

    fun y(lat: Double): Double {
        val clamped = lat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
        val rad = clamped * PI / 180.0
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
    }

    fun lon(x: Double): Double = x * 360.0 - 180.0

    fun lat(y: Double): Double {
        val n = PI - 2.0 * PI * y
        return 180.0 / PI * atan(0.5 * (exp(n) - exp(-n)))
    }

    /** World size in pixels (for [tileSize]-sized tiles) at a fractional [zoom]. */
    fun worldSize(zoom: Double, tileSize: Double = TILE_SIZE): Double = tileSize * 2.0.pow(zoom)

    /** Integer tile containing the point at integer zoom [z]. */
    fun tileOf(point: GeoPoint, z: Int): TileId {
        val n = 1 shl z
        val tx = floor(x(point.lon) * n).toInt().coerceIn(0, n - 1)
        val ty = floor(y(point.lat) * n).toInt().coerceIn(0, n - 1)
        return TileId(z, tx, ty)
    }
}

/** Slippy-map tile address (XYZ scheme, y down). */
internal data class TileId(val z: Int, val x: Int, val y: Int) {
    override fun toString(): String = "$z/$x/$y"
}

/** Distances, bearings and local projections on a spherical earth (mean radius). */
internal object GeoMath {
    const val EARTH_RADIUS_M: Double = 6_371_008.8

    fun haversineMeters(a: GeoPoint, b: GeoPoint): Double = haversineMeters(a.lat, a.lon, b.lat, b.lon)

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val h = sin(dp / 2).let { it * it } + cos(p1) * cos(p2) * sin(dl / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Initial bearing from [a] to [b], degrees 0..360 (0 = north). */
    fun bearingDeg(a: GeoPoint, b: GeoPoint): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dl = Math.toRadians(b.lon - a.lon)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return AngleMath.normalize(Math.toDegrees(atan2(y, x)))
    }
}

/**
 * Local equirectangular projection around [origin]: accurate to well under 1 % for the few-km extents used by
 * route snapping, and much cheaper than haversine per segment.
 */
internal class LocalProjection(private val origin: GeoPoint) {
    private val cosLat = cos(Math.toRadians(origin.lat))
    private val mPerDegLat = GeoMath.EARTH_RADIUS_M * PI / 180.0
    private val mPerDegLon = mPerDegLat * cosLat

    fun xMeters(lon: Double): Double = (lon - origin.lon) * mPerDegLon
    fun yMeters(lat: Double): Double = (lat - origin.lat) * mPerDegLat
    fun lon(xMeters: Double): Double = origin.lon + xMeters / mPerDegLon
    fun lat(yMeters: Double): Double = origin.lat + yMeters / mPerDegLat
}

/** Angle helpers (degrees). */
internal object AngleMath {
    /** Normalizes to `[0, 360)`. */
    fun normalize(deg: Double): Double {
        val r = deg % 360.0
        return if (r < 0) r + 360.0 else r
    }

    fun normalize(deg: Float): Float = normalize(deg.toDouble()).toFloat()

    /** Signed shortest rotation from [from] to [to], in `(-180, 180]`. */
    fun shortestDelta(from: Double, to: Double): Double {
        var d = (to - from) % 360.0
        if (d <= -180.0) d += 360.0
        if (d > 180.0) d -= 360.0
        return d
    }

    fun shortestDelta(from: Float, to: Float): Float = shortestDelta(from.toDouble(), to.toDouble()).toFloat()

    /**
     * Unwrapped target for animating an angle that may already be outside 0..360: returns `current + delta`
     * where delta is the shortest arc to [targetDeg]. Animating `current → result` never spins the long way.
     */
    fun unwrappedTarget(current: Float, targetDeg: Float): Float = current + shortestDelta(current, targetDeg)
}
