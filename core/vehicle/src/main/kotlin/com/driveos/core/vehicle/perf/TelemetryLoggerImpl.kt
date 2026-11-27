package com.driveos.core.vehicle.perf

import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.PerformanceMonitor
import com.driveos.core.model.TelemetryLogger
import com.driveos.core.model.TelemetrySample
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure parsers and formatters for [TelemetryLoggerImpl] (unit-testable without Android runtime).
 */
internal object TelemetryCodec {
    const val CSV_HEADER =
        "timestampMs,thermalLevel,deviceTempC,batteryTempC,tier,fps,jankPercent,cpuPercent,javaHeapMb,nativeHeapMb,note"

    fun toCsv(samples: List<TelemetrySample>): String = buildString {
        appendLine(CSV_HEADER)
        for (s in samples) {
            append(s.timestampMs).append(',')
            append(s.thermalLevel.name).append(',')
            append(fmt(s.deviceTempC)).append(',')
            append(fmt(s.batteryTempC)).append(',')
            append(s.tier.name).append(',')
            append(fmt(s.fps)).append(',')
            append(fmt(s.jankPercent)).append(',')
            append(fmt(s.cpuPercent)).append(',')
            append(fmt(s.javaHeapMb)).append(',')
            append(fmt(s.nativeHeapMb)).append(',')
            append(escapeCsv(s.note))
            appendLine()
        }
    }

    fun toJsonl(samples: List<TelemetrySample>): String = buildString {
        for (s in samples) {
            append('{')
            append("\"timestampMs\":").append(s.timestampMs)
            append(",\"thermalLevel\":\"").append(s.thermalLevel.name).append('"')
            append(",\"deviceTempC\":").append(jsonNum(s.deviceTempC))
            append(",\"batteryTempC\":").append(jsonNum(s.batteryTempC))
            append(",\"tier\":\"").append(s.tier.name).append('"')
            append(",\"fps\":").append(jsonNum(s.fps))
            append(",\"jankPercent\":").append(jsonNum(s.jankPercent))
            append(",\"cpuPercent\":").append(jsonNum(s.cpuPercent))
            append(",\"javaHeapMb\":").append(jsonNum(s.javaHeapMb))
            append(",\"nativeHeapMb\":").append(jsonNum(s.nativeHeapMb))
            append(",\"note\":").append(if (s.note == null) "null" else "\"${escapeJson(s.note!!)}\"")
            appendLine('}')
        }
    }

    /**
     * Parses `/proc/self/stat` and returns `utime + stime` in clock ticks (fields 14 and 15, 1-indexed).
     * Handles process names containing spaces/parentheses by finding the last `)`.
     */
    fun parseProcSelfStatTicks(statLine: String): Long? {
        val closeParen = statLine.lastIndexOf(')')
        if (closeParen < 0 || closeParen + 2 >= statLine.length) return null
        val fields = statLine.substring(closeParen + 2).trim().split(Regex("\\s+"))
        // Field 3 (state) is index 0 after ") ". utime is field 14 -> index 11, stime is field 15 -> index 12.
        if (fields.size <= 12) return null
        val utime = fields[11].toLongOrNull() ?: return null
        val stime = fields[12].toLongOrNull() ?: return null
        return utime + stime
    }

    /** Computes process CPU percentage (0..100 normalized by core count) from two `/proc/self/stat` samples. */
    fun computeCpuPercent(
        deltaTicks: Long,
        deltaWallMs: Long,
        clockTicksPerSecond: Long = 100L,
        cpuCores: Int = 1,
    ): Float? {
        if (deltaTicks < 0 || deltaWallMs <= 0 || clockTicksPerSecond <= 0 || cpuCores <= 0) return null
        val cpuMs = deltaTicks.toDouble() * 1000.0 / clockTicksPerSecond.toDouble()
        val pct = (cpuMs / (deltaWallMs.toDouble() * cpuCores.toDouble())) * 100.0
        return pct.toFloat().coerceIn(0f, 100f)
    }

