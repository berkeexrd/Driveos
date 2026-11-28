package com.driveos.core.map.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.driveos.core.map.settings.MapEndpoints
import com.driveos.core.map.settings.MapServiceSettings
import com.driveos.core.map.settings.VoiceGuidanceMode
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveDispatchers
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.resume

/** Pure contract for turn-by-turn Neural AI voice guidance playback. */
interface NavVoiceController {
    suspend fun announce(announcement: NavigationAnnouncement)
    suspend fun previewSample(isTurkish: Boolean)
    fun stop()
}

/**
 * Multi-tier Neural AI navigation audio engine:
 * 1. [VoiceGuidanceMode.AI_NEURAL] (default): Optional Cloud Neural AI TTS API (OpenAI `/v1/audio/speech` compatible,
 *    with local disk cache) → Built-in studio-mastered CC0 Piper VITS Neural Voice Pack (`assets/voice/{tr|en}/<clip>.m4a`)
 *    preceded by warm luxury automotive chimes. Zero robotic speech, 100% offline capable.
 * 2. [VoiceGuidanceMode.NATURAL_TTS]: On-device highest-quality Neural Android TTS (`Voice.QUALITY_VERY_HIGH`)
 *    announcing full street names.
 * 3. [VoiceGuidanceMode.CHIMES_ONLY]: Warm harmonic automotive chimes only.
 * 4. [VoiceGuidanceMode.MUTED]: Silent.
 *
 * Always requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` so active music
 * ducks smoothly during prompts and immediately resumes afterward.
 */
