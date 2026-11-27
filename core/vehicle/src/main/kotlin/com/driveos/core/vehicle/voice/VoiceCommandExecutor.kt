package com.driveos.core.vehicle.voice

import com.driveos.core.model.CallResult
import com.driveos.core.model.CommsRepository
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.VoiceCommand
import com.driveos.core.model.VoiceCommandOutcome
import dagger.Lazy
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.firstOrNull

/**
 * Executes parsed offline [VoiceCommand]s against DriveOS's core repositories (`NavigationRepository`,
 * `DestinationRepository`, `CommsRepository`, `MediaRepository`) and speaks a concise localized
 * confirmation in English or Turkish via [VoiceSpeaker].
 */
@Singleton
class VoiceCommandExecutor internal constructor(
    private val navigationRepository: Lazy<NavigationRepository>,
    private val destinationRepository: Lazy<DestinationRepository>,
    private val commsRepository: Lazy<CommsRepository>,
    private val mediaRepository: Lazy<MediaRepository>,
    private val speaker: VoiceSpeaker,
    private val defaultLanguageProvider: () -> VoiceLanguage,
) {

    @Inject
    constructor(
        navigationRepository: Lazy<NavigationRepository>,
        destinationRepository: Lazy<DestinationRepository>,
        commsRepository: Lazy<CommsRepository>,
        mediaRepository: Lazy<MediaRepository>,
        speaker: VoiceSpeaker,
    ) : this(
        navigationRepository = navigationRepository,
        destinationRepository = destinationRepository,
        commsRepository = commsRepository,
        mediaRepository = mediaRepository,
        speaker = speaker,
        defaultLanguageProvider = {
            if (Locale.getDefault().language.equals("tr", ignoreCase = true)) VoiceLanguage.TR else VoiceLanguage.EN
        },
    )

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
        val outcome = when (command) {
            VoiceCommand.NavigateHome -> handleNavigateHome(language)
            VoiceCommand.NavigateWork -> handleNavigateWork(language)
            is VoiceCommand.NavigateTo -> handleNavigateTo(command, language)
            VoiceCommand.CancelNavigation -> handleCancelNavigation(language)
            is VoiceCommand.CallContact -> handleCallContact(command, language)
            VoiceCommand.MediaPlay -> handleMedia(command, MediaCommand.Play, language)
            VoiceCommand.MediaPause -> handleMedia(command, MediaCommand.Pause, language)
            VoiceCommand.MediaNext -> handleMedia(command, MediaCommand.Next, language)
            VoiceCommand.MediaPrevious -> handleMedia(command, MediaCommand.Previous, language)
            VoiceCommand.ReadLastMessage -> handleReadLastMessage(language)
            is VoiceCommand.Unknown -> VoiceCommandOutcome(
                command = command,
                spokenResponse = msg(
                    language,
                    en = "Sorry, I didn't understand that command.",
                    tr = "Üzgünüm, bu komutu anlayamadım.",
                ),
                succeeded = false,
            )
        }
        speaker.speak(outcome.spokenResponse, language.tag)
        return outcome
    }

    private suspend fun handleNavigateHome(language: VoiceLanguage): VoiceCommandOutcome {
        val home = destinationRepository.get().home.firstOrNull()
            ?: return VoiceCommandOutcome(
                command = VoiceCommand.NavigateHome,
                spokenResponse = msg(language, en = "Home address is not set.", tr = "Ev adresi kayıtlı değil."),
                succeeded = false,
            )
        val started = navigationRepository.get().startRoute(home).isSuccess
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

        // Check saved favorite destinations first for fast offline resolution.
        val savedFavorite = destinationRepository.get().favorites.firstOrNull().orEmpty()
            .firstOrNull { VoiceCommandParser.normalizeForMatch(it.label) == normalizedQuery }

        val target = savedFavorite ?: run {
            val found = navigationRepository.get().search(query, near = null, limit = 1)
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

    private suspend fun handleCancelNavigation(language: VoiceLanguage): VoiceCommandOutcome {
        navigationRepository.get().stop()
        return VoiceCommandOutcome(
            command = VoiceCommand.CancelNavigation,
            spokenResponse = msg(language, en = "Navigation cancelled.", tr = "Navigasyon iptal edildi."),
            succeeded = true,
        )
    }

    private suspend fun handleCallContact(
        command: VoiceCommand.CallContact,
        language: VoiceLanguage,
    ): VoiceCommandOutcome {
        val query = command.nameQuery.trim()
        val favorites = commsRepository.get().favorites.firstOrNull().orEmpty()
        val match = findBestContact(favorites, query)
            ?: return VoiceCommandOutcome(
                command = command,
                spokenResponse = msg(
                    language,
                    en = "Contact $query not found in favorites.",
                    tr = "$query favorilerde bulunamadı.",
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

    private fun findBestContact(favorites: List<FavoriteContact>, query: String): FavoriteContact? {
        val needle = VoiceCommandParser.normalizeForMatch(query)
        if (needle.isEmpty()) return null
        val scored = favorites.map { contact -> contact to VoiceCommandParser.normalizeForMatch(contact.name) }
        return scored.firstOrNull { (_, folded) -> folded == needle }?.first
            ?: scored.firstOrNull { (_, folded) -> folded.startsWith(needle) }?.first
            ?: scored.firstOrNull { (_, folded) -> folded.contains(needle) }?.first
    }

    private fun msg(language: VoiceLanguage, en: String, tr: String): String =
        if (language == VoiceLanguage.TR) tr else en
}
