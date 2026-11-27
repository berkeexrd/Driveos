package com.driveos.core.map.tiles

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import com.driveos.core.map.net.UrlConnectionTransport
import java.io.FileNotFoundException
import java.io.IOException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Source of raw Mapbox Vector Tile (MVT v2, OpenMapTiles schema) bytes for the Lite Canvas renderer.
 *
 * Implementations must be main-safe and must never throw for "tile not available": return `null` (offline,
 * not cached, missing fixture). An empty array means "tile exists but has no data" (e.g. open sea).
 */
interface TileSource {
    /** Stable identifier; namespaces decoded-tile caches (two sources never share cache entries). */
    val id: String

    /** Highest zoom the source serves; the renderer over-zooms beyond it (OpenFreeMap: 14). */
    val maxZoom: Int get() = 14

    /** Decompressed MVT bytes for tile z/x/y (XYZ scheme), or null when unavailable. */
    suspend fun loadTile(z: Int, x: Int, y: Int): ByteArray?
}

/**
 * Tile source used by [com.driveos.core.map.DriveMap]'s Lite renderer.
 *
 * `null` (default) = the process-wide network source [OpenFreeMapTileSource.shared] (endpoint from
 * [com.driveos.core.map.settings.MapServiceSettings]). Screenshot/Robolectric tests and offline demos provide
 * [AssetFixtureTileSource]:
 * ```
 * CompositionLocalProvider(LocalMapTileSource provides AssetFixtureTileSource(context)) {
 *     DriveMap(state.copy(useLiteRenderer = true))
 * }
 * ```
 * The MapLibre GL renderer streams its own tiles and ignores this local.
 */
val LocalMapTileSource = staticCompositionLocalOf<TileSource?> { null }

/**
 * Reads tiles bundled in assets at `<basePath>/<z>/<x>/<y>.pbf` (raw or gzip-compressed MVT).
 * The default [basePath] holds real OpenFreeMap z14 tiles around Karaköy, Istanbul ([com.driveos.core.map.MapFixtures]).
 */
class AssetFixtureTileSource(
    context: Context,
    private val basePath: String = MapFixturesPaths.BASE,
    override val maxZoom: Int = 14,
) : TileSource {
    private val assets = context.applicationContext.assets
    override val id: String = "asset:$basePath"

    override suspend fun loadTile(z: Int, x: Int, y: Int): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val bytes = assets.open("$basePath/$z/$x/$y.pbf").use { it.readBytes() }
            if (UrlConnectionTransport.isGzip(bytes)) GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes
        } catch (_: FileNotFoundException) {
            null
        } catch (_: IOException) {
            null
        }
    }
}

internal object MapFixturesPaths {
    const val BASE = "map/fixtures"
}
