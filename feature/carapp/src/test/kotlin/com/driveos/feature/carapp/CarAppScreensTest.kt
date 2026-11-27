package com.driveos.feature.carapp

import android.content.ContextWrapper
import android.content.Intent
import androidx.car.app.AppManager
import androidx.car.app.ScreenManager
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.PlaceListNavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import com.driveos.core.model.Destination
import com.driveos.core.model.DestinationKind
import com.driveos.core.model.Gear
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.NavigationState
import com.driveos.core.model.Route
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.VehicleState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Before
import org.junit.Test

class CarAppScreensTest {

    private lateinit var testCarContext: TestCarContext

    @Before
    fun setUp() {
        androidx.arch.core.executor.ArchTaskExecutor.getInstance().setDelegate(
            object : androidx.arch.core.executor.TaskExecutor() {
                override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
                override fun postToMainThread(runnable: Runnable) = runnable.run()
                override fun isMainThread(): Boolean = true
            },
        )
        Dispatchers.setMain(Dispatchers.Unconfined)
        testCarContext = TestCarContext.createCarContext(ContextWrapper(null))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        androidx.arch.core.executor.ArchTaskExecutor.getInstance().setDelegate(null)
    }

    @Test
    fun navigationCarScreenRendersIdleRoutingActiveAndArrivedTemplates() {
        val navRepo = FakeNavigationRepository()
        val vehicleRepo = FakeVehicleRepository(
            VehicleState(
                speedKph = 72.4f,
                speedSource = SpeedSource.GPS,
                gear = Gear.D,
                gearInferred = true,
                headingDeg = 90f,
                location = GeoPoint(41.01, 28.97),
                accuracyM = 4f,
                timestampMs = 1_000L,
            ),
        )
        val deps = createFakeDeps(nav = navRepo, vehicle = vehicleRepo)
        val renderer = CarMapSurfaceRenderer(deps, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        val screen = NavigationCarScreen(testCarContext, deps, renderer)
        val controller = ScreenController(screen)
        controller.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)

        // Idle shows speed readout
        val idleTemplate = screen.onGetTemplate() as NavigationTemplate
        val idleInfo = idleTemplate.navigationInfo as RoutingInfo
        assertThat(idleInfo.currentStep?.cue?.toString()).contains("72 km/h")

        // Routing shows loading
        val dest = Destination("home", "Home", GeoPoint(41.05, 29.02), DestinationKind.HOME, "Bagdat Cd")
        navRepo.mutableState.value = NavigationState.Routing(dest)
        val routingTemplate = screen.onGetTemplate() as NavigationTemplate
        assertThat((routingTemplate.navigationInfo as RoutingInfo).isLoading).isTrue()

        // Active shows current maneuver + destination travel estimate
        val maneuver = Maneuver(ManeuverType.RIGHT, 240.0, "Istiklal Ave")
        val route = Route(
            geometry = listOf(GeoPoint(41.01, 28.97), GeoPoint(41.03, 29.00), GeoPoint(41.05, 29.02)),
            distanceMeters = 4_200.0,
            durationSec = 360.0,
            maneuvers = listOf(maneuver),
        )
        navRepo.mutableState.value = NavigationState.Active(
            destination = dest,
            route = route,
            nextManeuver = maneuver,
            distanceToNextManeuverMeters = 240.0,
            remainingMeters = 4_200.0,
            etaSeconds = 360L,
            arrivalEpochMs = 1_700_000_360_000L,
        )
        val activeTemplate = screen.onGetTemplate() as NavigationTemplate
        val activeInfo = activeTemplate.navigationInfo as RoutingInfo
        assertThat(activeInfo.currentStep?.cue?.toString()).isEqualTo("Istiklal Ave")
        assertThat(activeTemplate.destinationTravelEstimate).isNotNull()
        assertThat(activeTemplate.destinationTravelEstimate?.remainingTimeSeconds).isEqualTo(360L)

        // Arrived
        navRepo.mutableState.value = NavigationState.Arrived(dest)
        val arrivedTemplate = screen.onGetTemplate() as NavigationTemplate
        assertThat((arrivedTemplate.navigationInfo as RoutingInfo).currentStep?.cue?.toString()).contains("Arrived")
    }

