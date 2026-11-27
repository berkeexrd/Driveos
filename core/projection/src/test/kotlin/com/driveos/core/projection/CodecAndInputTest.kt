package com.driveos.core.projection

import com.driveos.core.model.VideoCodec
import com.driveos.core.projection.capture.TouchCoordinateMapper
import com.driveos.core.projection.codec.CodecCandidate
import com.driveos.core.projection.codec.CodecSelector
import com.driveos.core.projection.transport.Aoa
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CodecAndInputTest {

    @Test
    fun codecSelectorPrefersHardwareAndLowLatencyAndCbr() {
        val candidates = listOf(
            CodecCandidate("c2.android.avc.encoder", VideoCodec.H264.mimeType, true, isHardware = false, supportsLowLatency = true, supportsCbr = true, 1920, 1080, 60),
            CodecCandidate("c2.qti.avc.encoder", VideoCodec.H264.mimeType, true, isHardware = true, supportsLowLatency = false, supportsCbr = true, 3840, 2160, 60),
            CodecCandidate("c2.qti.avc.encoder.low_latency", VideoCodec.H264.mimeType, true, isHardware = true, supportsLowLatency = true, supportsCbr = true, 1920, 1080, 60),
        )
        val picked = CodecSelector.select(candidates, VideoCodec.H264.mimeType, encoder = true, width = 1280, height = 720)
        assertThat(picked?.name).isEqualTo("c2.qti.avc.encoder.low_latency")
        assertThat(CodecSelector.looksSoftware("OMX.google.h264.decoder")).isTrue()
        assertThat(CodecSelector.looksSoftware("c2.qti.avc.decoder")).isFalse()
        assertThat(CodecSelector.hardwareCodecs(candidates, encoder = true)).containsExactly(VideoCodec.H264)
    }

    @Test
    fun touchCoordinateMapperHandlesLetterboxingAndSourceScaling() {
        // 16:9 video (1280x720) displayed in a 1000x1000 square view -> letterboxed top/bottom
        val rect = TouchCoordinateMapper.fitVideoRect(viewW = 1000f, viewH = 1000f, videoW = 1280, videoH = 720)
        assertThat(rect.left).isWithin(0.01f).of(0f)
        assertThat(rect.width).isWithin(0.01f).of(1000f)
        assertThat(rect.height).isWithin(0.5f).of(562.5f)
        assertThat(rect.top).isWithin(0.5f).of(218.75f)

        // Center of view maps to (0.5, 0.5)
        val center = TouchCoordinateMapper.viewToNormalized(500f, 500f, rect)!!
        assertThat(center.first).isWithin(0.001f).of(0.5f)
        assertThat(center.second).isWithin(0.001f).of(0.5f)

        // Outside letterbox returns null when clampOutside = false
        assertThat(TouchCoordinateMapper.viewToNormalized(500f, 10f, rect, clampOutside = false)).isNull()

        val src = TouchCoordinateMapper.normalizedToSource(0.5f, 0.25f, 1280, 720)
        assertThat(src.first).isWithin(0.1f).of(640f)
        assertThat(src.second).isWithin(0.1f).of(180f)
    }

    @Test
    fun aoaHelpersParseVersionAndMatchAccessoryIdentity() {
        assertThat(Aoa.isAccessoryMode(Aoa.GOOGLE_VID, Aoa.PID_ACCESSORY)).isTrue()
        assertThat(Aoa.isAccessoryMode(Aoa.GOOGLE_VID, Aoa.PID_ACCESSORY_ADB)).isTrue()
        assertThat(Aoa.isAccessoryMode(0x1234, 0x5678)).isFalse()
        assertThat(Aoa.parseProtocolVersion(byteArrayOf(0x02, 0x00), 2)).isEqualTo(2)
        assertThat(Aoa.parseProtocolVersion(byteArrayOf(0x01), 1)).isEqualTo(0)

        val id = Aoa.Identity()
        assertThat(id.matches("DriveOS", "DriveOS Projection")).isTrue()
        assertThat(id.matches("Other", "DriveOS Projection")).isFalse()
        val payload = Aoa.stringPayload("DriveOS")
        assertThat(payload.last()).isEqualTo(0.toByte())
    }
}
