package com.driveos.core.media.comms

import com.driveos.core.model.CallState

/** Telephony-reported call status (TelephonyManager.CALL_STATE_*). */
enum class TelephonyCallStatus { IDLE, RINGING, OFFHOOK }

/** Telephony sample with the epoch time the status was entered. */
data class TelephonySample(val status: TelephonyCallStatus, val sinceEpochMs: Long)

/** A call as described by the dialer's CATEGORY_CALL notification. */
data class NotificationCall(val ringing: Boolean, val contactName: String?, val startedAtEpochMs: Long)

/**
 * Pure call-state policy. Telephony (when observable) is authoritative for RINGING/OFFHOOK; the dialer's call
 * notification supplies the display name and covers calls telephony does not see (e.g. Bluetooth HFP dialers on head
 * units, or API 31+ without READ_PHONE_STATE). Numbers are never available (no READ_CALL_LOG/READ_PHONE_STATE).
 */
object CallStateResolver {

    const val CALL_TYPE_INCOMING = 1
    const val CALL_TYPE_ONGOING = 2
    const val CALL_TYPE_SCREENING = 3
    const val CATEGORY_CALL = "call"

    fun resolve(
        telephony: TelephonySample?,
        listenerConnected: Boolean,
        notificationCall: NotificationCall?,
        unavailableReason: String,
    ): CallState {
        val name = notificationCall?.contactName
        if (telephony != null) {
            return when (telephony.status) {
                TelephonyCallStatus.RINGING -> CallState.Ringing(number = null, contactName = name)
                TelephonyCallStatus.OFFHOOK -> CallState.Active(
                    number = null,
                    contactName = name,
                    startedAtEpochMs = telephony.sinceEpochMs,
                )
                TelephonyCallStatus.IDLE -> notificationCall?.toState() ?: CallState.Idle
            }
        }
        if (listenerConnected) return notificationCall?.toState() ?: CallState.Idle
        return CallState.Unavailable(unavailableReason)
    }

    /**
     * Derives the current call from call-category notifications (newest wins). Ringing when CallStyle says
     * incoming/screening or a full-screen intent is present without a running chronometer; otherwise active.
     */
    fun fromNotifications(raws: List<RawNotification>): NotificationCall? {
        val call = raws
            .filter { it.category == CATEGORY_CALL || it.template?.endsWith("CallStyle") == true }
            .filterNot { it.isGroupSummary }
            // Live calls are ongoing (or CallStyle); this excludes missed-call notices that share CATEGORY_CALL.
            .filter { it.isOngoing || it.callType != null }
            .maxByOrNull { it.postTimeEpochMs }
            ?: return null
        val ringing = when (call.callType) {
            CALL_TYPE_INCOMING, CALL_TYPE_SCREENING -> true
            CALL_TYPE_ONGOING -> false
            else -> call.hasFullScreenIntent && !call.usesChronometer
        }
        val name = call.conversationTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: call.title?.trim()?.takeIf { it.isNotEmpty() }
        val started = call.whenEpochMs.takeIf { it > 0 } ?: call.postTimeEpochMs
        return NotificationCall(ringing = ringing, contactName = name, startedAtEpochMs = started)
    }

    private fun NotificationCall.toState(): CallState =
        if (ringing) CallState.Ringing(null, contactName) else CallState.Active(null, contactName, startedAtEpochMs)
}
