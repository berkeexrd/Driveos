package com.driveos.core.media.artwork

import kotlin.math.max
import kotlin.math.roundToInt

/** Pure size math for artwork decoding/downsampling. */
object ArtworkSizing {

    /**
     * Largest power-of-two `inSampleSize` such that the decoded image's longer side is still >= [maxSizePx]
     * (so the final scale step only shrinks). Returns 1 for invalid input or images already within bounds.
     */
    fun inSampleSize(srcWidth: Int, srcHeight: Int, maxSizePx: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxSizePx <= 0) return 1
        val longest = max(srcWidth, srcHeight)
        var sample = 1
        while (longest / (sample * 2) >= maxSizePx) sample *= 2
        return sample
    }

    /** Target size fitting inside a [maxSizePx] square, preserving aspect ratio; never upscales; min 1 px. */
    fun fitWithin(srcWidth: Int, srcHeight: Int, maxSizePx: Int): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0) return 0 to 0
        if (maxSizePx <= 0) return srcWidth to srcHeight
        val longest = max(srcWidth, srcHeight)
        if (longest <= maxSizePx) return srcWidth to srcHeight
        val scale = maxSizePx.toFloat() / longest
        return (srcWidth * scale).roundToInt().coerceAtLeast(1) to (srcHeight * scale).roundToInt().coerceAtLeast(1)
    }
}
