package com.driveos.feature.carapp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.car.app.AppManager
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope

/**
 * Mode D `Session` managing the DriveOS map [CarMapSurfaceRenderer] (`AppManager.setSurfaceCallback`)
 * and selecting [PermissionCarScreen] vs [NavigationCarScreen] based on location permission status.
 */
class DriveOsCarSession(
    private val depsProvider: () -> CarAppDependencies,
    private val hasLocationPermission: (() -> Boolean)? = null,
) : Session() {

    private lateinit var deps: CarAppDependencies
    internal lateinit var mapRenderer: CarMapSurfaceRenderer
        private set

    override fun onCreateScreen(intent: Intent): Screen {
        deps = depsProvider()
        mapRenderer = CarMapSurfaceRenderer(deps = deps, scope = lifecycleScope)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(mapRenderer)

        val locationGranted = hasLocationPermission?.invoke() ?: checkLocationPermission()
        return if (locationGranted) {
            NavigationCarScreen(carContext, deps, mapRenderer)
        } else {
            PermissionCarScreen(carContext, deps, mapRenderer)
        }
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        if (::mapRenderer.isInitialized) {
            mapRenderer.onConfigurationChanged()
        }
    }

    private fun checkLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED
    }
}
