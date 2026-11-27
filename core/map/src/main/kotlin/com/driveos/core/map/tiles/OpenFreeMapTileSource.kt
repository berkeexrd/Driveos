package com.driveos.core.map.tiles

import android.content.Context
import com.driveos.core.map.net.HttpRequest
import com.driveos.core.map.net.HttpTransport
import com.driveos.core.map.net.UrlConnectionTransport
import com.driveos.core.map.settings.MapEndpoints
import com.driveos.core.map.settings.SharedPrefsMapServiceSettings
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Network vector tiles from OpenFreeMap (or any OpenMapTiles TileJSON endpoint configured in settings).
 *
 * - Resolves the TileJSON once (versioned `{z}/{x}/{y}.pbf` template), caches it in memory and on disk for 24 h;
 *   a stale TileJSON is reused when the refresh fails (offline).
 * - Disk cache `cacheDir/map-tiles` bounded to [maxCacheBytes] (LRU by last access time).
 * - ≤ 4 parallel requests, identifying User-Agent, gzip handled (OpenFreeMap fair-use terms).
 * - Honest failure: returns null when offline / server error; never fabricates data.
 */
class OpenFreeMapTileSource internal constructor(
    private val rootDir: File,
    private val endpoints: () -> MapEndpoints,
    private val transport: HttpTransport,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
) : TileSource {

    constructor(context: Context, endpoints: () -> MapEndpoints) : this(
        rootDir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME),
        endpoints = endpoints,
        transport = UrlConnectionTransport(),
    )

    private val requestPermits = Semaphore(MAX_PARALLEL_REQUESTS)
    private val tileJsonMutex = Mutex()

    @Volatile
    private var resolved: ResolvedTileJson? = null
    private val diskCaches = HashMap<String, DiskTileCache>()

    override val id: String get() = "net:" + endpoints().tileJsonUrl

    override val maxZoom: Int get() = resolved?.maxZoom ?: DEFAULT_MAX_ZOOM

    override suspend fun loadTile(z: Int, x: Int, y: Int): ByteArray? = withContext(Dispatchers.IO) {
        val ep = endpoints()
        val cache = diskCache(ep.tileJsonUrl)
        val key = "$z-$x-$y"
        cache.get(key)?.let { return@withContext it }
        val tileJson = resolveTileJson(ep) ?: return@withContext null
        if (z > tileJson.maxZoom || z < tileJson.minZoom) return@withContext null
        val url = tileJson.template
            .replace("{z}", z.toString())
            .replace("{x}", x.toString())
            .replace("{y}", y.toString())
        try {
            val response = requestPermits.withPermit {
                transport.execute(HttpRequest(url, headers = mapOf("User-Agent" to ep.userAgent)))
            }
            when {
                response.code == 200 -> response.body.also { cache.put(key, it) }
                // No data for this tile (e.g. open sea on some servers): valid, empty tile.
                response.code == 204 || response.code == 404 -> ByteArray(0).also { cache.put(key, it) }
                else -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        }
    }

    private suspend fun resolveTileJson(ep: MapEndpoints): ResolvedTileJson? = tileJsonMutex.withLock {
        val now = nowMs()
        resolved?.let { if (it.sourceUrl == ep.tileJsonUrl && now - it.fetchedAtMs < TILEJSON_TTL_MS) return it }
        val file = File(rootDir, "tilejson-${ep.tileJsonUrl.hashCode().toUInt().toString(16)}.json")
        val fromDisk = runCatching {
            if (file.isFile) parseTileJson(file.readText(), ep.tileJsonUrl, file.lastModified()) else null
        }.getOrNull()
        if (fromDisk != null && now - fromDisk.fetchedAtMs < TILEJSON_TTL_MS) {
            resolved = fromDisk
            return fromDisk
        }
        val fresh = try {
            val response = transport.execute(
                HttpRequest(ep.tileJsonUrl, headers = mapOf("User-Agent" to ep.userAgent, "Accept" to "application/json")),
            )
            if (response.isSuccessful) {
                val text = response.bodyString()
                parseTileJson(text, ep.tileJsonUrl, now)?.also {
                    runCatching {
                        rootDir.mkdirs()
                        file.writeText(text)
                        file.setLastModified(now)
                    }
                }
            } else {
                null
            }
        } catch (_: IOException) {
            null
        }
        (fresh ?: fromDisk ?: resolved?.takeIf { it.sourceUrl == ep.tileJsonUrl })?.also { resolved = it }
    }

    @Synchronized
    private fun diskCache(tileJsonUrl: String): DiskTileCache = diskCaches.getOrPut(tileJsonUrl) {
        DiskTileCache(File(rootDir, "tiles-${tileJsonUrl.hashCode().toUInt().toString(16)}"), maxCacheBytes, nowMs)
    }

    internal data class ResolvedTileJson(
        val template: String,
        val minZoom: Int,
        val maxZoom: Int,
        val sourceUrl: String,
        val fetchedAtMs: Long,
    )

    companion object {
        const val CACHE_DIR_NAME = "map-tiles"
        const val DEFAULT_MAX_CACHE_BYTES: Long = 64L * 1024 * 1024
        const val MAX_PARALLEL_REQUESTS = 4
        const val TILEJSON_TTL_MS: Long = 24L * 60 * 60 * 1000
        private const val DEFAULT_MAX_ZOOM = 14

        private val json = Json { ignoreUnknownKeys = true }

        internal fun parseTileJson(text: String, sourceUrl: String, fetchedAtMs: Long): ResolvedTileJson? = runCatching {
            val obj = json.parseToJsonElement(text).jsonObject
            val template = obj["tiles"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull ?: return null
            if (!template.contains("{z}") || !template.contains("{x}") || !template.contains("{y}")) return null
            ResolvedTileJson(
                template = template,
                minZoom = obj["minzoom"]?.jsonPrimitive?.intOrNull ?: 0,
                maxZoom = obj["maxzoom"]?.jsonPrimitive?.intOrNull ?: DEFAULT_MAX_ZOOM,
                sourceUrl = sourceUrl,
                fetchedAtMs = fetchedAtMs,
            )
        }.getOrNull()

        @Volatile
        private var sharedInstance: OpenFreeMapTileSource? = null

        /**
         * Process-wide instance (shared request semaphore and disk cache) reading endpoints from
         * [SharedPrefsMapServiceSettings]. Used by DriveMap when [LocalMapTileSource] is null.
         */
        fun shared(context: Context): OpenFreeMapTileSource = sharedInstance ?: synchronized(this) {
            sharedInstance ?: run {
                val settings = SharedPrefsMapServiceSettings(context.applicationContext)
                OpenFreeMapTileSource(context.applicationContext) { settings.endpoints.value }.also { sharedInstance = it }
            }
        }
    }
}

/**
 * Size-bounded file cache. LRU by `lastModified` (touched on read). Thread-safe via intrinsic lock; writes go
 * through a temp file + rename so a crash never leaves a truncated tile.
 */
internal class DiskTileCache(
    private val dir: File,
    private val maxBytes: Long,
    private val nowMs: () -> Long,
) {
    private var knownSize: Long = -1

    @Synchronized
    fun get(key: String): ByteArray? {
        val f = File(dir, "$key.mvt")
        if (!f.isFile) return null
        return try {
            f.readBytes().also { f.setLastModified(nowMs()) }
        } catch (_: IOException) {
            null
        }
    }

    @Synchronized
    fun put(key: String, bytes: ByteArray) {
        try {
            if (!dir.isDirectory && !dir.mkdirs()) return
            ensureSize()
            val target = File(dir, "$key.mvt")
            val previous = if (target.isFile) target.length() else 0L
            val tmp = File(dir, "$key.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return
            }
            target.setLastModified(nowMs())
            knownSize += bytes.size - previous
            if (knownSize > maxBytes) trim((maxBytes * 0.9).toLong())
        } catch (_: IOException) {
            // Cache is best-effort.
        }
    }

    @Synchronized
    fun sizeBytes(): Long {
        ensureSize()
        return knownSize
    }

    private fun ensureSize() {
        if (knownSize >= 0) return
        knownSize = dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    private fun trim(targetBytes: Long) {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".mvt") }?.sortedBy { it.lastModified() } ?: return
        var size = files.sumOf { it.length() }
        for (f in files) {
            if (size <= targetBytes) break
            val len = f.length()
            if (f.delete()) size -= len
        }
        knownSize = size
    }
}
