package com.driveos.core.vehicle.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.driveos.core.model.AiAssistantConfig
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.VoiceAssistant
import com.driveos.core.model.VoiceAssistantState
import com.driveos.core.model.VoiceCommand
import com.driveos.core.model.VoiceCommandOutcome
import com.driveos.core.model.VoiceUiAction
import com.driveos.core.vehicle.VehicleServiceSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-featured DriveOS driving voice & AI assistant:
 * - Uses hybrid cloud/on-device Android [SpeechRecognizer] (with automatic offline fallback,
 *   real-time partial transcripts, live RMS mic level, and brief exclusive audio focus while listening
 *   so car speakers pause cleanly during speech capture).
 * - Routes transcripts through [VoiceCommandParser] -> [VoiceCommandExecutor] (25+ car actions,
 *   live telemetry, weather, apps, music search, calls, cockpit controls) -> [AiAssistantEngine]
 *   (OpenAI/Gemini/Groq agentic tool-calling + zero-key Wikipedia fallback) -> [VoiceSpeaker].
 */
@Singleton
class VoiceAssistantImpl internal constructor(
    private val context: Context?,
    private val executor: VoiceCommandExecutor,
    private val main: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val autoResetDelayMs: Long,
    private val speaker: VoiceSpeaker? = null,
    private val serviceSettings: VehicleServiceSettings? = null,
) : VoiceAssistant {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        executor: VoiceCommandExecutor,
        speaker: VoiceSpeaker,
        serviceSettings: VehicleServiceSettings,
        @Dispatcher(DriveDispatchers.MAIN) main: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        context = context,
        executor = executor,
        main = main,
        scope = scope,
        autoResetDelayMs = AUTO_RESET_DELAY_MS,
        speaker = speaker,
        serviceSettings = serviceSettings,
    )

    private val _state = MutableStateFlow(probeInitialState())
    override val state: StateFlow<VoiceAssistantState> = _state.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    override val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    override val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    override val uiActions: SharedFlow<VoiceUiAction> = executor.uiActions

    override val aiConfig: StateFlow<AiAssistantConfig> = serviceSettings?.config
        ?.map { it.aiAssistant }
        ?.stateIn(scope, SharingStarted.Eagerly, serviceSettings.config.value.aiAssistant)
        ?: MutableStateFlow(AiAssistantConfig())

    private val audioManager: AudioManager? =
        runCatching { context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()

    private var activeRecognizer: SpeechRecognizer? = null
    private var listenFocusRequest: AudioFocusRequest? = null
    private var autoResetJob: Job? = null

    override suspend fun trigger(): Boolean = withContext(main) {
        autoResetJob?.cancel()
        autoResetJob = null
        speaker?.stop()
        _partialTranscript.value = ""
        _audioLevel.value = 0f

        if (hasRecordAudioPermission() && startRecognizer(preferOffline = false, allowRetry = true)) {
            _state.value = VoiceAssistantState.Listening
            return@withContext true
        }

        val intent = resolveVoiceIntent()
        if (intent == null) {
            _state.value = VoiceAssistantState.Unavailable(NO_HANDLER_REASON)
            return@withContext false
        }
        val appContext = context
        val launched = appContext != null && runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
        }.isSuccess
        if (launched) {
            _state.value = VoiceAssistantState.Listening
            true
        } else {
            _state.value = VoiceAssistantState.Unavailable("Unable to launch system voice assistant")
            false
        }
    }

    override suspend fun submitTranscript(transcript: String): VoiceCommandOutcome {
        autoResetJob?.cancel()
        autoResetJob = null
        withContext(main) {
            tearDownRecognizer()
            abandonListenFocus()
        }
        _partialTranscript.value = ""
        _audioLevel.value = 0f

        _state.value = VoiceAssistantState.Processing(transcript)
        val outcome = executor.executeTranscript(transcript)
        val executedState = VoiceAssistantState.Executed(outcome)
        _state.value = executedState

        val displayDelay = computeDisplayDelayMs(outcome.spokenResponse)
        autoResetJob = scope.launch {
            delay(displayDelay)
            if (_state.value == executedState) {
                _state.value = VoiceAssistantState.Idle
            }
        }
        return outcome
    }

    override fun updateAiConfig(config: AiAssistantConfig) {
        serviceSettings?.update { it.copy(aiAssistant = config) }
    }

    override fun clearConversation() {
        executor.clearAiConversation()
    }

    override fun stopListening() {
        autoResetJob?.cancel()
        autoResetJob = null
        speaker?.stop()
        _partialTranscript.value = ""
        _audioLevel.value = 0f
        scope.launch(main) {
            tearDownRecognizer()
            abandonListenFocus()
        }
        if (_state.value != VoiceAssistantState.Idle) {
            _state.value = VoiceAssistantState.Idle
        }
    }

    /** Resets [VoiceAssistantState.Listening] back to [VoiceAssistantState.Idle] when returning to DriveOS. */
    fun resetIfListening() {
        if (_state.value == VoiceAssistantState.Listening) {
            stopListening()
        }
    }

    private fun computeDisplayDelayMs(spokenResponse: String): Long {
        if (autoResetDelayMs != AUTO_RESET_DELAY_MS) return autoResetDelayMs
        // Give the driver enough time to glance at longer AI replies (~5.5 s to 12 s)
        val estimatedReadMs = 3_800L + spokenResponse.length * 42L
        return estimatedReadMs.coerceIn(5_500L, 12_500L)
    }

    private fun startRecognizer(preferOffline: Boolean, allowRetry: Boolean): Boolean {
        val appContext = context ?: return false
        tearDownRecognizer()
        val recognizer = createRecognizer(appContext, preferOnDevice = preferOffline) ?: return false
        requestListenFocus()
        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    // Android RMS typically ranges roughly -2 dB (quiet) to 12 dB (loud speech).
                    _audioLevel.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                }

                override fun onEndOfSpeech() {
                    _audioLevel.value = 0f
                    abandonListenFocus()
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull { it.isNotBlank() }
                    if (text != null) {
                        _partialTranscript.value = text
                    }
                }

                override fun onError(error: Int) {
                    val lastPartial = _partialTranscript.value.trim()
                    tearDownRecognizer()
                    abandonListenFocus()
                    _audioLevel.value = 0f

                    // If we already captured partial speech right before timeout/no-match, execute it!
                    if (lastPartial.length >= 2 && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                        scope.launch { submitTranscript(lastPartial) }
                        return
                    }

                    // Automatic one-shot fallback if cloud recognizer failed due to offline/network/client error.
                    val retryable = error == SpeechRecognizer.ERROR_NETWORK ||
                        error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_SERVER
                    if (allowRetry && !preferOffline && retryable) {
                        if (startRecognizer(preferOffline = true, allowRetry = false)) {
                            _state.value = VoiceAssistantState.Listening
                            return
                        }
                    }

                    if (_state.value == VoiceAssistantState.Listening) {
                        val isTr = Locale.getDefault().language.equals("tr", ignoreCase = true)
                        val reason = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                            -> if (isTr) "Ses algılanamadı, tekrar dokunup konuşun." else "Didn't catch that, tap to try again."
                            SpeechRecognizer.ERROR_AUDIO ->
                                if (isTr) "Mikrofon hatası oluştu." else "Microphone audio error."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                if (isTr) "Mikrofon izni gerekiyor." else "Microphone permission required."
                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                            -> if (isTr) "İnternet bağlantısı yok, çevrimdışı ses paketi kurulu değil." else "No network and offline speech pack unavailable."
                            else ->
                                if (isTr) "Ses tanıma başlatılamadı (hata $error)." else "Speech recognition error ($error)."
                        }
                        val errOutcome = VoiceCommandOutcome(
                            command = VoiceCommand.Unknown(""),
                            spokenResponse = reason,
                            succeeded = false,
                        )
                        val errState = VoiceAssistantState.Executed(errOutcome)
                        _partialTranscript.value = ""
                        _state.value = errState
                        autoResetJob = scope.launch {
                            delay(4_000L)
                            if (_state.value == errState) _state.value = VoiceAssistantState.Idle
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val best = matches.firstOrNull { it.isNotBlank() } ?: _partialTranscript.value.trim().takeIf { it.isNotEmpty() }
                    tearDownRecognizer()
                    abandonListenFocus()
                    _audioLevel.value = 0f
                    if (best != null) {
                        scope.launch { submitTranscript(best) }
                    } else if (_state.value == VoiceAssistantState.Listening) {
                        _state.value = VoiceAssistantState.Idle
                    }
                }
            },
        )

        val langTag = if (Locale.getDefault().language.equals("tr", ignoreCase = true)) {
            "tr-TR"
        } else {
            Locale.getDefault().toLanguageTag()
        }
        val listenIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_RESULTS)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
            if (preferOffline) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }
        val started = runCatching {
            recognizer.startListening(listenIntent)
        }.isSuccess
        if (!started) {
            runCatching { recognizer.destroy() }
            abandonListenFocus()
            return false
        }
        activeRecognizer = recognizer
        return true
    }

    /**
     * Prefers the platform [SpeechRecognizer] first (supports full Turkish cloud + hybrid recognition on
     * aftermarket head units even without a downloaded offline TR pack), falling back to API 31+ on-device
     * recognition when requested or when no platform service exists.
     */
    private fun createRecognizer(appContext: Context, preferOnDevice: Boolean): SpeechRecognizer? {
        if (!preferOnDevice) {
            val platformAvailable = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
            if (platformAvailable) {
                runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()?.let { return it }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val onDeviceAvailable = runCatching {
                SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
            }.getOrDefault(false)
            if (onDeviceAvailable) {
                runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext) }.getOrNull()?.let { return it }
            }
        }
        if (preferOnDevice) {
            val platformAvailable = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
            if (platformAvailable) {
                runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun requestListenFocus() {
        val am = audioManager ?: return
        abandonListenFocus()
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { }
            .build()
        val granted = runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            listenFocusRequest = req
        }
    }

    private fun abandonListenFocus() {
        val req = listenFocusRequest ?: return
        listenFocusRequest = null
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }

    private fun tearDownRecognizer() {
        val current = activeRecognizer ?: return
        activeRecognizer = null
        runCatching { current.cancel() }
        runCatching { current.destroy() }
    }

    private fun hasRecordAudioPermission(): Boolean {
        val appContext = context ?: return false
        return runCatching {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    private fun isAnyRecognizerAvailable(): Boolean {
        val appContext = context ?: return false
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrDefault(false)
        if (onDevice) return true
        return runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
    }

    private fun probeInitialState(): VoiceAssistantState =
        if (isAnyRecognizerAvailable() || resolveVoiceIntent() != null) {
            VoiceAssistantState.Idle
        } else {
            VoiceAssistantState.Unavailable(NO_HANDLER_REASON)
        }

    private fun resolveVoiceIntent(): Intent? {
        val pm = context?.packageManager ?: return null
        val candidates = listOf(
            Intent(Intent.ACTION_VOICE_COMMAND),
            Intent(RecognizerIntent.ACTION_VOICE_SEARCH_HANDS_FREE),
            Intent(RecognizerIntent.ACTION_WEB_SEARCH),
            Intent(Intent.ACTION_ASSIST),
        )
        for (candidate in candidates) {
            val resolved = runCatching {
                pm.resolveActivity(candidate, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrNull()
            if (resolved != null) return candidate
        }
        return null
    }

    private companion object {
        const val NO_HANDLER_REASON = "No on-device speech recognizer or system voice assistant installed"
        const val AUTO_RESET_DELAY_MS = 6_000L
        const val MAX_RESULTS = 3
    }
}
