package com.driveos.core.designsystem.glass

/**
 * Integer stack blur (Mario Klingemann's algorithm, re-implemented) on ARGB pixels in place. Used on the tiny,
 * downsampled glass backdrop (e.g. 160×90 px), where it costs well under a millisecond on any ARM core.
 * Pure Kotlin: unit-testable without Android.
 */
object StackBlur {
    fun blur(pixels: IntArray, width: Int, height: Int, radius: Int) {
        if (radius < 1 || width < 1 || height < 1) return
        require(pixels.size >= width * height) { "pixel buffer too small" }
        val tmp = IntArray(width * height)
        pass(pixels, tmp, width, height, radius, horizontal = true)
        pass(tmp, pixels, width, height, radius, horizontal = false)
    }

    /** One separable pass using a triangular (stack) kernel of size 2r+1. */
    private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        val div = (r + 1) * (r + 1)
        val line = IntArray(len)
        for (ln in 0 until lines) {
            for (i in 0 until len) line[i] = src[index(ln, i, w, horizontal)]
            for (i in 0 until len) {
                var a = 0; var rr = 0; var g = 0; var b = 0
                for (k in -r..r) {
                    val weight = r + 1 - kotlin.math.abs(k)
                    val p = line[(i + k).coerceIn(0, len - 1)]
                    a += ((p ushr 24) and 0xFF) * weight
                    rr += ((p ushr 16) and 0xFF) * weight
                    g += ((p ushr 8) and 0xFF) * weight
                    b += (p and 0xFF) * weight
                }
                dst[index(ln, i, w, horizontal)] =
                    ((a / div) shl 24) or ((rr / div) shl 16) or ((g / div) shl 8) or (b / div)
            }
        }
    }

    private fun index(line: Int, i: Int, w: Int, horizontal: Boolean) = if (horizontal) line * w + i else i * w + line
}