    private fun fmt(v: Float?): String = if (v == null) "" else String.format(Locale.ROOT, "%.2f", v)

    private fun jsonNum(v: Float?): String = if (v == null) "null" else String.format(Locale.ROOT, "%.2f", v)

    private fun escapeCsv(note: String?): String {
        if (note == null) return ""
        val needsQuote = note.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuote) "\"${note.replace("\"", "\"\"")}\"" else note
    }

    private fun escapeJson(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }
}

/**
 * Windowed frame-timing accumulator fed by Choreographer (or tests). Thread-safe via synchronization.
 */
internal class FrameMetricsWindow(refreshRateHz: Float) {
    private val jankThresholdNs: Long = ((1_000_000_000.0 / refreshRateHz.coerceIn(30f, 240f)) * 1.25).toLong()
    private var lastFrameNs: Long = -1L
    private var totalFrames: Int = 0
    private var jankFrames: Int = 0
    private var totalDurationNs: Long = 0L

    @Synchronized
    fun onFrame(frameTimeNanos: Long) {
        if (lastFrameNs >= 0L) {
            val delta = frameTimeNanos - lastFrameNs
            if (delta in 1L..MAX_FRAME_DELTA_NS) {
                totalFrames++
                totalDurationNs += delta
                if (delta > jankThresholdNs) jankFrames++
            }
        }
        lastFrameNs = frameTimeNanos
    }

    @Synchronized
    fun snapshotAndReset(): Pair<Float?, Float?> {
        if (totalFrames == 0 || totalDurationNs <= 0L) return null to null
        val fps = (totalFrames.toDouble() * 1_000_000_000.0 / totalDurationNs.toDouble()).toFloat()
        val jankPct = (jankFrames.toFloat() * 100f) / totalFrames.toFloat()
        totalFrames = 0
        jankFrames = 0
        totalDurationNs = 0L
        return fps to jankPct
    }

    @Synchronized
    fun reset() {
        lastFrameNs = -1L
        totalFrames = 0
        jankFrames = 0
        totalDurationNs = 0L
    }

    private companion object {
        // Ignore pauses > 2 s (e.g. backgrounded / screen off).
        const val MAX_FRAME_DELTA_NS = 2_000_000_000L
    }
}

/**
 * On-device thermal & performance telemetry recorder (ADR-020, GDPR/KVKK data-minimized).
 *
 * Keeps a bounded in-memory ring buffer (~2 h at 1 sample / 5 s) and exports CSV or JSONL on user request.
 */
