package com.driveos.feature.dashboard

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat

/** Logical permission groups that DriveOS can request directly on-screen without leaving the app. */
enum class PermissionGroup {
    ESSENTIAL,
    ALL_MISSING,
    LOCATION,
    NOTIFICATIONS,
    CAMERA,
    BLUETOOTH,
    CONTACTS_AND_CALLS,
    MICROPHONE,
}

/**
 * Snapshot of live Android runtime permissions used across the dashboard overlays and Settings hub.
 * Defaults to [AllGranted] so stateless snapshot tests remain deterministic and free of missing-permission chrome.
 */
@Immutable
data class AppPermissionsState(
    val locationGranted: Boolean = true,
    val notificationsGranted: Boolean = true,
    val cameraGranted: Boolean = true,
    val bluetoothGranted: Boolean = true,
    val contactsGranted: Boolean = true,
    val callPhoneGranted: Boolean = true,
    val microphoneGranted: Boolean = true,
    val overlayGranted: Boolean = true,
    val isAndroid13Plus: Boolean = false,
) {
    val phoneAndContactsGranted: Boolean get() = contactsGranted && callPhoneGranted

    val missingRuntimeCount: Int
        get() = listOf(
            locationGranted,
            notificationsGranted,
            cameraGranted,
            bluetoothGranted,
            phoneAndContactsGranted,
            microphoneGranted,
        ).count { !it }

    val allRuntimeGranted: Boolean get() = missingRuntimeCount == 0

    companion object {
        val AllGranted = AppPermissionsState()

        fun from(context: Context): AppPermissionsState {
            fun has(permission: String): Boolean =
                ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

            val location = has(Manifest.permission.ACCESS_FINE_LOCATION) ||
                has(Manifest.permission.ACCESS_COARSE_LOCATION)
            val notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                has(Manifest.permission.POST_NOTIFICATIONS)
            val bluetooth = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                (has(Manifest.permission.BLUETOOTH_CONNECT) && has(Manifest.permission.BLUETOOTH_SCAN))
            val overlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

            return AppPermissionsState(
                locationGranted = location,
                notificationsGranted = notifications,
                cameraGranted = has(Manifest.permission.CAMERA),
                bluetoothGranted = bluetooth,
                contactsGranted = has(Manifest.permission.READ_CONTACTS),
                callPhoneGranted = has(Manifest.permission.CALL_PHONE),
                microphoneGranted = has(Manifest.permission.RECORD_AUDIO),
                overlayGranted = overlay,
                isAndroid13Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            )
        }

        fun permissionsFor(group: PermissionGroup, state: AppPermissionsState): Array<String> {
            val list = linkedSetOf<String>()
            when (group) {
                PermissionGroup.ESSENTIAL -> {
                    if (!state.locationGranted) {
                        list += Manifest.permission.ACCESS_FINE_LOCATION
                        list += Manifest.permission.ACCESS_COARSE_LOCATION
                    }
                    if (!state.notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        list += Manifest.permission.POST_NOTIFICATIONS
                    }
                }
                PermissionGroup.ALL_MISSING -> {
                    if (!state.locationGranted) {
                        list += Manifest.permission.ACCESS_FINE_LOCATION
                        list += Manifest.permission.ACCESS_COARSE_LOCATION
                    }
                    if (!state.notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        list += Manifest.permission.POST_NOTIFICATIONS
                    }
                    if (!state.cameraGranted) {
                        list += Manifest.permission.CAMERA
                    }
                    if (!state.bluetoothGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        list += Manifest.permission.BLUETOOTH_CONNECT
                        list += Manifest.permission.BLUETOOTH_SCAN
                    }
                    if (!state.contactsGranted) {
                        list += Manifest.permission.READ_CONTACTS
                    }
                    if (!state.callPhoneGranted) {
                        list += Manifest.permission.CALL_PHONE
                    }
                    if (!state.microphoneGranted) {
                        list += Manifest.permission.RECORD_AUDIO
                    }
                }
                PermissionGroup.LOCATION -> {
                    list += Manifest.permission.ACCESS_FINE_LOCATION
                    list += Manifest.permission.ACCESS_COARSE_LOCATION
                }
                PermissionGroup.NOTIFICATIONS -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        list += Manifest.permission.POST_NOTIFICATIONS
                    }
                }
                PermissionGroup.CAMERA -> {
                    list += Manifest.permission.CAMERA
                }
                PermissionGroup.BLUETOOTH -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        list += Manifest.permission.BLUETOOTH_CONNECT
                        list += Manifest.permission.BLUETOOTH_SCAN
                    }
                }
                PermissionGroup.CONTACTS_AND_CALLS -> {
                    list += Manifest.permission.READ_CONTACTS
                    list += Manifest.permission.CALL_PHONE
                }
                PermissionGroup.MICROPHONE -> {
                    list += Manifest.permission.RECORD_AUDIO
                }
            }
            return list.toTypedArray()
        }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Opens the direct per-app Notification Listener toggle on API 30+ (when supported by Settings),
 * falling back to the Notification Listener list or App Info page.
 */
internal fun openNotificationListenerSettings(context: Context) {
    val targetIntent = run {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val listener = ComponentName(
                context.packageName,
                "com.driveos.core.media.listener.DriveNotificationListener",
            )
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener.flattenToString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { detail.resolveActivity(context.packageManager) != null }.getOrDefault(false)) {
                return@run detail
            }
        }
        val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { list.resolveActivity(context.packageManager) != null }.getOrDefault(false)) {
            list
        } else {
            appDetailsSettingsIntent(context)
        }
    }
    runCatching { context.startActivity(targetIntent) }
}

/** Opens Android's per-app "Display over other apps" settings screen so DriveOS can render its Floating Cockpit Dock. */
internal fun openOverlayPermissionSettings(context: Context) {
    val overlayIntent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val resolved = runCatching { overlayIntent.resolveActivity(context.packageManager) != null }.getOrDefault(false)
    runCatching {
        context.startActivity(if (resolved) overlayIntent else appDetailsSettingsIntent(context))
    }
}

/** Opens DriveOS's Android App Info page (where Xiaomi / Android 13+ "Allow restricted settings" lives). */
internal fun openAppDetailsSettings(context: Context) {
    runCatching { context.startActivity(appDetailsSettingsIntent(context)) }
}

private fun appDetailsSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
