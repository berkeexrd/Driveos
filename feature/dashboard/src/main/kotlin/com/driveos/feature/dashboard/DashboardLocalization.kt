package com.driveos.feature.dashboard

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.driveos.core.model.AnimationIntensity
import com.driveos.core.model.DashboardWidget
import com.driveos.core.model.DayNightMode
import com.driveos.core.model.Gear
import com.driveos.core.model.IconPack
import com.driveos.core.model.LayoutMode
import com.driveos.core.model.LiteModeOverride
import com.driveos.core.model.NavApp
import com.driveos.core.model.ObdTransport
import com.driveos.core.model.PerformanceTier
import com.driveos.core.model.PolicyReason
import com.driveos.core.model.SpeedLimitSource
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.TemperatureUnit
import com.driveos.core.model.ThermalLevel

@Composable
internal fun UiText.asString(): String = when (this) {
    is UiText.Dynamic -> text
    is UiText.Resource -> {
        val resolvedArgs = args.map { arg ->
            when (arg) {
                is UiText -> arg.asString()
                is NavApp -> arg.localizedLabel()
                is com.driveos.core.map.settings.VoiceGuidanceMode -> arg.localizedLabel()
                else -> arg
            }
        }
        if (resolvedArgs.isEmpty()) {
            stringResource(resId)
        } else {
            stringResource(resId, *resolvedArgs.toTypedArray())
        }
    }
}

@Composable
internal fun DashboardUiState.localizedThermalFooterText(): String {
    val tierLabel = when (performancePolicy.tier) {
        PerformanceTier.FULL -> stringResource(R.string.thermal_tier_full)
        PerformanceTier.BALANCED -> stringResource(R.string.thermal_tier_balanced)
        PerformanceTier.LITE -> stringResource(R.string.thermal_tier_lite)
    }
    val tempC = thermal.deviceTempC ?: thermal.batteryTempC
    return if (tempC != null) {
        stringResource(
            R.string.thermal_footer_with_temp,
            tierLabel,
            DashboardFormatters.formatTemperature(tempC, units.temperature),
        )
    } else {
        tierLabel
    }
}

@Composable
internal fun DayNightMode.localizedLabel(): String = when (this) {
    DayNightMode.AUTO -> stringResource(R.string.enum_day_night_auto)
    DayNightMode.DAY -> stringResource(R.string.enum_day_night_day)
    DayNightMode.NIGHT -> stringResource(R.string.enum_day_night_night)
}

@Composable
internal fun IconPack.localizedLabel(): String = when (this) {
    IconPack.LINE -> stringResource(R.string.enum_icon_pack_line)
    IconPack.ROUNDED -> stringResource(R.string.enum_icon_pack_rounded)
    IconPack.BOLD -> stringResource(R.string.enum_icon_pack_bold)
}

@Composable
internal fun AnimationIntensity.localizedLabel(): String = when (this) {
    AnimationIntensity.OFF -> stringResource(R.string.enum_anim_off)
    AnimationIntensity.REDUCED -> stringResource(R.string.enum_anim_reduced)
    AnimationIntensity.STANDARD -> stringResource(R.string.enum_anim_standard)
    AnimationIntensity.EXPRESSIVE -> stringResource(R.string.enum_anim_expressive)
}

@Composable
internal fun LiteModeOverride.localizedLabel(): String = when (this) {
    LiteModeOverride.AUTO -> stringResource(R.string.enum_lite_auto)
    LiteModeOverride.ON -> stringResource(R.string.enum_lite_on)
    LiteModeOverride.OFF -> stringResource(R.string.enum_lite_off)
}

@Composable
internal fun SpeedUnit.localizedLabel(): String = when (this) {
    SpeedUnit.KPH -> "km/h"
    SpeedUnit.MPH -> "mph"
}

@Composable
internal fun TemperatureUnit.localizedLabel(): String = when (this) {
    TemperatureUnit.CELSIUS -> "°C"
    TemperatureUnit.FAHRENHEIT -> "°F"
}

@Composable
internal fun NavApp.localizedLabel(): String = when (this) {
    NavApp.BUILT_IN -> stringResource(R.string.enum_nav_built_in)
    NavApp.GOOGLE_MAPS -> stringResource(R.string.enum_nav_google_maps)
    NavApp.WAZE -> stringResource(R.string.enum_nav_waze)
    NavApp.YANDEX_NAVI -> stringResource(R.string.enum_nav_yandex)
    NavApp.OSMAND -> stringResource(R.string.enum_nav_osmand)
}

