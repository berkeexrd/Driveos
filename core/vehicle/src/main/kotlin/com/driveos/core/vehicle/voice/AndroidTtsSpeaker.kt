package com.driveos.core.vehicle.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** Minimal TTS abstraction so [VoiceCommandExecutor] is unit-testable without an Android TTS engine. */
interface VoiceSpeaker {
    fun speak(text: String, languageTag: String = VoiceLanguage.EN.tag)
    fun stop()
    fun shutdown()
}

/**
 * Android [TextToSpeech] speaker with [AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK] focus so music
 * ducks during voice confirmations and resumes cleanly afterward. Gracefully no-ops when no TTS engine
 * is available on the device.
 */
@Singleton
class AndroidTtsSpeaker @Inject constructor(
    @ApplicationContext private val context: Context,
) : VoiceSpeaker {

    private val audioManager: AudioManager? =
        runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val lock = Any()
    private val utteranceCounter = AtomicInteger(0)

    private var tts: TextToSpeech? = null
    private var ready: Boolean = false
    private var unavailable: Boolean = false
    private var activeFocusRequest: AudioFocusRequest? = null
    private var pendingUtterance: Pair<String, String>? = null

    override fun speak(text: String, languageTag: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        synchronized(lock) {
            if (unavailable) return
            if (tts == null) {
                pendingUtterance = clean to languageTag
                initEngineLocked()
                return
            }
            if (!ready) {
                pendingUtterance = clean to languageTag
                return
            }
            speakNowLocked(clean, languageTag)
        }
    }

    override fun stop() {
        synchronized(lock) {
            pendingUtterance = null
            runCatching { tts?.stop() }
            abandonFocusLocked()
        }
    }

    override fun shutdown() {
        synchronized(lock) {
            pendingUtterance = null
            ready = false
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
            abandonFocusLocked()
        }
    }

    private fun initEngineLocked() {
        val created = runCatching {
            TextToSpeech(context) { status ->
                synchronized(lock) {
                    if (status == TextToSpeech.SUCCESS) {
                        val engine = tts
                        if (engine != null) {
                            configureEngineLocked(engine)
                            ready = true
                            val pending = pendingUtterance
                            pendingUtterance = null
                            if (pending != null) {
                                speakNowLocked(pending.first, pending.second)
                            }
                        }
                    } else {
                        unavailable = true
                        pendingUtterance = null
                        runCatching { tts?.shutdown() }
                        tts = null
                    }
                }
            }
        }.getOrNull()

        if (created == null) {
            unavailable = true
            pendingUtterance = null
        } else {
            tts = created
        }
    }

    private fun configureEngineLocked(engine: TextToSpeech) {
        runCatching { engine.setAudioAttributes(audioAttributes) }
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    synchronized(lock) { abandonFocusLocked() }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    synchronized(lock) { abandonFocusLocked() }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    synchronized(lock) { abandonFocusLocked() }
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    synchronized(lock) { abandonFocusLocked() }
                }
            },
        )
    }

    private fun speakNowLocked(text: String, languageTag: String) {
        val engine = tts ?: return
        val locale = Locale.forLanguageTag(languageTag)
        val availability = runCatching { engine.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            runCatching { engine.language = locale }
        }
        requestFocusLocked()
        val id = "driveos-tts-${utteranceCounter.incrementAndGet()}"
        val status = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        }.getOrDefault(TextToSpeech.ERROR)
        if (status != TextToSpeech.SUCCESS) {
            abandonFocusLocked()
        }
    }

    private fun requestFocusLocked() {
        val am = audioManager ?: return
        abandonFocusLocked()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener { }
            .build()
        val granted = runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            activeFocusRequest = req
        }
    }

    private fun abandonFocusLocked() {
        val req = activeFocusRequest ?: return
        activeFocusRequest = null
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }
}