@Singleton
class NavigationVoiceEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mapServiceSettings: MapServiceSettings,
    @Dispatcher(DriveDispatchers.IO) private val io: CoroutineDispatcher,
) : NavVoiceController {
    private val audioManager: AudioManager? =
        runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()

    private val speechAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val playMutex = Mutex()
    private val utteranceSeq = AtomicInteger(0)

    @Volatile
    private var activePlayer: MediaPlayer? = null

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    override suspend fun announce(announcement: NavigationAnnouncement): Unit = withContext(io) {
        val ep = mapServiceSettings.endpoints.value
        val mode = ep.voiceMode
        if (mode == VoiceGuidanceMode.MUTED) return@withContext

        playMutex.withLock {
            val focus = requestDuckFocus()
            try {
                when (mode) {
                    VoiceGuidanceMode.CHIMES_ONLY -> {
                        playAssetClip(announcement.chime.assetPath)
                    }
                    VoiceGuidanceMode.AI_NEURAL -> {
                        // Subtle warm chime before the neural voice prompt
                        playAssetClip(announcement.chime.assetPath)
                        val playedCloud = if (ep.customTtsUrl.isNotBlank()) {
                            playCloudNeuralAudio(ep, announcement)
                        } else {
                            false
                        }
                        if (!playedCloud) {
                            val assetPath = resolveBundledClipPath(ep, announcement)
                            val ok = playAssetClip(assetPath)
                            if (!ok) {
                                speakNeuralOnDevice(announcement.spokenText, announcement.isTurkish)
                            }
                        }
                    }
                    VoiceGuidanceMode.NATURAL_TTS -> {
                        playAssetClip(announcement.chime.assetPath)
                        val spoke = speakNeuralOnDevice(announcement.spokenText, announcement.isTurkish)
                        if (!spoke) {
                            playAssetClip(resolveBundledClipPath(ep, announcement))
                        }
                    }
                    VoiceGuidanceMode.MUTED -> Unit
                }
            } finally {
                abandonFocus(focus)
            }
            Unit
        }
    }

    private fun resolveBundledClipPath(ep: MapEndpoints, announcement: NavigationAnnouncement): String =
        if (announcement.isTurkish) {
            "voice/tr/${ep.voiceProfile.assetFolder}/${announcement.clipId}.m4a"
        } else {
            "voice/en/${announcement.clipId}.m4a"
        }

    override suspend fun previewSample(isTurkish: Boolean) {
        announce(NavigationAnnouncementPlanner.sampleAnnouncement(isTurkish))
    }

    override fun stop() {
        runCatching {
            activePlayer?.stop()
            activePlayer?.release()
        }
        activePlayer = null
        runCatching { tts?.stop() }
    }

    private suspend fun playCloudNeuralAudio(ep: MapEndpoints, announcement: NavigationAnnouncement): Boolean {
        val file = fetchOrCacheCloudAudio(ep, announcement.spokenText) ?: return false
        return playFile(file)
    }

    private fun fetchOrCacheCloudAudio(ep: MapEndpoints, text: String): File? = runCatching {
        val cacheDir = File(context.cacheDir, "driveos_ai_voice").apply { mkdirs() }
        val key = sha256("${ep.customTtsUrl}|${ep.customTtsModel}|${ep.customTtsVoice}|$text")
        val target = File(cacheDir, "$key.mp3")
        if (target.isFile && target.length() > 512) return@runCatching target

        val payload = buildJsonObject {
            put("model", ep.customTtsModel)
            put("voice", ep.customTtsVoice)
            put("input", text)
            put("response_format", "mp3")
        }.toString().toByteArray(Charsets.UTF_8)

        val conn = (URL(ep.customTtsUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 4_500
            readTimeout = 7_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "audio/mpeg, audio/*")
            setRequestProperty("User-Agent", ep.userAgent)
            if (ep.customTtsApiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${ep.customTtsApiKey}")
            }
        }
        try {
            conn.outputStream.use { it.write(payload) }
            if (conn.responseCode !in 200..299) return@runCatching null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.size < 512) return@runCatching null
            val tmp = File(cacheDir, "$key.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(target)
            trimCache(cacheDir)
            target
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun trimCache(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= MAX_CACHE_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHE_FILES)
            .forEach { runCatching { it.delete() } }
    }

    private suspend fun playAssetClip(assetPath: String): Boolean = suspendCancellableCoroutine { cont ->
        val afd = runCatching { context.assets.openFd(assetPath) }.getOrNull()
        if (afd == null) {
            if (cont.isActive) cont.resume(false)
            return@suspendCancellableCoroutine
        }
        var player: MediaPlayer? = null
        try {
            player = MediaPlayer().apply {
                setAudioAttributes(speechAttributes)
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                setOnCompletionListener { mp ->
                    runCatching { mp.release() }
                    if (activePlayer === mp) activePlayer = null
                    runCatching { afd.close() }
                    if (cont.isActive) cont.resume(true)
                }
                setOnErrorListener { mp, _, _ ->
                    runCatching { mp.release() }
                    if (activePlayer === mp) activePlayer = null
                    runCatching { afd.close() }
                    if (cont.isActive) cont.resume(false)
                    true
                }
                prepare()
                activePlayer = this
                start()
            }
            cont.invokeOnCancellation {
                runCatching {
                    player?.stop()
                    player?.release()
                }
                if (activePlayer === player) activePlayer = null
                runCatching { afd.close() }
            }
        } catch (_: Throwable) {
            runCatching { player?.release() }
            runCatching { afd.close() }
            if (cont.isActive) cont.resume(false)
        }
    }

    private suspend fun playFile(file: File): Boolean = suspendCancellableCoroutine { cont ->
        var player: MediaPlayer? = null
        try {
            player = MediaPlayer().apply {
                setAudioAttributes(speechAttributes)
                setDataSource(file.absolutePath)
                setOnCompletionListener { mp ->
                    runCatching { mp.release() }
                    if (activePlayer === mp) activePlayer = null
                    if (cont.isActive) cont.resume(true)
                }
                setOnErrorListener { mp, _, _ ->
                    runCatching { mp.release() }
                    if (activePlayer === mp) activePlayer = null
                    if (cont.isActive) cont.resume(false)
                    true
                }
                prepare()
                activePlayer = this
                start()
            }
            cont.invokeOnCancellation {
                runCatching {
                    player?.stop()
                    player?.release()
                }
                if (activePlayer === player) activePlayer = null
            }
        } catch (_: Throwable) {
            runCatching { player?.release() }
            if (cont.isActive) cont.resume(false)
        }
    }

    private suspend fun ensureTtsReady(): TextToSpeech? {
        if (ttsReady && tts != null) return tts
        return suspendCancellableCoroutine { cont ->
            var engineRef: TextToSpeech? = null
            val created = runCatching {
                TextToSpeech(context.applicationContext) { status ->
                    val ok = status == TextToSpeech.SUCCESS
                    if (ok && engineRef != null) {
                        runCatching {
                            engineRef?.setAudioAttributes(speechAttributes)
                            engineRef?.setSpeechRate(0.98f)
                            engineRef?.setPitch(1.0f)
                        }
                        tts = engineRef
                        ttsReady = true
                        if (cont.isActive) cont.resume(engineRef)
                    } else {
                        runCatching { engineRef?.shutdown() }
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }.getOrNull()
            engineRef = created
            if (created == null && cont.isActive) {
                cont.resume(null)
            }
        }
    }

    private suspend fun speakNeuralOnDevice(text: String, isTurkish: Boolean): Boolean {
        val engine = ensureTtsReady() ?: return false
        val locale = if (isTurkish) Locale.forLanguageTag("tr-TR") else Locale.US
        val bestVoice = selectBestNeuralVoice(engine, locale)
        if (bestVoice != null) {
            runCatching { engine.voice = bestVoice }
        } else {
            runCatching { engine.language = locale }
        }
        return suspendCancellableCoroutine { cont ->
            val id = "driveos-nav-${utteranceSeq.incrementAndGet()}"
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == id && cont.isActive) cont.resume(true)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == id && cont.isActive) cont.resume(false)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == id && cont.isActive) cont.resume(false)
                    }
                },
            )
            val status = runCatching { engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) }
                .getOrDefault(TextToSpeech.ERROR)
            if (status != TextToSpeech.SUCCESS && cont.isActive) {
                cont.resume(false)
            }
            cont.invokeOnCancellation {
                runCatching { engine.stop() }
            }
        }
    }

    private fun selectBestNeuralVoice(engine: TextToSpeech, locale: Locale): Voice? {
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        val lang = locale.language.lowercase(Locale.ROOT)
        return voices
            .asSequence()
            .filter { v ->
                v.locale?.language?.lowercase(Locale.ROOT) == lang &&
                    !v.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            }
            .maxByOrNull { v ->
                var score = v.quality * 10
                val n = v.name.lowercase(Locale.ROOT)
                if ("neural" in n || "wavenet" in n || "network" in n || "-x-" in n) score += 250
                if (v.locale?.country.equals(locale.country, ignoreCase = true)) score += 60
                if (!v.isNetworkConnectionRequired) score += 40
                score
            }
    }

    private fun requestDuckFocus(): AudioFocusRequest? {
        val am = audioManager ?: return null
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speechAttributes)
            .setOnAudioFocusChangeListener { }
            .build()
        return if (runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        ) {
            req
        } else {
            null
        }
    }

    private fun abandonFocus(req: AudioFocusRequest?) {
        if (req == null) return
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }

    private fun sha256(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_CACHE_FILES = 60
    }
}