@Singleton
class TelemetryLoggerImpl internal constructor(
    private val context: Context?,
    private val performanceMonitor: PerformanceMonitor,
    private val clock: DriveClock,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val maxSamples: Int = DEFAULT_CAPACITY,
    private val sampleIntervalMs: Long = SAMPLE_INTERVAL_MS,
) : TelemetryLogger {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        performanceMonitor: PerformanceMonitor,
        clock: DriveClock,
        @Dispatcher(DriveDispatchers.IO) io: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope,
    ) : this(context, performanceMonitor, clock, io, scope, DEFAULT_CAPACITY, SAMPLE_INTERVAL_MS)

    private val _isRecording = MutableStateFlow(false)
    override val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val bufferLock = Any()
    private val buffer = ArrayDeque<TelemetrySample>(minOf(maxSamples, 128))

    private val frameWindow = FrameMetricsWindow(performanceMonitor.deviceCapabilities.refreshRateHz)
    private var samplingJob: Job? = null
    private var mainHandler: Handler? = null
    private var choreographerRunning = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!choreographerRunning) return
            frameWindow.onFrame(frameTimeNanos)
            runCatching { Choreographer.getInstance().postFrameCallback(this) }
        }
    }

    override fun start() {
        if (_isRecording.value) return
        _isRecording.value = true
        frameWindow.reset()
        startChoreographer()
        samplingJob = scope.launch(io) {
            var prevTicks = readProcSelfStatTicks()
            var prevElapsed = clock.elapsedRealtimeMs()
            while (isActive && _isRecording.value) {
                delay(sampleIntervalMs)
                val nowElapsed = clock.elapsedRealtimeMs()
                val curTicks = readProcSelfStatTicks()
                val cpuPct = if (prevTicks != null && curTicks != null) {
                    TelemetryCodec.computeCpuPercent(
                        deltaTicks = curTicks - prevTicks,
                        deltaWallMs = nowElapsed - prevElapsed,
                        cpuCores = performanceMonitor.deviceCapabilities.cpuCores.coerceAtLeast(1),
                    )
                } else {
                    null
                }
                prevTicks = curTicks
                prevElapsed = nowElapsed

                val (fps, jankPct) = frameWindow.snapshotAndReset()
                val thermal = performanceMonitor.thermal.value
                val policy = performanceMonitor.policy.value
                val runtime = Runtime.getRuntime()
                val javaHeapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024f * 1024f)
                val nativeHeapMb = runCatching { Debug.getNativeHeapAllocatedSize() / (1024f * 1024f) }.getOrNull()

                record(
                    TelemetrySample(
                        timestampMs = clock.nowEpochMs(),
                        thermalLevel = thermal.level,
                        deviceTempC = thermal.deviceTempC,
                        batteryTempC = thermal.batteryTempC,
                        tier = policy.tier,
                        fps = fps,
                        jankPercent = jankPct,
                        cpuPercent = cpuPct,
                        javaHeapMb = javaHeapMb,
                        nativeHeapMb = nativeHeapMb,
                    ),
                )
            }
        }
    }

    override fun stop() {
        if (!_isRecording.value) return
        _isRecording.value = false
        stopChoreographer()
        samplingJob?.cancel()
        samplingJob = null
    }

    override fun record(sample: TelemetrySample) {
        synchronized(bufferLock) {
            while (buffer.size >= maxSamples) buffer.removeFirst()
            buffer.addLast(sample)
        }
    }

    override suspend fun recent(limit: Int): List<TelemetrySample> = synchronized(bufferLock) {
        if (limit <= 0) return emptyList()
        if (buffer.size <= limit) buffer.toList() else buffer.subList(buffer.size - limit, buffer.size).toList()
    }

    override suspend fun exportCsv(): String = withContext(io) {
        TelemetryCodec.toCsv(recent(maxSamples))
    }

    /** JSONL export for structured analysis or file dump. */
    suspend fun exportJsonl(): String = withContext(io) {
        TelemetryCodec.toJsonl(recent(maxSamples))
    }

    /** Writes the current telemetry ring buffer to an app-private export file (CSV or JSONL). */
    suspend fun exportToPrivateFile(format: String = "csv"): File? = withContext(io) {
        val dir = context?.getExternalFilesDir("telemetry") ?: context?.filesDir ?: return@withContext null
        dir.mkdirs()
        val isJsonl = format.equals("jsonl", ignoreCase = true)
        val ext = if (isJsonl) "jsonl" else "csv"
        val file = File(dir, "driveos_telemetry_${clock.nowEpochMs()}.$ext")
        file.writeText(if (isJsonl) exportJsonl() else exportCsv(), Charsets.UTF_8)
        file
    }

    override suspend fun clear() {
        synchronized(bufferLock) {
            buffer.clear()
        }
    }

    private fun startChoreographer() {
        val looper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return
        val handler = mainHandler ?: Handler(looper).also { mainHandler = it }
        choreographerRunning = true
        handler.post {
            if (choreographerRunning) {
                runCatching { Choreographer.getInstance().postFrameCallback(frameCallback) }
            }
        }
    }

    private fun stopChoreographer() {
        choreographerRunning = false
        mainHandler?.post {
            runCatching { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        }
    }

    private fun readProcSelfStatTicks(): Long? = runCatching {
        val text = File("/proc/self/stat").readText()
        TelemetryCodec.parseProcSelfStatTicks(text)
    }.getOrNull()

    companion object {
        /** 2 hours at 1 sample / 5 s. */
        const val DEFAULT_CAPACITY = 1_440
        const val SAMPLE_INTERVAL_MS = 5_000L
    }
}
