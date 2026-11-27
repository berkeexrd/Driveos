package com.driveos.core.projection

import com.driveos.core.model.KeyAction
import com.driveos.core.model.ProjectionConfig
import com.driveos.core.model.ProjectionInputEvent
import com.driveos.core.model.ProjectionRole
import com.driveos.core.model.ProjectionTransport
import com.driveos.core.model.TouchAction
import com.driveos.core.model.VideoCodec
import com.driveos.core.projection.protocol.ByeReason
import com.driveos.core.projection.protocol.Capabilities
import com.driveos.core.projection.protocol.Feedback
import com.driveos.core.projection.protocol.IdrReason
import com.driveos.core.projection.protocol.InputKind
import com.driveos.core.projection.protocol.SourceStats
import com.driveos.core.projection.protocol.StreamConfig
import com.driveos.core.projection.protocol.StreamNegotiator
import com.driveos.core.projection.session.ProtocolConnection
import com.driveos.core.projection.session.SinkEndpoint
import com.driveos.core.projection.session.SourceEndpoint
import com.driveos.core.projection.transport.TcpServer
import com.driveos.core.projection.transport.connectTcp
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * Full-duplex loopback integration test over a real localhost TCP socket verifying:
 * HELLO handshake -> StreamNegotiator -> StreamConfig -> CodecConfig -> VideoFrames (IDR + P) ->
 * Touch / Key / Rotary back-channel -> Feedback -> RequestIdr -> DisplayConfig -> Ping/Pong RTT -> Bye.
 */
class LoopbackSessionTest {

