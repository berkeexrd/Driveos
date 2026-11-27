package com.driveos.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.driveos.feature.dashboard.DashboardRoute
import dagger.hilt.android.AndroidEntryPoint

/**
 * Single activity for Mode A (phone) and Mode C (head unit). Handles all configuration changes itself
 * (see manifest `configChanges`) so resize/rotation never recreates the Activity; Compose re-layouts.
 */
// Initial activity stub.
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            DashboardRoute(modifier = Modifier.fillMaxSize())
        }
    }
}
