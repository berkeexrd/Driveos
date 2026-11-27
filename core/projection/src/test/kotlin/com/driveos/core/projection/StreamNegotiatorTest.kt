package com.driveos.core.projection

import com.driveos.core.model.ProjectionConfig
import com.driveos.core.model.ProjectionRole
import com.driveos.core.model.VideoCodec
import com.driveos.core.projection.protocol.Capabilities
import com.driveos.core.projection.protocol.ClockSync
import com.driveos.core.projection.protocol.InputKind
import com.driveos.core.projection.protocol.StreamNegotiator
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StreamNegotiatorTest {

    private fun caps(
        role: ProjectionRole,
        codecs: Set<VideoCodec> = setOf(VideoCodec.H264, VideoCodec.HEVC),
        maxW: Int = 1920,
        maxH: Int = 1080,
        displayW: Int = 1920,
        displayH: Int = 720,
        dpi: Int = 160,
        fps: Int = 60,
    ) = Capabilities(
        role = role,
        codecs = codecs,
        inputKinds = setOf(InputKind.TOUCH, InputKind.KEY, InputKind.ROTARY),
        lowLatency = true,
        maxWidth = maxW,
        maxHeight = maxH,
        displayWidthPx = displayW,
        displayHeightPx = displayH,
        densityDpi = dpi,
        maxFps = fps,
        deviceName = role.name,
    )

    @Test
    fun selectsPreferredCodecWhenSupportedByBothElseFallsBackToH264() {
        val reqHevc = ProjectionConfig(width = 1920, height = 1080, fps = 60, codec = VideoCodec.HEVC)
        val bothHevc = StreamNegotiator.negotiate(
            reqHevc,
            caps(ProjectionRole.SOURCE, setOf(VideoCodec.H264, VideoCodec.HEVC)),
            caps(ProjectionRole.SINK, setOf(VideoCodec.H264, VideoCodec.HEVC)),
        ) as StreamNegotiator.Result.Ok
        assertThat(bothHevc.config.codec).isEqualTo(VideoCodec.HEVC)

        val sinkH264Only = StreamNegotiator.negotiate(
            reqHevc,
            caps(ProjectionRole.SOURCE, setOf(VideoCodec.H264, VideoCodec.HEVC)),
            caps(ProjectionRole.SINK, setOf(VideoCodec.H264)),
        ) as StreamNegotiator.Result.Ok
        assertThat(sinkH264Only.config.codec).isEqualTo(VideoCodec.H264)
    }

    @Test
    fun reportsIncompatibleWhenNoCommonCodec() {
        val res = StreamNegotiator.negotiate(
            ProjectionConfig(),
            caps(ProjectionRole.SOURCE, setOf(VideoCodec.HEVC)),
            caps(ProjectionRole.SINK, setOf(VideoCodec.H264)),
        )
        assertThat(res).isInstanceOf(StreamNegotiator.Result.Incompatible::class.java)
    }

    @Test
    fun preservesSinkAspectRatioAndScalesDensityProportionally() {
        // Ultra-wide 1920x720 sink, user cap 1280x720 pixel budget
        val res = StreamNegotiator.negotiate(
            ProjectionConfig(width = 1280, height = 720, fps = 60),
            caps(ProjectionRole.SOURCE, maxW = 1920, maxH = 1080, fps = 60),
            caps(ProjectionRole.SINK, displayW = 1920, displayH = 720, dpi = 160, fps = 30),
        ) as StreamNegotiator.Result.Ok

        val cfg = res.config
        assertThat(cfg.width % 2).isEqualTo(0)
        assertThat(cfg.height % 2).isEqualTo(0)
        assertThat(cfg.width.toLong() * cfg.height).isAtMost(1280L * 720L)
        // Aspect ratio preserved closely (~2.67)
        assertThat(cfg.width.toFloat() / cfg.height).isWithin(0.05f).of(1920f / 720f)
        // Density scaled so dp width stays ~1920 dp
        val dpWidth = cfg.width * 160f / cfg.densityDpi
        assertThat(dpWidth).isWithin(25f).of(1920f)
        // FPS clamped to sink maxFps (30)
        assertThat(cfg.fps).isEqualTo(30)
    }

    @Test
    fun clockSyncComputesMinRttOffsetAndIgnoresNegativeRtt() {
        val sync = ClockSync(windowSize = 4)
        // Peer clock is +50_000 us ahead of local clock.
        // Sample 1: RTT = 10_000 us (t0=1000, t1=56000, t2=56000, t3=11000) -> offset = +50_000
        sync.onPong(t0 = 1_000, t1 = 56_000, t2 = 56_000, t3 = 11_000)
        assertThat(sync.lastRttUs).isEqualTo(10_000L)
        assertThat(sync.offsetUs).isEqualTo(50_000L)
        assertThat(sync.peerToLocalUs(60_000L)).isEqualTo(10_000L)

        // Sample 2: asymmetric queuing spike (RTT = 40_000 us); min-RTT sample should still win!
        sync.onPong(t0 = 20_000, t1 = 105_000, t2 = 105_000, t3 = 60_000)
        assertThat(sync.minRttUs).isEqualTo(10_000L)
        assertThat(sync.offsetUs).isEqualTo(50_000L)

        // Bogus negative RTT ignored
        sync.onPong(t0 = 100_000, t1 = 10_000, t2 = 20_000, t3 = 105_000)
        assertThat(sync.lastRttUs).isEqualTo(40_000L)
    }
}
