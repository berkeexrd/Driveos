package com.driveos.core.vehicle.voice

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.driveos.core.model.AmbientRepository
import com.driveos.core.model.CallResult
import com.driveos.core.model.CommsRepository
import com.driveos.core.model.DayNightMode
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DockDestination
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VoiceCommand
import com.driveos.core.model.VoiceCommandOutcome
import com.driveos.core.model.VoiceMapAction
import com.driveos.core.model.VoiceUiAction
import com.driveos.core.model.VolumeAction
import com.driveos.core.vehicle.util.GeoMath
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext

/**
 * Executes parsed [VoiceCommand]s against DriveOS's repositories, Android system services (audio volume,
 * full Contacts, installed app launcher, media search playback), cockpit UI actions, Open-Meteo weather,
 * and [AiAssistantEngine] (OpenAI/Gemini/Groq agentic LLM + zero-key Wikipedia fallback), then speaks
 * concise localized feedback via [VoiceSpeaker].
 */
@Singleton
class VoiceCommandExecutor internal constructor(
    private val navigationRepository: Lazy<NavigationRepository>,
    private val destinationRepository: Lazy<DestinationRepository>,
    private val commsRepository: Lazy<CommsRepository>,
    private val mediaRepository: Lazy<MediaRepository>,
    private val speaker: VoiceSpeaker,
    private val defaultLanguageProvider: () -> VoiceLanguage,
    private val context: Context? = null,
    private val vehicleRepository: Lazy<VehicleRepository>? = null,
    private val speedLimitRepository: Lazy<SpeedLimitRepository>? = null,
    private val ambientRepository: Lazy<AmbientRepository>? = null,
    private val aiEngine: AiAssistantEngine? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        navigationRepository: Lazy<NavigationRepository>,
        destinationRepository: Lazy<DestinationRepository>,
        commsRepository: Lazy<CommsRepository>,
        mediaRepository: Lazy<MediaRepository>,
        vehicleRepository: Lazy<VehicleRepository>,
        speedLimitRepository: Lazy<SpeedLimitRepository>,
        ambientRepository: Lazy<AmbientRepository>,
        aiEngine: AiAssistantEngine,
        speaker: VoiceSpeaker,
        @Dispatcher(DriveDispatchers.IO) ioDispatcher: CoroutineDispatcher,
    ) : this(
        navigationRepository = navigationRepository,
        destinationRepository = destinationRepository,
        commsRepository = commsRepository,
        mediaRepository = mediaRepository,
        speaker = speaker,
        defaultLanguageProvider = {
            if (Locale.getDefault().language.equals("tr", ignoreCase = true)) VoiceLanguage.TR else VoiceLanguage.EN
        },
        context = context,
        vehicleRepository = vehicleRepository,
        speedLimitRepository = speedLimitRepository,
        ambientRepository = ambientRepository,
        aiEngine = aiEngine,
        ioDispatcher = ioDispatcher,
    )

    private val _uiActions = MutableSharedFlow<VoiceUiAction>(extraBufferCapacity = 16)
    val uiActions: SharedFlow<VoiceUiAction> = _uiActions.asSharedFlow()

    fun clearAiConversation() {
        aiEngine?.clearHistory()
    }

    /** Parses and executes [transcript], speaking the outcome via [VoiceSpeaker]. */
    suspend fun executeTranscript(transcript: String): VoiceCommandOutcome {
        val parsed = VoiceCommandParser.parseWithLanguage(transcript, defaultLanguageProvider())
        return execute(parsed.command, parsed.language)
    }

    /** Executes a structured [command] and speaks the localized confirmation in [language]. */
    suspend fun execute(
        command: VoiceCommand,
        language: VoiceLanguage = defaultLanguageProvider(),
    ): VoiceCommandOutcome {
        val outcome = executeInternal(command, language, allowAiFallback = true)
        speaker.speak(outcome.spokenResponse, language.tag)
        return outcome
    }

    private suspend fun executeInternal(
        command: VoiceCommand,
        language: VoiceLanguage,
        allowAiFallback: Boolean,
    ): VoiceCommandOutcome = when (command) {
        VoiceCommand.NavigateHome -> handleNavigateHome(language)
        VoiceCommand.NavigateWork -> handleNavigateWork(language)
        is VoiceCommand.NavigateTo -> handleNavigateTo(command, language)
        is VoiceCommand.SearchNearby -> handleSearchNearby(command, language)
        VoiceCommand.CancelNavigation -> handleCancelNavigation(language)
        VoiceCommand.QueryRouteStatus -> handleQueryRouteStatus(language)
        is VoiceCommand.CallContact -> handleCallContact(command, language)
        is VoiceCommand.DialNumber -> handleDialNumber(command, language)
        VoiceCommand.MediaPlay -> handleMedia(command, MediaCommand.Play, language)
        VoiceCommand.MediaPause -> handleMedia(command, MediaCommand.Pause, language)
        VoiceCommand.MediaNext -> handleMedia(command, MediaCommand.Next, language)
        VoiceCommand.MediaPrevious -> handleMedia(command, MediaCommand.Previous, language)
        is VoiceCommand.PlayMusic -> handlePlayMusic(command, language)
        VoiceCommand.QueryNowPlaying -> handleQueryNowPlaying(language)
        is VoiceCommand.AdjustVolume -> handleAdjustVolume(command, language)
        is VoiceCommand.OpenApp -> handleOpenApp(command, language)
        is VoiceCommand.OpenPanel -> handleOpenPanel(command, language)
        is VoiceCommand.SetThemeMode -> handleSetThemeMode(command, language)
        is VoiceCommand.SetMapStyle -> handleSetMapStyle(command, language)
        is VoiceCommand.MapControl -> handleMapControl(command, language)
        is VoiceCommand.SetNavVoiceMuted -> handleSetNavVoiceMuted(command, language)
        VoiceCommand.ReadLastMessage -> handleReadLastMessage(language)
        VoiceCommand.QueryTime -> handleQueryTime(language)
        VoiceCommand.QueryDate -> handleQueryDate(language)
        is VoiceCommand.QueryWeather -> handleQueryWeather(command, language)
        VoiceCommand.QueryVehicleStatus -> handleQueryVehicleStatus(language)
        is VoiceCommand.Calculate -> handleCalculate(command, language)
        is VoiceCommand.AiResponse -> VoiceCommandOutcome(command, command.prompt, succeeded = true)
        is VoiceCommand.Unknown -> if (allowAiFallback) handleUnknownWithAi(command, language) else fallbackUnknown(command, language)
    }

    private suspend fun handleUnknownWithAi(
        command: VoiceCommand.Unknown,
        language: VoiceLanguage,
    ): VoiceCommandOutcome {
        val engine = aiEngine ?: return fallbackUnknown(command, language)
        val prompt = command.rawTranscript.trim()
        if (prompt.isEmpty()) return fallbackUnknown(command, language)

        val decision = engine.ask(prompt, language, buildLiveCopilotContext(language))
            ?: return fallbackUnknown(command, language)

        val aiAction = decision.action
        if (aiAction != null && aiAction !is VoiceCommand.Unknown) {
            val actionOutcome = executeInternal(aiAction, language, allowAiFallback = false)
            val reply = if (actionOutcome.succeeded) {
                decision.reply.ifBlank { actionOutcome.spokenResponse }
            } else {
                actionOutcome.spokenResponse
            }
            return VoiceCommandOutcome(
                command = VoiceCommand.AiResponse(prompt = prompt, executedAction = aiAction),
                spokenResponse = reply,
                succeeded = actionOutcome.succeeded,
            )
        }
        return VoiceCommandOutcome(
            command = VoiceCommand.AiResponse(prompt = prompt, executedAction = null),
            spokenResponse = decision.reply,
            succeeded = decision.succeeded,
        )
    }

    private fun fallbackUnknown(command: VoiceCommand.Unknown, language: VoiceLanguage): VoiceCommandOutcome =
        VoiceCommandOutcome(
            command = command,
            spokenResponse = msg(
                language,
                en = "Sorry, I didn't understand that command.",
                tr = "Üzgünüm, bu komutu anlayamadım.",
            ),
            succeeded = false,
        )

    private fun currentLocation(): GeoPoint? =
        vehicleRepository?.get()?.vehicleState?.value?.location

    private fun buildLiveCopilotContext(language: VoiceLanguage): CopilotContext {
        val veh = vehicleRepository?.get()?.vehicleState?.value
        val limit = speedLimitRepository?.get()?.speedLimit?.value
        val ambient = ambientRepository?.get()?.state?.value
        val media = mediaRepository.get().state.value
        val nav = navigationRepository.get().state.value
        val routeSummary = when (nav) {
            is NavigationState.Active -> {
                val km = String.format(Locale.US, "%.1f km", nav.remainingMeters / 1000.0)
                val mins = (nav.etaSeconds / 60.0).roundToInt().coerceAtLeast(1)
                "${nav.destination.label} ($km, $mins min)"
            }
            else -> null
        }
        val track = media.track
        val playing = if (track != null) {
            listOfNotNull(track.title, track.artist).joinToString(" - ")
        } else {
            null
        }
        val timeFmt = SimpleDateFormat("HH:mm", if (language == VoiceLanguage.TR) Locale("tr", "TR") else Locale.US)
        return CopilotContext(
            speedKph = veh?.speedKph?.roundToInt(),
            speedLimitKph = limit?.kph,
            activeRouteSummary = routeSummary,
            nowPlaying = playing,
            outsideTempC = ambient?.outsideTempC?.roundToInt(),
            currentTimeText = timeFmt.format(Date()),
        )
    }

    private suspend fun handleNavigateHome(language: VoiceLanguage): VoiceCommandOutcome {
        val home = destinationRepository.get().home.firstOrNull()
            ?: return VoiceCommandOutcome(
                command = VoiceCommand.NavigateHome,
                spokenResponse = msg(language, en = "Home address is not set.", tr = "Ev adresi kayıtlı değil."),
                succeeded = false,
            )
        val started = navigationRepository.get().startRoute(home).isSuccess
        if (started) _uiActions.tryEmit(VoiceUiAction.OpenDock(null))
        return VoiceCommandOutcome(
            command = VoiceCommand.NavigateHome,
            spokenResponse = if (started) {
                msg(language, en = "Navigating home.", tr = "Eve yönlendiriliyor.")
            } else {
                msg(language, en = "Could not start route home.", tr = "Eve rota başlatılamadı.")
            },
            succeeded = started,
        )
    }

    private suspend fun handleNavigateWork(language: VoiceLanguage): VoiceCommandOutcome {
        val work = destinationRepository.get().work.firstOrNull()
            ?: return VoiceCommandOutcome(
                command = VoiceCommand.NavigateWork,
                spokenResponse = msg(language, en = "Work address is not set.", tr = "İş adresi kayıtlı değil."),
                succeeded = false,
            )
        val started = navigationRepository.get().startRoute(work).isSuccess
        if (started) _uiActions.tryEmit(VoiceUiAction.OpenDock(null))
        return VoiceCommandOutcome(
            command = VoiceCommand.NavigateWork,
            spokenResponse = if (started) {
                msg(language, en = "Navigating to work.", tr = "İşe yönlendiriliyor.")
            } else {
                msg(language, en = "Could not start route to work.", tr = "İşe rota başlatılamadı.")
            },
            succeeded = started,
        )
    }

    private suspend fun handleNavigateTo(
        command: VoiceCommand.NavigateTo,
        language: VoiceLanguage,
    ): VoiceCommandOutcome {
        val query = command.query.trim()
        val normalizedQuery = VoiceCommandParser.normalizeForMatch(query)

        val savedFavorite = destinationRepository.get().favorites.firstOrNull().orEmpty()
            .firstOrNull { VoiceCommandParser.normalizeForMatch(it.label) == normalizedQuery }

        val target = savedFavorite ?: run {
            val found = navigationRepository.get().search(query, near = currentLocation(), limit = 1)
                .getOrNull()
                ?.firstOrNull()
                ?: return VoiceCommandOutcome(
                    command = command,
                    spokenResponse = msg(
                        language,
                        en = "Could not find $query.",
                        tr = "$query bulunamadı.",
                    ),
                    succeeded = false,
                )
            found.toDestination(id = "voice-${normalizedQuery.hashCode()}")
        }

        val started = navigationRepository.get().startRoute(target).isSuccess
        if (started) _uiActions.tryEmit(VoiceUiAction.OpenDock(null))
        return VoiceCommandOutcome(
            command = command,
            spokenResponse = if (started) {
                msg(
                    language,
                    en = "Navigating to ${target.label}.",
                    tr = "${target.label} konumuna yönlendiriliyor.",
                )
            } else {
                msg(
                    language,
                    en = "Could not start route to ${target.label}.",
                    tr = "${target.label} için rota başlatılamadı.",
                )
            },
            succeeded = started,
        )
    }

    private suspend fun handleSearchNearby(
        command: VoiceCommand.SearchNearby,
        language: VoiceLanguage,
    ): VoiceCommandOutcome {
        val near = currentLocation()
        val results = navigationRepository.get().search(command.query, near = near, limit = 5)
            .getOrNull()
            .orEmpty()
        val nearest = if (near != null && results.size > 1) {
            results.minByOrNull { r -> GeoMath.haversineMeters(near.lat, near.lon, r.point.lat, r.point.lon) }
        } else {
            results.firstOrNull()
        }
        if (nearest == null) {
            return VoiceCommandOutcome(
                command = command,
                spokenResponse = msg(
                    language,
                    en = "No nearby ${command.displayLabel.lowercase(Locale.US)} found.",
                    tr = "Yakında ${command.displayLabel.lowercase(Locale("tr", "TR"))} bulunamadı.",
                ),
                succeeded = false,
            )
        }
        val dest = nearest.toDestination(id = "nearby-${nearest.label.hashCode()}")
        val started = navigationRepository.get().startRoute(dest).isSuccess
        if (started) _uiActions.tryEmit(VoiceUiAction.OpenDock(null))
        val distStr = if (near != null) {
            val m = GeoMath.haversineMeters(near.lat, near.lon, nearest.point.lat, nearest.point.lon)
            if (m < 1000.0) "${m.roundToInt()} metre" else String.format(Locale("tr", "TR"), "%.1f kilometre", m / 1000.0)
        } else {
            null
        }
        val spoken = if (started) {
            if (language == VoiceLanguage.TR) {
                val distPart = if (distStr != null) ", $distStr mesafede" else ""
                "En yakın ${command.displayLabel.lowercase(Locale("tr", "TR"))}: ${dest.label}$distPart. Rota başlatılıyor."
            } else {
                "Navigating to nearest ${command.displayLabel.lowercase(Locale.US)}: ${dest.label}."
            }
        } else {
            msg(
                language,
                en = "Found ${dest.label}, but could not start the route.",
                tr = "${dest.label} bulundu ancak rota başlatılamadı.",
            )
        }
        return VoiceCommandOutcome(command, spoken, succeeded = started)
    }

    private suspend fun handleCancelNavigation(language: VoiceLanguage): VoiceCommandOutcome {
        navigationRepository.get().stop()
        return VoiceCommandOutcome(
            command = VoiceCommand.CancelNavigation,
            spokenResponse = msg(language, en = "Navigation cancelled.", tr = "Navigasyon iptal edildi."),
            succeeded = true,
        )
    }

    private fun handleQueryRouteStatus(language: VoiceLanguage): VoiceCommandOutcome {
        val nav = navigationRepository.get().state.value
        if (nav !is NavigationState.Active) {
            return VoiceCommandOutcome(
                command = VoiceCommand.QueryRouteStatus,
                spokenResponse = msg(language, en = "There is no active route right now.", tr = "Şu an aktif bir rota yok."),
                succeeded = true,
            )
        }
        val km = nav.remainingMeters / 1000.0
        val totalMins = (nav.etaSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val hours = totalMins / 60
        val mins = totalMins % 60
        val arrivalFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val etaEpoch = if (nav.arrivalEpochMs > 0L) nav.arrivalEpochMs else System.currentTimeMillis() + nav.etaSeconds * 1000L
        val etaTime = arrivalFmt.format(Date(etaEpoch))
        val spoken = if (language == VoiceLanguage.TR) {
            val dist = if (km < 1.0) "${nav.remainingMeters.roundToInt()} metre" else String.format(Locale("tr", "TR"), "%.1f kilometre", km)
            val dur = if (hours > 0) "$hours saat $mins dakika" else "$mins dakika"
            "${nav.destination.label} hedefine $dist ve yaklaşık $dur kaldı. Tahmini varış saati $etaTime."
        } else {
            val dist = if (km < 1.0) "${nav.remainingMeters.roundToInt()} meters" else String.format(Locale.US, "%.1f kilometers", km)
            val dur = if (hours > 0) "$hours hours $mins minutes" else "$mins minutes"
            "$dist and about $dur remaining to ${nav.destination.label}. Estimated arrival at $etaTime."
        }
        return VoiceCommandOutcome(VoiceCommand.QueryRouteStatus, spoken, succeeded = true)
    }

    private suspend fun handleCallContact(
        command: VoiceCommand.CallContact,
        language: VoiceLanguage,
    ): VoiceCommandOutcome {
        val query = command.nameQuery.trim()
        val favorites = commsRepository.get().favorites.firstOrNull().orEmpty()
        val match = findBestContact(favorites, query) ?: findContactInSystemBook(query)
            ?: return VoiceCommandOutcome(
                command = command,
                spokenResponse = msg(
                    language,
                    en = "Contact $query not found.",
                    tr = "$query rehberde veya favorilerde bulunamadı.",
                ),
                succeeded = false,
            )

        val result = commsRepository.get().call(match)
        val ok = result == CallResult.STARTED || result == CallResult.DIALER_OPENED
        val spoken = when (result) {
            CallResult.STARTED, CallResult.DIALER_OPENED -> msg(
                language,
                en = "Calling ${match.name}.",
                tr = "${match.name} aranıyor.",
            )
            CallResult.PERMISSION_REQUIRED -> msg(
                language,
                en = "Phone permission is required to call ${match.name}.",
                tr = "${match.name} araması için telefon izni gerekiyor.",
            )
            CallResult.NO_TELEPHONY, CallResult.FAILED -> msg(
                language,
                en = "Unable to call ${match.name}.",
                tr = "${match.name} aranamadı.",
            )
        }
        return VoiceCommandOutcome(command = command, spokenResponse = spoken, succeeded = ok)
    }

    private suspend fun handleDialNumber(
        command: VoiceCommand.DialNumber,
        language: VoiceLanguage,
    ): VoiceCommandOutcome {
        val synthetic = FavoriteContact(id = "dial-${command.phoneNumber}", name = command.phoneNumber, phoneNumber = command.phoneNumber)
        val result = commsRepository.get().call(synthetic)
        val ok = result == CallResult.STARTED || result == CallResult.DIALER_OPENED
        val spoken = if (ok) {
            msg(language, en = "Calling ${command.phoneNumber}.", tr = "${command.phoneNumber} aranıyor.")
        } else {
            msg(language, en = "Unable to dial ${command.phoneNumber}.", tr = "${command.phoneNumber} aranamadı.")
        }
        return VoiceCommandOutcome(command, spoken, succeeded = ok)
    }

    private suspend fun findContactInSystemBook(query: String): FavoriteContact? = withContext(ioDispatcher) {
        val appContext = context ?: return@withContext null
        val granted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return@withContext null

        val candidates = mutableListOf<FavoriteContact>()
        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && candidates.size < 1_500) {
                    val name = cursor.getString(nameCol)?.trim().orEmpty()
                    val num = cursor.getString(numCol)?.trim().orEmpty()
                    if (name.isNotEmpty() && num.isNotEmpty()) {
                        candidates += FavoriteContact(
                            id = "sys-${cursor.getString(idCol)}",
                            name = name,
                            phoneNumber = num,
                        )
                    }
                }
            }
        }
        findBestContact(candidates, query)
    }

    private suspend fun handleMedia(
        command: VoiceCommand,
        mediaCommand: MediaCommand,
        language: VoiceLanguage,
    ): VoiceCommandOutcome {
        val ok = mediaRepository.get().send(mediaCommand)
        val spoken = when (command) {
            VoiceCommand.MediaPlay -> if (ok) {
                msg(language, en = "Playing media.", tr = "Müzik oynatılıyor.")
            } else {
                msg(language, en = "No media session available.", tr = "Aktif medya oturumu yok.")
            }
            VoiceCommand.MediaPause -> if (ok) {
                msg(language, en = "Paused.", tr = "Duraklatıldı.")
            } else {
                msg(language, en = "No media session available.", tr = "Aktif medya oturumu yok.")
            }
            VoiceCommand.MediaNext -> if (ok) {
                msg(language, en = "Next track.", tr = "Sonraki parça.")
            } else {
                msg(language, en = "Cannot skip track.", tr = "Sonraki parçaya geçilemedi.")
            }
            VoiceCommand.MediaPrevious -> if (ok) {
                msg(language, en = "Previous track.", tr = "Önceki parça.")
            } else {
                msg(language, en = "Cannot go to previous track.", tr = "Önceki parçaya geçilemedi.")
            }
            else -> ""
        }
        return VoiceCommandOutcome(command = command, spokenResponse = spoken, succeeded = ok)
    }

    private fun handlePlayMusic(command: VoiceCommand.PlayMusic, language: VoiceLanguage): VoiceCommandOutcome {
        val appContext = context
        val query = command.query.trim()
        if (appContext == null) {
            return VoiceCommandOutcome(
                command = command,
                spokenResponse = msg(language, en = "Playing $query.", tr = "$query çalınıyor."),
                succeeded = true,
            )
        }
        val activePkg = mediaRepository.get().state.value.source?.packageName
        val preferredPlayers = listOfNotNull(
            activePkg,
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "com.google.android.youtube",
            "com.apple.android.music",
        ).distinct()

        val baseIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
            putExtra(SearchManager.QUERY, query)
            putExtra(MediaStore.EXTRA_MEDIA_TITLE, query)
            putExtra(MediaStore.EXTRA_MEDIA_ARTIST, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pm = appContext.packageManager
        val launched = preferredPlayers.any { pkg ->
            val targeted = Intent(baseIntent).setPackage(pkg)
            pm.resolveActivity(targeted, PackageManager.MATCH_DEFAULT_ONLY) != null &&
                runCatching { appContext.startActivity(targeted) }.isSuccess
        } || (pm.resolveActivity(baseIntent, PackageManager.MATCH_DEFAULT_ONLY) != null &&
            runCatching { appContext.startActivity(baseIntent) }.isSuccess)

        val spoken = if (launched) {
            msg(language, en = "Playing $query.", tr = "$query çalınıyor.")
        } else {
            msg(
                language,
                en = "No music app found to play $query.",
                tr = "$query çalmak için uyumlu müzik uygulaması bulunamadı.",
            )
        }
        return VoiceCommandOutcome(command, spoken, succeeded = launched)
    }

    private fun handleQueryNowPlaying(language: VoiceLanguage): VoiceCommandOutcome {
        val track = mediaRepository.get().state.value.track
            ?: return VoiceCommandOutcome(
                command = VoiceCommand.QueryNowPlaying,
                spokenResponse = msg(language, en = "Nothing is playing right now.", tr = "Şu an çalan bir parça yok."),
                succeeded = true,
            )
        val spoken = if (language == VoiceLanguage.TR) {
            if (!track.artist.isNullOrBlank()) {
                "Şu an ${track.artist} sanatçısından ${track.title} çalıyor."
            } else {
                "Şu an ${track.title} çalıyor."
            }
        } else {
            if (!track.artist.isNullOrBlank()) {
                "Now playing ${track.title} by ${track.artist}."
            } else {
                "Now playing ${track.title}."
            }
        }
        return VoiceCommandOutcome(VoiceCommand.QueryNowPlaying, spoken, succeeded = true)
    }

    private fun handleAdjustVolume(command: VoiceCommand.AdjustVolume, language: VoiceLanguage): VoiceCommandOutcome {
        val am = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val step = (max / 8).coerceAtLeast(1)
            runCatching {
                when (command.action) {
                    VolumeAction.UP -> am.setStreamVolume(AudioManager.STREAM_MUSIC, (cur + step).coerceAtMost(max), AudioManager.FLAG_SHOW_UI)
                    VolumeAction.DOWN -> am.setStreamVolume(AudioManager.STREAM_MUSIC, (cur - step).coerceAtLeast(0), AudioManager.FLAG_SHOW_UI)
                    VolumeAction.MUTE -> am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                    VolumeAction.UNMUTE -> am.setStreamVolume(AudioManager.STREAM_MUSIC, (max / 2).coerceAtLeast(1), AudioManager.FLAG_SHOW_UI)
                    VolumeAction.SET -> {
                        val pct = (command.percent ?: 50).coerceIn(0, 100)
                        val target = (max * pct / 100f).roundToInt().coerceIn(0, max)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    }
                }
            }
        }
        val spoken = when (command.action) {
            VolumeAction.UP -> msg(language, en = "Volume up.", tr = "Ses yükseltildi.")
            VolumeAction.DOWN -> msg(language, en = "Volume down.", tr = "Ses kısıldı.")
            VolumeAction.MUTE -> msg(language, en = "Muted.", tr = "Ses kapatıldı.")
            VolumeAction.UNMUTE -> msg(language, en = "Volume restored.", tr = "Ses açıldı.")
            VolumeAction.SET -> msg(
                language,
                en = "Volume set to ${command.percent ?: 50} percent.",
                tr = "Ses yüzde ${command.percent ?: 50} yapıldı.",
            )
        }
        return VoiceCommandOutcome(command, spoken, succeeded = true)
    }

    private fun handleOpenApp(command: VoiceCommand.OpenApp, language: VoiceLanguage): VoiceCommandOutcome {
        val appContext = context
            ?: return VoiceCommandOutcome(
                command,
                msg(language, en = "Opening ${command.appQuery}.", tr = "${command.appQuery} açılıyor."),
                succeeded = true,
            )
        val pm = appContext.packageManager
        val needle = VoiceCommandParser.normalizeForMatch(command.appQuery)
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = runCatching { pm.queryIntentActivities(launcherIntent, 0) }.getOrDefault(emptyList())

        val aliasPackages = APP_ALIASES[needle].orEmpty()
        val matched = activities.firstOrNull { info ->
            info.activityInfo.packageName in aliasPackages
        } ?: activities.firstOrNull { info ->
            val label = VoiceCommandParser.normalizeForMatch(info.loadLabel(pm).toString())
            label == needle
        } ?: activities.firstOrNull { info ->
            val label = VoiceCommandParser.normalizeForMatch(info.loadLabel(pm).toString())
            label.startsWith(needle) || label.contains(needle) || needle.contains(label)
        }

        if (matched == null) {
            return VoiceCommandOutcome(
                command,
                msg(
                    language,
                    en = "App ${command.appQuery} is not installed.",
                    tr = "${command.appQuery} uygulaması cihazda bulunamadı.",
                ),
                succeeded = false,
            )
        }
        val pkg = matched.activityInfo.packageName
        val label = matched.loadLabel(pm).toString().ifBlank { command.appQuery }
        val launch = pm.getLaunchIntentForPackage(pkg)?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val ok = launch != null && runCatching { appContext.startActivity(launch) }.isSuccess
        return VoiceCommandOutcome(
            command = command,
            spokenResponse = if (ok) {
                msg(language, en = "Opening $label.", tr = "$label açılıyor.")
            } else {
                msg(language, en = "Could not open $label.", tr = "$label açılamadı.")
            },
            succeeded = ok,
        )
    }

    private fun handleOpenPanel(command: VoiceCommand.OpenPanel, language: VoiceLanguage): VoiceCommandOutcome {
        _uiActions.tryEmit(VoiceUiAction.OpenDock(command.destination))
        val spoken = when (command.destination) {
            DockDestination.CAMERA -> msg(language, en = "Opening camera.", tr = "Kamera açılıyor.")
            DockDestination.SETTINGS -> msg(language, en = "Opening settings.", tr = "Ayarlar açılıyor.")
            DockDestination.PHONE -> msg(language, en = "Opening phone.", tr = "Telefon açılıyor.")
            DockDestination.MEDIA -> msg(language, en = "Opening media.", tr = "Medya ekranı açılıyor.")
            DockDestination.APPS -> msg(language, en = "Opening apps.", tr = "Uygulamalar açılıyor.")
            DockDestination.VEHICLE -> msg(language, en = "Opening vehicle status.", tr = "Araç bilgileri açılıyor.")
            DockDestination.NAVIGATION -> msg(language, en = "Opening navigation.", tr = "Navigasyon açılıyor.")
            null -> msg(language, en = "Returning to the map.", tr = "Haritaya dönülüyor.")
        }
        return VoiceCommandOutcome(command, spoken, succeeded = true)
    }

    private fun handleSetThemeMode(command: VoiceCommand.SetThemeMode, language: VoiceLanguage): VoiceCommandOutcome {
        _uiActions.tryEmit(VoiceUiAction.SetDayNight(command.mode))
        val spoken = when (command.mode) {
            DayNightMode.NIGHT -> msg(language, en = "Switched to night mode.", tr = "Gece moduna geçildi.")
            DayNightMode.DAY -> msg(language, en = "Switched to day mode.", tr = "Gündüz moduna geçildi.")
            DayNightMode.AUTO -> msg(language, en = "Switched to automatic theme.", tr = "Otomatik temaya geçildi.")
        }
        return VoiceCommandOutcome(command, spoken, succeeded = true)
    }

    private fun handleSetMapStyle(command: VoiceCommand.SetMapStyle, language: VoiceLanguage): VoiceCommandOutcome {
        _uiActions.tryEmit(VoiceUiAction.SetMapStyle(command.styleName))
        val spoken = when (command.styleName) {
            "SATELLITE" -> msg(language, en = "Switched to satellite map.", tr = "Uydu haritasına geçildi.")
            "DARK" -> msg(language, en = "Switched to dark map.", tr = "Karanlık haritaya geçildi.")
            "BRIGHT" -> msg(language, en = "Switched to daytime map.", tr = "Gündüz haritasına geçildi.")
            else -> msg(language, en = "Switched to standard map.", tr = "Standart haritaya geçildi.")
        }
        return VoiceCommandOutcome(command, spoken, succeeded = true)
    }

    private fun handleMapControl(command: VoiceCommand.MapControl, language: VoiceLanguage): VoiceCommandOutcome {
        val uiAction = when (command.action) {
            VoiceMapAction.ZOOM_IN -> VoiceUiAction.MapZoomIn
            VoiceMapAction.ZOOM_OUT -> VoiceUiAction.MapZoomOut
            VoiceMapAction.RECENTER -> VoiceUiAction.MapRecenter
            VoiceMapAction.OVERVIEW -> VoiceUiAction.MapToggleOverview
            VoiceMapAction.TOGGLE_3D -> VoiceUiAction.MapToggle3D
            VoiceMapAction.SHOW_BUILDINGS -> VoiceUiAction.SetShow3dBuildings(true)
            VoiceMapAction.HIDE_BUILDINGS -> VoiceUiAction.SetShow3dBuildings(false)
        }
        _uiActions.tryEmit(uiAction)
        val spoken = when (command.action) {
            VoiceMapAction.ZOOM_IN -> msg(language, en = "Zooming in.", tr = "Harita yakınlaştırıldı.")
            VoiceMapAction.ZOOM_OUT -> msg(language, en = "Zooming out.", tr = "Harita uzaklaştırıldı.")
            VoiceMapAction.RECENTER -> msg(language, en = "Recentering map.", tr = "Konumunuza dönüldü.")
            VoiceMapAction.OVERVIEW -> msg(language, en = "Showing route overview.", tr = "Rota genel bakış açıldı.")
            VoiceMapAction.TOGGLE_3D -> msg(language, en = "Toggled 3D view.", tr = "Harita açısı değiştirildi.")
            VoiceMapAction.SHOW_BUILDINGS -> msg(language, en = "3D buildings enabled.", tr = "3B binalar açıldı.")
            VoiceMapAction.HIDE_BUILDINGS -> msg(language, en = "3D buildings hidden.", tr = "3B binalar kapatıldı.")
        }
        return VoiceCommandOutcome(command, spoken, succeeded = true)
    }

    private fun handleSetNavVoiceMuted(command: VoiceCommand.SetNavVoiceMuted, language: VoiceLanguage): VoiceCommandOutcome {
        _uiActions.tryEmit(VoiceUiAction.SetNavVoiceMuted(command.muted))
        val spoken = if (command.muted) {
            msg(language, en = "Navigation voice muted.", tr = "Navigasyon sesi kapatıldı.")
        } else {
            msg(language, en = "Navigation voice enabled.", tr = "Navigasyon sesi açıldı.")
        }
        return VoiceCommandOutcome(command, spoken, succeeded = true)
    }

    private fun handleReadLastMessage(language: VoiceLanguage): VoiceCommandOutcome {
        val last = commsRepository.get().messages.value.firstOrNull()
            ?: return VoiceCommandOutcome(
                command = VoiceCommand.ReadLastMessage,
                spokenResponse = msg(language, en = "No recent messages.", tr = "Yeni mesaj yok."),
                succeeded = false,
            )
        val spoken = msg(
            language,
            en = "Message from ${last.sender}: ${last.preview}",
            tr = "${last.sender} kişisinden mesaj: ${last.preview}",
        )
        return VoiceCommandOutcome(
            command = VoiceCommand.ReadLastMessage,
            spokenResponse = spoken,
            succeeded = true,
        )
    }

    private fun handleQueryTime(language: VoiceLanguage): VoiceCommandOutcome {
        val fmt = SimpleDateFormat("HH:mm", if (language == VoiceLanguage.TR) Locale("tr", "TR") else Locale.US)
        val now = fmt.format(Date())
        return VoiceCommandOutcome(
            command = VoiceCommand.QueryTime,
            spokenResponse = msg(language, en = "It is $now.", tr = "Saat $now."),
            succeeded = true,
        )
    }

    private fun handleQueryDate(language: VoiceLanguage): VoiceCommandOutcome {
        val locale = if (language == VoiceLanguage.TR) Locale("tr", "TR") else Locale.US
        val fmt = SimpleDateFormat("d MMMM EEEE", locale)
        val today = fmt.format(Date())
        return VoiceCommandOutcome(
            command = VoiceCommand.QueryDate,
            spokenResponse = msg(language, en = "Today is $today.", tr = "Bugün $today."),
            succeeded = true,
        )
    }

    private suspend fun handleQueryWeather(
        command: VoiceCommand.QueryWeather,
        language: VoiceLanguage,
    ): VoiceCommandOutcome {
        val engine = aiEngine
        var point = currentLocation()
        var placeName = command.cityQuery

        val cityQuery = command.cityQuery
        if (!cityQuery.isNullOrBlank()) {
            val found = navigationRepository.get().search(cityQuery, near = point, limit = 1)
                .getOrNull()?.firstOrNull()
            if (found != null) {
                point = found.point
                placeName = found.label
            }
        }
        if (engine != null && point != null) {
            val report = engine.fetchWeatherReport(point, placeName, language)
            if (report != null) {
                return VoiceCommandOutcome(command, report, succeeded = true)
            }
        }
        val tempC = ambientRepository?.get()?.state?.value?.outsideTempC?.roundToInt()
        if (tempC != null) {
            return VoiceCommandOutcome(
                command,
                msg(language, en = "Outside temperature is $tempC degrees.", tr = "Dış sıcaklık $tempC derece."),
                succeeded = true,
            )
        }
        return VoiceCommandOutcome(
            command,
            msg(
                language,
                en = "Weather data is currently unavailable.",
                tr = "Şu an konum veya internet olmadığı için hava durumu alınamadı.",
            ),
            succeeded = false,
        )
    }

    private fun handleQueryVehicleStatus(language: VoiceLanguage): VoiceCommandOutcome {
        val veh = vehicleRepository?.get()?.vehicleState?.value
        val limit = speedLimitRepository?.get()?.speedLimit?.value
        val tempC = ambientRepository?.get()?.state?.value?.outsideTempC?.roundToInt()
        val parts = mutableListOf<String>()
        if (veh != null && veh.speedKph != null) {
            val spd = veh.speedKph!!.roundToInt()
            parts += msg(language, en = "Speed $spd km/h", tr = "Hızınız saatte $spd kilometre")
        }
        if (limit != null) {
            parts += msg(language, en = "speed limit ${limit.kph}", tr = "hız sınırı ${limit.kph}")
        }
        if (tempC != null) {
            parts += msg(language, en = "outside $tempC degrees", tr = "dışarısı $tempC derece")
        }
        val spoken = if (parts.isEmpty()) {
            msg(language, en = "Waiting for GPS and vehicle sensors.", tr = "GPS ve araç sensör verisi bekleniyor.")
        } else {
            parts.joinToString(", ") + "."
        }
        return VoiceCommandOutcome(VoiceCommand.QueryVehicleStatus, spoken, succeeded = true)
    }

    private fun handleCalculate(command: VoiceCommand.Calculate, language: VoiceLanguage): VoiceCommandOutcome {
        val expr = command.expression.replace(',', '.')
        val unitMatch = Regex("^(\\d+(?:\\.\\d+)?)\\s*(mil|miles|km|kilometre|kilometers|pound|libre|kg|kilogram)\\s*(?:kac|to|in)\\s*(km|kilometre|kilometers|mil|miles|kg|kilogram|pound|libre)$").find(expr)
        if (unitMatch != null) {
            val v = unitMatch.groupValues[1].toDoubleOrNull() ?: return fallbackCalc(command, language)
            val from = unitMatch.groupValues[2]
            val to = unitMatch.groupValues[3]
            val converted = when {
                from.startsWith("mil") && to.startsWith("k") -> v * 1.60934
                from.startsWith("k") && to.startsWith("mil") -> v / 1.60934
                (from == "pound" || from == "libre") && to.startsWith("k") -> v * 0.453592
                from.startsWith("k") && (to == "pound" || to == "libre") -> v / 0.453592
                else -> null
            } ?: return fallbackCalc(command, language)
            val formatted = formatNumber(converted)
            return VoiceCommandOutcome(
                command,
                msg(language, en = "That is about $formatted $to.", tr = "Yaklaşık $formatted $to eder."),
                succeeded = true,
            )
        }

        val mathMatch = Regex("^(\\d+(?:\\.\\d+)?)\\s*(\\+|arti|plus|-|eksi|minus|\\*|x|carpi|kere|times|/|bolu|divided by)\\s*(\\d+(?:\\.\\d+)?)$").find(expr)
            ?: return fallbackCalc(command, language)
        val a = mathMatch.groupValues[1].toDoubleOrNull() ?: return fallbackCalc(command, language)
        val op = mathMatch.groupValues[2]
        val b = mathMatch.groupValues[3].toDoubleOrNull() ?: return fallbackCalc(command, language)
        val result = when (op) {
            "+", "arti", "plus" -> a + b
            "-", "eksi", "minus" -> a - b
            "*", "x", "carpi", "kere", "times" -> a * b
            "/", "bolu", "divided by" -> if (b != 0.0) a / b else return fallbackCalc(command, language)
            else -> return fallbackCalc(command, language)
        }
        val formatted = formatNumber(result)
        return VoiceCommandOutcome(
            command,
            msg(language, en = "The answer is $formatted.", tr = "Sonuç $formatted."),
            succeeded = true,
        )
    }

    private fun fallbackCalc(command: VoiceCommand.Calculate, language: VoiceLanguage): VoiceCommandOutcome =
        VoiceCommandOutcome(
            command,
            msg(language, en = "Could not calculate that.", tr = "Bu hesaplama yapılamadı."),
            succeeded = false,
        )

    private fun formatNumber(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else String.format(Locale.US, "%.2f", value)

    private fun findBestContact(contacts: List<FavoriteContact>, query: String): FavoriteContact? {
        val rawNeedle = VoiceCommandParser.normalizeForMatch(query)
        if (rawNeedle.isEmpty()) return null
        val needles = buildTurkishNameVariants(rawNeedle)
        val scored = contacts.map { contact -> contact to VoiceCommandParser.normalizeForMatch(contact.name) }
        for (n in needles) {
            scored.firstOrNull { (_, folded) -> folded == n }?.first?.let { return it }
        }
        for (n in needles) {
            scored.firstOrNull { (_, folded) -> folded.startsWith(n) }?.first?.let { return it }
        }
        for (n in needles) {
            scored.firstOrNull { (_, folded) -> folded.contains(n) }?.first?.let { return it }
        }
        return null
    }

    /** Generates Turkish morphological stem variants (`annemi` -> `annemi`, `annem`, `anne`; `ahmeti` -> `ahmet`). */
    private fun buildTurkishNameVariants(folded: String): List<String> {
        val out = LinkedHashSet<String>()
        out += folded
        val withoutApostrophe = folded.substringBefore('\'')
        if (withoutApostrophe.length >= 2) out += withoutApostrophe
        val suffixes = listOf("imi", "umu", "yi", "yu", "ni", "nu", "mi", "mu", "i", "u")
        for (s in suffixes) {
            if (folded.length > s.length + 2 && folded.endsWith(s)) {
                out += folded.dropLast(s.length)
            }
        }
        if (folded.startsWith("annem")) out += "anne"
        if (folded.startsWith("babam")) out += "baba"
        if (folded.startsWith("abim")) out += "abi"
        if (folded.startsWith("ablam")) out += "abla"
        if (folded.startsWith("esim")) out += "es"
        return out.toList()
    }

    private fun msg(language: VoiceLanguage, en: String, tr: String): String =
        if (language == VoiceLanguage.TR) tr else en

    private companion object {
        val APP_ALIASES: Map<String, List<String>> = mapOf(
            "spotify" to listOf("com.spotify.music"),
            "youtube" to listOf("com.google.android.youtube"),
            "youtube music" to listOf("com.google.android.apps.youtube.music"),
            "yt music" to listOf("com.google.android.apps.youtube.music"),
            "whatsapp" to listOf("com.whatsapp"),
            "haritalar" to listOf("com.google.android.apps.maps"),
            "google haritalar" to listOf("com.google.android.apps.maps"),
            "google maps" to listOf("com.google.android.apps.maps"),
            "maps" to listOf("com.google.android.apps.maps"),
            "waze" to listOf("com.waze"),
            "yandex" to listOf("ru.yandex.yandexnavi", "ru.yandex.yandexmaps"),
            "yandex navigasyon" to listOf("ru.yandex.yandexnavi"),
            "telegram" to listOf("org.telegram.messenger"),
            "chrome" to listOf("com.android.chrome"),
            "tarayici" to listOf("com.android.chrome"),
        )
    }
}
