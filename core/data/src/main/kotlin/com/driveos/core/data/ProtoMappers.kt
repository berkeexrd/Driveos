package com.driveos.core.data

import com.driveos.core.data.proto.AppSettingsProto
import com.driveos.core.data.proto.SpeedAlertSettingsProto
import com.driveos.core.data.proto.ThemeSettingsProto
import com.driveos.core.data.proto.UnitSettingsProto
import com.driveos.core.data.proto.WidgetArrangementProto
import com.driveos.core.model.AnimationIntensity
import com.driveos.core.model.AppSettings
import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.DayNightMode
import com.driveos.core.model.DockDestination
import com.driveos.core.model.DriverProfile
import com.driveos.core.model.IconPack
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.LiteModeOverride
import com.driveos.core.model.NavApp
import com.driveos.core.model.SpeedAlertSettings
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureUnit
import com.driveos.core.model.ThemeSettings
import com.driveos.core.model.UnitSettings
import com.driveos.core.model.WidgetArrangement

internal inline fun <reified E : Enum<E>> enumByNameOrDefault(name: String?, default: E): E =
    if (name.isNullOrBlank()) default else runCatching { enumValueOf<E>(name) }.getOrDefault(default)

internal fun AppSettingsProto.toDomainAppSettings(): AppSettings = AppSettings(
    activeProfileId = activeProfileId.ifBlank { DriverProfile.DEFAULT_ID },
    onboardingCompleted = onboardingCompleted,
    telemetryEnabled = telemetryEnabled,
    lastDockDestination = enumByNameOrDefault(lastDockDestination, DockDestination.NAVIGATION),
    lockSearchWhileDriving = lockSearchWhileDriving,
)

internal fun AppSettingsProto.Builder.applyAppSettings(settings: AppSettings): AppSettingsProto.Builder = apply {
    activeProfileId = settings.activeProfileId.ifBlank { DriverProfile.DEFAULT_ID }
    onboardingCompleted = settings.onboardingCompleted
    telemetryEnabled = settings.telemetryEnabled
    lastDockDestination = settings.lastDockDestination.name
    lockSearchWhileDriving = settings.lockSearchWhileDriving
}

internal fun ThemeSettings.toProto(): ThemeSettingsProto {
    val norm = normalized()
    return ThemeSettingsProto.newBuilder()
        .setAccentArgb(norm.accentArgb)
        .setFontScale(norm.fontScale)
        .setIconPack(norm.iconPack.name)
        .setCornerRadiusScale(norm.cornerRadiusScale)
        .setAnimationIntensity(norm.animationIntensity.name)
        .setGlassBlurEnabled(norm.glassBlurEnabled)
        .setDayNightMode(norm.dayNightMode.name)
        .setLiteModeOverride(norm.liteModeOverride.name)
        .build()
}

internal fun ThemeSettingsProto.toDomain(): ThemeSettings = ThemeSettings(
    accentArgb = if (accentArgb == 0) ThemeSettings.DEFAULT_ACCENT_ARGB else accentArgb,
    fontScale = if (fontScale == 0f) 1f else fontScale,
    iconPack = enumByNameOrDefault(iconPack, IconPack.LINE),
    cornerRadiusScale = if (cornerRadiusScale == 0f) 1f else cornerRadiusScale,
    animationIntensity = enumByNameOrDefault(animationIntensity, AnimationIntensity.STANDARD),
    glassBlurEnabled = glassBlurEnabled,
    dayNightMode = enumByNameOrDefault(dayNightMode, DayNightMode.AUTO),
    liteModeOverride = enumByNameOrDefault(liteModeOverride, LiteModeOverride.AUTO),
).normalized()

internal fun SpeedAlertSettings.toProto(): SpeedAlertSettingsProto = SpeedAlertSettingsProto.newBuilder()
    .setEnabled(enabled)
    .setToleranceKph(toleranceKph)
    .setAudioEnabled(audioEnabled)
    .build()

internal fun SpeedAlertSettingsProto.toDomain(): SpeedAlertSettings = SpeedAlertSettings(
    enabled = enabled,
    toleranceKph = toleranceKph,
    audioEnabled = audioEnabled,
)

internal fun UnitSettings.toProto(): UnitSettingsProto = UnitSettingsProto.newBuilder()
    .setSpeedUnit(speed.name)
    .setTemperatureUnit(temperature.name)
    .setUse24HourClock(use24HourClock)
    .build()

internal fun UnitSettingsProto.toDomain(): UnitSettings = UnitSettings(
    speed = enumByNameOrDefault(speedUnit, SpeedUnit.KPH),
    temperature = enumByNameOrDefault(temperatureUnit, TemperatureUnit.CELSIUS),
    use24HourClock = use24HourClock,
)

internal fun WidgetArrangement.toProto(): WidgetArrangementProto {
    val norm = normalized()
    return WidgetArrangementProto.newBuilder()
        .setLayoutMode(norm.mode.name)
        .addAllOrderedVisibleWidgets(norm.orderedVisibleWidgets.map { it.name })
        .addAllHiddenWidgets(norm.hidden.map { it.name })
        .build()
}

internal fun WidgetArrangementProto.toDomain(): WidgetArrangement? {
    val mode = runCatching { LayoutMode.valueOf(layoutMode) }.getOrNull() ?: return null
    val visible = orderedVisibleWidgetsList.mapNotNull { runCatching { DashboardWidget.valueOf(it) }.getOrNull() }
    val hidden = hiddenWidgetsList.mapNotNull { runCatching { DashboardWidget.valueOf(it) }.getOrNull() }.toSet()
    return WidgetArrangement(mode, visible, hidden).normalized()
}

internal fun AppSettingsProto.Builder.applyActiveProfileCache(profile: DriverProfile): AppSettingsProto.Builder = apply {
    val norm = profile.normalized()
    activeProfileId = norm.id
    theme = norm.theme.toProto()
    speedAlert = norm.speedAlert.toProto()
    units = norm.units.toProto()
    preferredNavApp = norm.preferredNavApp.name
    clearArrangements()
    LayoutMode.entries.forEach { mode ->
        addArrangements(norm.arrangementFor(mode).toProto())
    }
    hasActiveCache = true
}

internal fun AppSettingsProto.cachedArrangements(): Map<LayoutMode, WidgetArrangement> {
    val decoded = arrangementsList.mapNotNull { it.toDomain() }.associateBy { it.mode }
    return LayoutMode.entries.associateWith { mode -> decoded[mode] ?: WidgetArrangement.default(mode) }
}

internal fun AppSettingsProto.cachedPreferredNavApp(): NavApp =
    enumByNameOrDefault(preferredNavApp, NavApp.BUILT_IN)
