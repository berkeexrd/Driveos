package com.driveos.feature.carapp

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Mode D status & settings screen (`ListTemplate`) surfacing adaptive performance tier, thermal
 * reading, ambient temperature/theme, and live speed/location availability.
 */
class SettingsCarScreen(
    carContext: CarContext,
    private val deps: CarAppDependencies,
) : Screen(carContext) {

    private var collectorJob: Job? = null

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    collectorJob?.cancel()
                    collectorJob = lifecycleScope.launch {
                        combine(
                            deps.performanceMonitor.policy,
                            deps.performanceMonitor.thermal,
                            deps.ambientRepository.state,
                            deps.vehicleRepository.vehicleState,
                        ) { _, _, _, _ -> Unit }
                            .collect { runCatching { invalidate() } }
                    }
                }

                override fun onStop(owner: LifecycleOwner) {
                    collectorJob?.cancel()
                    collectorJob = null
                }
            },
        )
    }

    override fun onGetTemplate(): Template {
        val policy = deps.performanceMonitor.policy.value
        val thermal = deps.performanceMonitor.thermal.value
        val ambient = deps.ambientRepository.state.value
        val vehicle = deps.vehicleRepository.vehicleState.value

        val tempText = thermal.deviceTempC ?: thermal.batteryTempC
        val thermalSummary = buildString {
            append(policy.tier.name)
            append(" · ")
            append("${policy.mapMaxFps} fps cap")
            if (tempText != null) {
                append(String.format(Locale.ROOT, " · %.0f°C", tempText))
            }
            if (thermal.isPowerSave) append(" · Battery saver")
        }

        val ambientSummary = buildString {
            append(if (ambient.isNight) "Night" else "Day")
            ambient.outsideTempC?.let {
                append(String.format(Locale.ROOT, " · %.0f°C outside", it))
            }
        }

        val speedSummary = vehicle.speedKph?.let {
            "${it.roundToInt()} km/h (${vehicle.speedSource.name})"
        } ?: "No speed fix yet (${deps.vehicleRepository.locationAvailability.value.name})"

        val list = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle("Adaptive Performance")
                    .addText(thermalSummary)
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Ambient & Theme")
                    .addText(ambientSummary)
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Vehicle Speed Source")
                    .addText(speedSummary)
                    .build(),
            )
            .build()

        return ListTemplate.Builder()
            .setTitle("DriveOS Status")
            .setHeaderAction(Action.BACK)
            .setSingleList(list)
            .build()
    }
}
