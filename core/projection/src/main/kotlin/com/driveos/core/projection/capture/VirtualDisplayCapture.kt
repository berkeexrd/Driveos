package com.driveos.core.projection.capture

import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.driveos.core.model.ProjectionInputEvent
import java.io.Closeable
import kotlin.math.roundToInt

/** Mode B capture pipeline selection (FEASIBILITY §2.4). */
enum class ProjectionCaptureMode {
    /** Private VirtualDisplay + Presentation rendering DriveOS Compose UI directly (default, rootless input). */
    VIRTUAL_DISPLAY_B1,

    /** Opt-in MediaProjection full-device/app screen mirroring (requires per-session user consent). */
    MEDIA_PROJECTION_B2,
}

/** Honest reporting of whether back-channel input injection works in the active capture mode. */
sealed interface ProjectionInputCapability {
    /** B1: events are dispatched directly into our own Presentation window without special permissions. */
    data object DirectWindow : ProjectionInputCapability

    /** B2 without AOA 2.0 HID or opt-in AccessibilityService: display-only mirroring. */
    data class InputUnavailable(val reason: String) : ProjectionInputCapability
}

/** Held MediaProjection consent result obtained from `MediaProjectionManager.createScreenCaptureIntent()`. */
data class MediaProjectionConsent(val resultCode: Int, val data: Intent)

/** Abstraction over B1 (Presentation on private VirtualDisplay) and B2 (MediaProjection VirtualDisplay). */
interface ProjectionCapture : Closeable {
    val inputCapability: ProjectionInputCapability
    fun resize(width: Int, height: Int, densityDpi: Int, surface: Surface)
    fun injectInput(event: ProjectionInputEvent): Boolean
}

/**
 * Mode B1 capture: creates a private `VirtualDisplay` whose output [Surface] is the hardware encoder's
 * input surface, and hosts a Compose UI tree inside an `android.app.Presentation` on that display.
 *
 * Touch/key/rotary back-channel events are dispatched directly into `presentation.window.decorView`.
 */
class B1VirtualDisplayCapture(
    private val context: Context,
    private val contentProvider: ProjectionContentProvider,
    initialWidth: Int,
    initialHeight: Int,
    initialDensityDpi: Int,
    surface: Surface,
) : ProjectionCapture {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val injector = PresentationInputInjector()
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: DriveOsPresentation? = null

    @Volatile
    private var widthPx: Int = initialWidth

    @Volatile
    private var heightPx: Int = initialHeight

    @Volatile
    private var densityDpi: Int = initialDensityDpi

    override val inputCapability: ProjectionInputCapability = ProjectionInputCapability.DirectWindow

    init {
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
        val vd = displayManager.createVirtualDisplay(
            VIRTUAL_DISPLAY_NAME,
            initialWidth,
            initialHeight,
            initialDensityDpi,
            surface,
            flags,
        ) ?: throw IllegalStateException("DisplayManager.createVirtualDisplay returned null")
        virtualDisplay = vd
        val display = vd.display ?: throw IllegalStateException("VirtualDisplay has no Display")
        runOnMainSync {
            val pres = DriveOsPresentation(
                outerContext = context,
                display = display,
                contentProvider = contentProvider,
                initialWidthDp = pxToDp(initialWidth, initialDensityDpi),
                initialHeightDp = pxToDp(initialHeight, initialDensityDpi),
            )
            pres.show()
            presentation = pres
        }
    }

    override fun resize(width: Int, height: Int, densityDpi: Int, surface: Surface) {
        widthPx = width
        heightPx = height
        this.densityDpi = densityDpi
        virtualDisplay?.let { vd ->
            vd.surface = surface
            vd.resize(width, height, densityDpi)
        }
        mainHandler.post {
            presentation?.updateDpSize(pxToDp(width, densityDpi), pxToDp(height, densityDpi))
        }
    }

    override fun injectInput(event: ProjectionInputEvent): Boolean {
        val pres = presentation ?: return false
        val decor = pres.window?.decorView ?: return false
        val w = widthPx
        val h = heightPx
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return injector.inject(decor, w, h, event)
        }
        mainHandler.post { injector.inject(decor, w, h, event) }
        return true
    }

    override fun close() {
        runOnMainSync {
            injector.reset()
            runCatching { presentation?.dismiss() }
            presentation = null
        }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
    }

    private fun runOnMainSync(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        var failure: Throwable? = null
        mainHandler.post {
            try {
                block()
            } catch (t: Throwable) {
                failure = t
            } finally {
                latch.countDown()
            }
        }
        latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
        failure?.let { throw it }
    }

    private fun pxToDp(px: Int, dpi: Int): Int =
        (px * 160f / dpi.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)

    private companion object {
        const val VIRTUAL_DISPLAY_NAME = "DriveOS-Projection-B1"
    }
}

