package com.driveos.feature.carapp

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination as CarDestination
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.driveos.core.model.NavigationState
import com.driveos.core.model.SpeedUnit
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Primary Mode D screen using `NavigationTemplate` + `RoutingInfo` + `TravelEstimate` + `NavigationManager`
 * while [CarMapSurfaceRenderer] draws the dark map canvas on the host surface.
 */
class NavigationCarScreen(
    carContext: CarContext,
    private val deps: CarAppDependencies,
    private val mapRenderer: CarMapSurfaceRenderer,
) : Screen(carContext) {

    private val navigationManager: NavigationManager =
        carContext.getCarService(NavigationManager::class.java)

    private var navStartedOnHost = false
    private var collectorJob: Job? = null

    init {
        navigationManager.setNavigationManagerCallback(
            object : NavigationManagerCallback {
                override fun onStopNavigation() {
                    lifecycleScope.launch { deps.navigationRepository.stop() }
                }

                override fun onAutoDriveEnabled() = Unit
            },
        )
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    collectorJob?.cancel()
                    collectorJob = lifecycleScope.launch {
                        combine(
                            deps.navigationRepository.state,
                            deps.vehicleRepository.vehicleState,
                        ) { nav, vehicle -> nav to vehicle }
                            .collect { (nav, _) ->
                                syncNavigationManager(nav)
                                runCatching { invalidate() }
                            }
                    }
                }

                override fun onStop(owner: LifecycleOwner) {
                    collectorJob?.cancel()
                    collectorJob = null
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    if (navStartedOnHost) {
                        runCatching { navigationManager.navigationEnded() }
                        navStartedOnHost = false
                    }
                    runCatching { navigationManager.clearNavigationManagerCallback() }
                }
            },
        )
    }

    override fun onGetTemplate(): Template {
        val nav = deps.navigationRepository.state.value
        val vehicle = deps.vehicleRepository.vehicleState.value

        val actionStripBuilder = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle("Places")
                    .setOnClickListener {
                        screenManager.push(PlacesCarScreen(carContext, deps))
                    }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setTitle("Status")
                    .setOnClickListener {
                        screenManager.push(SettingsCarScreen(carContext, deps))
                    }
                    .build(),
            )

        if (nav is NavigationState.Active || nav is NavigationState.Routing) {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setTitle("End")
                    .setOnClickListener {
                        lifecycleScope.launch { deps.navigationRepository.stop() }
                    }
                    .build(),
            )
        }

        // Car App Library requires map action strip buttons to be icon-only (zero custom titles).
        val mapActionStripBuilder = ActionStrip.Builder()
            .addAction(Action.PAN)
        runCatching {
            mapActionStripBuilder
                .addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_zoom_in)).build())
                        .setOnClickListener { mapRenderer.zoomIn() }
                        .build(),
                )
                .addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_zoom_out)).build())
                        .setOnClickListener { mapRenderer.zoomOut() }
                        .build(),
                )
                .addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_recenter)).build())
                        .setOnClickListener { mapRenderer.recenter() }
                        .build(),
                )
        }
        val mapActionStrip = mapActionStripBuilder.build()

        val builder = NavigationTemplate.Builder()
            .setActionStrip(actionStripBuilder.build())
            .setMapActionStrip(mapActionStrip)
            .setBackgroundColor(CarColor.PRIMARY)

        when (nav) {
            is NavigationState.Routing -> {
                builder.setNavigationInfo(
                    RoutingInfo.Builder()
                        .setLoading(true)
                        .build(),
                )
            }
            is NavigationState.Active -> {
                val maneuver = nav.nextManeuver
                if (maneuver != null) {
                    val step = Step.Builder(ManeuverMapper.formatCue(maneuver))
                        .setManeuver(ManeuverMapper.toCarManeuver(maneuver))
                        .apply {
                            maneuver.streetName?.takeIf { it.isNotBlank() }?.let { setRoad(it) }
                        }
                        .build()
                    val stepDist = ManeuverMapper.toCarDistance(
                        nav.distanceToNextManeuverMeters ?: maneuver.distanceMeters,
                        SpeedUnit.KPH,
                    )
                    builder.setNavigationInfo(
                        RoutingInfo.Builder()
                            .setCurrentStep(step, stepDist)
                            .build(),
                    )
                }
                val arrival = DateTimeWithZone.create(nav.arrivalEpochMs, TimeZone.getDefault())
                val estimate = TravelEstimate.Builder(
                    ManeuverMapper.toCarDistance(nav.remainingMeters, SpeedUnit.KPH),
                    arrival,
                )
                    .setRemainingTimeSeconds(nav.etaSeconds.coerceAtLeast(0L))
                    .build()
                builder.setDestinationTravelEstimate(estimate)
            }
            is NavigationState.Arrived -> {
                val arrivedStep = Step.Builder("Arrived at ${nav.destination.label}")
                    .setManeuver(
                        androidx.car.app.navigation.model.Maneuver.Builder(
                            androidx.car.app.navigation.model.Maneuver.TYPE_DESTINATION,
                        ).build(),
                    )
                    .build()
                builder.setNavigationInfo(
                    RoutingInfo.Builder()
                        .setCurrentStep(arrivedStep, ManeuverMapper.toCarDistance(0.0, SpeedUnit.KPH))
                        .build(),
                )
            }
            is NavigationState.Error,
            NavigationState.Idle,
            -> {
                val speedText = vehicle.speedKph?.let { "${it.roundToInt()} km/h" } ?: "DriveOS Ready"
                val idleStep = Step.Builder(speedText)
                    .setManeuver(
                        androidx.car.app.navigation.model.Maneuver.Builder(
                            androidx.car.app.navigation.model.Maneuver.TYPE_STRAIGHT,
                        ).build(),
                    )
                    .build()
                builder.setNavigationInfo(
                    RoutingInfo.Builder()
                        .setCurrentStep(idleStep, ManeuverMapper.toCarDistance(0.0, SpeedUnit.KPH))
                        .build(),
                )
            }
        }
        return builder.build()
    }

    private fun syncNavigationManager(nav: NavigationState) {
        when (nav) {
            is NavigationState.Active -> {
                if (!navStartedOnHost) {
                    runCatching { navigationManager.navigationStarted() }
                    navStartedOnHost = true
                }
                val destBuilder = CarDestination.Builder()
                    .setName(nav.destination.label)
                nav.destination.address?.let { destBuilder.setAddress(it) }
                val arrival = DateTimeWithZone.create(nav.arrivalEpochMs, TimeZone.getDefault())
                val destEstimate = TravelEstimate.Builder(
                    ManeuverMapper.toCarDistance(nav.remainingMeters, SpeedUnit.KPH),
                    arrival,
                )
                    .setRemainingTimeSeconds(nav.etaSeconds.coerceAtLeast(0L))
                    .build()
                val tripBuilder = Trip.Builder()
                    .addDestination(destBuilder.build(), destEstimate)
                nav.nextManeuver?.let { m ->
                    val step = Step.Builder(ManeuverMapper.formatCue(m))
                        .setManeuver(ManeuverMapper.toCarManeuver(m))
                        .build()
                    val stepEst = TravelEstimate.Builder(
                        ManeuverMapper.toCarDistance(nav.distanceToNextManeuverMeters ?: m.distanceMeters, SpeedUnit.KPH),
                        arrival,
                    ).setRemainingTimeSeconds(nav.etaSeconds.coerceAtLeast(0L)).build()
                    tripBuilder.addStep(step, stepEst)
                }
                runCatching { navigationManager.updateTrip(tripBuilder.build()) }
            }
            else -> {
                if (navStartedOnHost) {
                    runCatching { navigationManager.navigationEnded() }
                    navStartedOnHost = false
                }
            }
        }
    }
}
