package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/** Quick-call favorite. [photoUri] is a content:// URI (contacts provider) or null. */
@Immutable
@Serializable
data class FavoriteContact(
    val id: String,
    val name: String,
    val phoneNumber: String,
    val photoUri: String? = null,
)

/**
 * A messaging notification captured by the NotificationListenerService.
 * [preview] is already truncated/sanitized by the repository; UI must still apply [UxRestrictions].
 *
 * @property key `StatusBarNotification.key`, used for [CommsRepository.dismiss] / reply.
 * @property canReply true when the notification exposes a RemoteInput reply action.
 */
@Immutable
data class MessageNotification(
    val key: String,
    val appPackage: String,
    val appLabel: String,
    val sender: String,
    val preview: String,
    val postedAtEpochMs: Long,
    val canReply: Boolean,
)

/** Telephony call state. */
sealed interface CallState {
    data object Idle : CallState
    data class Ringing(val number: String?, val contactName: String?) : CallState
    data class Active(val number: String?, val contactName: String?, val startedAtEpochMs: Long) : CallState
    /** Call state cannot be observed (permission denied / no telephony). */
    data class Unavailable(val reason: String) : CallState
}

/** Result of [CommsRepository.call]. */
enum class CallResult { STARTED, DIALER_OPENED, PERMISSION_REQUIRED, NO_TELEPHONY, FAILED }

/** Runtime permission/access snapshot for communication features. */
@Immutable
data class CommsAccess(
    val contactsGranted: Boolean,
    val callPhoneGranted: Boolean,
    val phoneStateGranted: Boolean,
    val notificationAccessGranted: Boolean,
)