    @Test
    fun fullLoopbackHandshakeVideoInputAndRttOverLocalhostTcp() = runBlocking {
        val server = TcpServer(port = 0, bindAddress = InetAddress.getLoopbackAddress()).bind()
        val port = server.localPort
        assertThat(port).isGreaterThan(0)

        val acceptDeferred = async { server.acceptOne(ProjectionTransport.ADB_SOCKET) }
        val clientLink = connectTcp("127.0.0.1", port, ProjectionTransport.ADB_SOCKET)
        val serverLink = acceptDeferred.await()

        val receivedInputs = CopyOnWriteArrayList<ProjectionInputEvent>()
        val inputsLatch = CountDownLatch(3)
        val feedbackLatch = CountDownLatch(1)
        val idrLatch = CountDownLatch(1)
        val displayLatch = CountDownLatch(1)
        val sourceRttLatch = CountDownLatch(1)
        val sinkClosedLatch = CountDownLatch(1)
        val receivedFeedback = AtomicReference<Feedback?>()
        val receivedIdr = AtomicReference<IdrReason?>()
        val receivedDisplay = AtomicReference<Triple<Int, Int, Int>?>()
        val sinkCloseReason = AtomicReference<ByeReason?>()

        val streamConfigLatch = CountDownLatch(1)
        val codecConfigLatch = CountDownLatch(1)
        val framesLatch = CountDownLatch(2)
        val statsLatch = CountDownLatch(1)
        val sinkRttLatch = CountDownLatch(1)
        val receivedStreamConfig = AtomicReference<StreamConfig?>()
        val receivedCodecConfig = AtomicReference<Pair<VideoCodec, ByteArray>?>()
        val receivedFrames = CopyOnWriteArrayList<Triple<Long, Boolean, ByteArray>>()
        val receivedSourceStats = AtomicReference<SourceStats?>()

        val sourceCaps = Capabilities(
            role = ProjectionRole.SOURCE,
            codecs = setOf(VideoCodec.H264, VideoCodec.HEVC),
            inputKinds = setOf(InputKind.TOUCH, InputKind.KEY, InputKind.ROTARY),
            lowLatency = true,
            maxWidth = 1920,
            maxHeight = 1080,
            displayWidthPx = 1080,
            displayHeightPx = 2400,
            densityDpi = 420,
            maxFps = 60,
            deviceName = "TestPhone",
        )
        val sinkCaps = Capabilities(
            role = ProjectionRole.SINK,
            codecs = setOf(VideoCodec.H264),
            inputKinds = setOf(InputKind.TOUCH, InputKind.KEY, InputKind.ROTARY),
            lowLatency = true,
            maxWidth = 1920,
            maxHeight = 1080,
            displayWidthPx = 1280,
            displayHeightPx = 720,
            densityDpi = 160,
            maxFps = 60,
            deviceName = "TestHeadUnit",
        )

        val source = SourceEndpoint(
            ProtocolConnection(serverLink),
            sourceCaps,
            object : SourceEndpoint.Listener {
                override fun onInput(event: ProjectionInputEvent) {
                    receivedInputs += event
                    inputsLatch.countDown()
                }
                override fun onFeedback(feedback: Feedback) {
                    receivedFeedback.set(feedback)
                    feedbackLatch.countDown()
                }
                override fun onIdrRequested(reason: IdrReason) {
                    receivedIdr.set(reason)
                    idrLatch.countDown()
                }
                override fun onDisplayConfig(widthPx: Int, heightPx: Int, densityDpi: Int) {
                    receivedDisplay.set(Triple(widthPx, heightPx, densityDpi))
                    displayLatch.countDown()
                }
                override fun onRtt(rttUs: Long) {
                    sourceRttLatch.countDown()
                }
                override fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?) = Unit
            },
        )
        val sink = SinkEndpoint(
            ProtocolConnection(clientLink),
            sinkCaps,
            object : SinkEndpoint.Listener {
                override fun onStreamConfig(config: StreamConfig) {
                    receivedStreamConfig.set(config)
                    streamConfigLatch.countDown()
                }
                override fun onCodecConfig(codec: VideoCodec, data: ByteArray) {
                    receivedCodecConfig.set(codec to data)
                    codecConfigLatch.countDown()
                }
                override fun onFrame(ptsUs: Long, keyframe: Boolean, data: ByteArray, arrivalUs: Long) {
                    receivedFrames += Triple(ptsUs, keyframe, data)
                    framesLatch.countDown()
                }
                override fun onSourceStats(stats: SourceStats) {
                    receivedSourceStats.set(stats)
                    statsLatch.countDown()
                }
                override fun onRtt(rttUs: Long) {
                    sinkRttLatch.countDown()
                }
                override fun onClosed(reason: ByeReason?, detail: String?, error: Throwable?) {
                    sinkCloseReason.set(reason)
                    sinkClosedLatch.countDown()
                }
            },
        )

        try {
            // 1. Concurrent HELLO handshake
            val srcHandshake = async(kotlinx.coroutines.Dispatchers.IO) { source.handshake(5_000) }
            val sinkHandshake = async(kotlinx.coroutines.Dispatchers.IO) { sink.handshake(5_000) }
            val peerSinkCaps = srcHandshake.await()
            val peerSourceCaps = sinkHandshake.await()
            assertThat(peerSinkCaps.deviceName).isEqualTo("TestHeadUnit")
            assertThat(peerSourceCaps.deviceName).isEqualTo("TestPhone")

            // 2. Negotiate & send StreamConfig + CodecConfig + IDR + P-frame + SourceStats
            val neg = StreamNegotiator.negotiate(
                ProjectionConfig(width = 1280, height = 720, fps = 60, bitrateBps = 6_000_000, codec = VideoCodec.HEVC),
                sourceCaps,
                peerSinkCaps,
            ) as StreamNegotiator.Result.Ok
            assertThat(neg.config.codec).isEqualTo(VideoCodec.H264) // sink only supports H.264

            val spsPps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1F, 0, 0, 0, 1, 0x68, 0xCE.toByte())
            val idrPayload = ByteArray(1024) { (it and 0xFF).toByte() }
            val pPayload = ByteArray(256) { ((it + 13) and 0xFF).toByte() }

