package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

/** Priority tier assigned by [NotificationPriorityFilter] without persisting message bodies. */
enum class NotificationPriority {
    /** Incoming calls, emergency / safety alerts. */
    CRITICAL,
    /** Messages from starred/favorite contacts or active navigation alerts. */
    HIGH,
    /** Regular messaging conversations. */
    NORMAL,
    /** Group chatter or low-urgency notifications. */
    LOW,
    /** Suppressed while driving or explicitly muted. */
    MUTED,
}

/** User-configurable on-device priority rules for distraction-safe notifications. */
@Immutable
data class NotificationFilterPolicy(
    val quietWhileMoving: Boolean = true,
    val alwaysAllowFavorites: Boolean = true,
    val allowCalls: Boolean = true,
    val allowNavigationAlerts: Boolean = true,
    val mutedPackages: Set<String> = emptySet(),
)

/** Evaluated notification with priority tier and suppression reason. */
@Immutable
data class PrioritizedNotification(
    val notification: MessageNotification,
    val priority: NotificationPriority,
    val suppressed: Boolean,
    val reason: String,
)

/**
 * On-device smart notification priority filter.
 *
 * Ranks notifications in memory (favorites > calls/navigation > messaging > other) and suppresses
 * low-priority distractions while [DrivingState.MOVING] without persisting notification content.
 */
interface NotificationPriorityFilter {
    val policy: StateFlow<NotificationFilterPolicy>

    fun updatePolicy(transform: (NotificationFilterPolicy) -> NotificationFilterPolicy)

    fun evaluate(
        notification: MessageNotification,
        favoriteNames: Set<String>,
        drivingState: DrivingState,
    ): PrioritizedNotification

    fun rank(
        notifications: List<MessageNotification>,
        favoriteNames: Set<String>,
        drivingState: DrivingState,
    ): List<PrioritizedNotification>
}