    @Test
    fun placesCarScreenOrdersHomeWorkFavoritesAndRespectsConstraintLimit() {
        val home = Destination("h", "Home", GeoPoint(41.01, 29.01), DestinationKind.HOME, "Home St")
        val work = Destination("w", "Work", GeoPoint(41.02, 29.02), DestinationKind.WORK, "Office Plaza")
        val favs = (1..10).map { i ->
            Destination("f$i", "Fav $i", GeoPoint(41.0 + i * 0.01, 29.0), DestinationKind.FAVORITE)
        }
        val destRepo = FakeDestinationRepository(home = home, work = work, favorites = favs)
        val navRepo = FakeNavigationRepository()
        val deps = createFakeDeps(nav = navRepo, destinations = destRepo)

        val screen = PlacesCarScreen(testCarContext, deps)
        // Before start -> loading PlaceListNavigationTemplate
        val loadingTemplate = screen.onGetTemplate() as PlaceListNavigationTemplate
        assertThat(loadingTemplate.isLoading).isTrue()

        val controller = ScreenController(screen)
        controller.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)

        val limit = screen.resolvePlaceListLimit()
        val itemList = screen.buildPlacesItemList(limit)
        val rows = itemList.items.filterIsInstance<Row>()
        assertThat(rows.size).isAtMost(limit)
        assertThat(rows.size).isGreaterThan(0)
        assertThat(rows[0].title?.toString()).isEqualTo("Home")
        assertThat(rows[1].title?.toString()).isEqualTo("Work")
        assertThat(rows[0].metadata?.place?.location?.latitude).isWithin(1e-6).of(home.point.lat)

        // Verify clicking Home triggers route start
        rows[0].onClickDelegate?.sendClick(object : androidx.car.app.OnDoneCallback {
            override fun onSuccess(response: androidx.car.app.serialization.Bundleable?) = Unit
            override fun onFailure(response: androidx.car.app.serialization.Bundleable) = Unit
        })
        assertThat(navRepo.startedDestinations).contains(home)

        // Empty destinations list builds a valid PlaceListNavigationTemplate
        val emptyScreen = PlacesCarScreen(testCarContext, createFakeDeps())
        ScreenController(emptyScreen).moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        val emptyTemplate = emptyScreen.onGetTemplate() as PlaceListNavigationTemplate
        assertThat(emptyTemplate.isLoading).isFalse()
        assertThat(emptyTemplate.itemList?.items).isEmpty()
    }

    @Test
    fun settingsCarScreenRendersThermalAmbientAndSpeedRows() {
        val deps = createFakeDeps()
        val screen = SettingsCarScreen(testCarContext, deps)
        val template = screen.onGetTemplate() as ListTemplate
        val rows = template.singleList?.items.orEmpty().filterIsInstance<Row>()
        assertThat(rows).hasSize(3)
        assertThat(rows[0].title?.toString()).isEqualTo("Adaptive Performance")
        assertThat(rows[0].texts.first().toString()).contains("36°C")
        assertThat(rows[1].title?.toString()).isEqualTo("Ambient & Theme")
        assertThat(rows[1].texts.first().toString()).contains("Night")
    }

    @Test
    fun sessionRoutesBasedOnPermissionAndRegistersSurfaceCallback() {
        val deps = createFakeDeps()

        // Permission denied -> PermissionCarScreen
        val deniedSession = DriveOsCarSession(depsProvider = { deps }, hasLocationPermission = { false })
        val deniedCtrl = SessionController(deniedSession, testCarContext, Intent())
        deniedCtrl.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        val deniedTop = testCarContext.getCarService(ScreenManager::class.java).top
        assertThat(deniedTop).isInstanceOf(PermissionCarScreen::class.java)
        assertThat(deniedTop.onGetTemplate()).isInstanceOf(MessageTemplate::class.java)

        // Permission granted -> NavigationCarScreen + SurfaceCallback registered
        val grantedCtx = TestCarContext.createCarContext(ContextWrapper(null))
        val grantedSession = DriveOsCarSession(depsProvider = { deps }, hasLocationPermission = { true })
        val grantedCtrl = SessionController(grantedSession, grantedCtx, Intent())
        grantedCtrl.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        val grantedTop = grantedCtx.getCarService(ScreenManager::class.java).top
        assertThat(grantedTop).isInstanceOf(NavigationCarScreen::class.java)
        assertThat(grantedCtx.getCarService(AppManager::class.java)).isNotNull()

        // Exercise pan/zoom/recenter hooks safely without a live host surface
        grantedSession.mapRenderer.zoomIn()
        grantedSession.mapRenderer.zoomOut()
        grantedSession.mapRenderer.onScroll(10f, -5f)
        grantedSession.mapRenderer.onScale(100f, 100f, 1.5f)
        grantedSession.mapRenderer.recenter()
    }
}
