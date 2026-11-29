package com.driveos.core.media.artwork

import android.app.Notification
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.net.Uri
import android.os.Build
import android.util.Log
import com.driveos.core.media.MediaRepositoryImpl
import com.driveos.core.media.listener.NotificationListenerBridge
import com.driveos.core.media.session.SessionSnapshots
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.MediaArtworkProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * 5-tier memory-bounded artwork resolver for [com.driveos.core.model.MediaTrack.artworkKey]:
 * 1. Embedded [MediaMetadata] bitmaps (`ALBUM_ART` -> `ART` -> `DISPLAY_ICON` -> `description.iconBitmap`).
 * 2. Local [MediaMetadata] URIs (`content://`, `android.resource://`, `file://`) via [ContentResolver].
 * 3. Active media notification `largeIcon` via [NotificationListenerBridge] (works offline even when apps deny
 *    `content://` URI permissions or omit metadata bitmaps).
 * 4. Remote `https://` / `http://` artwork URIs from [MediaMetadata] (Spotify, YouTube Music, SoundCloud, etc.).
 * 5. Track-based cover-art fallback via iTunes Search API for players (like Bluetooth AVRCP on car head units)
 *    that publish song title/artist without any embedded artwork or URI.
 *
 * All bitmaps are private RGB_565 (when opaque) fitted copies inside a strict 6 MB / 12-entry LRU cache.
 */