@Composable
internal fun com.driveos.core.map.settings.MapStylePreset.localizedLabel(): String = when (this) {
    com.driveos.core.map.settings.MapStylePreset.AUTO -> stringResource(R.string.map_style_auto)
    com.driveos.core.map.settings.MapStylePreset.BRIGHT -> stringResource(R.string.map_style_bright)
    com.driveos.core.map.settings.MapStylePreset.DARK -> stringResource(R.string.map_style_dark)
    com.driveos.core.map.settings.MapStylePreset.SATELLITE -> stringResource(R.string.map_style_satellite)
}

@Composable
internal fun com.driveos.core.map.settings.VoiceGuidanceMode.localizedLabel(): String = when (this) {
    com.driveos.core.map.settings.VoiceGuidanceMode.AI_NEURAL -> stringResource(R.string.voice_mode_ai_neural)
    com.driveos.core.map.settings.VoiceGuidanceMode.NATURAL_TTS -> stringResource(R.string.voice_mode_natural_tts)
    com.driveos.core.map.settings.VoiceGuidanceMode.CHIMES_ONLY -> stringResource(R.string.voice_mode_chimes_only)
    com.driveos.core.map.settings.VoiceGuidanceMode.MUTED -> stringResource(R.string.voice_mode_muted)
}

@Composable
internal fun com.driveos.core.map.settings.NavVoiceProfile.localizedLabel(): String = when (this) {
    com.driveos.core.map.settings.NavVoiceProfile.NISA -> stringResource(R.string.voice_profile_nisa)
    com.driveos.core.map.settings.NavVoiceProfile.DEFNE -> stringResource(R.string.voice_profile_defne)
    com.driveos.core.map.settings.NavVoiceProfile.MERT -> stringResource(R.string.voice_profile_mert)
}

@Composable
internal fun com.driveos.core.map.settings.CameraViewPreset.localizedLabel(): String = when (this) {
    com.driveos.core.map.settings.CameraViewPreset.CLOSE_3D -> stringResource(R.string.camera_preset_close)
    com.driveos.core.map.settings.CameraViewPreset.BALANCED_3D -> stringResource(R.string.camera_preset_balanced)
    com.driveos.core.map.settings.CameraViewPreset.WIDE -> stringResource(R.string.camera_preset_wide)
}

@Composable
internal fun com.driveos.core.map.settings.MapDetailLevel.localizedLabel(): String = when (this) {
    com.driveos.core.map.settings.MapDetailLevel.MINIMAL -> stringResource(R.string.map_detail_minimal)
    com.driveos.core.map.settings.MapDetailLevel.STANDARD -> stringResource(R.string.map_detail_standard)
    com.driveos.core.map.settings.MapDetailLevel.DETAILED -> stringResource(R.string.map_detail_detailed)
}

@Composable
internal fun com.driveos.core.map.settings.VoiceDetailLevel.localizedLabel(): String = when (this) {
    com.driveos.core.map.settings.VoiceDetailLevel.MINIMAL -> stringResource(R.string.voice_detail_minimal)
    com.driveos.core.map.settings.VoiceDetailLevel.STANDARD -> stringResource(R.string.voice_detail_standard)
    com.driveos.core.map.settings.VoiceDetailLevel.DETAILED -> stringResource(R.string.voice_detail_detailed)
}

@Composable
internal fun LayoutMode.localizedLabel(): String = when (this) {
    LayoutMode.COMPACT_LANDSCAPE -> stringResource(R.string.enum_layout_compact)
    LayoutMode.STANDARD_LANDSCAPE -> stringResource(R.string.enum_layout_standard)
    LayoutMode.ULTRA_WIDE -> stringResource(R.string.enum_layout_ultra_wide)
    LayoutMode.PORTRAIT -> stringResource(R.string.enum_layout_portrait)
    LayoutMode.SQUARE_FALLBACK -> stringResource(R.string.enum_layout_square)
}