            assertThat(source.sendStreamConfig(neg.config)).isTrue()
            assertThat(source.sendCodecConfig(VideoCodec.H264, spsPps)).isTrue()
            assertThat(source.sendFrame(100_000L, keyframe = true, data = idrPayload)).isTrue()
            assertThat(source.sendFrame(116_667L, keyframe = false, data = pPayload)).isTrue()
            assertThat(source.sendStats(SourceStats(5_500L, 1_200L, 6_000_000, 60, 0))).isTrue()

            assertThat(streamConfigLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(codecConfigLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(framesLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(statsLatch.await(3, TimeUnit.SECONDS)).isTrue()

            assertThat(receivedStreamConfig.get()).isEqualTo(neg.config)
            assertThat(receivedCodecConfig.get()?.first).isEqualTo(VideoCodec.H264)
            assertThat(receivedCodecConfig.get()?.second).isEqualTo(spsPps)
            assertThat(receivedFrames).hasSize(2)
            assertThat(receivedFrames[0].second).isTrue()
            assertThat(receivedFrames[0].third).isEqualTo(idrPayload)
            assertThat(receivedFrames[1].second).isFalse()
            assertThat(receivedFrames[1].third).isEqualTo(pPayload)
            assertThat(receivedSourceStats.get()?.fps).isEqualTo(60)
            assertThat(source.bytesSent).isGreaterThan(1300L)
            assertThat(sink.bytesReceived).isGreaterThan(1300L)

            // 3. Back-channel Touch + Key + Rotary + Feedback + RequestIdr + DisplayConfig
            assertThat(sink.sendInput(ProjectionInputEvent.Touch(TouchAction.DOWN, 1, 0.75f, 0.25f, 1_000L))).isTrue()
            assertThat(sink.sendInput(ProjectionInputEvent.Key(85, KeyAction.DOWN, 0, 1_010L))).isTrue()
            assertThat(sink.sendInput(ProjectionInputEvent.Rotary(2, 1_020L))).isTrue()
            assertThat(sink.sendFeedback(Feedback(500, 2, 2, 0, 1400, 4_200, 0))).isTrue()
            assertThat(sink.requestIdr(IdrReason.SURFACE_CHANGED)).isTrue()
            assertThat(sink.sendDisplayConfig(1920, 720, 160)).isTrue()

            assertThat(inputsLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(feedbackLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(idrLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(displayLatch.await(3, TimeUnit.SECONDS)).isTrue()

            val touch = receivedInputs[0] as ProjectionInputEvent.Touch
            assertThat(touch.action).isEqualTo(TouchAction.DOWN)
            assertThat(touch.xNorm).isWithin(1f / 65535f).of(0.75f)
            assertThat(touch.yNorm).isWithin(1f / 65535f).of(0.25f)
            assertThat(receivedInputs[1]).isEqualTo(ProjectionInputEvent.Key(85, KeyAction.DOWN, 0, 1_010L))
            assertThat(receivedInputs[2]).isEqualTo(ProjectionInputEvent.Rotary(2, 1_020L))
            assertThat(receivedFeedback.get()?.meanDecodeLatencyUs).isEqualTo(4_200L)
            assertThat(receivedIdr.get()).isEqualTo(IdrReason.SURFACE_CHANGED)
            assertThat(receivedDisplay.get()).isEqualTo(Triple(1920, 720, 160))

            // 4. Bidirectional PING/PONG RTT + ClockSync
            assertThat(source.ping()).isTrue()
            assertThat(sink.ping()).isTrue()
            assertThat(sourceRttLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(sinkRttLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(source.clockSync.lastRttUs).isNotNull()
            assertThat(sink.clockSync.lastRttUs).isNotNull()
            assertThat(sink.clockSync.offsetUs).isNotNull()

            // 5. Clean BYE shutdown
            source.close(ByeReason.USER_STOPPED, "loopback complete")
            assertThat(sinkClosedLatch.await(3, TimeUnit.SECONDS)).isTrue()
            assertThat(sinkCloseReason.get()).isEqualTo(ByeReason.USER_STOPPED)
        } finally {
            runCatching { source.close() }
            runCatching { sink.close() }
            runCatching { server.close() }
        }
    }
}
