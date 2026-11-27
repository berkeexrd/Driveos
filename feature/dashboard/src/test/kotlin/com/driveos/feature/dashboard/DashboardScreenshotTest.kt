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
        val home = Destination("home", "Home", GeoPoint(41.0422, 29.0083), DestinationKind.HOME)
        val work = Destination("work", "Work", GeoPoint(41.0811, 29.0112), DestinationKind.WORK)
        val maneuver = Maneuver(ManeuverType.RIGHT, 350.0, "Barbaros Bulvarı")
        val route = Route(
            geometry = listOf(GeoPoint(41.03, 29.00), home.point),
            distanceMeters = 8400.0,
            durationSec = 840.0,
            maneuvers = listOf(maneuver),
        )
        val speed = if (overspeed) 86f else 68f
        return DashboardUiState(
            vehicle = VehicleState(
                speedKph = speed,
                speedSource = SpeedSource.GPS,
                gear = Gear.D,
                gearInferred = false,
                headingDeg = 28f,
                location = GeoPoint(41.03, 29.00),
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
                distanceToNextManeuverMeters = 350.0,
                remainingMeters = 8400.0,
                etaSeconds = 840L,
                arrivalEpochMs = 1_700_000_840_000L,
            ),
            quickEtas = listOf(
                QuickDestinationEta(home, 12, 8400.0),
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
