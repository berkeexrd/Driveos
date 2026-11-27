package com.driveos.core.projection.service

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
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.driveos.core.projection.R
import com.driveos.core.projection.capture.ProjectionCaptureMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Foreground service keeping Mode B projection alive (`connectedDevice` for B1, `mediaProjection` for B2).
 *
 * On API 34+, `mediaProjection` foreground service MUST be running before calling
 * `MediaProjectionManager.getMediaProjection(...)`.
 */
class ProjectionSourceService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                _stopRequests.tryEmit(Unit)
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val modeName = intent?.getStringExtra(EXTRA_CAPTURE_MODE)
                val mode = ProjectionCaptureMode.entries.firstOrNull { it.name == modeName }
                    ?: ProjectionCaptureMode.VIRTUAL_DISPLAY_B1
                val statusText = intent?.getStringExtra(EXTRA_STATUS)
                    ?: getString(R.string.projection_service_default_status)
                val notification = buildNotification(statusText)
                val fgType = foregroundTypeFor(mode)
                try {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
                } catch (e: Exception) {
                    Log.w(TAG, "startForeground failed ($fgType): ${e.message}")
                    runCatching { startForeground(NOTIFICATION_ID, notification) }
                }
                acquireWakeLock()
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun foregroundTypeFor(mode: ProjectionCaptureMode): Int {
        if (Build.VERSION.SDK_INT < 29) return 0
        return when (mode) {
            ProjectionCaptureMode.VIRTUAL_DISPLAY_B1 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            ProjectionCaptureMode.MEDIA_PROJECTION_B2 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.projection_service_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.projection_service_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(status: String): Notification {
        val stopIntent = Intent(this, ProjectionSourceService::class.java).apply { action = ACTION_STOP }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        val stopPi = PendingIntent.getService(this, 1, stopIntent, flags)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.projection_service_channel_name))
            .setContentText(status)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.projection_service_stop), stopPi)
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        runCatching {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DriveOS:ProjectionSource").apply {
                setReferenceCounted(false)
                acquire(MAX_WAKELOCK_MS)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    companion object {
        private const val TAG = "DriveOsProjService"
        private const val CHANNEL_ID = "driveos_projection"
        private const val NOTIFICATION_ID = 4102
        private const val MAX_WAKELOCK_MS = 6 * 60 * 60 * 1_000L
        const val ACTION_START = "com.driveos.core.projection.ACTION_START"
        const val ACTION_STOP = "com.driveos.core.projection.ACTION_STOP"
        const val EXTRA_CAPTURE_MODE = "capture_mode"
        const val EXTRA_STATUS = "status"

        private val _stopRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val stopRequests: SharedFlow<Unit> = _stopRequests.asSharedFlow()

        fun start(context: Context, mode: ProjectionCaptureMode, status: String) {
            val intent = Intent(context, ProjectionSourceService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_CAPTURE_MODE, mode.name)
                putExtra(EXTRA_STATUS, status)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, ProjectionSourceService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }
    }
}