@Singleton
class MediaArtworkProviderImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: MediaRepositoryImpl,
    private val notificationBridge: NotificationListenerBridge,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
) : MediaArtworkProvider {

    private val cache = BoundedLruCache<String, Bitmap>(MAX_CACHE_BYTES, MAX_ENTRIES) { it.allocationByteCount.toLong() }
    private val negativeLookupCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, Boolean>(NEGATIVE_CACHE_LIMIT + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
                size > NEGATIVE_CACHE_LIMIT
        },
    )

    override suspend fun artwork(artworkKey: String, maxSizePx: Int): Bitmap? {
        if (maxSizePx <= 0) return null
        val cacheKey = "$maxSizePx/$artworkKey"
        cache.get(cacheKey)?.let { return it }

        val lookup = repository.lookupForArtwork(artworkKey) ?: return null
        val trackCacheKey = trackCacheKey(lookup, maxSizePx)
        if (trackCacheKey != null) {
            cache.get(trackCacheKey)?.let {
                cache.put(cacheKey, it)
                return it
            }
        }

        return withContext(ioDispatcher) {
            try {
                resolveAllTiers(lookup, maxSizePx)?.also { bmp ->
                    cache.put(cacheKey, bmp)
                    if (trackCacheKey != null) cache.put(trackCacheKey, bmp)
                }
            } catch (e: OutOfMemoryError) {
                cache.clear()
                Log.w(TAG, "Artwork decode OOM", e)
                null
            } catch (e: RuntimeException) {
                Log.w(TAG, "Artwork decode failed", e)
                null
            }
        }
    }

    private fun resolveAllTiers(lookup: MediaRepositoryImpl.ArtworkLookup, maxSizePx: Int): Bitmap? {
        val metadata = lookup.metadata

        // Tier 1: Embedded MediaMetadata bitmaps
        if (metadata != null) {
            for (key in SessionSnapshots.BITMAP_KEYS) {
                val src = runCatching { metadata.getBitmap(key) }.getOrNull() ?: continue
                scaledCopy(src, maxSizePx)?.let { return it }
            }
            val descBmp = runCatching { metadata.description?.iconBitmap }.getOrNull()
            if (descBmp != null) {
                scaledCopy(descBmp, maxSizePx)?.let { return it }
            }
        }

        // Collect all candidate URIs from metadata + MediaDescription
        val candidateUris = buildList {
            if (metadata != null) {
                for (key in SessionSnapshots.URI_KEYS) {
                    val raw = metadata.getString(key)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    runCatching { Uri.parse(raw) }.getOrNull()?.let { add(it) }
                }
                runCatching { metadata.description?.iconUri }.getOrNull()?.let { add(it) }
            }
        }.distinctBy { it.toString() }

        // Tier 2: Local content/file/resource URIs
        for (uri in candidateUris) {
            if (uri.scheme in LOCAL_SCHEMES) {
                decodeLocalUri(uri, maxSizePx)?.let { return it }
            }
        }

        // Tier 3: Active media notification largeIcon (offline-capable fallback for Spotify/YT Music/etc.)
        decodeNotificationArtwork(lookup.packageName, maxSizePx)?.let { return it }

        // Tier 4: Remote HTTPS/HTTP URIs from MediaMetadata (Spotify https://i.scdn.co/..., YouTube Music, etc.)
        for (uri in candidateUris) {
            if (uri.scheme in REMOTE_SCHEMES) {
                decodeRemoteUrl(uri.toString(), maxSizePx)?.let { return it }
            }
        }

        // Tier 5: Online album cover search fallback for Bluetooth AVRCP / untagged tracks
        return lookupOnlineAlbumCover(lookup, maxSizePx)
    }

    private fun decodeLocalUri(uri: Uri, maxSizePx: Int): Bitmap? {
        val resolver = context.contentResolver
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = ArtworkSizing.inSampleSize(bounds.outWidth, bounds.outHeight, maxSizePx)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            fitDecoded(decoded, maxSizePx)
        } catch (e: SecurityException) {
            null
        } catch (e: IOException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun decodeNotificationArtwork(packageName: String, maxSizePx: Int): Bitmap? {
        val sbn = notificationBridge.findMediaNotification(packageName) ?: return null
        val notif = sbn.notification ?: return null
        val extras = notif.extras

        // 1. Check Notification.getLargeIcon() (API 23+ Icon — handles both Bitmap & Resource/Content Icons)
        val icon: Icon? = runCatching { notif.getLargeIcon() }.getOrNull()
        if (icon != null) {
            val drawable = runCatching { icon.loadDrawable(context) }.getOrNull()
            if (drawable != null) {
                drawableToFittedBitmap(drawable, maxSizePx)?.let { return it }
            }
        }

        // 2. Check legacy extras (EXTRA_LARGE_ICON_BIG / EXTRA_LARGE_ICON)
        if (extras != null) {
            val extraKeys = listOf(Notification.EXTRA_LARGE_ICON_BIG, Notification.EXTRA_LARGE_ICON)
            for (k in extraKeys) {
                val obj = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        extras.getParcelable(k, Bitmap::class.java) ?: extras.getParcelable(k, Icon::class.java)
                    } else {
                        extras.getParcelable(k)
                    }
                }.getOrNull() ?: continue
                when (obj) {
                    is Bitmap -> scaledCopy(obj, maxSizePx)?.let { return it }
                    is Icon -> {
                        val d = runCatching { obj.loadDrawable(context) }.getOrNull()
                        if (d != null) drawableToFittedBitmap(d, maxSizePx)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun drawableToFittedBitmap(drawable: Drawable, maxSizePx: Int): Bitmap? {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return scaledCopy(drawable.bitmap, maxSizePx)
        }
        val rawW = drawable.intrinsicWidth.takeIf { it > 0 } ?: maxSizePx
        val rawH = drawable.intrinsicHeight.takeIf { it > 0 } ?: maxSizePx
        val (w, h) = ArtworkSizing.fitWithin(rawW, rawH, maxSizePx)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        return out
    }

    private fun decodeRemoteUrl(urlString: String, maxSizePx: Int): Bitmap? {
        val bytes = fetchBytes(urlString, MAX_IMAGE_BYTES, connectMs = 5_000, readMs = 7_000) ?: return null
        return decodeByteArray(bytes, maxSizePx)
    }

    private fun lookupOnlineAlbumCover(lookup: MediaRepositoryImpl.ArtworkLookup, maxSizePx: Int): Bitmap? {
        val title = cleanQueryPart(lookup.title)
        val artist = cleanQueryPart(lookup.artist)
        if (title == null) return null
        val lowerTitle = title.lowercase(Locale.ROOT)
        if (lowerTitle.length < 2 || lowerTitle in IGNORED_GENERIC_TITLES) return null

        val queryTerm = listOfNotNull(artist, title).joinToString(" ").take(120)
        val negativeKey = queryTerm.lowercase(Locale.ROOT)
        if (negativeLookupCache.containsKey(negativeKey)) return null

        val encoded = URLEncoder.encode(queryTerm, "UTF-8")
        val searchUrl = "https://itunes.apple.com/search?term=$encoded&media=music&entity=song&limit=1"
        val jsonBytes = fetchBytes(searchUrl, MAX_JSON_BYTES, connectMs = 4_000, readMs = 5_000)
        if (jsonBytes == null) {
            negativeLookupCache[negativeKey] = true
            return null
        }
        val body = String(jsonBytes, Charsets.UTF_8)
        val rawArtworkUrl = extractItunesArtworkUrl(body)
        if (rawArtworkUrl == null) {
            negativeLookupCache[negativeKey] = true
            return null
        }
        val targetSize = maxSizePx.coerceIn(180, 400)
        val hiResUrl = rawArtworkUrl
            .replace("100x100bb", "${targetSize}x${targetSize}bb")
            .replace("60x60bb", "${targetSize}x${targetSize}bb")
        val bmp = decodeRemoteUrl(hiResUrl, maxSizePx) ?: decodeRemoteUrl(rawArtworkUrl, maxSizePx)
        if (bmp == null) {
            negativeLookupCache[negativeKey] = true
        }
        return bmp
    }

    private fun fetchBytes(urlString: String, maxBytes: Int, connectMs: Int, readMs: Int): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectMs
                readTimeout = readMs
                instanceFollowRedirects = true
                useCaches = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (conn.responseCode !in 200..299) {
                runCatching { conn.errorStream?.close() }
                return null
            }
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun decodeByteArray(bytes: ByteArray, maxSizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = ArtworkSizing.inSampleSize(bounds.outWidth, bounds.outHeight, maxSizePx)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return fitDecoded(decoded, maxSizePx)
    }

    private fun fitDecoded(decoded: Bitmap, maxSizePx: Int): Bitmap? {
        val (w, h) = ArtworkSizing.fitWithin(decoded.width, decoded.height, maxSizePx)
        return if (w == decoded.width && h == decoded.height) {
            decoded
        } else {
            scaledCopy(decoded, maxSizePx).also { if (it !== decoded) decoded.recycle() }
        }
    }

    /** Private, fitted copy of [src] (RGB_565 when opaque). Never returns [src] itself. */
    private fun scaledCopy(src: Bitmap, maxSizePx: Int): Bitmap? {
        if (src.isRecycled || src.width <= 0 || src.height <= 0) return null
        val software = if (src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            src
        }
        val (w, h) = ArtworkSizing.fitWithin(software.width, software.height, maxSizePx)
        val config = if (software.hasAlpha()) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        val out = Bitmap.createBitmap(w, h, config)
        Canvas(out).drawBitmap(software, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
        if (software !== src) software.recycle()
        return out
    }

    private fun trackCacheKey(lookup: MediaRepositoryImpl.ArtworkLookup, maxSizePx: Int): String? {
        val t = lookup.title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val a = lookup.artist?.trim().orEmpty()
        return "$maxSizePx/track:${lookup.packageName}|${a.lowercase(Locale.ROOT)}|${t.lowercase(Locale.ROOT)}"
    }

    internal companion object {
        const val TAG = "DriveArtwork"
        private const val USER_AGENT = "DriveOS/1.0 (+https://github.com/berkeexrd/Driveos)"
        private const val MAX_CACHE_BYTES = 6L * 1024 * 1024
        private const val MAX_ENTRIES = 12
        private const val NEGATIVE_CACHE_LIMIT = 48
        private const val MAX_IMAGE_BYTES = 2_500_000
        private const val MAX_JSON_BYTES = 128_000

        private val LOCAL_SCHEMES = setOf(
            ContentResolver.SCHEME_CONTENT,
            ContentResolver.SCHEME_ANDROID_RESOURCE,
            ContentResolver.SCHEME_FILE,
        )
        private val REMOTE_SCHEMES = setOf("https", "http")
        private val IGNORED_GENERIC_TITLES = setOf(
            "bluetooth", "bt music", "bt audio", "bluetooth audio", "radio", "fm", "am", "aux",
            "unknown", "unknown track", "bilinmiyor", "no title", "music", "media", "spotify", "youtube",
        )
        private val ITUNES_ARTWORK_REGEX = Regex("\"artworkUrl100\"\\s*:\\s*\"(https?:\\\\?/\\\\?/[^\"]+)\"")

        internal fun extractItunesArtworkUrl(json: String): String? =
            ITUNES_ARTWORK_REGEX.find(json)?.groupValues?.getOrNull(1)?.replace("\\/", "/")

        internal fun cleanQueryPart(raw: String?): String? {
            val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            // Strip noisy suffixes like "(Official Video)", "[Lyrics]", "(feat. ...)" for cleaner album matching
            val cleaned = t
                .replace(Regex("\\s*[(\\[](official|lyrics|audio|video|hd|4k|visualizer)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            return cleaned.takeIf { it.isNotEmpty() }
        }
    }
}
