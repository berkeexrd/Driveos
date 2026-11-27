package com.driveos.core.projection.abr

import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One encoder output waiting to be written to the transport. */
class EncodedUnit(
    val data: ByteArray,
    val ptsUs: Long,
    val isKeyframe: Boolean,
    val isCodecConfig: Boolean,
    /** Local monotonic time (ms) when the unit was enqueued. */
    val enqueuedAtMs: Long,
)

/** Result of [SendQueue.offer]. */
enum class OfferResult { QUEUED, DROPPED_LATE, DROPPED_AWAITING_KEYFRAME }

/**
 * Latency-bounded sender queue between the encoder and the (possibly slow) transport writer — the sender-side half
 * of the frame-differencing / frame-skip strategy (ADR-014).
 *
 * Policy:
 * - Codec config and keyframes are always queued. A keyframe purges every queued non-config unit in front of it
 *   (they are superseded: the decoder can start from the IDR).
 * - A non-key frame is dropped when the oldest queued unit is older than [latencyBudgetMs] (the link cannot keep
 *   up). Once a P-frame is dropped, every following P-frame is also dropped until the next keyframe (they would
 *   reference a missing frame), and [onKeyframeNeeded] is invoked once so the encoder emits an IDR
 *   (`PARAMETER_KEY_REQUEST_SYNC_FRAME`).
 * - A hard [maxUnits] bound protects memory.
 *
 * Thread-safe: the encoder thread offers, a writer thread takes.
 */
class SendQueue(
    private val latencyBudgetMs: Long = 40,
    private val maxUnits: Int = 30,
    private val nowMs: () -> Long,
    private val onKeyframeNeeded: () -> Unit,
) {
    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val queue = ArrayDeque<EncodedUnit>()
    private var awaitingKeyframe = false
    private var closed = false

    var droppedFrames: Long = 0
        private set
    var queuedBytes: Long = 0
        private set

    fun offer(unit: EncodedUnit): OfferResult = lock.withLock {
        if (closed) return OfferResult.DROPPED_LATE
        if (unit.isCodecConfig) {
            enqueue(unit)
            return OfferResult.QUEUED
        }
        if (unit.isKeyframe) {
            purgeNonConfig()
            awaitingKeyframe = false
            enqueue(unit)
            return OfferResult.QUEUED
        }
        if (awaitingKeyframe) {
            droppedFrames++
            return OfferResult.DROPPED_AWAITING_KEYFRAME
        }
        val oldest = queue.peekFirst()
        val late = oldest != null && nowMs() - oldest.enqueuedAtMs > latencyBudgetMs
        if (late || queue.size >= maxUnits) {
            droppedFrames++
            awaitingKeyframe = true
            onKeyframeNeeded()
            return OfferResult.DROPPED_LATE
        }
        enqueue(unit)
        OfferResult.QUEUED
    }

    /** Blocks up to [timeoutMs] for the next unit; null on timeout or when closed and drained. */
    fun take(timeoutMs: Long): EncodedUnit? = lock.withLock {
        var remainingNs = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (queue.isEmpty()) {
            if (closed || remainingNs <= 0) return null
            remainingNs = notEmpty.awaitNanos(remainingNs)
        }
        val u = queue.pollFirst()!!
        queuedBytes -= u.data.size
        u
    }

    /** Age (ms) of the oldest queued unit, 0 when empty. Fed to the ABR as `sendQueueDelayMs`. */
    fun oldestAgeMs(): Long = lock.withLock {
        queue.peekFirst()?.let { (nowMs() - it.enqueuedAtMs).coerceAtLeast(0) } ?: 0
    }

    fun size(): Int = lock.withLock { queue.size }

    fun close() = lock.withLock {
        closed = true
        queue.clear()
        queuedBytes = 0
        notEmpty.signalAll()
    }

    private fun enqueue(unit: EncodedUnit) {
        queue.addLast(unit)
        queuedBytes += unit.data.size
        notEmpty.signal()
    }

    private fun purgeNonConfig() {
        val it = queue.iterator()
        while (it.hasNext()) {
            val u = it.next()
            if (!u.isCodecConfig) {
                it.remove()
                queuedBytes -= u.data.size
                droppedFrames++
            }
        }
    }
}
