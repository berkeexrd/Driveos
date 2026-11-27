package com.driveos.core.map.nav

import com.driveos.core.model.GeoPoint
import kotlin.math.pow

/**
 * Google / Valhalla encoded polyline decoder (precision 5 for OSRM polyline, precision 6 for Valhalla shape).
 */
internal object PolylineDecoder {
    fun decode(encoded: String, precision: Int = 6): List<GeoPoint> {
        if (encoded.isEmpty()) return emptyList()
        val factor = 10.0.pow(precision)
        val out = ArrayList<GeoPoint>(encoded.length / 4)
        var index = 0
        var lat = 0
        var lon = 0
        val len = encoded.length

        while (index < len) {
            var shift = 0
            var result = 0
            var b: Int
            do {
                if (index >= len) return out
                b = encoded[index++].code - 63
                result = result or ((b and 0x1F) shl shift)
                shift += 5
            } while (b >= 0x20)
            val dLat = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lat += dLat

            shift = 0
            result = 0
            do {
                if (index >= len) return out
                b = encoded[index++].code - 63
                result = result or ((b and 0x1F) shl shift)
                shift += 5
            } while (b >= 0x20)
            val dLon = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lon += dLon

            val latDeg = (lat / factor).coerceIn(-90.0, 90.0)
            val lonDeg = (lon / factor).coerceIn(-180.0, 180.0)
            out += GeoPoint(latDeg, lonDeg)
        }
        return out
    }
}
