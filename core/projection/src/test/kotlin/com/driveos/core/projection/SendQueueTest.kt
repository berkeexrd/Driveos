package com.driveos.core.projection

import com.driveos.core.projection.abr.EncodedUnit
import com.driveos.core.projection.abr.OfferResult
import com.driveos.core.projection.abr.SendQueue
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SendQueueTest {

    @Test
    fun dropsLatePFramesRequestsKeyframeOnceAndRecoversOnIdr() {
        var now = 1_000L
        var keyframeRequests = 0
        val queue = SendQueue(
            latencyBudgetMs = 40L,
            maxUnits = 10,
            nowMs = { now },
            onKeyframeNeeded = { keyframeRequests++ },
        )

        val cfg = EncodedUnit(byteArrayOf(1, 2), ptsUs = 0, isKeyframe = false, isCodecConfig = true, enqueuedAtMs = now)
        assertThat(queue.offer(cfg)).isEqualTo(OfferResult.QUEUED)

        val p1 = EncodedUnit(byteArrayOf(3, 4), ptsUs = 16_000, isKeyframe = false, isCodecConfig = false, enqueuedAtMs = now)
        assertThat(queue.offer(p1)).isEqualTo(OfferResult.QUEUED)

        // Advance past 40 ms budget
        now += 55L
        assertThat(queue.oldestAgeMs()).isEqualTo(55L)

        val p2 = EncodedUnit(byteArrayOf(5), ptsUs = 33_000, isKeyframe = false, isCodecConfig = false, enqueuedAtMs = now)
        assertThat(queue.offer(p2)).isEqualTo(OfferResult.DROPPED_LATE)
        assertThat(keyframeRequests).isEqualTo(1)

        // Subsequent P-frame dropped without re-requesting IDR
        val p3 = EncodedUnit(byteArrayOf(6), ptsUs = 50_000, isKeyframe = false, isCodecConfig = false, enqueuedAtMs = now)
        assertThat(queue.offer(p3)).isEqualTo(OfferResult.DROPPED_AWAITING_KEYFRAME)
        assertThat(keyframeRequests).isEqualTo(1)

        // IDR arrives: purges stale p1, preserves codec config, resumes queuing
        val idr = EncodedUnit(byteArrayOf(7, 8, 9), ptsUs = 66_000, isKeyframe = true, isCodecConfig = false, enqueuedAtMs = now)
        assertThat(queue.offer(idr)).isEqualTo(OfferResult.QUEUED)
        assertThat(queue.size()).isEqualTo(2) // cfg + idr
        assertThat(queue.droppedFrames).isEqualTo(3L) // p2 + p3 + purged p1

        assertThat(queue.take(100)).isSameInstanceAs(cfg)
        assertThat(queue.take(100)).isSameInstanceAs(idr)

        val p4 = EncodedUnit(byteArrayOf(10), ptsUs = 83_000, isKeyframe = false, isCodecConfig = false, enqueuedAtMs = now)
        assertThat(queue.offer(p4)).isEqualTo(OfferResult.QUEUED)
        queue.close()
        assertThat(queue.take(10)).isNull()
    }
}
