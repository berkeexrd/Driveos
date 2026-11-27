package com.driveos.core.vehicle.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.VoiceAssistant
import com.driveos.core.model.VoiceAssistantState
import com.driveos.core.model.VoiceCommandOutcome
import dagger.hilt.android.qualifiers.ApplicationContext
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Offline-first driving voice assistant (Phase 2a).
 *
 * - When `RECORD_AUDIO` is granted and a speech recognizer is available, prefers Android's on-device
 *   [SpeechRecognizer] (`createOnDeviceSpeechRecognizer` on API 31+ when available, otherwise
 *   `createSpeechRecognizer` with `EXTRA_PREFER_OFFLINE = true`) and routes transcripts directly into
 *   [submitTranscript] -> [VoiceCommandParser] -> [VoiceCommandExecutor] -> [VoiceSpeaker].
 * - Falls back to system voice intents (`ACTION_VOICE_COMMAND`, `ACTION_VOICE_SEARCH_HANDS_FREE`,
 *   `ACTION_WEB_SEARCH`, `ACTION_ASSIST`) when on-device recognition or `RECORD_AUDIO` is unavailable.
 * - Reports [VoiceAssistantState.Unavailable] honestly when neither a recognizer nor a system voice
 *   handler is installed.
 */
@Singleton
class VoiceAssistantImpl internal constructor(
    private val context: Context?,
    private val executor: VoiceCommandExecutor,
    private val main: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val autoResetDelayMs: Long,
) : VoiceAssistant {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        executor: VoiceCommandExecutor,
        @Dispatcher(DriveDispatchers.MAIN) main: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        context = context,
        executor = executor,
        main = main,
        scope = scope,
        autoResetDelayMs = AUTO_RESET_DELAY_MS,
    )

    private val _state = MutableStateFlow(probeInitialState())
    override val state: StateFlow<VoiceAssistantState> = _state.asStateFlow()

    private var activeRecognizer: SpeechRecognizer? = null
    private var autoResetJob: Job? = null

    override suspend fun trigger(): Boolean = withContext(main) {
        autoResetJob?.cancel()
        autoResetJob = null

        if (hasRecordAudioPermission() && startOnDeviceRecognizer()) {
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
        withContext(main) { tearDownRecognizer() }

        _state.value = VoiceAssistantState.Processing(transcript)
        val outcome = executor.executeTranscript(transcript)
        val executedState = VoiceAssistantState.Executed(outcome)
        _state.value = executedState

        autoResetJob = scope.launch {
            delay(autoResetDelayMs)
            if (_state.value == executedState) {
                _state.value = VoiceAssistantState.Idle
            }
        }
        return outcome
    }

    override fun stopListening() {
        autoResetJob?.cancel()
        autoResetJob = null
        scope.launch(main) {
            tearDownRecognizer()
        }
        if (_state.value == VoiceAssistantState.Listening) {
            _state.value = VoiceAssistantState.Idle
        }
    }

    /** Resets [VoiceAssistantState.Listening] back to [VoiceAssistantState.Idle] when returning to DriveOS. */
    fun resetIfListening() {
        stopListening()
    }

    private fun startOnDeviceRecognizer(): Boolean {
        val appContext = context ?: return false
        tearDownRecognizer()
        val recognizer = createRecognizer(appContext) ?: return false
        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onError(error: Int) {
                    tearDownRecognizer()
                    if (_state.value == VoiceAssistantState.Listening) {
                        _state.value = VoiceAssistantState.Idle
                    }
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val best = matches.firstOrNull { it.isNotBlank() }
                    tearDownRecognizer()
                    if (best != null) {
                        scope.launch { submitTranscript(best) }
                    } else if (_state.value == VoiceAssistantState.Listening) {
                        _state.value = VoiceAssistantState.Idle
                    }
                }
            },
        )

        val listenIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_RESULTS)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        }
        val started = runCatching {
            recognizer.startListening(listenIntent)
        }.isSuccess
        if (!started) {
            runCatching { recognizer.destroy() }
            return false
        }
        activeRecognizer = recognizer
        return true
    }

    private fun createRecognizer(appContext: Context): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val onDeviceAvailable = runCatching {
                SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
            }.getOrDefault(false)
            if (onDeviceAvailable) {
                val created = runCatching {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                }.getOrNull()
                if (created != null) return created
            }
        }
        val platformAvailable = runCatching {
            SpeechRecognizer.isRecognitionAvailable(appContext)
        }.getOrDefault(false)
        if (platformAvailable) {
            return runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
        }
        return null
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
        const val AUTO_RESET_DELAY_MS = 3_000L
        const val MAX_RESULTS = 3
    }
}
