package com.driveos.feature.carapp

import android.Manifest
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template

/**
 * Mode D permission rationale screen (`MessageTemplate`) displayed when location access has not
 * yet been granted, allowing the driver to grant location permissions cleanly on the car display.
 */
class PermissionCarScreen(
    carContext: CarContext,
    private val deps: CarAppDependencies,
    private val mapRenderer: CarMapSurfaceRenderer,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val grantAction = Action.Builder()
            .setTitle("Grant Location")
            .setBackgroundColor(CarColor.BLUE)
            .setOnClickListener {
                carContext.requestPermissions(REQUIRED_PERMISSIONS) { granted, _ ->
                    if (granted.any { it in REQUIRED_PERMISSIONS }) {
                        deps.vehicleRepository.onPermissionsChanged()
                        screenManager.push(NavigationCarScreen(carContext, deps, mapRenderer))
                        screenManager.remove(this)
                    } else {
                        invalidate()
                    }
                }
            }
            .build()

        val continueWithoutGps = Action.Builder()
            .setTitle("Continue")
            .setOnClickListener {
                screenManager.push(NavigationCarScreen(carContext, deps, mapRenderer))
                screenManager.remove(this)
            }
            .build()

        return MessageTemplate.Builder(
            "DriveOS uses on-device location to display live speed, vehicle position, and turn-by-turn navigation. No location data leaves your device except map/routing requests.",
        )
            .setTitle("Location Access")
            .setHeaderAction(Action.APP_ICON)
            .addAction(grantAction)
            .addAction(continueWithoutGps)
            .build()
    }

    companion object {
        val REQUIRED_PERMISSIONS: List<String> = listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
    }
}
