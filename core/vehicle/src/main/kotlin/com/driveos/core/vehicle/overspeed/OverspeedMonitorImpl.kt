package com.driveos.core.vehicle.overspeed

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.OverspeedAlert
import com.driveos.core.model.OverspeedMonitor
import com.driveos.core.model.SettingsRepository
import com.driveos.core.model.SpeedAlertSettings
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.VehicleRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Rate limiter for the overspeed chime (COMPLIANCE §1.4: ≤ 1 chime / 30 s per limit; a new limit value may
 * chime immediately). Pure, unit-tested.
 */
class ChimeRateLimiter(private val minIntervalMs: Long = 30_000L) {
    private var lastChimeMs: Long = Long.MIN_VALUE
    private var lastLimit: Int? = null

    fun tryAcquire(limitKph: Int?, nowMs: Long): Boolean {
        val limitChanged = limitKph != lastLimit
        val elapsedOk = lastChimeMs == Long.MIN_VALUE || nowMs - lastChimeMs >= minIntervalMs
        if (!limitChanged && !elapsedOk) return false
        lastChimeMs = nowMs
        lastLimit = limitKph
        return true
    }
}

/**
 * Short synthesized two-tone chime played through [AudioTrack] with navigation-guidance audio attributes and
 * transient may-duck audio focus (music ducks, never pauses). No bundled audio asset needed.
 */
@Singleton
class OverspeedChimePlayer @Inject constructor(
    @ApplicationContext private val context: Context,
    @Dispatcher(DriveDispatchers.IO) private val io: CoroutineDispatcher,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private val pcm: ShortArray by lazy { synthesize() }

    suspend fun play() = withContext(io) {
        val am = audioManager ?: return@withContext
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { }
            .build()
        if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return@withContext
        var track: AudioTrack? = null
        try {
            val data = pcm
            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(data.size * 2)
                .build()
            track.write(data, 0, data.size)
            track.play()
            delay(data.size * 1000L / SAMPLE_RATE + 60)
        } catch (e: IllegalStateException) {
            // Audio HAL unavailable / track init failed: the visual alert still works.
        } catch (e: UnsupportedOperationException) {
            // Same as above.
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
            am.abandonAudioFocusRequest(focus)
        }
    }

    /** 2 × 140 ms tones (880 Hz then 1175 Hz) with 10 ms attack/release envelopes. */
    private fun synthesize(): ShortArray {
        val toneSamples = SAMPLE_RATE * 140 / 1000
        val gapSamples = SAMPLE_RATE * 60 / 1000
        val out = ShortArray(toneSamples * 2 + gapSamples)
        fun tone(offset: Int, freq: Double) {
            val ramp = SAMPLE_RATE * 10 / 1000
            for (i in 0 until toneSamples) {
                val env = min(1.0, min(i, toneSamples - 1 - i).toDouble() / ramp)
                val v = sin(2 * PI * freq * i / SAMPLE_RATE) * env * 0.55
                out[offset + i] = (v * Short.MAX_VALUE).toInt().toShort()
            }
        }
        tone(0, 880.0)
        tone(toneSamples + gapSamples, 1174.66)
        return out
    }

    private companion object {
        const val SAMPLE_RATE = 22_050
    }
}

/**
 * [OverspeedMonitor]: vehicle speed + OSM limit + the active profile's [SpeedAlertSettings] through
 * [OverspeedAlert.evaluate] (tolerance + hysteresis); the chime plays on the edge into OVER, rate-limited.
 */
@Singleton
class OverspeedMonitorImpl @Inject constructor(
    vehicle: VehicleRepository,
    speedLimits: SpeedLimitRepository,
    settings: SettingsRepository,
    private val chime: OverspeedChimePlayer,
    private val clock: DriveClock,
    @ApplicationScope private val scope: CoroutineScope,
) : OverspeedMonitor {
    private val limiter = ChimeRateLimiter()

    override val alert: StateFlow<OverspeedAlert> = combine(
        vehicle.vehicleState.map { it.speedKph }.distinctUntilChanged(),
        speedLimits.speedLimit,
        settings.speedAlertSettings.onStart { emit(SpeedAlertSettings()) }.distinctUntilChanged(),
    ) { speed, limit, alertSettings -> Triple(speed, limit, alertSettings) }
        .scan(OverspeedAlert.None) { previous, (speed, limit, alertSettings) ->
            OverspeedAlert.evaluate(speed, limit, alertSettings, previous)
        }
        .onEach { a ->
            if (a.shouldPlayChime && limiter.tryAcquire(a.limitKph, clock.elapsedRealtimeMs())) {
                scope.launch { chime.play() }
            }
        }
        .catch { emit(OverspeedAlert.None) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), OverspeedAlert.None)
}
