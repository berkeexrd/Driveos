package com.driveos.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.driveos.core.designsystem.component.Dock
import com.driveos.core.designsystem.component.DriveButton
import com.driveos.core.designsystem.component.DriveButtonStyle
import com.driveos.core.designsystem.component.EtaBlock
import com.driveos.core.designsystem.component.GearSelector
import com.driveos.core.designsystem.component.HairlineDivider
import com.driveos.core.designsystem.component.MiniPlayer
import com.driveos.core.designsystem.component.NextTurnCard
import com.driveos.core.designsystem.component.QuickChip
import com.driveos.core.designsystem.component.SearchTrigger
import com.driveos.core.designsystem.component.SpeedLimitSign
import com.driveos.core.designsystem.component.SpeedReadout
import com.driveos.core.designsystem.component.StatusPill
import com.driveos.core.designsystem.component.ThermalFooter
import com.driveos.core.designsystem.component.VehicleChevron
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.designsystem.theme.MapPalette
import com.driveos.core.model.AnimationIntensity
import com.driveos.core.model.DockDestination
import com.driveos.core.model.Gear
import com.driveos.core.model.IconPack
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.PerformancePolicy
import com.driveos.core.model.ThemeSettings
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1280dp-h720dp-mdpi")
class DesignSystemScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun components_night_full() {
        captureShowcase(
            name = "designsystem_components_night",
            isNight = true,
            policy = PerformancePolicy.Full,
            settings = ThemeSettings(animationIntensity = AnimationIntensity.OFF),
        )
    }

    @Test
    fun components_day_full() {
        captureShowcase(
            name = "designsystem_components_day",
            isNight = false,
            policy = PerformancePolicy.Full,
            settings = ThemeSettings(animationIntensity = AnimationIntensity.OFF),
        )
    }

    @Test
    fun components_night_lite_roundedIcons() {
        captureShowcase(
            name = "designsystem_components_night_lite",
            isNight = true,
            policy = PerformancePolicy.Lite,
            settings = ThemeSettings(
                accentArgb = 0xFF2ED573.toInt(),
                iconPack = IconPack.ROUNDED,
                animationIntensity = AnimationIntensity.OFF,
            ),
        )
    }

    private fun captureShowcase(
        name: String,
        isNight: Boolean,
        policy: PerformancePolicy,
        settings: ThemeSettings,
    ) {
        composeRule.setContent {
            DriveTheme(
                themeSettings = settings,
                isNight = isNight,
                performancePolicy = policy,
            ) {
                DesignSystemShowcase()
            }
        }
        composeRule.onRoot().captureRoboImage("src/test/snapshots/images/$name.png")
    }
}

@Composable
private fun DesignSystemShowcase() {
    Box(
        Modifier
            .fillMaxSize()
            .background(MapPalette.Background)
            .padding(24.dp),
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(clock = "14:28", temperature = "21°C")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SearchTrigger(onClick = {})
                    QuickChip(DriveGlyph.HOME, "Home", "12 min", onClick = {})
                    QuickChip(DriveGlyph.WORK, "Work", "19 min", onClick = {})
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassPanel(Modifier.width(340.dp)) {
                    Column(
                        Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SpeedReadout(speed = "68", unit = "km/h")
                            SpeedLimitSign(limit = 70)
                        }
                        GearSelector(active = Gear.D)
                        HairlineDivider()
                        NextTurnCard(
                            maneuver = ManeuverType.RIGHT,
                            distance = "350",
                            distanceUnit = "m",
                            street = "Barbaros Bulvarı",
                        )
                        HairlineDivider()
                        EtaBlock(minutes = "14", distance = "8.4", arrival = "14:42")
                        ThermalFooter(text = "Adaptive performance · 36°C")
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    VehicleChevron(headingDeg = 35f, size = 40.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DriveButton("Primary", onClick = {}, glyph = DriveGlyph.NAVIGATION, style = DriveButtonStyle.PRIMARY)
                        DriveButton("Secondary", onClick = {}, glyph = DriveGlyph.SETTINGS, style = DriveButtonStyle.SECONDARY)
                    }
                    MiniPlayer(
                        title = "Midnight City",
                        artist = "M83",
                        artwork = null,
                        isPlaying = true,
                        onPlayPause = {},
                        onOpen = {},
                        onNext = {},
                        modifier = Modifier.width(360.dp),
                    )
                }
            }

            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Dock(
                    selected = DockDestination.NAVIGATION,
                    onSelect = {},
                )
            }
        }
    }
}
