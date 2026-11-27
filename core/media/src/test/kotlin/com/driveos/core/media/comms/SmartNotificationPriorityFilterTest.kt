package com.driveos.core.media.comms

import com.driveos.core.model.DrivingState
import com.driveos.core.model.MessageNotification
import com.driveos.core.model.NotificationPriority
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SmartNotificationPriorityFilterTest {

    private fun notification(
        key: String = "k1",
        appPackage: String = "com.whatsapp",
        appLabel: String = "WhatsApp",
        sender: String = "Bob",
        preview: String = "Hey there",
        postedAtEpochMs: Long = 1_000L,
        canReply: Boolean = true,
    ) = MessageNotification(
        key = key,
        appPackage = appPackage,
        appLabel = appLabel,
        sender = sender,
        preview = preview,
        postedAtEpochMs = postedAtEpochMs,
        canReply = canReply,
    )

    @Test
    fun `muted package always evaluates to MUTED and suppressed even for favorites or calls`() {
        val filter = SmartNotificationPriorityFilter()
        filter.updatePolicy { it.copy(mutedPackages = setOf("com.whatsapp", "com.google.android.dialer")) }

        val favMsg = filter.evaluate(
            notification(appPackage = "com.whatsapp", sender = "Mom"),
            favoriteNames = setOf("Mom"),
            drivingState = DrivingState.PARKED,
        )
        assertThat(favMsg.priority).isEqualTo(NotificationPriority.MUTED)
        assertThat(favMsg.suppressed).isTrue()

        val mutedCall = filter.evaluate(
            notification(appPackage = "com.google.android.dialer", sender = "Emergency"),
            favoriteNames = emptySet(),
            drivingState = DrivingState.MOVING,
        )
        assertThat(mutedCall.priority).isEqualTo(NotificationPriority.MUTED)
        assertThat(mutedCall.suppressed).isTrue()
    }

    @Test
    fun `call and emergency notifications evaluate to CRITICAL when allowCalls is enabled`() {
        val filter = SmartNotificationPriorityFilter()

        val dialer = filter.evaluate(
            notification(appPackage = "com.google.android.dialer", appLabel = "Phone", sender = "Alice", preview = "Incoming call"),
            favoriteNames = emptySet(),
            drivingState = DrivingState.MOVING,
        )
        assertThat(dialer.priority).isEqualTo(NotificationPriority.CRITICAL)
        assertThat(dialer.suppressed).isFalse()

        val emergency = filter.evaluate(
            notification(appPackage = "com.google.android.cellbroadcastreceiver", appLabel = "Alerts", sender = "Alert", preview = "Weather warning"),
            favoriteNames = emptySet(),
            drivingState = DrivingState.MOVING,
        )
        assertThat(emergency.priority).isEqualTo(NotificationPriority.CRITICAL)
        assertThat(emergency.suppressed).isFalse()

        // When allowCalls is disabled, dialer falls through to regular messaging rules
        filter.updatePolicy { it.copy(allowCalls = false) }
        val disabled = filter.evaluate(
            notification(appPackage = "com.google.android.dialer", appLabel = "Phone", sender = "Alice", preview = "Missed call"),
            favoriteNames = emptySet(),
            drivingState = DrivingState.MOVING,
        )
        assertThat(disabled.priority).isEqualTo(NotificationPriority.LOW)
        assertThat(disabled.suppressed).isTrue()
    }

    @Test
    fun `favorite contact bypasses quiet-while-moving with case and diacritic folding and group prefix support`() {
        val filter = SmartNotificationPriorityFilter()

        val exactTurkish = filter.evaluate(
            notification(sender = "çağrı yılmaz"),
            favoriteNames = setOf("Çağrı Yılmaz"),
            drivingState = DrivingState.MOVING,
        )
        assertThat(exactTurkish.priority).isEqualTo(NotificationPriority.HIGH)
        assertThat(exactTurkish.suppressed).isFalse()

        val groupSender = filter.evaluate(
            notification(sender = "Mom · Family Chat"),
            favoriteNames = setOf("MOM"),
            drivingState = DrivingState.MOVING,
        )
        assertThat(groupSender.priority).isEqualTo(NotificationPriority.HIGH)
        assertThat(groupSender.suppressed).isFalse()

        // When alwaysAllowFavorites is disabled, favorite is suppressed while moving
        filter.updatePolicy { it.copy(alwaysAllowFavorites = false) }
        val suppressedFav = filter.evaluate(
            notification(sender = "Mom"),
            favoriteNames = setOf("Mom"),
            drivingState = DrivingState.MOVING,
        )
        assertThat(suppressedFav.priority).isEqualTo(NotificationPriority.LOW)
        assertThat(suppressedFav.suppressed).isTrue()
    }

    @Test
    fun `known navigation app packages evaluate to HIGH when allowNavigationAlerts is enabled`() {
        val filter = SmartNotificationPriorityFilter()

        for (pkg in listOf("com.google.android.apps.maps", "com.waze", "ru.yandex.yandexnavi", "net.osmand.plus")) {
            val res = filter.evaluate(
                notification(appPackage = pkg, sender = "Navigation", preview = "Accident ahead"),
                favoriteNames = emptySet(),
                drivingState = DrivingState.MOVING,
            )
            assertThat(res.priority).isEqualTo(NotificationPriority.HIGH)
            assertThat(res.suppressed).isFalse()
        }

        filter.updatePolicy { it.copy(allowNavigationAlerts = false) }
        val disabled = filter.evaluate(
            notification(appPackage = "com.waze", sender = "Waze", preview = "Traffic jam"),
            favoriteNames = emptySet(),
            drivingState = DrivingState.MOVING,
        )
        assertThat(disabled.priority).isEqualTo(NotificationPriority.LOW)
        assertThat(disabled.suppressed).isTrue()
    }

    @Test
    fun `regular messaging respects parked vs moving and unknown states and quietWhileMoving policy`() {
        val filter = SmartNotificationPriorityFilter()
        val msg = notification(sender = "Coworker", preview = "Lunch?")

        val parked = filter.evaluate(msg, emptySet(), DrivingState.PARKED)
        assertThat(parked.priority).isEqualTo(NotificationPriority.NORMAL)
        assertThat(parked.suppressed).isFalse()

        val moving = filter.evaluate(msg, emptySet(), DrivingState.MOVING)
        assertThat(moving.priority).isEqualTo(NotificationPriority.LOW)
        assertThat(moving.suppressed).isTrue()
        assertThat(moving.reason).isEqualTo("Quiet while moving")

        // UNKNOWN driving state must be treated conservatively as MOVING
        val unknown = filter.evaluate(msg, emptySet(), DrivingState.UNKNOWN)
        assertThat(unknown.priority).isEqualTo(NotificationPriority.LOW)
        assertThat(unknown.suppressed).isTrue()
        assertThat(unknown.reason).isEqualTo("Quiet while moving")

        // Turning off quietWhileMoving keeps regular messages NORMAL and visible while moving
        filter.updatePolicy { it.copy(quietWhileMoving = false) }
        val allowedMoving = filter.evaluate(msg, emptySet(), DrivingState.MOVING)
        assertThat(allowedMoving.priority).isEqualTo(NotificationPriority.NORMAL)
        assertThat(allowedMoving.suppressed).isFalse()
    }

    @Test
    fun `rank orders by priority ordinal ascending then postedAtEpochMs descending`() {
        val filter = SmartNotificationPriorityFilter()
        filter.updatePolicy { it.copy(mutedPackages = setOf("com.spam.chat")) }

        val mutedNewest = notification(key = "muted", appPackage = "com.spam.chat", sender = "Promo", postedAtEpochMs = 9_000L)
        val regularNewer = notification(key = "reg2", sender = "Dan", postedAtEpochMs = 8_000L)
        val regularOlder = notification(key = "reg1", sender = "Eve", postedAtEpochMs = 2_000L)
        val favOlder = notification(key = "fav1", sender = "Mom", postedAtEpochMs = 3_000L)
        val navNewer = notification(key = "nav1", appPackage = "com.waze", sender = "Waze", postedAtEpochMs = 7_000L)
        val callOldest = notification(key = "call1", appPackage = "com.google.android.dialer", sender = "Boss", postedAtEpochMs = 1_000L)

        // While PARKED: CRITICAL (call1) -> HIGH (nav1 7000, fav1 3000) -> NORMAL (reg2 8000, reg1 2000) -> MUTED (muted 9000)
        val rankedParked = filter.rank(
            notifications = listOf(mutedNewest, regularOlder, favOlder, callOldest, regularNewer, navNewer),
            favoriteNames = setOf("Mom"),
            drivingState = DrivingState.PARKED,
        )
        assertThat(rankedParked.map { it.notification.key })
            .containsExactly("call1", "nav1", "fav1", "reg2", "reg1", "muted")
            .inOrder()
        assertThat(rankedParked.map { it.priority }).containsExactly(
            NotificationPriority.CRITICAL,
            NotificationPriority.HIGH,
            NotificationPriority.HIGH,
            NotificationPriority.NORMAL,
            NotificationPriority.NORMAL,
            NotificationPriority.MUTED,
        ).inOrder()

        // While MOVING: regular messages drop to LOW & suppressed, favorites/nav/calls stay non-suppressed at top
        val rankedMoving = filter.rank(
            notifications = listOf(mutedNewest, regularOlder, favOlder, callOldest, regularNewer, navNewer),
            favoriteNames = setOf("Mom"),
            drivingState = DrivingState.MOVING,
        )
        val visibleWhileMoving = rankedMoving.filterNot { it.suppressed }.map { it.notification.key }
        assertThat(visibleWhileMoving).containsExactly("call1", "nav1", "fav1").inOrder()
    }
}
