package com.driveos.core.vehicle.voice

import com.driveos.core.model.CallResult
import com.driveos.core.model.CallState
import com.driveos.core.model.CommsAccess
import com.driveos.core.model.CommsRepository
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DestinationRepository
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.GeocodeResult
import com.driveos.core.model.MediaAccessState
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.MediaSourceInfo
import com.driveos.core.model.MediaState
import com.driveos.core.model.MessageNotification
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.QuickDestinationEta
import com.driveos.core.model.Route
import com.driveos.core.model.VoiceAssistantState
import com.driveos.core.model.VoiceCommand
import com.google.common.truth.Truth.assertThat
import dagger.Lazy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceCommandEngineTest {

    @Test
    fun `parses English and Turkish NavigateHome commands including diacritics`() {
        val enInputs = listOf("navigate home", "Go Home!", "take me home", "DRIVE HOME")
        enInputs.forEach { input ->
            val parsed = VoiceCommandParser.parseWithLanguage(input)
            assertThat(parsed.command).isEqualTo(VoiceCommand.NavigateHome)
            assertThat(parsed.language).isEqualTo(VoiceLanguage.EN)
        }

        val trInputs = listOf("eve git", "EVE SÜR", "eve sur", "ev", "Ev.")
        trInputs.forEach { input ->
            val parsed = VoiceCommandParser.parseWithLanguage(input)
            assertThat(parsed.command).isEqualTo(VoiceCommand.NavigateHome)
            assertThat(parsed.language).isEqualTo(VoiceLanguage.TR)
        }
    }

    @Test
    fun `parses English and Turkish NavigateWork commands including Turkish I and S`() {
        listOf("navigate work", "go to work", "drive to work").forEach { input ->
            val parsed = VoiceCommandParser.parseWithLanguage(input)
            assertThat(parsed.command).isEqualTo(VoiceCommand.NavigateWork)
            assertThat(parsed.language).isEqualTo(VoiceLanguage.EN)
        }

        listOf("işe git", "İŞE GİT", "ise git", "iş", "İŞ", "işyerine git", "ISYERI\u0307NE GIT".replace("YERI\u0307NE", "YERİNE")).forEach { input ->
            val parsed = VoiceCommandParser.parseWithLanguage(input)
            assertThat(parsed.command).isEqualTo(VoiceCommand.NavigateWork)
            assertThat(parsed.language).isEqualTo(VoiceLanguage.TR)
        }
    }

    @Test
    fun `parses English and Turkish CancelNavigation commands`() {
        listOf("cancel navigation", "stop navigation", "end route").forEach { input ->
            assertThat(VoiceCommandParser.parse(input)).isEqualTo(VoiceCommand.CancelNavigation)
        }
        listOf("navigasyonu iptal et", "rotayı iptal et", "ROTAYI İPTAL ET", "navigasyonu durdur").forEach { input ->
            val parsed = VoiceCommandParser.parseWithLanguage(input)
            assertThat(parsed.command).isEqualTo(VoiceCommand.CancelNavigation)
            assertThat(parsed.language).isEqualTo(VoiceLanguage.TR)
        }
    }

    @Test
    fun `parses English and Turkish NavigateTo commands preserving query text`() {
        assertThat(VoiceCommandParser.parse("navigate to Istanbul Airport"))
            .isEqualTo(VoiceCommand.NavigateTo("Istanbul Airport"))
        assertThat(VoiceCommandParser.parse("Take me to Central Park!"))
            .isEqualTo(VoiceCommand.NavigateTo("Central Park"))
        assertThat(VoiceCommandParser.parse("directions to Coffee Shop"))
            .isEqualTo(VoiceCommand.NavigateTo("Coffee Shop"))

        val tr1 = VoiceCommandParser.parseWithLanguage("Kadıköy konumuna git")
        assertThat(tr1.command).isEqualTo(VoiceCommand.NavigateTo("Kadıköy"))
        assertThat(tr1.language).isEqualTo(VoiceLanguage.TR)

        val tr2 = VoiceCommandParser.parseWithLanguage("Taksim git")
        assertThat(tr2.command).isEqualTo(VoiceCommand.NavigateTo("Taksim"))
        assertThat(tr2.language).isEqualTo(VoiceLanguage.TR)

        val tr3 = VoiceCommandParser.parseWithLanguage("Beşiktaş yol tarifi")
        assertThat(tr3.command).isEqualTo(VoiceCommand.NavigateTo("Beşiktaş"))
        assertThat(tr3.language).isEqualTo(VoiceLanguage.TR)
    }

    @Test
    fun `parses English and Turkish CallContact commands preserving contact name`() {
        assertThat(VoiceCommandParser.parse("call Mom")).isEqualTo(VoiceCommand.CallContact("Mom"))
        assertThat(VoiceCommandParser.parse("dial John Smith")).isEqualTo(VoiceCommand.CallContact("John Smith"))
        assertThat(VoiceCommandParser.parse("phone Alice")).isEqualTo(VoiceCommand.CallContact("Alice"))

        val tr1 = VoiceCommandParser.parseWithLanguage("Annemi ara")
        assertThat(tr1.command).isEqualTo(VoiceCommand.CallContact("Annemi"))
        assertThat(tr1.language).isEqualTo(VoiceLanguage.TR)

        val tr2 = VoiceCommandParser.parseWithLanguage("Çağrı kişisini ara")
        assertThat(tr2.command).isEqualTo(VoiceCommand.CallContact("Çağrı"))
        assertThat(tr2.language).isEqualTo(VoiceLanguage.TR)
    }

    @Test
    fun `parses English and Turkish media control commands`() {
        listOf("play", "resume", "oynat", "devam et").forEach {
            assertThat(VoiceCommandParser.parse(it)).isEqualTo(VoiceCommand.MediaPlay)
        }
        listOf("pause", "stop music", "duraklat", "müziği durdur", "MÜZİĞİ DURDUR").forEach {
            assertThat(VoiceCommandParser.parse(it)).isEqualTo(VoiceCommand.MediaPause)
        }
        listOf("next", "next track", "skip", "sonraki", "ileri", "İLERİ").forEach {
            assertThat(VoiceCommandParser.parse(it)).isEqualTo(VoiceCommand.MediaNext)
        }
        listOf("previous", "previous track", "önceki", "ÖNCEKİ", "geri").forEach {
            assertThat(VoiceCommandParser.parse(it)).isEqualTo(VoiceCommand.MediaPrevious)
        }
    }

    @Test
    fun `parses English and Turkish ReadLastMessage commands`() {
        listOf("read last message", "read message", "read messages").forEach { input ->
            val parsed = VoiceCommandParser.parseWithLanguage(input)
            assertThat(parsed.command).isEqualTo(VoiceCommand.ReadLastMessage)
            assertThat(parsed.language).isEqualTo(VoiceLanguage.EN)
        }
        listOf("son mesajı oku", "mesajı oku", "mesajları oku", "SON MESAJI OKU").forEach { input ->
            val parsed = VoiceCommandParser.parseWithLanguage(input)
            assertThat(parsed.command).isEqualTo(VoiceCommand.ReadLastMessage)
            assertThat(parsed.language).isEqualTo(VoiceLanguage.TR)
        }
    }

    @Test
    fun `falls back to Unknown for unrecognized or empty transcripts`() {
        assertThat(VoiceCommandParser.parse("what is the weather on mars"))
            .isEqualTo(VoiceCommand.Unknown("what is the weather on mars"))
        assertThat(VoiceCommandParser.parse("   ")).isEqualTo(VoiceCommand.Unknown("   "))
        assertThat(VoiceCommandParser.parse("navigate to")).isEqualTo(VoiceCommand.Unknown("navigate to"))
        assertThat(VoiceCommandParser.parse("call")).isEqualTo(VoiceCommand.Unknown("call"))
    }

    @Test
    fun `executes navigation commands against repositories and speaks localized confirmations`() = runTest {
        val env = TestEnv()
        val homeDest = Destination("home", "Home", GeoPoint(41.0, 29.0), DestinationKind.HOME)
        val workDest = Destination("work", "Office", GeoPoint(41.1, 29.1), DestinationKind.WORK)
        env.destinations.homeFlow.value = homeDest
        env.destinations.workFlow.value = workDest
        env.nav.searchResults = listOf(GeocodeResult("Istanbul Airport", "Arnavutköy", GeoPoint(41.27, 28.75)))

        val homeOutcome = env.executor.executeTranscript("eve git")
        assertThat(homeOutcome.succeeded).isTrue()
        assertThat(homeOutcome.command).isEqualTo(VoiceCommand.NavigateHome)
        assertThat(env.nav.startedDestinations.last()).isEqualTo(homeDest)
        assertThat(env.speaker.spoken.last()).isEqualTo(homeOutcome.spokenResponse to "tr")

        val workOutcome = env.executor.executeTranscript("go to work")
        assertThat(workOutcome.succeeded).isTrue()
        assertThat(env.nav.startedDestinations.last()).isEqualTo(workDest)
        assertThat(env.speaker.spoken.last().second).isEqualTo("en")

        val searchOutcome = env.executor.executeTranscript("navigate to Istanbul Airport")
        assertThat(searchOutcome.succeeded).isTrue()
        assertThat(env.nav.lastSearchQuery).isEqualTo("Istanbul Airport")
        assertThat(env.nav.startedDestinations.last().label).isEqualTo("Istanbul Airport")

        val cancelOutcome = env.executor.executeTranscript("navigasyonu iptal et")
        assertThat(cancelOutcome.succeeded).isTrue()
        assertThat(env.nav.stopCalls).isEqualTo(1)
        assertThat(env.speaker.spoken.last().second).isEqualTo("tr")
    }

    @Test
    fun `handles missing home address and unknown navigation target gracefully`() = runTest {
        val env = TestEnv()
        env.destinations.homeFlow.value = null
        env.nav.searchResults = emptyList()

        val homeMissing = env.executor.executeTranscript("go home")
        assertThat(homeMissing.succeeded).isFalse()
        assertThat(homeMissing.spokenResponse).contains("Home")

        val notFound = env.executor.executeTranscript("Atlantis konumuna git")
        assertThat(notFound.succeeded).isFalse()
        assertThat(notFound.spokenResponse).contains("Atlantis")
        assertThat(env.speaker.spoken.last().second).isEqualTo("tr")
    }

    @Test
    fun `executes call, media, read message, and unknown commands against fakes`() = runTest {
        val env = TestEnv()
        val contact = FavoriteContact("c1", "Çağrı Yılmaz", "+905551234567")
        env.comms.favoritesFlow.value = listOf(contact)
        env.comms.messagesFlow.value = listOf(
            MessageNotification(
                key = "k1",
                appPackage = "com.whatsapp",
                appLabel = "WhatsApp",
                sender = "Ayşe",
                preview = "5 dakikaya oradayım",
                postedAtEpochMs = 1000L,
                canReply = true,
            ),
        )

        // Call contact with diacritic-folded Turkish match
        val callOutcome = env.executor.executeTranscript("cagri kişisini ara")
        assertThat(callOutcome.succeeded).isTrue()
        assertThat(env.comms.calledContacts).containsExactly(contact)
        assertThat(callOutcome.spokenResponse).contains("Çağrı Yılmaz")

        // Missing contact
        val missingCall = env.executor.executeTranscript("call Nobody")
        assertThat(missingCall.succeeded).isFalse()

        // Media controls
        assertThat(env.executor.executeTranscript("play").succeeded).isTrue()
        assertThat(env.executor.executeTranscript("duraklat").succeeded).isTrue()
        assertThat(env.executor.executeTranscript("next track").succeeded).isTrue()
        assertThat(env.executor.executeTranscript("önceki").succeeded).isTrue()
        assertThat(env.media.sentCommands).containsExactly(
            MediaCommand.Play,
            MediaCommand.Pause,
            MediaCommand.Next,
            MediaCommand.Previous,
        ).inOrder()

        // Read last message
        val readOutcome = env.executor.executeTranscript("son mesajı oku")
        assertThat(readOutcome.succeeded).isTrue()
        assertThat(readOutcome.spokenResponse).contains("Ayşe")
        assertThat(readOutcome.spokenResponse).contains("5 dakikaya oradayım")

        // Unknown command
        val unknownOutcome = env.executor.executeTranscript("do a barrel roll")
        assertThat(unknownOutcome.succeeded).isFalse()
        assertThat(unknownOutcome.command).isEqualTo(VoiceCommand.Unknown("do a barrel roll"))
    }

    @Test
    fun `VoiceAssistantImpl transitions Executed to Idle after delay and reports Unavailable without context`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bgScope = TestScope(dispatcher)
        val env = TestEnv()

        val assistant = VoiceAssistantImpl(
            context = null,
            executor = env.executor,
            main = dispatcher,
            scope = bgScope,
            autoResetDelayMs = 200L,
        )

        assertThat(assistant.state.value).isInstanceOf(VoiceAssistantState.Unavailable::class.java)
        assertThat(assistant.trigger()).isFalse()

        val outcome = assistant.submitTranscript("next track")
        assertThat(outcome.succeeded).isTrue()
        assertThat(assistant.state.value).isEqualTo(VoiceAssistantState.Executed(outcome))

        bgScope.advanceTimeBy(250L)
        bgScope.runCurrent()
        assertThat(assistant.state.value).isEqualTo(VoiceAssistantState.Idle)
    }

    @Test
    fun `parses natural Turkish and English Google-Assistant-style driving commands`() {
        assertThat(VoiceCommandParser.parse("Hey DriveOS beni Kadıköy'e götürür müsün"))
            .isEqualTo(VoiceCommand.NavigateTo("Kadıköy"))
        assertThat(VoiceCommandParser.parse("Sabiha Gökçen Havalimanı'na rota çiz"))
            .isEqualTo(VoiceCommand.NavigateTo("Sabiha Gökçen Havalimanı"))
        assertThat(VoiceCommandParser.parse("en yakın benzinlik"))
            .isEqualTo(VoiceCommand.SearchNearby("fuel", "Akaryakıt istasyonu"))
        assertThat(VoiceCommandParser.parse("yakındaki eczane"))
            .isEqualTo(VoiceCommand.SearchNearby("pharmacy", "Eczane"))
        assertThat(VoiceCommandParser.parse("Spotify'da Tarkan çal"))
            .isEqualTo(VoiceCommand.PlayMusic("Tarkan"))
        assertThat(VoiceCommandParser.parse("play Daft Punk on Spotify"))
            .isEqualTo(VoiceCommand.PlayMusic("Daft Punk"))
        assertThat(VoiceCommandParser.parse("sesi yüzde 70 yap"))
            .isEqualTo(VoiceCommand.AdjustVolume(com.driveos.core.model.VolumeAction.SET, 70))
        assertThat(VoiceCommandParser.parse("sesi yükselt"))
            .isEqualTo(VoiceCommand.AdjustVolume(com.driveos.core.model.VolumeAction.UP))
        assertThat(VoiceCommandParser.parse("gece moduna geç"))
            .isEqualTo(VoiceCommand.SetThemeMode(com.driveos.core.model.DayNightMode.NIGHT))
        assertThat(VoiceCommandParser.parse("uydu haritasına geç"))
            .isEqualTo(VoiceCommand.SetMapStyle("SATELLITE"))
        assertThat(VoiceCommandParser.parse("kamerayı aç"))
            .isEqualTo(VoiceCommand.OpenPanel(com.driveos.core.model.DockDestination.CAMERA))
        assertThat(VoiceCommandParser.parse("Spotify'ı aç"))
            .isEqualTo(VoiceCommand.OpenApp("Spotify"))
        assertThat(VoiceCommandParser.parse("0532 123 45 67 ara"))
            .isEqualTo(VoiceCommand.DialNumber("05321234567"))
        assertThat(VoiceCommandParser.parse("İstanbul'da hava nasıl?"))
            .isEqualTo(VoiceCommand.QueryWeather("İstanbul"))
        assertThat(VoiceCommandParser.parse("ne kadar yol kaldı"))
            .isEqualTo(VoiceCommand.QueryRouteStatus)
        assertThat(VoiceCommandParser.parse("25 çarpı 4 kaç eder"))
            .isEqualTo(VoiceCommand.Calculate("25 carpi 4"))
    }

    @Test
    fun `executes Turkish suffix contact match, math, route status, and cockpit UI actions`() = runTest {
        val env = TestEnv()
        val mom = FavoriteContact("m1", "Anne", "+905321112233")
        env.comms.favoritesFlow.value = listOf(mom)

        // "Annemi ara" should match contact saved as "Anne"
        val callMom = env.executor.executeTranscript("Annemi ara")
        assertThat(callMom.succeeded).isTrue()
        assertThat(env.comms.calledContacts).containsExactly(mom)

        // Math & unit conversion
        val calc = env.executor.executeTranscript("25 çarpı 4 kaç eder")
        assertThat(calc.succeeded).isTrue()
        assertThat(calc.spokenResponse).contains("100")

        val miles = env.executor.executeTranscript("100 mil kaç kilometre")
        assertThat(miles.succeeded).isTrue()
        assertThat(miles.spokenResponse).contains("160.93")

        // Cockpit UI actions emit directly without crashing
        val emitted = mutableListOf<com.driveos.core.model.VoiceUiAction>()
        val collectJob = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            env.executor.uiActions.collect { emitted += it }
        }
        assertThat(env.executor.executeTranscript("gece moduna geç").succeeded).isTrue()
        assertThat(env.executor.executeTranscript("uydu haritasına geç").succeeded).isTrue()
        assertThat(env.executor.executeTranscript("kamerayı aç").succeeded).isTrue()
        assertThat(env.executor.executeTranscript("haritayı yaklaştır").succeeded).isTrue()
        assertThat(emitted).containsAtLeast(
            com.driveos.core.model.VoiceUiAction.SetDayNight(com.driveos.core.model.DayNightMode.NIGHT),
            com.driveos.core.model.VoiceUiAction.SetMapStyle("SATELLITE"),
            com.driveos.core.model.VoiceUiAction.OpenDock(com.driveos.core.model.DockDestination.CAMERA),
            com.driveos.core.model.VoiceUiAction.MapZoomIn,
        )
        collectJob.cancel()
    }

    private class TestEnv {
        val nav = FakeNavigationRepository()
        val destinations = FakeDestinationRepository()
        val comms = FakeCommsRepository()
        val media = FakeMediaRepository()
        val speaker = RecordingSpeaker()
        val executor = VoiceCommandExecutor(
            navigationRepository = Lazy { nav },
            destinationRepository = Lazy { destinations },
            commsRepository = Lazy { comms },
            mediaRepository = Lazy { media },
            speaker = speaker,
            defaultLanguageProvider = { VoiceLanguage.EN },
        )
    }

    private class RecordingSpeaker : VoiceSpeaker {
        val spoken = mutableListOf<Pair<String, String>>()
        override fun speak(text: String, languageTag: String) {
            spoken += text to languageTag
        }
        override fun stop() = Unit
        override fun shutdown() = Unit
    }

    private class FakeNavigationRepository : NavigationRepository {
        override val state: StateFlow<NavigationState> = MutableStateFlow(NavigationState.Idle)
        override val quickDestinationEtas: Flow<List<QuickDestinationEta>> = emptyFlow()
        var searchResults: List<GeocodeResult> = emptyList()
        var lastSearchQuery: String? = null
        val startedDestinations = mutableListOf<Destination>()
        var stopCalls: Int = 0

        override suspend fun search(query: String, near: GeoPoint?, limit: Int): Result<List<GeocodeResult>> {
            lastSearchQuery = query
            return Result.success(searchResults.take(limit))
        }

        override suspend fun reverseGeocode(point: GeoPoint): Result<GeocodeResult?> = Result.success(null)

        override suspend fun startRoute(destination: Destination): Result<Route> {
            startedDestinations += destination
            return Result.success(Route(emptyList(), 1_000.0, 120.0, emptyList()))
        }

        override suspend fun stop() {
            stopCalls++
        }
    }

    private class FakeDestinationRepository : DestinationRepository {
        val homeFlow = MutableStateFlow<Destination?>(null)
        val workFlow = MutableStateFlow<Destination?>(null)
        val favFlow = MutableStateFlow<List<Destination>>(emptyList())
        override val home: Flow<Destination?> = homeFlow
        override val work: Flow<Destination?> = workFlow
        override val favorites: Flow<List<Destination>> = favFlow
        override val recents: Flow<List<Destination>> = emptyFlow()
        override suspend fun save(destination: Destination) = Unit
        override suspend fun recordRecent(destination: Destination) = Unit
        override suspend fun remove(destinationId: String) = Unit
        override suspend fun all(): List<Destination> = emptyList()
        override suspend fun replaceAll(destinations: List<Destination>, merge: Boolean) = Unit
    }

    private class FakeCommsRepository : CommsRepository {
        val favoritesFlow = MutableStateFlow<List<FavoriteContact>>(emptyList())
        val messagesFlow = MutableStateFlow<List<MessageNotification>>(emptyList())
        val calledContacts = mutableListOf<FavoriteContact>()
        override val favorites: Flow<List<FavoriteContact>> = favoritesFlow
        override val messages: StateFlow<List<MessageNotification>> = messagesFlow
        override val callState: StateFlow<CallState> = MutableStateFlow(CallState.Idle)
        override val access: StateFlow<CommsAccess> = MutableStateFlow(CommsAccess(true, true, true, true))
        override suspend fun call(contact: FavoriteContact): CallResult {
            calledContacts += contact
            return CallResult.STARTED
        }
        override suspend fun addFavorite(contact: FavoriteContact) = Unit
        override suspend fun removeFavorite(contactId: String) = Unit
        override suspend fun dismiss(key: String) = Unit
        override suspend fun reply(key: String, text: String): Boolean = false
        override fun refreshAccess() = Unit
    }

    private class FakeMediaRepository : MediaRepository {
        val sentCommands = mutableListOf<MediaCommand>()
        override val state: StateFlow<MediaState> = MutableStateFlow(MediaState.Empty)
        override val accessState: StateFlow<MediaAccessState> = MutableStateFlow(MediaAccessState.GRANTED)
        override val sources: StateFlow<List<MediaSourceInfo>> = MutableStateFlow(emptyList())
        override suspend fun send(command: MediaCommand): Boolean {
            sentCommands += command
            return true
        }
        override suspend fun selectSource(packageName: String) = Unit
        override fun refreshAccess() = Unit
    }
}
