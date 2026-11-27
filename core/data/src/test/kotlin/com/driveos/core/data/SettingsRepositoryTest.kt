package com.driveos.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.driveos.core.data.db.DriveDatabase
import com.driveos.core.data.proto.AppSettingsProto
import com.driveos.core.data.repository.DestinationRepositoryImpl
import com.driveos.core.data.repository.ProfileRepositoryImpl
import com.driveos.core.data.repository.SettingsRepositoryImpl
import com.driveos.core.model.AnimationIntensity
import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.DayNightMode
import com.driveos.core.model.DockDestination
import com.driveos.core.model.IconPack
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.LiteModeOverride
import com.driveos.core.model.NavApp
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureUnit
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
class SettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: DriveDatabase
    private lateinit var dataStore: DataStore<AppSettingsProto>
    private lateinit var clock: FakeClock
    private val dispatcher = StandardTestDispatcher()
    private lateinit var dsScope: CoroutineScope
    private lateinit var appScope: CoroutineScope
    private lateinit var profileRepo: ProfileRepositoryImpl
    private lateinit var settingsRepo: SettingsRepositoryImpl

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DriveDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        clock = FakeClock(5_000L)
        dsScope = CoroutineScope(SupervisorJob() + dispatcher)
        appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val protoFile = File(tempFolder.root, "settings_test.pb")
        dataStore = DataStoreFactory.create(
            serializer = AppSettingsSerializer(),
            scope = dsScope,
            produceFile = { protoFile },
        )
        val destRepo = DestinationRepositoryImpl(db.destinationDao(), clock, dispatcher)
        profileRepo = ProfileRepositoryImpl(db.profileDao(), dataStore, destRepo, clock, dispatcher, appScope)
        settingsRepo = SettingsRepositoryImpl(dataStore, profileRepo, dispatcher)
    }

    @After
    fun tearDown() {
        appScope.cancel()
        dsScope.cancel()
        db.close()
    }

    @Test
    fun updateTheme_clampsRanges_andMirrorsToProtoDataStore() = runTest(dispatcher) {
        settingsRepo.updateTheme {
            it.copy(
                accentArgb = 0x00FF5500, // alpha 0 -> forced opaque
                fontScale = 5.0f, // clamped to 1.3f
                cornerRadiusScale = 0.1f, // clamped to 0.5f
                iconPack = IconPack.BOLD,
                animationIntensity = AnimationIntensity.REDUCED,
                glassBlurEnabled = false,
                dayNightMode = DayNightMode.DAY,
                liteModeOverride = LiteModeOverride.ON,
            )
        }

        val theme = settingsRepo.theme.first { it.iconPack == IconPack.BOLD }
        assertThat(theme.accentArgb).isEqualTo(0xFFFF5500.toInt())
        assertThat(theme.fontScale).isWithin(0.001f).of(1.3f)
        assertThat(theme.cornerRadiusScale).isWithin(0.001f).of(0.5f)
        assertThat(theme.glassBlurEnabled).isFalse()
        assertThat(theme.dayNightMode).isEqualTo(DayNightMode.DAY)
        assertThat(theme.liteModeOverride).isEqualTo(LiteModeOverride.ON)

        val proto = dataStore.data.first()
        assertThat(proto.hasActiveCache).isTrue()
        assertThat(proto.theme.iconPack).isEqualTo("BOLD")
        assertThat(proto.theme.glassBlurEnabled).isFalse()
    }

    @Test
    fun updateAndResetArrangement_enforcesEssentialWidgets() = runTest(dispatcher) {
        val custom = WidgetArrangement(
            mode = LayoutMode.ULTRA_WIDE,
            orderedVisibleWidgets = listOf(DashboardWidget.MEDIA_PLAYER), // missing essentials
            hidden = setOf(DashboardWidget.INFO_PANEL, DashboardWidget.DOCK),
        )
        settingsRepo.updateArrangement(custom)

        val persisted = settingsRepo.arrangement(LayoutMode.ULTRA_WIDE).first {
            it.orderedVisibleWidgets.first() == DashboardWidget.MEDIA_PLAYER
        }
        assertThat(persisted.isVisible(DashboardWidget.INFO_PANEL)).isTrue()
        assertThat(persisted.isVisible(DashboardWidget.DOCK)).isTrue()
        assertThat(persisted.isVisible(DashboardWidget.SPEED_ALERT)).isTrue()

        settingsRepo.resetArrangement(LayoutMode.ULTRA_WIDE)
        val reset = settingsRepo.arrangement(LayoutMode.ULTRA_WIDE).first {
            it == WidgetArrangement.default(LayoutMode.ULTRA_WIDE)
        }
        assertThat(reset).isEqualTo(WidgetArrangement.default(LayoutMode.ULTRA_WIDE))
    }

    @Test
    fun unitsSpeedAlertNavAppAndAppSettings_persistCleanly() = runTest(dispatcher) {
        settingsRepo.updateUnits {
            it.copy(speed = SpeedUnit.MPH, temperature = TemperatureUnit.FAHRENHEIT, use24HourClock = false)
        }
        settingsRepo.updateSpeedAlert {
            it.copy(enabled = true, toleranceKph = 5, audioEnabled = false)
        }
        settingsRepo.setPreferredNavApp(NavApp.WAZE)
        settingsRepo.updateAppSettings {
            it.copy(onboardingCompleted = true, telemetryEnabled = true, lastDockDestination = DockDestination.MEDIA)
        }

        val units = settingsRepo.units.first { it.speed == SpeedUnit.MPH }
        assertThat(units.temperature).isEqualTo(TemperatureUnit.FAHRENHEIT)
        assertThat(units.use24HourClock).isFalse()

        val alert = settingsRepo.speedAlertSettings.first { it.toleranceKph == 5 }
        assertThat(alert.audioEnabled).isFalse()

        val nav = settingsRepo.preferredNavApp.first { it == NavApp.WAZE }
        assertThat(nav).isEqualTo(NavApp.WAZE)

        val app = settingsRepo.appSettings.first { it.onboardingCompleted }
        assertThat(app.telemetryEnabled).isTrue()
        assertThat(app.lastDockDestination).isEqualTo(DockDestination.MEDIA)
    }
}
