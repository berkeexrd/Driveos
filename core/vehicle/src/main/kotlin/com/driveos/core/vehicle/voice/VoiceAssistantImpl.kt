package com.driveos.core.vehicle.voice

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.VoiceAssistant
import com.driveos.core.model.VoiceAssistantState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * MVP voice trigger hook (A-026; offline voice assistant is Phase 2).
 *
 * Resolves and launches a system voice handler in preference order (`ACTION_VOICE_COMMAND`,
 * `RecognizerIntent.ACTION_VOICE_SEARCH_HANDS_FREE`, `RecognizerIntent.ACTION_WEB_SEARCH`, `ACTION_ASSIST`).
 * On GMS-less head units with no voice handler installed, reports [VoiceAssistantState.Unavailable] honestly.
 */
@Singleton
class VoiceAssistantImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    @Dispatcher(DriveDispatchers.MAIN) private val main: CoroutineDispatcher,
) : VoiceAssistant {

    private val _state = MutableStateFlow<VoiceAssistantState>(probeInitialState())
    override val state: StateFlow<VoiceAssistantState> = _state.asStateFlow()

    override suspend fun trigger(): Boolean = withContext(main) {
        val intent = resolveVoiceIntent()
        if (intent == null) {
            _state.value = VoiceAssistantState.Unavailable(NO_HANDLER_REASON)
            return@withContext false
        }
        val launched = runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.isSuccess
        if (launched) {
            _state.value = VoiceAssistantState.Listening
            true
        } else {
            _state.value = VoiceAssistantState.Unavailable("Unable to launch system voice assistant")
            false
        }
    }

    /** Resets [VoiceAssistantState.Listening] back to [VoiceAssistantState.Idle] when returning to DriveOS. */
    fun resetIfListening() {
        if (_state.value == VoiceAssistantState.Listening) {
            _state.value = VoiceAssistantState.Idle
        }
    }

    private fun probeInitialState(): VoiceAssistantState =
        if (resolveVoiceIntent() != null) {
            VoiceAssistantState.Idle
        } else {
            VoiceAssistantState.Unavailable(NO_HANDLER_REASON)
        }

    private fun resolveVoiceIntent(): Intent? {
        val pm = context.packageManager ?: return null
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
        const val NO_HANDLER_REASON = "No system voice assistant installed on this device"
    }
}
