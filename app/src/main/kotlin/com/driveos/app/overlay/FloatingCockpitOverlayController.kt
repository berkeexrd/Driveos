package com.driveos.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.driveos.app.MainActivity
import com.driveos.core.map.settings.MapServiceSettings
import com.driveos.core.model.MediaArtworkProvider
import com.driveos.core.model.MediaCommand
import com.driveos.core.model.MediaRepository
import com.driveos.core.model.OverspeedMonitor
import com.driveos.core.model.SettingsRepository
import com.driveos.core.model.SpeedLimitRepository
import com.driveos.core.model.SpeedUnit
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VoiceAssistant
import com.driveos.core.model.VoiceAssistantState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * CarPlay / AAOS-style Floating DriveOS Cockpit Dock rendered via [WindowManager] (`TYPE_APPLICATION_OVERLAY`)
 * whenever DriveOS moves to the background (e.g., while Google Maps, Yandex Navi, Waze, Spotify, or YouTube
 * is open full-screen) and automatically hidden whenever DriveOS returns to the foreground or runs side-by-side
 * in Split-Screen mode.
 *
 * Uses ultra-lightweight native Android Views (~1 MB RAM, 0% CPU when hidden) for silky performance on
 * Unisoc 4/64 car head units.
 */
@Singleton
class FloatingCockpitOverlayController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mapServiceSettings: MapServiceSettings,
    private val vehicleRepository: VehicleRepository,
    private val speedLimitRepository: SpeedLimitRepository,
    private val overspeedMonitor: OverspeedMonitor,
    private val mediaRepository: MediaRepository,
    private val mediaArtworkProvider: MediaArtworkProvider,
    private val voiceAssistant: VoiceAssistant,
    private val settingsRepository: SettingsRepository,
) {
    private val windowManager: WindowManager? =
        runCatching { context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager }.getOrNull()

    private var overlayScope: CoroutineScope? = null
    private var rootView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var expandedPanel: LinearLayout? = null
    private var collapsedBubble: LinearLayout? = null
    private var voiceToastView: TextView? = null

    private var speedText: TextView? = null
    private var unitText: TextView? = null
    private var limitBadge: TextView? = null
    private var miniSpeedText: TextView? = null

    private var artworkImage: ImageView? = null
    private var playBadge: TextView? = null
    private var nextButton: TextView? = null
    private var micButton: TextView? = null

    private var collapsed = false
    private var dockedRight = false
    private var savedY = -1
    private var currentSpeedUnit: SpeedUnit = SpeedUnit.KPH
    private var currentArtworkBitmap: Bitmap? = null

    fun onAppForeground() {
        hide()
    }

    fun onAppBackground(isInMultiWindowMode: Boolean) {
        if (isInMultiWindowMode) {
            hide()
            return
        }
        if (!mapServiceSettings.endpoints.value.floatingDockEnabled) {
            hide()
            return
        }
        if (!canDrawOverlays()) {
            hide()
            return
        }
        show()
    }

    fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun show() {
        if (rootView != null) return
        val wm = windowManager ?: return
        if (!canDrawOverlays()) return

        val dm = context.resources.displayMetrics
        val density = dm.density
        val defaultY = if (savedY >= 0) savedY else ((dm.heightPixels * 0.18f).roundToInt()).coerceAtLeast(dp(24))
        val marginX = dp(10)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (dockedRight) (dm.widthPixels - dp(76)).coerceAtLeast(marginX) else marginX
            y = defaultY
        }

        val root = buildOverlayViews(density)
        val attached = runCatching {
            wm.addView(root, params)
            true
        }.getOrDefault(false)
        if (!attached) return

        rootView = root
        layoutParams = params
        applyCollapsedState()
        startObserving()
    }

    fun hide() {
        overlayScope?.cancel()
        overlayScope = null
        val view = rootView ?: return
        rootView = null
        layoutParams = null
        expandedPanel = null
        collapsedBubble = null
        voiceToastView = null
        speedText = null
        unitText = null
        limitBadge = null
        miniSpeedText = null
        artworkImage = null
        playBadge = null
        nextButton = null
        micButton = null
        currentArtworkBitmap = null
        runCatching { windowManager?.removeViewImmediate(view) }
    }

    private fun startObserving() {
        overlayScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        overlayScope = scope

        scope.launch {
            settingsRepository.units.collect { units ->
                currentSpeedUnit = units.speed
                unitText?.text = if (units.speed == SpeedUnit.MPH) "mph" else "km/h"
            }
        }

        scope.launch {
            combine(
                vehicleRepository.vehicleState,
                speedLimitRepository.speedLimit,
                overspeedMonitor.alert,
                ::Triple,
            ).collect { (veh, limit, overspeed) ->
                val rawKph = veh.speedKph
                val displayed = rawKph?.let { kph ->
                    if (currentSpeedUnit == SpeedUnit.MPH) (kph * 0.621371f).roundToInt() else kph.roundToInt()
                }
                val speedStr = displayed?.toString() ?: "--"
                val speedColor = if (overspeed.isOverspeed) COLOR_OVERSPEED else Color.WHITE
                speedText?.text = speedStr
                speedText?.setTextColor(speedColor)
                miniSpeedText?.text = speedStr
                miniSpeedText?.setTextColor(speedColor)

                val limitVal = limit?.kph?.let { kph ->
                    if (currentSpeedUnit == SpeedUnit.MPH) (kph * 0.621371f).roundToInt() else kph
                }
                limitBadge?.apply {
                    isVisible = limitVal != null
                    if (limitVal != null) text = limitVal.toString()
                }
            }
        }

        scope.launch {
            mediaRepository.state.collect { media ->
                playBadge?.text = if (media.isPlaying) "⏸" else "▶"
                nextButton?.alpha = if (media.canSkipNext || media.track != null) 1f else 0.4f
            }
        }

        scope.launch {
            mediaRepository.state
                .map { it.track?.artworkKey }
                .distinctUntilChanged()
                .collectLatest { key ->
                    val bmp = if (key == null) {
                        null
                    } else {
                        runCatching { mediaArtworkProvider.artwork(key, maxSizePx = 144) }.getOrNull()
                    }
                    currentArtworkBitmap = bmp
                    artworkImage?.let { img ->
                        if (bmp != null) {
                            img.setImageBitmap(bmp)
                            img.scaleType = ImageView.ScaleType.CENTER_CROP
                        } else {
                            img.setImageDrawable(null)
                        }
                    }
                }
        }

        scope.launch {
            combine(
                voiceAssistant.state,
                voiceAssistant.partialTranscript,
                ::Pair,
            ).collect { (vState, partial) ->
                val active = vState is VoiceAssistantState.Listening || vState is VoiceAssistantState.Processing
                micButton?.background = circleDrawable(
                    fillColor = if (active) COLOR_ACCENT else COLOR_SURFACE_PILL,
                    strokeColor = if (active) Color.WHITE else COLOR_BORDER,
                    strokeWidthPx = dp(1),
                )
                val toastText = when (vState) {
                    VoiceAssistantState.Idle -> null
                    VoiceAssistantState.Listening -> {
                        val p = partial.trim()
                        if (p.isNotEmpty()) "“$p”" else {
                            if (isTurkish()) "Dinleniyor…" else "Listening…"
                        }
                    }
                    is VoiceAssistantState.Processing -> "“${vState.transcript}”"
                    is VoiceAssistantState.Executed -> vState.outcome.spokenResponse
                    is VoiceAssistantState.Unavailable -> vState.reason
                }
                voiceToastView?.apply {
                    isVisible = !toastText.isNullOrBlank()
                    if (!toastText.isNullOrBlank()) text = toastText
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildOverlayViews(density: Float): LinearLayout {
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dockContainer = FrameLayout(context)

        // 1. Expanded CarPlay / AAOS glass vertical cockpit bar
        val expanded = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(10), dp(8), dp(10))
            background = roundedRectDrawable(
                fillColor = COLOR_GLASS_BG,
                strokeColor = COLOR_BORDER,
                radiusPx = dp(22).toFloat(),
                strokeWidthPx = (1.2f * density).roundToInt().coerceAtLeast(1),
            )
            elevation = dp(10).toFloat()
        }

        // Top drag handle bar + collapse/close mini row
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(24))
        }
        val collapseBtn = TextView(context).apply {
            text = "—"
            setTextColor(COLOR_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(24))
            setOnClickListener {
                collapsed = true
                applyCollapsedState()
            }
        }
        val closeBtn = TextView(context).apply {
            text = "×"
            setTextColor(COLOR_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(24))
            setOnClickListener { hide() }
        }
        topRow.addView(collapseBtn)
        topRow.addView(closeBtn)
        expanded.addView(topRow)

        // Return-to-DriveOS glowing Home button
        val homeBtn = TextView(context).apply {
            text = "D"
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            background = circleDrawable(COLOR_ACCENT, COLOR_ACCENT_STROKE, dp(1))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                topMargin = dp(4)
            }
            setOnClickListener { bringDriveOsToFront() }
        }
        expanded.addView(homeBtn)

        // Live digital speedometer + optional speed limit ring
        val spdText = TextView(context).apply {
            text = "--"
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val uText = TextView(context).apply {
            text = "km/h"
            setTextColor(COLOR_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
        }
        val limBadge = TextView(context).apply {
            text = ""
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            background = circleDrawable(Color.WHITE, COLOR_OVERSPEED, dp(2))
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                topMargin = dp(4)
            }
        }
        expanded.addView(spdText)
        expanded.addView(uText)
        expanded.addView(limBadge)

        // Divider hairline
        expanded.addView(hairlineDivider())

        // Album art + Play/Pause tap target
        val artFrame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                topMargin = dp(6)
            }
            background = roundedRectDrawable(COLOR_SURFACE_PILL, COLOR_BORDER, dp(12).toFloat(), dp(1))
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            setOnClickListener {
                overlayScope?.launch { mediaRepository.send(MediaCommand.TogglePlayPause) }
            }
        }
        val artImg = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val badge = TextView(context).apply {
            text = "▶"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            background = roundedRectDrawable(0x880B1220.toInt(), Color.TRANSPARENT, dp(12).toFloat(), 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        artFrame.addView(artImg)
        artFrame.addView(badge)
        expanded.addView(artFrame)

        // Next Track button
        val nxtBtn = TextView(context).apply {
            text = "⏭"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            background = roundedRectDrawable(COLOR_SURFACE_PILL, COLOR_BORDER, dp(12).toFloat(), dp(1))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(34)).apply {
                topMargin = dp(6)
            }
            setOnClickListener {
                overlayScope?.launch { mediaRepository.send(MediaCommand.Next) }
            }
        }
        expanded.addView(nxtBtn)

        expanded.addView(hairlineDivider())

        // AI Voice Assistant Mic button
        val mBtn = TextView(context).apply {
            text = "🎙"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            background = circleDrawable(COLOR_SURFACE_PILL, COLOR_BORDER, dp(1))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                topMargin = dp(6)
            }
            setOnClickListener {
                overlayScope?.launch { voiceAssistant.trigger() }
            }
        }
        expanded.addView(mBtn)

        // 2. Collapsed super-compact pill (Speed + DriveOS tap to expand / long-press to open DriveOS)
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = roundedRectDrawable(
                fillColor = COLOR_GLASS_BG,
                strokeColor = COLOR_ACCENT,
                radiusPx = dp(24).toFloat(),
                strokeWidthPx = dp(2),
            )
            elevation = dp(8).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56))
            isVisible = false
            setOnClickListener {
                collapsed = false
                applyCollapsedState()
            }
            setOnLongClickListener {
                bringDriveOsToFront()
                true
            }
        }
        val mSpeed = TextView(context).apply {
            text = "--"
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
        }
        val mTag = TextView(context).apply {
            text = "DriveOS"
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
            gravity = Gravity.CENTER
        }
        bubble.addView(mSpeed)
        bubble.addView(mTag)

        dockContainer.addView(expanded)
        dockContainer.addView(bubble)

        // 3. Companion AI Voice Toast Pill (appears beside dock when speaking/listening over Google Maps/Yandex)
        val toast = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = roundedRectDrawable(COLOR_GLASS_BG, COLOR_ACCENT, dp(16).toFloat(), dp(1))
            elevation = dp(8).toFloat()
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(dp(260), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
            }
            setOnClickListener { voiceAssistant.stopListening() }
        }

        if (dockedRight) {
            outer.addView(toast)
            outer.addView(dockContainer)
        } else {
            outer.addView(dockContainer)
            outer.addView(toast)
        }

        attachDragBehavior(expanded, outer, dockContainer, toast)
        attachDragBehavior(bubble, outer, dockContainer, toast)
        // Also allow dragging via the speed readout & top bar directly
        attachDragBehavior(spdText, outer, dockContainer, toast)
        attachDragBehavior(topRow, outer, dockContainer, toast)

        expandedPanel = expanded
        collapsedBubble = bubble
        voiceToastView = toast
        speedText = spdText
        unitText = uText
        limitBadge = limBadge
        miniSpeedText = mSpeed
        artworkImage = artImg
        playBadge = badge
        nextButton = nxtBtn
        micButton = mBtn

        return outer
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragBehavior(
        handle: View,
        outer: LinearLayout,
        dockContainer: View,
        toast: View,
    ) {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var dragging = false

        handle.setOnTouchListener { v, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            val wm = windowManager ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val dm = context.resources.displayMetrics
                        val totalW = rootView?.width?.takeIf { it > 0 } ?: v.width
                        val totalH = rootView?.height?.takeIf { it > 0 } ?: v.height
                        lp.x = (startX + dx).coerceIn(0, (dm.widthPixels - totalW).coerceAtLeast(0))
                        lp.y = (startY + dy).coerceIn(dp(12), (dm.heightPixels - totalH - dp(12)).coerceAtLeast(dp(12)))
                        runCatching { wm.updateViewLayout(rootView, lp) }
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val dm = context.resources.displayMetrics
                        val mid = dm.widthPixels / 2
                        val marginX = dp(10)
                        val dockW = dockContainer.width.takeIf { it > 0 } ?: dp(68)
                        val newDockedRight = (lp.x + dockW / 2) > mid
                        if (newDockedRight != dockedRight) {
                            dockedRight = newDockedRight
                            outer.removeAllViews()
                            if (dockedRight) {
                                outer.addView(toast)
                                outer.addView(dockContainer)
                            } else {
                                outer.addView(dockContainer)
                                outer.addView(toast)
                            }
                        }
                        lp.x = if (dockedRight) {
                            (dm.widthPixels - (rootView?.width ?: dockW) - marginX).coerceAtLeast(marginX)
                        } else {
                            marginX
                        }
                        savedY = lp.y
                        runCatching { wm.updateViewLayout(rootView, lp) }
                        dragging = false
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }

    private fun applyCollapsedState() {
        expandedPanel?.isVisible = !collapsed
        collapsedBubble?.isVisible = collapsed
    }

    private fun bringDriveOsToFront() {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        runCatching { context.startActivity(intent) }
    }

    private fun hairlineDivider(): View = View(context).apply {
        setBackgroundColor(COLOR_BORDER)
        layoutParams = LinearLayout.LayoutParams(dp(36), 1).apply {
            topMargin = dp(8)
        }
    }

    private fun roundedRectDrawable(
        fillColor: Int,
        strokeColor: Int,
        radiusPx: Float,
        strokeWidthPx: Int,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    private fun circleDrawable(fillColor: Int, strokeColor: Int, strokeWidthPx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
        }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private fun isTurkish(): Boolean = Locale.getDefault().language.equals("tr", ignoreCase = true)

    private companion object {
        const val COLOR_GLASS_BG = 0xE60E1624.toInt()
        const val COLOR_SURFACE_PILL = 0xFF1C283B.toInt()
        const val COLOR_BORDER = 0x38FFFFFF
        const val COLOR_ACCENT = 0xFF2B8AFF.toInt()
        const val COLOR_ACCENT_STROKE = 0x8090C8FF.toInt()
        const val COLOR_MUTED = 0xFF9EB0C8.toInt()
        const val COLOR_OVERSPEED = 0xFFFF4D5E.toInt()
    }
}
