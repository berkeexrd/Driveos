package com.driveos.core.media.comms

/** One MessagingStyle message (Android-free). [sender] null = the device user ("me"). */
data class RawMessage(val sender: String?, val text: String?, val timestampEpochMs: Long)

/**
 * Android-free snapshot of a posted notification with exactly the fields the comms pipeline needs
 * (built from a StatusBarNotification by [RawNotificationFactory]).
 */
data class RawNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val category: String?,
    val isGroupSummary: Boolean,
    val isOngoing: Boolean,
    val title: String?,
    val text: String?,
    val bigText: String?,
    val conversationTitle: String?,
    val isGroupConversation: Boolean,
    val messages: List<RawMessage>,
    val template: String?,
    /** `Notification.visibility` (VISIBILITY_SECRET = -1). */
    val visibility: Int,
    val postTimeEpochMs: Long,
    val hasReplyAction: Boolean,
    /** `Notification.EXTRA_CALL_TYPE` (1 incoming, 2 ongoing, 3 screening) or null. */
    val callType: Int? = null,
    val usesChronometer: Boolean = false,
    val hasFullScreenIntent: Boolean = false,
    /** `Notification.when` (epoch ms, 0 if unset). */
    val whenEpochMs: Long = 0L,
)
