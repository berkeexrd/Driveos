package com.driveos.core.media.listener

import android.content.ComponentName
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * The single DriveOS NotificationListenerService (ADR-011). Its enabled state is what authorises
 * `MediaSessionManager.getActiveSessions(ComponentName)`; while bound it forwards notifications to
 * [NotificationListenerBridge]. It stores nothing itself.
 */
@AndroidEntryPoint
class DriveNotificationListener : NotificationListenerService() {

    @Inject
    lateinit var bridge: NotificationListenerBridge

    override fun onListenerConnected() {
        super.onListenerConnected()
        val active = try {
            activeNotifications
        } catch (e: RuntimeException) {
            // SecurityException if access was revoked during binding; treat as empty.
            Log.w(TAG, "activeNotifications unavailable", e)
            null
        }
        bridge.onConnected(this, active)
    }

    override fun onListenerDisconnected() {
        bridge.onDisconnected()
        super.onListenerDisconnected()
        // The system may unbind us (e.g. process trimmed) while access is still granted: ask to be re-bound.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { requestRebind(ComponentName(this, DriveNotificationListener::class.java)) }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) bridge.onPosted(sbn)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        onNotificationPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) bridge.onRemoved(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        onNotificationRemoved(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        onNotificationRemoved(sbn)
    }

    override fun onDestroy() {
        bridge.onDisconnected()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "DriveNotifListener"
    }
}