@Composable
internal fun DashboardWidget.localizedLabel(): String = when (this) {
    DashboardWidget.INFO_PANEL -> stringResource(R.string.widget_info_panel)
    DashboardWidget.STATUS_PILL -> stringResource(R.string.widget_status_pill)
    DashboardWidget.SEARCH_BAR -> stringResource(R.string.widget_search_bar)
    DashboardWidget.QUICK_DESTINATIONS -> stringResource(R.string.widget_quick_destinations)
    DashboardWidget.MEDIA_PLAYER -> stringResource(R.string.widget_media_player)
    DashboardWidget.DOCK -> stringResource(R.string.widget_dock)
    DashboardWidget.QUICK_CALLS -> stringResource(R.string.widget_quick_calls)
    DashboardWidget.MESSAGES -> stringResource(R.string.widget_messages)
    DashboardWidget.VEHICLE_GAUGES -> stringResource(R.string.widget_vehicle_gauges)
    DashboardWidget.SPEED_ALERT -> stringResource(R.string.widget_speed_alert)
}

@Composable
internal fun DashboardWidget.localizedShortLabel(): String = when (this) {
    DashboardWidget.MEDIA_PLAYER -> stringResource(R.string.widget_short_media)
    DashboardWidget.QUICK_CALLS -> stringResource(R.string.widget_short_calls)
    DashboardWidget.MESSAGES -> stringResource(R.string.widget_short_msgs)
    DashboardWidget.VEHICLE_GAUGES -> stringResource(R.string.widget_short_obd)
    else -> localizedLabel()
}

@Composable
internal fun SpeedSource.localizedLabel(): String = when (this) {
    SpeedSource.GPS -> stringResource(R.string.enum_speed_source_gps)
    SpeedSource.OBD -> stringResource(R.string.enum_speed_source_obd)
    SpeedSource.NONE -> stringResource(R.string.common_none)
}

@Composable
internal fun SpeedLimitSource.localizedLabel(): String = when (this) {
    SpeedLimitSource.OSM -> stringResource(R.string.enum_speed_limit_osm)
    SpeedLimitSource.VEHICLE -> stringResource(R.string.enum_speed_limit_vehicle)
    SpeedLimitSource.ROUTE -> stringResource(R.string.enum_speed_limit_route)
    SpeedLimitSource.NONE -> stringResource(R.string.common_none)
}

@Composable
internal fun PerformanceTier.localizedLabel(): String = when (this) {
    PerformanceTier.FULL -> stringResource(R.string.enum_perf_tier_full)
    PerformanceTier.BALANCED -> stringResource(R.string.enum_perf_tier_balanced)
    PerformanceTier.LITE -> stringResource(R.string.enum_perf_tier_lite)
}

@Composable
internal fun PolicyReason.localizedLabel(): String = when (this) {
    PolicyReason.DEFAULT -> stringResource(R.string.enum_policy_default)
    PolicyReason.LOW_RAM_DEVICE -> stringResource(R.string.enum_policy_low_ram)
    PolicyReason.LOW_GPU_TIER -> stringResource(R.string.enum_policy_low_gpu)
    PolicyReason.THERMAL -> stringResource(R.string.enum_policy_thermal)
    PolicyReason.POWER_SAVE -> stringResource(R.string.enum_policy_power_save)
    PolicyReason.USER_OVERRIDE -> stringResource(R.string.enum_policy_override)
}

@Composable
internal fun ThermalLevel.localizedLabel(): String = when (this) {
    ThermalLevel.NONE -> stringResource(R.string.enum_thermal_none)
    ThermalLevel.LIGHT -> stringResource(R.string.enum_thermal_light)
    ThermalLevel.MODERATE -> stringResource(R.string.enum_thermal_moderate)
    ThermalLevel.SEVERE -> stringResource(R.string.enum_thermal_severe)
    ThermalLevel.CRITICAL -> stringResource(R.string.enum_thermal_critical)
    ThermalLevel.EMERGENCY -> stringResource(R.string.enum_thermal_emergency)
    ThermalLevel.SHUTDOWN -> stringResource(R.string.enum_thermal_shutdown)
}

@Composable
internal fun ObdTransport.localizedLabel(): String = when (this) {
    ObdTransport.BLUETOOTH_CLASSIC -> stringResource(R.string.enum_obd_bt_classic)
    ObdTransport.BLUETOOTH_LE -> stringResource(R.string.enum_obd_bt_le)
    ObdTransport.WIFI -> stringResource(R.string.enum_obd_wifi)
}

@Composable
internal fun Gear.localizedLabel(): String = when (this) {
    Gear.UNKNOWN -> stringResource(R.string.common_unknown)
    else -> name
}
