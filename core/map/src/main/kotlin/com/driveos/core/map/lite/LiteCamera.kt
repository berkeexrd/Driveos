package com.driveos.core.map.lite

import com.driveos.core.map.MapDimens
import com.driveos.core.map.geo.TileId
import com.driveos.core.map.geo.WebMercator
import com.driveos.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Lite renderer camera in screen pixels.
 *
 * @property centerX normalized mercator X of the point drawn at ([anchorX], [anchorY]).
 * @property tileSizePx size of a 256-dp tile at integer zoom in px (i.e. `256 * density`).
 * @property bearingDeg map rotation; the map is rotated by `-bearing` so the bearing direction points up.
 */
internal data class LiteCamera(
    val centerX: Double,
    val centerY: Double,
    val zoom: Double,
    val bearingDeg: Float,
    val anchorX: Float,
    val anchorY: Float,
    val tileSizePx: Double,
) {
    val worldSizePx: Double get() = tileSizePx * 2.0.pow(zoom)

    /** Screen position of a geographic point (accounts for rotation). */
    fun project(lat: Double, lon: Double): Pair<Float, Float> {
        val ws = worldSizePx
        val dx = (WebMercator.x(lon) - centerX) * ws
        val dy = (WebMercator.y(lat) - centerY) * ws
        val r = -bearingDeg * PI / 180.0
        val rx = dx * cos(r) - dy * sin(r)
        val ry = dx * sin(r) + dy * cos(r)
        return (anchorX + rx).toFloat() to (anchorY + ry).toFloat()
    }

    /**
     * Tiles at integer zoom `tz` (≤ [maxTileZoom]) covering the rotated viewport of [viewW]×[viewH] px.
     * Returned row-major, nearest-first ordering is left to the caller.
     */
    fun visibleTiles(viewW: Float, viewH: Float, maxTileZoom: Int): List<TileId> {
        val tz = floor(zoom).toInt().coerceIn(0, maxTileZoom)
        val n = 1 shl tz
        val tilePx = tileSizePx * 2.0.pow(zoom - tz)
        // Rotation is around the anchor: the farthest corner bounds the area we may need.
        val radius = max(
            max(hypot(anchorX.toDouble(), anchorY.toDouble()), hypot((viewW - anchorX).toDouble(), anchorY.toDouble())),
            max(hypot(anchorX.toDouble(), (viewH - anchorY).toDouble()), hypot((viewW - anchorX).toDouble(), (viewH - anchorY).toDouble())),
        )
        val cx = centerX * n
        val cy = centerY * n
        val r = radius / tilePx
        val x0 = floor(cx - r).toInt()
        val x1 = ceil(cx + r).toInt() - 1
        val y0 = floor(cy - r).toInt().coerceAtLeast(0)
        val y1 = (ceil(cy + r).toInt() - 1).coerceAtMost(n - 1)
        val out = ArrayList<TileId>()
        for (y in y0..y1) {
            for (x in x0..x1) {
                out += TileId(tz, ((x % n) + n) % n, y)
            }
        }
        return out.distinct().sortedBy { t ->
            val dx = t.x + 0.5 - cx
            val dy = t.y + 0.5 - cy
            dx * dx + dy * dy
        }
    }

    companion object {
        private const val MIN_ZOOM = 2.0
        private const val MAX_ZOOM = 17.0

        /**
         * Camera rules (shared semantics with the GL renderer):
         * - follow + vehicle: vehicle at ([MapDimens.FOLLOW_ANCHOR_Y] of height), zoom 16, heading-up.
         * - otherwise with a route: fit route (+ vehicle) north-up with padding.
         * - otherwise with a vehicle: vehicle centered, zoom 16, north-up.
         * - nothing known: null (renderer shows background + attribution only).
         */
        fun compute(
            viewW: Float,
            viewH: Float,
            density: Float,
            vehicle: GeoPoint?,
            headingDeg: Float,
            route: List<GeoPoint>?,
            follow: Boolean,
            anchorXFraction: Float = 0.50f,
            anchorYFraction: Float = MapDimens.FOLLOW_ANCHOR_Y,
        ): LiteCamera? {
            if (viewW <= 0f || viewH <= 0f) return null
            val tile = WebMercator.TILE_SIZE * density
            if (follow && vehicle != null) {
                return LiteCamera(
                    WebMercator.x(vehicle.lon), WebMercator.y(vehicle.lat), MapDimens.FOLLOW_ZOOM, headingDeg,
                    viewW * anchorXFraction.coerceIn(0.15f, 0.85f),
                    viewH * anchorYFraction.coerceIn(0.15f, 0.85f),
                    tile,
                )
            }
            val points = buildList {
                route?.let { addAll(it) }
                vehicle?.let { add(it) }
            }
            if (route.isNullOrEmpty() || points.size < 2) {
                if (vehicle == null) return null
                return LiteCamera(
                    WebMercator.x(vehicle.lon), WebMercator.y(vehicle.lat), MapDimens.FOLLOW_ZOOM, 0f,
                    viewW / 2f, viewH / 2f, tile,
                )
            }
            var minX = Double.MAX_VALUE
            var maxX = -Double.MAX_VALUE
            var minY = Double.MAX_VALUE
            var maxY = -Double.MAX_VALUE
            for (p in points) {
                val x = WebMercator.x(p.lon)
                val y = WebMercator.y(p.lat)
                minX = min(minX, x); maxX = max(maxX, x)
                minY = min(minY, y); maxY = max(maxY, y)
            }
            val pad = 48f * density
            val availW = (viewW - 2 * pad).coerceAtLeast(viewW * 0.5f)
            val availH = (viewH - 2 * pad).coerceAtLeast(viewH * 0.5f)
            val dx = (maxX - minX).coerceAtLeast(1e-9)
            val dy = (maxY - minY).coerceAtLeast(1e-9)
            val zoom = log2(min(availW / (dx * tile), availH / (dy * tile))).coerceIn(MIN_ZOOM, MAX_ZOOM)
            return LiteCamera((minX + maxX) / 2, (minY + maxY) / 2, zoom, 0f, viewW / 2f, viewH / 2f, tile)
        }
    }
}
