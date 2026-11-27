package com.driveos.core.media

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import com.driveos.core.media.listener.DriveNotificationListener
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Answers "has the user enabled DriveOS's notification listener?" (special access, COMPLIANCE §2.1).
 * The answer gates both MediaSessionManager.getActiveSessions() and the message pipeline.
 */
@Singleton
class NotificationAccessChecker @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** Component that must be enabled for [android.media.session.MediaSessionManager.getActiveSessions]. */
    val listenerComponent: ComponentName = ComponentName(context, DriveNotificationListener::class.java)

    fun isGranted(): Boolean = try {
        val nm = context.getSystemService<NotificationManager>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && nm != null) {
            nm.isNotificationListenerAccessGranted(listenerComponent)
        } else {
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        }
    } catch (e: RuntimeException) {
        // Some OEM builds throw from the secure-settings lookup; fall back to the compat parser.
        runCatching { NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName) }
            .getOrDefault(false)
    }
}
