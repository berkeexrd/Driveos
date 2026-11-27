package com.driveos.feature.dashboard

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.driveos.core.adaptive.AdaptiveLayoutInfo
import com.driveos.core.model.AmbientSource
import com.driveos.core.model.AmbientState
import com.driveos.core.model.AnimationIntensity
import com.driveos.core.model.DayNightMode
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.Gear
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.MediaAccessState
import com.driveos.core.model.MediaSourceInfo
import com.driveos.core.model.MediaState
import com.driveos.core.model.MediaTrack
import com.driveos.core.model.MessageNotification
import com.driveos.core.model.NavigationState
import com.driveos.core.model.OverspeedAlert
import com.driveos.core.model.OverspeedLevel
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.PlaybackStatus
import com.driveos.core.model.QuickDestinationEta
import com.driveos.core.model.Route
import com.driveos.core.model.SpeedLimit
import com.driveos.core.model.SpeedLimitSource
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.TemperatureSource
import com.driveos.core.model.ThemeSettings
import com.driveos.core.model.ThermalLevel
import com.driveos.core.model.ThermalSnapshot
import com.driveos.core.model.VehicleState
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Automated Roborazzi screenshot matrix covering ALL 5 adaptive layout modes across the spec's resolution
 * matrix (`800x480`, `1024x600`, `1280x720`, `1280x800`, `1920x1080`, `1920x720`, `2560x720`,
 * `1080x2400`, `1200x1920`, `720x720`) plus Day theme, Lite Mode, and Overspeed alert.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DashboardScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w800dp-h480dp-mdpi")
    fun compactLandscape_800x480() {
        capture("dashboard_compact_800x480", 800f, 480f)
    }

    @Test
    @Config(qualifiers = "w1024dp-h600dp-mdpi")
    fun compactLandscape_1024x600() {
        capture("dashboard_compact_1024x600", 1024f, 600f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-mdpi")
    fun standardLandscape_1280x720_night() {
        capture("dashboard_standard_1280x720_night", 1280f, 720f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun standardLandscape_1280x800() {
        capture("dashboard_standard_1280x800", 1280f, 800f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-hdpi")
    fun standardLandscape_1920x1080_hdpi() {
        capture("dashboard_standard_1920x1080_hdpi", 1280f, 720f)
    }

    @Test
    @Config(qualifiers = "w1920dp-h720dp-mdpi")
    fun ultraWide_1920x720() {
        capture("dashboard_ultrawide_1920x720", 1920f, 720f)
    }

    @Test
    @Config(qualifiers = "w2560dp-h720dp-mdpi")
    fun ultraWide_2560x720() {
        capture("dashboard_ultrawide_2560x720", 2560f, 720f)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi")
    fun portrait_1080x2400() {
        capture("dashboard_portrait_1080x2400", 411f, 914f)
    }

    @Test
    @Config(qualifiers = "w600dp-h960dp-xhdpi")
    fun portrait_1200x1920() {
        capture("dashboard_portrait_1200x1920", 600f, 960f)
    }

    @Test
    @Config(qualifiers = "w720dp-h720dp-mdpi")
    fun squareFallback_720x720() {
        capture("dashboard_square_720x720", 720f, 720f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-mdpi")
    fun standardLandscape_1280x720_day() {
        capture(
            name = "dashboard_standard_1280x720_day",
            widthDp = 1280f,
            heightDp = 720f,
            state = sampleState(dayNightMode = DayNightMode.DAY),
        )
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-mdpi")
    fun standardLandscape_1280x720_lite() {
        capture(
            name = "dashboard_standard_1280x720_lite",
            widthDp = 1280f,
            heightDp = 720f,
            state = sampleState(policy = PerformancePolicy.Lite),
        )
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-mdpi")
    fun standardLandscape_1280x720_overspeed() {
        capture(
            name = "dashboard_standard_1280x720_overspeed",
            widthDp = 1280f,
            heightDp = 720f,
            state = sampleState(overspeed = true),
        )
    }

    private fun capture(
        name: String,
        widthDp: Float,
        heightDp: Float,
        state: DashboardUiState = sampleState(),
    ) {
        val layoutInfo = AdaptiveLayoutInfo.forSize(widthDp, heightDp)
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val fixtureSource = com.driveos.core.map.tiles.AssetFixtureTileSource(context)
        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                com.driveos.core.map.tiles.LocalMapTileSource provides fixtureSource,
            ) {
                DashboardScreen(
                    uiState = state,
                    layoutInfo = layoutInfo,
                    onEvent = {},
                    modifier = Modifier.fillMaxSize(),
                    useLiteMapRenderer = true,
                )
            }
        }
        composeRule.waitForIdle()
        Thread.sleep(250)
        composeRule.waitForIdle()
        composeRule.onRoot().captureRoboImage("src/test/snapshots/images/$name.png")
    }

    private fun sampleState(
        dayNightMode: DayNightMode = DayNightMode.NIGHT,
        policy: PerformancePolicy = PerformancePolicy.Full,
        overspeed: Boolean = false,
    ): DashboardUiState {
        val home = Destination("home", "Home", GeoPoint(41.036628, 28.985278), DestinationKind.HOME)
        val work = Destination("work", "Work", GeoPoint(41.0811, 29.0112), DestinationKind.WORK)
        val maneuver = Maneuver(ManeuverType.RIGHT, 280.0, "Ragıp Gümüşpala Cd.")
        // Real road-snapped FOSSGIS OSRM geometry: Karaköy -> Galata Bridge -> Ragıp Gümüşpala -> Unkapanı Ramp -> Atatürk Bridge -> Taksim
        val osrmGeometry = listOf(
            GeoPoint(41.022633, 28.974502),
            GeoPoint(41.022352, 28.974683),
            GeoPoint(41.022160, 28.974565),
            GeoPoint(41.021898, 28.974404),
            GeoPoint(41.020450, 28.973350),
            GeoPoint(41.018256, 28.971771),
            GeoPoint(41.018143, 28.971672),
            GeoPoint(41.018074, 28.971606),
            GeoPoint(41.018017, 28.971521),
            GeoPoint(41.017973, 28.971393),
            GeoPoint(41.017956, 28.971168),
            GeoPoint(41.018005, 28.970894),
            GeoPoint(41.018060, 28.970544),
            GeoPoint(41.018203, 28.969599),
            GeoPoint(41.018258, 28.969133),
            GeoPoint(41.018362, 28.968670),
            GeoPoint(41.018451, 28.968431),
            GeoPoint(41.018532, 28.968140),
            GeoPoint(41.018571, 28.967838),
            GeoPoint(41.018594, 28.967418),
            GeoPoint(41.018647, 28.967069),
            GeoPoint(41.018790, 28.966554),
            GeoPoint(41.019004, 28.965955),
            GeoPoint(41.019358, 28.965177),
            GeoPoint(41.019757, 28.964487),
            GeoPoint(41.020414, 28.963650),
            GeoPoint(41.020880, 28.963165),
            GeoPoint(41.021304, 28.962716),
            GeoPoint(41.021579, 28.962473),
            GeoPoint(41.021786, 28.962340),
            GeoPoint(41.021940, 28.962236),
            GeoPoint(41.022039, 28.962211),
            GeoPoint(41.022168, 28.962265),
            GeoPoint(41.022353, 28.962333),
            GeoPoint(41.022617, 28.962353),
            GeoPoint(41.022723, 28.962377),
            GeoPoint(41.022822, 28.962433),
            GeoPoint(41.022902, 28.962522),
            GeoPoint(41.022965, 28.962591),
            GeoPoint(41.023178, 28.963050),
            GeoPoint(41.023769, 28.964336),
            GeoPoint(41.024756, 28.966468),
            GeoPoint(41.025358, 28.967749),
            GeoPoint(41.025534, 28.968173),
            GeoPoint(41.025665, 28.968494),
            GeoPoint(41.025836, 28.968679),
            GeoPoint(41.026024, 28.968765),
            GeoPoint(41.026368, 28.968800),
            GeoPoint(41.026590, 28.968844),
            GeoPoint(41.026793, 28.969002),
            GeoPoint(41.027397, 28.969629),
            GeoPoint(41.027790, 28.970109),
            GeoPoint(41.028009, 28.970558),
            GeoPoint(41.028372, 28.971455),
            GeoPoint(41.028667, 28.971793),
            GeoPoint(41.029025, 28.971935),
            GeoPoint(41.029366, 28.971933),
            GeoPoint(41.029943, 28.971692),
            GeoPoint(41.030358, 28.971705),
            GeoPoint(41.030662, 28.972007),
            GeoPoint(41.031026, 28.972908),
            GeoPoint(41.031634, 28.973648),
            GeoPoint(41.032975, 28.974362),
            GeoPoint(41.033565, 28.974571),
            GeoPoint(41.034606, 28.974263),
            GeoPoint(41.035418, 28.975676),
            GeoPoint(41.036628, 28.985278),
        )
        val route = Route(
            geometry = osrmGeometry,
            distanceMeters = 5580.0,
            durationSec = 540.0,
            maneuvers = listOf(maneuver),
        )
        val speed = if (overspeed) 86f else 68f
        return DashboardUiState(
            vehicle = VehicleState(
                speedKph = speed,
                speedSource = SpeedSource.GPS,
                gear = Gear.D,
                gearInferred = false,
                headingDeg = 208.6f,
                location = GeoPoint(41.020450, 28.973350),
                accuracyM = 4f,
                timestampMs = 1_700_000_000_000L,
            ),
            speedLimit = SpeedLimit(70, SpeedLimitSource.OSM),
            overspeedAlert = if (overspeed) {
                OverspeedAlert(OverspeedLevel.OVER, speed, 70, 16f, false)
            } else {
                OverspeedAlert.None
            },
            navigation = NavigationState.Active(
                destination = home,
                route = route,
                nextManeuver = maneuver,
                distanceToNextManeuverMeters = 280.0,
                remainingMeters = 5580.0,
                etaSeconds = 540L,
                arrivalEpochMs = 1_700_000_540_000L,
            ),
            quickEtas = listOf(
                QuickDestinationEta(home, 9, 5580.0),
                QuickDestinationEta(work, 19, 14200.0),
            ),
            homeDestination = home,
            workDestination = work,
            media = MediaState(
                source = MediaSourceInfo("com.spotify.music", "Spotify"),
                track = MediaTrack("Midnight City", "M83", "Hurry Up, We're Dreaming", 243_000L, null),
                status = PlaybackStatus.PLAYING,
                positionMs = 82_000L,
                positionUpdatedElapsedMs = 50_000L,
                playbackSpeed = 1f,
                canPlayPause = true,
                canSkipNext = true,
                canSkipPrevious = true,
                canSeek = true,
            ),
            mediaAccess = MediaAccessState.GRANTED,
            favoriteContacts = listOf(
                FavoriteContact("c1", "Alex", "+905551112233"),
                FavoriteContact("c2", "Sam", "+905554445566"),
            ),
            messages = listOf(
                MessageNotification("k1", "com.whatsapp", "WhatsApp", "Alex", "See you at 15:00!", 1_700_000_000_000L, true),
            ),
            theme = ThemeSettings(
                dayNightMode = dayNightMode,
                animationIntensity = AnimationIntensity.OFF,
            ),
            thermal = ThermalSnapshot(ThermalLevel.NONE, 36f, 36f, isPowerSave = false, timestampMs = 1_700_000_000_000L),
            performancePolicy = policy,
            ambient = AmbientState(
                outsideTempC = 21f,
                temperatureSource = TemperatureSource.WEATHER_SERVICE,
                isNight = dayNightMode != DayNightMode.DAY,
                sunriseEpochMs = null,
                sunsetEpochMs = null,
                lux = null,
                source = AmbientSource.SOLAR_CALCULATION,
            ),
            nowEpochMs = 1_700_000_000_000L,
            elapsedRealtimeMs = 50_000L,
        )
    }
}
