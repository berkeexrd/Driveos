package com.driveos.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.driveos.app.cluster.ClusterDisplayManager
import com.driveos.app.nav.NavigationForegroundService
import com.driveos.app.onboarding.PermissionOnboardingSheet
import com.driveos.core.media.MediaAccessIntents
import com.driveos.core.model.CommsRepository
import com.driveos.core.model.DrivingState
import com.driveos.core.model.DrivingStateRepository
import com.driveos.core.model.MediaAccessState
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import com.driveos.core.model.OverspeedMonitor
import com.driveos.core.model.SettingsRepository
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.VehicleInputAction
import com.driveos.core.model.VehicleInputDispatcher
import com.driveos.core.model.VehicleRepository
import com.driveos.core.projection.session.ProjectionControllerImpl
import com.driveos.core.vehicle.input.VehicleKeyEventMapper
import com.driveos.feature.dashboard.DashboardRoute
import com.driveos.feature.dashboard.LocalMediaProjectionRequester
import com.driveos.feature.dashboard.LocalProjectionAutoOpenSignal
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Single activity for Mode A (phone) and Mode C (head unit).
 *
 * - Handles all configuration changes without recreation (`configChanges` in manifest; ADR-003).
 * - Keeps screen awake and runs [NavigationForegroundService] strictly during active guidance.
 * - Routes steering-wheel keys (`dispatchKeyEvent`) and rotary controllers (`onGenericMotionEvent`)
 *   into [VehicleInputDispatcher].
 * - Provides Mode B MediaProjection consent bridging and USB AOA accessory auto-open signal.
 * - Hosts a secondary instrument cluster HUD via [ClusterDisplayManager] when a presentation display is attached.
 * - Presents a non-blocking privacy & runtime-permission rationale sheet on first launch (COMPLIANCE §4/§5).
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var inputDispatcher: VehicleInputDispatcher

    @Inject
    lateinit var navigationRepository: NavigationRepository

    @Inject
    lateinit var vehicleRepository: VehicleRepository

    @Inject
    lateinit var speedLimitRepository: SpeedLimitRepository

    @Inject
    lateinit var overspeedMonitor: OverspeedMonitor

    @Inject
    lateinit var mediaRepository: MediaRepository

    @Inject
    lateinit var commsRepository: CommsRepository

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var drivingStateRepository: DrivingStateRepository

    @Inject
    lateinit var projectionController: ProjectionControllerImpl

    @Inject
    lateinit var floatingDockOverlay: com.driveos.app.overlay.FloatingCockpitOverlayController

    private var clusterDisplayManager: ClusterDisplayManager? = null
    private val projectionAutoOpenSignal = MutableStateFlow(0)

    private var locationGranted by mutableStateOf(false)
    private var notificationsGranted by mutableStateOf(true)
    private var extrasGranted by mutableStateOf(false)
    private var onboardingDismissedThisSession by mutableStateOf(false)
    private var autoPromptedEssentialThisSession = false
    private val requestedOnce = mutableSetOf<String>()

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshPermissions()
    }

    private val mediaProjectionConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            projectionController.provideMediaProjectionConsent(result.resultCode, data)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        refreshPermissions()
        observeNavigationLifecycle()
        handleUsbAccessoryIntent(intent)

        clusterDisplayManager = ClusterDisplayManager(
            context = this,
            vehicleRepository = vehicleRepository,
            speedLimitRepository = speedLimitRepository,
            overspeedMonitor = overspeedMonitor,
            navigationRepository = navigationRepository,
            settingsRepository = settingsRepository,
        )

        setContent {
            val appSettings by settingsRepository.appSettings.collectAsState(initial = null)
            val drivingState by drivingStateRepository.drivingState.collectAsState()
            val mediaAccess by mediaRepository.accessState.collectAsState()

            val loadedSettings = appSettings
            val showOnboarding = loadedSettings != null &&
                !loadedSettings.onboardingCompleted &&
                !onboardingDismissedThisSession &&
                drivingState != DrivingState.MOVING

            // If onboarding was completed in an earlier session/install but essential permissions (GPS / Notifications)
            // are still missing, prompt cleanly on-screen once instead of forcing the user into Android/Xiaomi App Info.
            LaunchedEffect(loadedSettings?.onboardingCompleted, drivingState) {
                if (loadedSettings?.onboardingCompleted == true &&
                    !autoPromptedEssentialThisSession &&
                    drivingState != DrivingState.MOVING
                ) {
                    val missing = missingEssentialPermissions()
                    if (missing.isNotEmpty()) {
                        autoPromptedEssentialThisSession = true
                        requestedOnce.addAll(missing)
                        runtimePermissionLauncher.launch(missing)
                    }
                }
            }

            CompositionLocalProvider(
                LocalMediaProjectionRequester provides ::requestMediaProjectionConsent,
                LocalProjectionAutoOpenSignal provides projectionAutoOpenSignal,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    DashboardRoute(modifier = Modifier.fillMaxSize())

                    if (showOnboarding) {
                        PermissionOnboardingSheet(
                            locationGranted = locationGranted,
                            notificationsGranted = notificationsGranted,
                            extrasGranted = extrasGranted,
                            notificationAccessGranted = mediaAccess == MediaAccessState.GRANTED,
                            onRequestAllRuntime = ::requestAllRuntimePermissions,
                            onRequestLocation = ::requestLocationPermission,
                            onRequestNotifications = ::requestNotificationPermission,
                            onRequestExtras = ::requestExtraHardwarePermissions,
                            onOpenNotificationListener = ::openNotificationListenerSettings,
                            onOpenAppSettings = ::openAppDetailsSettings,
                            onContinue = ::completeOnboarding,
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUsbAccessoryIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        floatingDockOverlay.onAppForeground()
        clusterDisplayManager?.start()
    }

    override fun onStop() {
        clusterDisplayManager?.stop()
        if (!isChangingConfigurations) {
            val inMultiWindow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode
            floatingDockOverlay.onAppBackground(isInMultiWindowMode = inMultiWindow)
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) {
            floatingDockOverlay.hide()
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        floatingDockOverlay.onAppForeground()
        refreshPermissions()
    }

    // Public android.app.Activity.dispatchKeyEvent override; androidx.core.app.ComponentActivity marks it
    // @RestrictTo(LIBRARY_GROUP_PREFIX) (known AndroidX issue b/143903025).
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val mapped = VehicleKeyEventMapper.mapKeyCode(event.keyCode, event.action, event.repeatCount)
        if (mapped != null) {
            val isGlobalHardwareKey = mapped is VehicleInputAction.MediaPlayPause ||
                mapped is VehicleInputAction.MediaNext ||
                mapped is VehicleInputAction.MediaPrevious ||
                mapped is VehicleInputAction.Voice ||
                mapped is VehicleInputAction.CallAnswer ||
                mapped is VehicleInputAction.CallEnd
            if (isGlobalHardwareKey) {
                inputDispatcher.dispatch(mapped)
                return true
            }
            // Broadcast directional/select/back actions on the bus while still allowing Compose focus to handle them.
            inputDispatcher.dispatch(mapped)
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL) {
            val isRotary = (event.source and InputDevice.SOURCE_ROTARY_ENCODER) == InputDevice.SOURCE_ROTARY_ENCODER
            val axis = if (isRotary) MotionEvent.AXIS_SCROLL else MotionEvent.AXIS_VSCROLL
            val delta = event.getAxisValue(axis)
            val action = VehicleKeyEventMapper.mapRotaryScroll(delta)
            if (action != null && inputDispatcher.dispatch(action)) {
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    private fun handleUsbAccessoryIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED) {
            projectionAutoOpenSignal.update { it + 1 }
        }
    }

    private fun requestMediaProjectionConsent() {
        runCatching {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager ?: return
            mediaProjectionConsentLauncher.launch(mpm.createScreenCaptureIntent())
        }
    }

    private fun observeNavigationLifecycle() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                navigationRepository.state
                    .map { it is NavigationState.Active || it is NavigationState.Routing }
                    .distinctUntilChanged()
                    .collect { navigating ->
                        if (navigating) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            NavigationForegroundService.start(this@MainActivity)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            NavigationForegroundService.stop(this@MainActivity)
                        }
                    }
            }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun refreshPermissions() {
        locationGranted = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        val bluetoothOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            (hasPermission(Manifest.permission.BLUETOOTH_CONNECT) && hasPermission(Manifest.permission.BLUETOOTH_SCAN))
        extrasGranted = hasPermission(Manifest.permission.CAMERA) &&
            bluetoothOk &&
            hasPermission(Manifest.permission.READ_CONTACTS) &&
            hasPermission(Manifest.permission.CALL_PHONE) &&
            hasPermission(Manifest.permission.RECORD_AUDIO)

        vehicleRepository.onPermissionsChanged()
        mediaRepository.refreshAccess()
        commsRepository.refreshAccess()
    }

    private fun missingEssentialPermissions(): Array<String> = buildList {
        if (!locationGranted) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    private fun missingExtraHardwarePermissions(): Array<String> = buildList {
        if (!hasPermission(Manifest.permission.CAMERA)) add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) add(Manifest.permission.BLUETOOTH_CONNECT)
            if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN)) add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) add(Manifest.permission.READ_CONTACTS)
        if (!hasPermission(Manifest.permission.CALL_PHONE)) add(Manifest.permission.CALL_PHONE)
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
    }.toTypedArray()

    private fun launchPermissionsOrAppSettings(permissions: Array<String>) {
        if (drivingStateRepository.drivingState.value == DrivingState.MOVING) return
        if (permissions.isEmpty()) return
        val permanentlyDenied = permissions.all { perm ->
            perm in requestedOnce && !ActivityCompat.shouldShowRequestPermissionRationale(this, perm)
        }
        if (permanentlyDenied) {
            openAppDetailsSettings()
        } else {
            requestedOnce.addAll(permissions)
            runtimePermissionLauncher.launch(permissions)
        }
    }

    private fun requestAllRuntimePermissions() {
        val all = (missingEssentialPermissions().toList() + missingExtraHardwarePermissions().toList())
            .distinct()
            .toTypedArray()
        launchPermissionsOrAppSettings(all)
    }

    private fun requestLocationPermission() {
        launchPermissionsOrAppSettings(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
        )
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            launchPermissionsOrAppSettings(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    private fun requestExtraHardwarePermissions() {
        launchPermissionsOrAppSettings(missingExtraHardwarePermissions())
    }

    private fun openNotificationListenerSettings() {
        runCatching { startActivity(MediaAccessIntents.notificationListenerSettings(this)) }
    }

    private fun openAppDetailsSettings() {
        runCatching { startActivity(MediaAccessIntents.appDetailsSettings(this)) }
    }

    private fun completeOnboarding() {
        onboardingDismissedThisSession = true
        lifecycleScope.launch {
            settingsRepository.updateAppSettings { it.copy(onboardingCompleted = true) }
        }
    }
}
