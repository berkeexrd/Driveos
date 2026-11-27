package com.driveos.core.media.comms

import com.driveos.core.model.DrivingState
import com.driveos.core.model.MessageNotification
import com.driveos.core.model.NavApp
import com.driveos.core.model.NotificationFilterPolicy
import com.driveos.core.model.NotificationPriority
import com.driveos.core.model.NotificationPriorityFilter
import com.driveos.core.model.PrioritizedNotification
import java.text.Normalizer
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Deterministic, purely in-memory [NotificationPriorityFilter] (never persists notification content).
 *
 * Evaluation precedence:
 * 1. Package in `policy.mutedPackages` -> [NotificationPriority.MUTED] (`suppressed = true`).
 * 2. Call / emergency / dialer notification when `policy.allowCalls` -> [NotificationPriority.CRITICAL].
 * 3. Sender matches a favorite contact (case/diacritic-folded) when `policy.alwaysAllowFavorites` -> [NotificationPriority.HIGH].
 * 4. Known navigation app package when `policy.allowNavigationAlerts` -> [NotificationPriority.HIGH].
 * 5. Other messaging notifications: [NotificationPriority.NORMAL] while [DrivingState.PARKED];
 *    when [DrivingState.MOVING] or [DrivingState.UNKNOWN] and `policy.quietWhileMoving`, downgraded to
 *    [NotificationPriority.LOW] with `suppressed = true` ("Quiet while moving").
 */
@Singleton
class SmartNotificationPriorityFilter @Inject constructor() : NotificationPriorityFilter {

    private val _policy = MutableStateFlow(NotificationFilterPolicy())
    override val policy: StateFlow<NotificationFilterPolicy> = _policy.asStateFlow()

    override fun updatePolicy(transform: (NotificationFilterPolicy) -> NotificationFilterPolicy) {
        _policy.update(transform)
    }

    override fun evaluate(
        notification: MessageNotification,
        favoriteNames: Set<String>,
        drivingState: DrivingState,
    ): PrioritizedNotification {
        val currentPolicy = _policy.value
        val pkgLower = notification.appPackage.trim().lowercase(Locale.ROOT)

        // Rule 1: Explicitly muted package
        if (currentPolicy.mutedPackages.any { it.trim().equals(pkgLower, ignoreCase = true) }) {
            return PrioritizedNotification(
                notification = notification,
                priority = NotificationPriority.MUTED,
                suppressed = true,
                reason = "Muted package",
            )
        }

        // Rule 2: Call / emergency / dialer notification
        if (currentPolicy.allowCalls && isCallOrEmergency(notification, pkgLower)) {
            return PrioritizedNotification(
                notification = notification,
                priority = NotificationPriority.CRITICAL,
                suppressed = false,
                reason = "Call or emergency alert",
            )
        }

        // Rule 3: Favorite contact match (exact or group-chat sender prefix before " · ")
        if (currentPolicy.alwaysAllowFavorites && matchesFavorite(notification.sender, favoriteNames)) {
            return PrioritizedNotification(
                notification = notification,
                priority = NotificationPriority.HIGH,
                suppressed = false,
                reason = "Favorite contact",
            )
        }

        // Rule 4: Known navigation app alert
        if (currentPolicy.allowNavigationAlerts && pkgLower in NAVIGATION_PACKAGES) {
            return PrioritizedNotification(
                notification = notification,
                priority = NotificationPriority.HIGH,
                suppressed = false,
                reason = "Navigation alert",
            )
        }

        // Rule 5: Other messaging notifications (UNKNOWN is treated as MOVING per UxRestrictions)
        val isMovingOrUnknown = drivingState != DrivingState.PARKED
        if (isMovingOrUnknown && currentPolicy.quietWhileMoving) {
            return PrioritizedNotification(
                notification = notification,
                priority = NotificationPriority.LOW,
                suppressed = true,
                reason = "Quiet while moving",
            )
        }

        return PrioritizedNotification(
            notification = notification,
            priority = NotificationPriority.NORMAL,
            suppressed = false,
            reason = if (isMovingOrUnknown) "Messaging" else "Messaging while parked",
        )
    }

