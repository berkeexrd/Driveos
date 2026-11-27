package com.driveos.core.media.listener

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide hand-off between the system-bound [DriveNotificationListener] and the repositories.
 *
 * - Holds only a [WeakReference] to the connected service (used for [cancelNotification]).
 * - Retains **in memory only** the notifications DriveOS can use (messaging / call notifications, see [isRelevant]),
 *   capped at [MAX_RETAINED]; everything is dropped when the listener disconnects. Media notifications are not
 *   retained (media comes from MediaSessionManager).
 */
@Singleton
class NotificationListenerBridge @Inject constructor() {

    @Volatile
    private var serviceRef: WeakReference<NotificationListenerService>? = null

    private val _connected = MutableStateFlow(false)

    /** True while the system has the listener bound (i.e. notification access is granted and active). */
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _notifications = MutableStateFlow<List<StatusBarNotification>>(emptyList())

    /** Relevant active notifications, oldest first (by arrival). Empty while disconnected. */
    val notifications: StateFlow<List<StatusBarNotification>> = _notifications.asStateFlow()

    /** Own package; notifications posted by DriveOS itself are ignored. */
    @Volatile
    private var ownPackage: String? = null

    internal fun onConnected(service: NotificationListenerService, active: Array<StatusBarNotification>?) {
        serviceRef = WeakReference(service)
        ownPackage = service.packageName
        val initial = active.orEmpty()
            .filter { isRelevant(it) }
            .sortedBy { it.postTime }
            .takeLast(MAX_RETAINED)
        _notifications.value = initial
        _connected.value = true
    }

    internal fun onDisconnected() {
        serviceRef = null
        _connected.value = false
        _notifications.value = emptyList()
    }

    internal fun onPosted(sbn: StatusBarNotification) {
        val relevant = isRelevant(sbn)
        _notifications.update { current ->
            val without = current.filterNot { it.key == sbn.key }
            if (relevant) (without + sbn).takeLast(MAX_RETAINED) else without
        }
    }

    internal fun onRemoved(sbn: StatusBarNotification) {
        _notifications.update { current -> current.filterNot { it.key == sbn.key } }
    }

    fun find(key: String): StatusBarNotification? = _notifications.value.firstOrNull { it.key == key }

    /** Cancels a notification in its source app. False when the listener is not connected or the call fails. */
    fun cancelNotification(key: String): Boolean {
        val service = serviceRef?.get() ?: return false
        return try {
            service.cancelNotification(key)
            true
        } catch (e: SecurityException) {
            // Listener unbound between our check and the call.
            Log.w(TAG, "cancelNotification failed: listener not bound")
            false
        } catch (e: RuntimeException) {
            Log.w(TAG, "cancelNotification failed", e)
            false
        }
    }

    private fun isRelevant(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == ownPackage) return false
        val n = sbn.notification ?: return false
        val category = n.category
        if (category == Notification.CATEGORY_MESSAGE || category == Notification.CATEGORY_CALL) return true
        val template = n.extras?.getString(Notification.EXTRA_TEMPLATE)
        if (template != null && (template.endsWith("MessagingStyle") || template.endsWith("CallStyle"))) return true
        // AndroidX MessagingStyle notifications always carry EXTRA_MESSAGES on API 24+.
        return n.extras?.containsKey(NotificationCompat.EXTRA_MESSAGES) == true
    }

    companion object {
        private const val TAG = "DriveNotifBridge"

        /** Upper bound of retained notifications (bounded memory; UI caps lists further). */
        const val MAX_RETAINED = 50
    }
}
