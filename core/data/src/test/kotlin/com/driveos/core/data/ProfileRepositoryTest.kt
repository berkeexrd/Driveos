package com.driveos.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.driveos.core.data.db.DriveDatabase
import com.driveos.core.data.proto.AppSettingsProto
import com.driveos.core.data.repository.DestinationRepositoryImpl
import com.driveos.core.data.repository.ProfileRepositoryImpl
import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.DriverProfile
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.IconPack
import com.driveos.core.model.ImportMode
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.ProfileImportException
import com.driveos.core.model.ThemeSettings
import com.driveos.core.model.WidgetArrangement
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: DriveDatabase
    private lateinit var dataStore: DataStore<AppSettingsProto>
    private lateinit var clock: FakeClock
    private val dispatcher = StandardTestDispatcher()
    private lateinit var dsScope: CoroutineScope
    private lateinit var appScope: CoroutineScope
    private lateinit var destRepo: DestinationRepositoryImpl
    private lateinit var profileRepo: ProfileRepositoryImpl

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DriveDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        clock = FakeClock(10_000L)
        dsScope = CoroutineScope(SupervisorJob() + dispatcher)
        appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val protoFile = File(tempFolder.root, "profile_test_settings.pb")
        dataStore = DataStoreFactory.create(
            serializer = AppSettingsSerializer(),
            scope = dsScope,
            produceFile = { protoFile },
        )
        destRepo = DestinationRepositoryImpl(db.destinationDao(), clock, dispatcher)
        profileRepo = ProfileRepositoryImpl(
            profileDao = db.profileDao(),
            dataStore = dataStore,
            destinationRepository = destRepo,
            clock = clock,
            ioDispatcher = dispatcher,
            appScope = appScope,
        )
    }

    @After
    fun tearDown() {
        appScope.cancel()
        dsScope.cancel()
        db.close()
    }

    @Test
    fun defaultProfile_createdOnFirstAccess_andCannotDeleteLastProfile() = runTest(dispatcher) {
        val list = profileRepo.profiles.first()
        assertThat(list).hasSize(1)
        assertThat(list.first().id).isEqualTo(DriverProfile.DEFAULT_ID)

        val deleteResult = profileRepo.delete(DriverProfile.DEFAULT_ID)
        assertThat(deleteResult.isFailure).isTrue()
        assertThat(deleteResult.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun createSetActiveAndDeleteActive_fallsBackToRemainingProfile() = runTest(dispatcher) {
        val second = profileRepo.create(name = "Alex", vehicleName = "Model 3")
        profileRepo.setActive(second.id)

        profileRepo.activeProfile.test {
            // Skip initial default if emitted before combine settles
            var active = awaitItem()
            if (active.id != second.id) active = awaitItem()
            assertThat(active.id).isEqualTo(second.id)
            assertThat(active.vehicleName).isEqualTo("Model 3")

            val deleted = profileRepo.delete(second.id)
            assertThat(deleted.isSuccess).isTrue()

            val fallback = awaitItem()
            assertThat(fallback.id).isEqualTo(DriverProfile.DEFAULT_ID)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun exportAndImportJson_roundTrip_mergeAndReplace_withDestinations() = runTest(dispatcher) {
        val custom = profileRepo.create("Roadtrip", "SUV").copy(
            theme = ThemeSettings(accentArgb = 0xFF2ED573.toInt(), iconPack = IconPack.ROUNDED, fontScale = 1.15f),
            arrangements = mapOf(
                LayoutMode.STANDARD_LANDSCAPE to WidgetArrangement.default(LayoutMode.STANDARD_LANDSCAPE)
                    .hide(DashboardWidget.QUICK_DESTINATIONS),
            ),
            favoriteContacts = listOf(FavoriteContact("c1", "Jane", "+905551112233")),
        )
        profileRepo.update(custom)
        profileRepo.setActive(custom.id)

        val home = Destination("home-1", "Home", GeoPoint(41.0082, 28.9784), DestinationKind.HOME, "Istanbul")
        destRepo.save(home)

        val exportedJson = profileRepo.exportJson()
        assertThat(exportedJson).contains("driveos.profile-backup")
        assertThat(exportedJson).contains("Roadtrip")
        assertThat(exportedJson).contains("Istanbul")

        // Mutate state then restore via REPLACE
        profileRepo.setActive(DriverProfile.DEFAULT_ID)
        profileRepo.delete(custom.id)
        destRepo.remove(home.id)

        val replaceResult = profileRepo.importJson(exportedJson, ImportMode.REPLACE)
        assertThat(replaceResult.isSuccess).isTrue()
        val summary = replaceResult.getOrThrow()
        assertThat(summary.profilesImported).isEqualTo(2)
        assertThat(summary.destinationsImported).isEqualTo(1)
        assertThat(summary.activeProfileId).isEqualTo(custom.id)

        val restoredProfiles = profileRepo.profiles.first()
        val restoredCustom = restoredProfiles.first { it.id == custom.id }
        assertThat(restoredCustom.theme.iconPack).isEqualTo(IconPack.ROUNDED)
        assertThat(restoredCustom.favoriteContacts).hasSize(1)
        assertThat(restoredCustom.arrangementFor(LayoutMode.STANDARD_LANDSCAPE).isVisible(DashboardWidget.QUICK_DESTINATIONS)).isFalse()
        assertThat(destRepo.home.first()).isEqualTo(home)

        // MERGE preserves an extra local profile while merging backup
        val extra = profileRepo.create("Extra", "Coupe")
        val mergeResult = profileRepo.importJson(exportedJson, ImportMode.MERGE)
        assertThat(mergeResult.isSuccess).isTrue()
        val afterMerge = profileRepo.profiles.first()
        assertThat(afterMerge.map { it.id }).contains(extra.id)
        assertThat(afterMerge.map { it.id }).contains(custom.id)
    }

    @Test
    fun importJson_rejectsMalformedAndNewerSchemaVersion() = runTest(dispatcher) {
        val malformed = profileRepo.importJson("{not valid json")
        assertThat(malformed.exceptionOrNull()).isInstanceOf(ProfileImportException.MalformedJson::class.java)

        val futureSchema = """
            {
              "format": "driveos.profile-backup",
              "backup": {
                "schemaVersion": 99,
                "exportedAtEpochMs": 1,
                "appVersion": "9.0.0",
                "activeProfileId": "default",
                "profiles": []
              }
            }
        """.trimIndent()
        val unsupported = profileRepo.importJson(futureSchema)
        assertThat(unsupported.exceptionOrNull()).isInstanceOf(ProfileImportException.UnsupportedSchemaVersion::class.java)
    }
}