/**
 * `android.app.Presentation` hosting a Jetpack Compose UI with its own lifecycle, ViewModelStore,
 * and SavedStateRegistry owners attached to `window.decorView`.
 */
internal class DriveOsPresentation(
    outerContext: Context,
    display: Display,
    private val contentProvider: ProjectionContentProvider,
    initialWidthDp: Int,
    initialHeightDp: Int,
) : Presentation(outerContext, display), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)
    private val widthDpState = mutableIntStateOf(initialWidthDp)
    private val heightDpState = mutableIntStateOf(initialHeightDp)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    fun updateDpSize(widthDp: Int, heightDp: Int) {
        widthDpState.intValue = widthDp
        heightDpState.intValue = heightDp
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedStateController.performRestore(savedInstanceState)
        window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(this)
            decor.setViewTreeViewModelStoreOwner(this)
            decor.setViewTreeSavedStateRegistryOwner(this)
        }
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                contentProvider.Content(widthDpState.intValue, heightDpState.intValue)
            }
        }
        setContentView(composeView)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun dismiss() {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        store.clear()
        super.dismiss()
    }
}

/**
 * Mode B2 opt-in screen mirror capture: uses a user-consented `MediaProjection` token to mirror
 * the screen into the hardware encoder's input surface.
 *
 * Input back-channel is honestly reported as [ProjectionInputCapability.InputUnavailable] because
 * DriveOS does not ship a privileged AccessibilityService in the default build (FEASIBILITY §2.4 / §4).
 */
class B2MediaProjectionCapture(
    context: Context,
    consent: MediaProjectionConsent,
    width: Int,
    height: Int,
    densityDpi: Int,
    surface: Surface,
    private val onProjectionStopped: () -> Unit,
) : ProjectionCapture {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null

    override val inputCapability: ProjectionInputCapability = ProjectionInputCapability.InputUnavailable(
        reason = "Touch/key injection into third-party apps is unavailable in B2 screen-mirror mode " +
            "without AccessibilityService or AOA 2.0 HID. Switch to B1 (DriveOS UI) for full interactive control.",
    )

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system/user")
            onProjectionStopped()
        }
    }

    init {
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(consent.resultCode, consent.data)
            ?: throw IllegalStateException("MediaProjectionManager.getMediaProjection returned null")
        mp.registerCallback(callback, mainHandler)
        projection = mp
        virtualDisplay = mp.createVirtualDisplay(
            VIRTUAL_DISPLAY_NAME,
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            mainHandler,
        ) ?: throw IllegalStateException("MediaProjection.createVirtualDisplay returned null")
    }

    override fun resize(width: Int, height: Int, densityDpi: Int, surface: Surface) {
        virtualDisplay?.let { vd ->
            vd.surface = surface
            vd.resize(width, height, densityDpi)
        }
    }

    override fun injectInput(event: ProjectionInputEvent): Boolean {
        // Honest: we do not fake injection when AccessibilityService / AOA HID is absent.
        return false
    }

    override fun close() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { projection?.unregisterCallback(callback) }
        runCatching { projection?.stop() }
        projection = null
    }

    private companion object {
        const val TAG = "DriveOsMediaProjB2"
        const val VIRTUAL_DISPLAY_NAME = "DriveOS-Projection-B2"
    }
}
