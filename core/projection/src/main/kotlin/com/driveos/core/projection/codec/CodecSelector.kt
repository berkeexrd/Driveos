package com.driveos.core.projection.codec

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import com.driveos.core.model.VideoCodec

/** Snapshot of one codec from `MediaCodecList` (plain data so selection logic is unit-testable). */
data class CodecCandidate(
    val name: String,
    val mime: String,
    val isEncoder: Boolean,
    /** `MediaCodecInfo.isHardwareAccelerated` (API 29+) or name heuristic below. */
    val isHardware: Boolean,
    val supportsLowLatency: Boolean,
    val supportsCbr: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFps: Int,
)

/**
 * Hardware-first codec selection (ADR-013): skip Google/AOSP software codecs (`OMX.google.*`, `c2.android.*`,
 * `c2.google.*`) whenever a hardware codec exists for the MIME type; prefer low-latency capable codecs.
 * Falls back to software only when no hardware codec exists (reported via [CodecCandidate.isHardware] = false).
 */
object CodecSelector {

    private val SOFTWARE_PREFIXES = listOf("omx.google.", "c2.android.", "c2.google.", "omx.ffmpeg.", "c2.ffmpeg.")

    /** Name heuristic used below API 29 (no `isHardwareAccelerated`). */
    fun looksSoftware(name: String): Boolean {
        val n = name.lowercase(java.util.Locale.ROOT)
        return SOFTWARE_PREFIXES.any { n.startsWith(it) } || n.contains(".sw.")
    }

    fun select(candidates: List<CodecCandidate>, mime: String, encoder: Boolean, width: Int = 0, height: Int = 0): CodecCandidate? {
        val matching = candidates.filter { it.mime.equals(mime, ignoreCase = true) && it.isEncoder == encoder }
            .filter { width <= 0 || height <= 0 || (it.maxWidth >= width && it.maxHeight >= height) || (it.maxWidth >= height && it.maxHeight >= width) }
        val hardware = matching.filter { it.isHardware }
        val pool = hardware.ifEmpty { matching }
        // Stable order: low-latency first, then CBR support, then original (vendor-preferred) order.
        return pool.withIndex()
            .sortedWith(compareByDescending<IndexedValue<CodecCandidate>> { it.value.supportsLowLatency }
                .thenByDescending { it.value.supportsCbr }
                .thenBy { it.index })
            .firstOrNull()?.value
    }

    /** Codecs for which a *hardware* implementation exists. */
    fun hardwareCodecs(candidates: List<CodecCandidate>, encoder: Boolean): Set<VideoCodec> =
        VideoCodec.entries.filter { codec ->
            candidates.any { it.isEncoder == encoder && it.isHardware && it.mime.equals(codec.mimeType, ignoreCase = true) }
        }.toSet()

    /** Reads the device codec list. */
    fun deviceCandidates(): List<CodecCandidate> {
        val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull() ?: return emptyList()
        val out = ArrayList<CodecCandidate>()
        for (info in infos) {
            if (Build.VERSION.SDK_INT >= 29 && info.isAlias) continue
            for (type in info.supportedTypes) {
                if (VideoCodec.entries.none { it.mimeType.equals(type, ignoreCase = true) }) continue
                val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                val video = caps.videoCapabilities ?: continue
                val hw = if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated && !info.isSoftwareOnly else !looksSoftware(info.name)
                val lowLatency = Build.VERSION.SDK_INT >= 30 &&
                    caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
                val cbr = info.isEncoder && caps.encoderCapabilities
                    ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true
                out += CodecCandidate(
                    name = info.name,
                    mime = type,
                    isEncoder = info.isEncoder,
                    isHardware = hw,
                    supportsLowLatency = lowLatency,
                    supportsCbr = cbr,
                    maxWidth = video.supportedWidths.upper,
                    maxHeight = video.supportedHeights.upper,
                    maxFps = video.supportedFrameRates.upper.coerceAtMost(240),
                )
            }
        }
        return out
    }
}
