package com.driveos.core.media.artwork

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaMetadata
import android.net.Uri
import android.util.Log
import com.driveos.core.media.MediaRepositoryImpl
import com.driveos.core.media.session.SessionSnapshots
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.MediaArtworkProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Artwork for [com.driveos.core.model.MediaTrack.artworkKey] under a strict memory budget:
 * - source: the matching session's current metadata (ALBUM_ART → ART → DISPLAY_ICON bitmaps, else the *_URI keys via
 *   [ContentResolver.openInputStream] with bounds-first `inSampleSize` decoding; http(s) URIs are not fetched);
 * - output: always a private copy fitted inside `maxSizePx` (aspect kept, never upscaled), RGB_565 when opaque;
 *   the session's original (possibly huge) bitmap is never retained;
 * - cache: LRU of at most [MAX_ENTRIES] bitmaps and [MAX_CACHE_BYTES] (2 MB) total; all work on the IO dispatcher.
 */
@Singleton
class MediaArtworkProviderImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: MediaRepositoryImpl,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
) : MediaArtworkProvider {

    private val cache = BoundedLruCache<String, Bitmap>(MAX_CACHE_BYTES, MAX_ENTRIES) { it.allocationByteCount.toLong() }

    override suspend fun artwork(artworkKey: String, maxSizePx: Int): Bitmap? {
        if (maxSizePx <= 0) return null
        val cacheKey = "$maxSizePx/$artworkKey"
        cache.get(cacheKey)?.let { return it }
        val metadata = repository.metadataForArtwork(artworkKey) ?: return null
        return withContext(ioDispatcher) {
            try {
                decode(metadata, maxSizePx)?.also { cache.put(cacheKey, it) }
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

    private fun decode(metadata: MediaMetadata, maxSizePx: Int): Bitmap? {
        for (key in SessionSnapshots.BITMAP_KEYS) {
            val src = runCatching { metadata.getBitmap(key) }.getOrNull() ?: continue
            return scaledCopy(src, maxSizePx)
        }
        for (key in SessionSnapshots.URI_KEYS) {
            val uri = metadata.getString(key)?.trim()?.takeIf { it.isNotEmpty() }?.let(Uri::parse) ?: continue
            decodeUri(uri, maxSizePx)?.let { return it }
        }
        return null
    }

    private fun decodeUri(uri: Uri, maxSizePx: Int): Bitmap? {
        if (uri.scheme !in LOCAL_SCHEMES) return null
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
            val (w, h) = ArtworkSizing.fitWithin(decoded.width, decoded.height, maxSizePx)
            if (w == decoded.width && h == decoded.height) {
                decoded
            } else {
                // `decoded` is our own private bitmap: safe to recycle after scaling.
                scaledCopy(decoded, maxSizePx).also { if (it !== decoded) decoded.recycle() }
            }
        } catch (e: SecurityException) {
            // The player did not grant us read access to its content URI.
            null
        } catch (e: java.io.IOException) {
            null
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

    private companion object {
        const val TAG = "DriveArtwork"
        const val MAX_CACHE_BYTES = 2L * 1024 * 1024
        const val MAX_ENTRIES = 4
        val LOCAL_SCHEMES = setOf(
            ContentResolver.SCHEME_CONTENT,
            ContentResolver.SCHEME_ANDROID_RESOURCE,
            ContentResolver.SCHEME_FILE,
        )
    }
}
