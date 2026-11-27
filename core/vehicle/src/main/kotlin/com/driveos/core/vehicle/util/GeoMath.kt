package com.driveos.core.vehicle.util

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Small, allocation-free geodesy helpers (WGS84 sphere approximation, good to ~0.5 % for car distances). */
internal object GeoMath {
    const val EARTH_RADIUS_M = 6_371_008.8

    fun toRad(deg: Double): Double = deg * PI / 180.0

    fun toDeg(rad: Double): Double = rad * 180.0 / PI

    /** Great-circle distance in meters. */
    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = toRad(lat2 - lat1)
        val dLon = toRad(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(toRad(lat1)) * cos(toRad(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Initial bearing from point 1 to point 2, degrees 0..360 (0 = north). */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = toRad(lat1)
        val p2 = toRad(lat2)
        val dl = toRad(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return normalizeDeg(toDeg(atan2(y, x)))
    }

    fun normalizeDeg(deg: Double): Double {
        val r = deg % 360.0
        return if (r < 0) r + 360.0 else r
    }

    /** Shortest signed angular difference `to - from` in -180..180. */
    fun angleDiff(from: Double, to: Double): Double {
        var d = (to - from) % 360.0
        if (d > 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        return d
    }

    /**
     * Distance in meters from point P to segment AB using a local equirectangular projection centred on P
     * (accurate for segments up to a few km). Returns distance and the segment parameter t in 0..1.
     */
    fun pointToSegment(
        pLat: Double,
        pLon: Double,
        aLat: Double,
        aLon: Double,
        bLat: Double,
        bLon: Double,
    ): Pair<Double, Double> {
        val kx = cos(toRad(pLat)) * EARTH_RADIUS_M * PI / 180.0
        val ky = EARTH_RADIUS_M * PI / 180.0
        val ax = (aLon - pLon) * kx
        val ay = (aLat - pLat) * ky
        val bx = (bLon - pLon) * kx
        val by = (bLat - pLat) * ky
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 1e-9) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
        val cx = ax + t * dx
        val cy = ay + t * dy
        return sqrt(cx * cx + cy * cy) to t
    }
}
