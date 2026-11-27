package com.driveos.feature.dashboard

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.driveos.core.map.DriveMap
import com.driveos.core.map.DriveMapState
import com.driveos.core.model.ThemeSettings

/**
 * Entry point of the adaptive dashboard (all 5 layout modes).
 */
// Initial dashboard route placeholder.
@Composable
fun DashboardRoute(modifier: Modifier = Modifier) {
    DriveMap(
        state = DriveMapState(
            vehicle = null,
            route = null,
            accentArgb = ThemeSettings.DEFAULT_ACCENT_ARGB,
            isNight = true,
            followVehicle = true,
            maxFps = 60,
            useLiteRenderer = false,
        ),
        modifier = modifier.fillMaxSize(),
    )
}
