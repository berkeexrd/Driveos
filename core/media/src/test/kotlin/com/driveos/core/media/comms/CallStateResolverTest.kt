package com.driveos.core.media.comms

import com.driveos.core.model.CallState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CallStateResolverTest {
    private fun callNotif(
        callType: Int? = null,
        isOngoing: Boolean = true,
        hasFullScreen: Boolean = false,
        chronometer: Boolean = false,
        title: String? = "Deniz",
        postTime: Long = 10_000L,
    ) = RawNotification(
        key = "call-1",
        packageName = "com.android.dialer",
        appLabel = "Phone",
        category = CallStateResolver.CATEGORY_CALL,
        isGroupSummary = false,
        isOngoing = isOngoing,
        title = title,
        text = null,
        bigText = null,
        conversationTitle = null,
        isGroupConversation = false,
        messages = emptyList(),
        template = "android.app.Notification\$CallStyle",
        visibility = 0,
        postTimeEpochMs = postTime,
        hasReplyAction = false,
        callType = callType,
        usesChronometer = chronometer,
        hasFullScreenIntent = hasFullScreen,
        whenEpochMs = postTime,
    )

    @Test
    fun `extracts ringing and ongoing calls from notifications and ignores missed calls`() {
        val incoming = CallStateResolver.fromNotifications(listOf(callNotif(callType = CallStateResolver.CALL_TYPE_INCOMING)))
        assertThat(incoming?.ringing).isTrue()
        assertThat(incoming?.contactName).isEqualTo("Deniz")

        val ongoing = CallStateResolver.fromNotifications(listOf(callNotif(callType = CallStateResolver.CALL_TYPE_ONGOING)))
        assertThat(ongoing?.ringing).isFalse()

        val missed = CallStateResolver.fromNotifications(listOf(callNotif(callType = null, isOngoing = false)))
        assertThat(missed).isNull()
    }

    @Test
    fun `resolves telephony priority notification fallback and unavailable state`() {
        val notif = NotificationCall(ringing = false, contactName = "Deniz", startedAtEpochMs = 5_000L)

        val telephonyActive = CallStateResolver.resolve(
            telephony = TelephonySample(TelephonyCallStatus.OFFHOOK, 4_000L),
            listenerConnected = true,
            notificationCall = notif,
            unavailableReason = "need access",
        )
        assertThat(telephonyActive).isEqualTo(CallState.Active(number = null, contactName = "Deniz", startedAtEpochMs = 4_000L))

        val listenerOnly = CallStateResolver.resolve(
            telephony = null,
            listenerConnected = true,
            notificationCall = notif,
            unavailableReason = "need access",
        )
        assertThat(listenerOnly).isEqualTo(CallState.Active(number = null, contactName = "Deniz", startedAtEpochMs = 5_000L))

        val unavailable = CallStateResolver.resolve(
            telephony = null,
            listenerConnected = false,
            notificationCall = null,
            unavailableReason = "need access",
        )
        assertThat(unavailable).isEqualTo(CallState.Unavailable("need access"))
    }
}
