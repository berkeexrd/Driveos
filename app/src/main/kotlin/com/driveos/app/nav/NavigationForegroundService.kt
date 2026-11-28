package com.driveos.app.nav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.driveos.app.MainActivity
import com.driveos.app.R
import com.driveos.core.model.NavigationRepository
import com.driveos.core.model.NavigationState
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Location foreground service active strictly during built-in route guidance (COMPLIANCE §2.1).
 *
 * Updates the ongoing notification as maneuvers/ETA progress and stops cleanly whenever
 * [NavigationRepository.state] returns to [NavigationState.Idle], [NavigationState.Arrived], or [NavigationState.Error].
 */
@AndroidEntryPoint
class NavigationForegroundService : Service() {

    @Inject
    lateinit var navigationRepository: NavigationRepository

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var startedObserving = false
    private var cachedOpenPending: PendingIntent? = null
    private var cachedStopPending: PendingIntent? = null
    private var lastNotificationContent: Pair<String, String>? = null
    private var lastNotifyElapsedMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        cachedOpenPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, NavigationForegroundService::class.java).setAction(ACTION_STOP)
        cachedStopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            serviceScope.launch {
                navigationRepository.stop()
                stopCleanly()
            }
            return START_NOT_STICKY
        }

        val current = navigationRepository.state.value
        if (current !is NavigationState.Active && current !is NavigationState.Routing) {
            stopCleanly()
            return START_NOT_STICKY
        }

        val initialContent = formatNotificationContent(current)
        val notification = buildNotification(initialContent.first, initialContent.second)
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        val promoted = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
            true
        }.getOrDefault(false)
        if (!promoted) {
            stopSelf()
            return START_NOT_STICKY
        }
        lastNotificationContent = initialContent
        lastNotifyElapsedMs = android.os.SystemClock.elapsedRealtime()

        if (!startedObserving) {
            startedObserving = true
            serviceScope.launch {
                val nm = getSystemService<NotificationManager>()
                navigationRepository.state.collect { state ->
                    when (state) {
                        is NavigationState.Routing, is NavigationState.Active -> {
                            val content = formatNotificationContent(state)
                            val now = android.os.SystemClock.elapsedRealtime()
                            val changed = content != lastNotificationContent
                            val intervalElapsed = now - lastNotifyElapsedMs >= NOTIFY_MIN_INTERVAL_MS
                            if (changed && (intervalElapsed || state is NavigationState.Routing)) {
                                lastNotificationContent = content
                                lastNotifyElapsedMs = now
                                nm?.notify(NOTIFICATION_ID, buildNotification(content.first, content.second))
                            }
                        }
                        NavigationState.Idle, is NavigationState.Arrived, is NavigationState.Error -> {
                            stopCleanly()
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun stopCleanly() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService<NotificationManager>() ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.nav_fgs_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.nav_fgs_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun formatNotificationContent(state: NavigationState): Pair<String, String> = when (state) {
        is NavigationState.Routing -> {
            getString(R.string.nav_fgs_routing_title) to state.destination.label
        }
        is NavigationState.Active -> {
            val mins = ceil(state.etaSeconds / 60.0).toInt().coerceAtLeast(1)
            val km = state.remainingMeters / 1000.0
            val distText = if (km >= 1.0) {
                String.format(Locale.getDefault(), "%.1f km", km)
            } else {
                val roundedMeters = ((state.remainingMeters / 20.0).roundToInt() * 20).coerceAtLeast(0)
                String.format(Locale.getDefault(), "%d m", roundedMeters)
            }
            val street = state.nextManeuver?.streetName
            val subtitle = if (street != null) {
                getString(R.string.nav_fgs_subtitle_with_street, mins, distText, street)
            } else {
                getString(R.string.nav_fgs_subtitle, mins, distText)
            }
            getString(R.string.nav_fgs_active_title, state.destination.label) to subtitle
        }
        else -> getString(R.string.app_name) to ""
    }

    private fun buildNotification(title: String, body: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(cachedOpenPending)
            .addAction(0, getString(R.string.nav_fgs_stop_action), cachedStopPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "driveos_navigation"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFY_MIN_INTERVAL_MS = 2_000L
        private const val ACTION_STOP = "com.driveos.app.action.STOP_NAVIGATION"

        fun start(context: Context) {
            val intent = Intent(context, NavigationForegroundService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, NavigationForegroundService::class.java)
            runCatching { context.stopService(intent) }
        }
    }
}
