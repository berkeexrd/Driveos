package com.driveos.core.media.session

import com.driveos.core.model.PlaybackStatus

/**
 * Plain description of one active media session, used to decide which one DriveOS controls.
 *
 * @property id caller-defined identity (e.g. index into the controller list)
 * @property order position in `MediaSessionManager.getActiveSessions` (0 = highest system priority)
 * @property lastActiveElapsedMs `SystemClock.elapsedRealtime` of the session's last playback-state change
 */
data class SessionCandidate(
    val id: Int,
    val packageName: String,
    val status: PlaybackStatus,
    val lastActiveElapsedMs: Long,
    val order: Int,
)

/**
 * Pure selection policy for the controlled session (ADR-011):
 * 1. the pinned package ([com.driveos.core.model.MediaRepository.selectSource]) if it still has a session
 *    (its best session by the rules below);
 * 2. otherwise a PLAYING session, 3. else a BUFFERING one, 4. else the most recently active one;
 * ties broken by most recent activity, then by system order.
 */
object ControllerSelector {

    fun select(candidates: List<SessionCandidate>, pinnedPackage: String?): SessionCandidate? {
        if (candidates.isEmpty()) return null
        if (pinnedPackage != null) {
            val pinned = candidates.filter { it.packageName == pinnedPackage }
            if (pinned.isNotEmpty()) return best(pinned)
        }
        return best(candidates)
    }

    private fun best(candidates: List<SessionCandidate>): SessionCandidate =
        candidates.minWith(
            compareBy<SessionCandidate> { rank(it.status) }
                .thenByDescending { it.lastActiveElapsedMs }
                .thenBy { it.order },
        )

    private fun rank(status: PlaybackStatus): Int = when (status) {
        PlaybackStatus.PLAYING -> 0
        PlaybackStatus.BUFFERING -> 1
        else -> 2
    }
}