    override fun rank(
        notifications: List<MessageNotification>,
        favoriteNames: Set<String>,
        drivingState: DrivingState,
    ): List<PrioritizedNotification> = notifications
        .map { evaluate(it, favoriteNames, drivingState) }
        .sortedWith(
            compareBy<PrioritizedNotification> { it.priority.ordinal }
                .thenByDescending { it.notification.postedAtEpochMs },
        )

    private fun isCallOrEmergency(notification: MessageNotification, pkgLower: String): Boolean {
        if (pkgLower in CALL_AND_EMERGENCY_PACKAGES) return true
        if (CALL_PACKAGE_TOKENS.any { pkgLower.contains(it) }) return true
        val senderFolded = foldName(notification.sender)
        val previewFolded = foldName(notification.preview)
        return EMERGENCY_OR_CALL_PHRASES.any { phrase ->
            senderFolded.contains(phrase) || previewFolded.contains(phrase)
        }
    }

    private fun matchesFavorite(sender: String, favoriteNames: Set<String>): Boolean {
        if (favoriteNames.isEmpty() || sender.isBlank()) return false
        val normalizedFavorites = favoriteNames.mapNotNull { foldName(it).takeIf { f -> f.isNotEmpty() } }
        if (normalizedFavorites.isEmpty()) return false

        val fullSender = foldName(sender)
        if (fullSender in normalizedFavorites) return true

        // MessageExtractor formats group messages as "<sender> · <conversation>"
        val groupPrefix = sender.substringBefore(GROUP_SEPARATOR, missingDelimiterValue = "")
        if (groupPrefix.isNotEmpty()) {
            val prefixFolded = foldName(groupPrefix)
            if (prefixFolded in normalizedFavorites) return true
        }
        return false
    }

    private fun foldName(raw: String): String {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val collapsed = WHITESPACE.replace(nfc, " ").trim()
        val sb = StringBuilder(collapsed.length)
        for (ch in collapsed) {
            sb.append(
                when (ch) {
                    'İ', 'I', 'ı', 'i', 'î', 'Î', 'ï', 'Ï', 'í', 'Í' -> 'i'
                    'Ş', 'ş' -> 's'
                    'Ğ', 'ğ' -> 'g'
                    'Ü', 'ü', 'û', 'Û' -> 'u'
                    'Ö', 'ö', 'ô', 'Ô' -> 'o'
                    'Ç', 'ç' -> 'c'
                    else -> if (ch in 'A'..'Z') (ch.code + 32).toChar() else ch.lowercaseChar()
                },
            )
        }
        return sb.toString()
    }

    companion object {
        private const val GROUP_SEPARATOR = " · "
        private val WHITESPACE = Regex("\\s+")

        val NAVIGATION_PACKAGES: Set<String> = buildSet {
            NavApp.entries.forEach { app ->
                app.packageNames.forEach { add(it.lowercase(Locale.ROOT)) }
            }
            add("com.here.app.maps")
            add("com.sygic.aura")
            add("com.tomtom.gplay.navapp")
            add("com.mapfactor.navigator")
            add("com.driveos.app")
            add("com.driveos.automotive")
        }

        private val CALL_AND_EMERGENCY_PACKAGES: Set<String> = setOf(
            "com.android.dialer",
            "com.google.android.dialer",
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.android.incallui",
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.cellbroadcastreceiver",
            "com.google.android.cellbroadcastreceiver",
            "com.android.emergency",
            "com.google.android.apps.safetyhub",
        )

        private val CALL_PACKAGE_TOKENS: List<String> = listOf(
            "dialer",
            "incallui",
            "telecom",
            "cellbroadcast",
            "emergency",
            "safetyhub",
        )

        private val EMERGENCY_OR_CALL_PHRASES: List<String> = listOf(
            "incoming call",
            "missed call",
            "emergency alert",
            "amber alert",
            "gelen arama",
            "cevapsiz arama",
            "acil durum",
        )
    }
}
