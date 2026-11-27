package com.driveos.core.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.driveos.core.media.listener.DriveNotificationListener

/**
 * Settings deep links for the notification-listener special-access flow (COMPLIANCE §5).
 *
 * Android 13+ sideloaded APKs (head units, A-032) get "Restricted setting" when toggling the listener; the user
 * must first open the app's details page → ⋮ → "Allow restricted settings". Use [appDetailsSettings] for that
 * guidance step and [notificationListenerSettings] for the grant itself. All intents carry
 * [Intent.FLAG_ACTIVITY_NEW_TASK] so they can be started from any context.
 */
object MediaAccessIntents {

    /** True when the "Allow restricted settings" guidance may be needed (Android 13+, typically sideloaded). */
    val mayNeedRestrictedSettingsGuidance: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /**
     * API 30+: the per-listener detail page for DriveOS (one toggle) when a Settings app handles it; otherwise the
     * generic notification-listener list.
     */
    fun notificationListenerSettings(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val component = ComponentName(context, DriveNotificationListener::class.java)
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (canResolve(context, detail)) return detail
        }
        val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (canResolve(context, list)) list else appDetailsSettings(context)
    }

    /** App details page (where "Allow restricted settings" lives on Android 13+). */
    fun appDetailsSettings(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun canResolve(context: Context, intent: Intent): Boolean =
        runCatching { intent.resolveActivity(context.packageManager) != null }.getOrDefault(false)
}
