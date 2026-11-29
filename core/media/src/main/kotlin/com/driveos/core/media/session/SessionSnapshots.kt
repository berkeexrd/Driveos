package com.driveos.core.media.session

import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.PlaybackState

/** Android → snapshot adapters (kept tiny so the logic in [MediaStateMapper] stays pure). */
internal object SessionSnapshots {

    /** Bitmap keys in preference order (album art first). */
    val BITMAP_KEYS = listOf(
        MediaMetadata.METADATA_KEY_ALBUM_ART,
        MediaMetadata.METADATA_KEY_ART,
        MediaMetadata.METADATA_KEY_DISPLAY_ICON,
    )

    /** URI keys in preference order. */
    val URI_KEYS = listOf(
        MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
        MediaMetadata.METADATA_KEY_ART_URI,
        MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
    )

    fun metadata(m: MediaMetadata?): MetadataSnapshot? {
        if (m == null) return null
        return MetadataSnapshot(
            title = m.text(MediaMetadata.METADATA_KEY_TITLE),
            displayTitle = m.text(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            artist = m.text(MediaMetadata.METADATA_KEY_ARTIST),
            albumArtist = m.text(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            displaySubtitle = m.text(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
            album = m.text(MediaMetadata.METADATA_KEY_ALBUM),
            durationMs = if (m.containsKey(MediaMetadata.METADATA_KEY_DURATION)) {
                m.getLong(MediaMetadata.METADATA_KEY_DURATION)
            } else {
                null
            },
            artworkToken = artworkToken(m),
        )
    }

    fun playback(p: PlaybackState?): PlaybackSnapshot? {
        if (p == null) return null
        return PlaybackSnapshot(
            state = p.state,
            actions = p.actions,
            positionMs = p.position,
            lastPositionUpdateElapsedMs = p.lastPositionUpdateTime,
            speed = p.playbackSpeed,
        )
    }

    /**
     * Stable artwork identity across binder parcels (a re-parcelled bitmap gets a new generationId, so that cannot
     * be used): dimensions + a sparse pixel sample for bitmaps, the URI string hash for URIs. Reads a handful of
     * pixels only; the bitmap reference is not retained.
     */
    fun artworkToken(m: MediaMetadata): String? {
        for (key in BITMAP_KEYS) {
            val bmp = runCatching { m.getBitmap(key) }.getOrNull() ?: continue
            return "b" + bitmapFingerprint(bmp)
        }
        val descBmp = runCatching { m.description?.iconBitmap }.getOrNull()
        if (descBmp != null) return "b" + bitmapFingerprint(descBmp)
        for (key in URI_KEYS) {
            val uri = m.getString(key)?.trim()
            if (!uri.isNullOrEmpty()) return "u" + Integer.toHexString(uri.hashCode())
        }
        val descUri = runCatching { m.description?.iconUri?.toString()?.trim() }.getOrNull()
        if (!descUri.isNullOrEmpty()) return "u" + Integer.toHexString(descUri.hashCode())
        return null
    }

    private fun bitmapFingerprint(bmp: Bitmap): String {
        val w = bmp.width
        val h = bmp.height
        var hash = 17
        if (w > 0 && h > 0 && bmp.config != Bitmap.Config.HARDWARE && !bmp.isRecycled) {
            val steps = 4
            for (iy in 0 until steps) {
                for (ix in 0 until steps) {
                    val x = (w - 1) * (2 * ix + 1) / (2 * steps)
                    val y = (h - 1) * (2 * iy + 1) / (2 * steps)
                    hash = 31 * hash + runCatching { bmp.getPixel(x, y) }.getOrDefault(0)
                }
            }
        }
        return "${w}x$h:${Integer.toHexString(hash)}"
    }

    private fun MediaMetadata.text(key: String): String? = runCatching { getText(key)?.toString() }.getOrNull()
}
