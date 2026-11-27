package com.driveos.feature.dashboard

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import com.driveos.core.projection.session.ProjectionControllerImpl
import com.driveos.core.projection.session.ProjectionReceiverImpl
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Activity-provided callback that launches `MediaProjectionManager.createScreenCaptureIntent()`
 * and forwards `(resultCode, data)` into [ProjectionControllerImpl.provideMediaProjectionConsent].
 */
val LocalMediaProjectionRequester = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * Signal incremented by `MainActivity` whenever `UsbManager.ACTION_USB_ACCESSORY_ATTACHED` arrives,
 * instructing [DashboardRoute] to open the Mode B Projection Source overlay automatically.
 */
val LocalProjectionAutoOpenSignal = staticCompositionLocalOf<StateFlow<Int>> { MutableStateFlow(0) }

/**
 * Lightweight Hilt bridge giving [DashboardRoute] access to the singleton Mode B projection
 * controller and receiver without coupling [DashboardViewModel] to Android `Context` classes.
 */
@HiltViewModel
class ProjectionHostViewModel @Inject constructor(
    val controller: ProjectionControllerImpl,
    val receiver: ProjectionReceiverImpl,
) : ViewModel()
