package com.driveos.core.map.voice

import com.driveos.core.map.settings.VoiceDetailLevel
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.NavigationState

/** Warm acoustic chime played ahead of or instead of speech guidance. */
enum class ChimeKind(val assetPath: String) {
    TURN("voice/chimes/chime_turn.m4a"),
    REROUTE("voice/chimes/chime_reroute.m4a"),
    ARRIVE("voice/chimes/chime_arrive.m4a"),
}

/** Distance stage for a turn-by-turn announcement so each maneuver speaks cleanly once per stage. */
enum class AnnouncementStage { FAR_500, NEAR_200, IMMEDIATE_NOW }

/** Single planned voice guidance prompt carrying both a bundled Neural AI clip ID and full street-name text. */
data class NavigationAnnouncement(
    val clipId: String,
    val chime: ChimeKind,
    val spokenText: String,
    val isTurkish: Boolean,
)

/**
 * Pure, unit-tested state machine deciding *when* and *what* DriveOS announces during turn-by-turn guidance.
 * Prevents duplicate announcements, adapts verbosity to [VoiceDetailLevel], and rate-limits off-route cues.
 */
class NavigationAnnouncementPlanner {
    private var lastManeuverKey: String? = null
    private val spokenStages = HashSet<AnnouncementStage>()
    private var lastRerouteElapsedMs: Long = Long.MIN_VALUE
    private var announcedArrival: Boolean = false

    fun reset() {
        lastManeuverKey = null
        spokenStages.clear()
        lastRerouteElapsedMs = Long.MIN_VALUE
        announcedArrival = false
    }

    fun onRouteStarted(
        isTurkish: Boolean,
        detail: VoiceDetailLevel = VoiceDetailLevel.DETAILED,
    ): NavigationAnnouncement? {
        reset()
        if (detail == VoiceDetailLevel.MINIMAL) return null
        return NavigationAnnouncement(
            clipId = "route_start",
            chime = ChimeKind.TURN,
            spokenText = if (isTurkish) {
                "Rota başlatıldı. İyi yolculuklar."
            } else {
                "Route started. Have a safe drive."
            },
            isTurkish = isTurkish,
        )
    }

    fun onOffRoute(nowElapsedMs: Long, isTurkish: Boolean): NavigationAnnouncement? {
        if (lastRerouteElapsedMs != Long.MIN_VALUE && nowElapsedMs - lastRerouteElapsedMs < REROUTE_COOLDOWN_MS) {
            return null
        }
        lastRerouteElapsedMs = nowElapsedMs
        return NavigationAnnouncement(
            clipId = "rerouting",
            chime = ChimeKind.REROUTE,
            spokenText = if (isTurkish) {
                "Rotadan çıkıldı. Yeni rota hesaplanıyor."
            } else {
                "Off route. Recalculating."
            },
            isTurkish = isTurkish,
        )
    }

    fun onArrived(destinationLabel: String?, isTurkish: Boolean): NavigationAnnouncement? {
        if (announcedArrival) return null
        announcedArrival = true
        val label = destinationLabel?.trim().orEmpty()
        val spoken = when {
            isTurkish && label.isNotEmpty() -> "$label hedefinize ulaştınız."
            isTurkish -> "Hedefinize ulaştınız."
            label.isNotEmpty() -> "You have arrived at $label."
            else -> "You have arrived at your destination."
        }
        return NavigationAnnouncement(
            clipId = "arrived",
            chime = ChimeKind.ARRIVE,
            spokenText = spoken,
            isTurkish = isTurkish,
        )
    }

    fun onProgress(
        active: NavigationState.Active,
        isTurkish: Boolean,
        detail: VoiceDetailLevel = VoiceDetailLevel.DETAILED,
    ): NavigationAnnouncement? {
        val m = active.nextManeuver ?: return null
        val dist = active.distanceToNextManeuverMeters ?: return null
        if (m.type == ManeuverType.DEPART || m.type == ManeuverType.ARRIVE) return null
        // In minimal/standard mode, skip noisy "continue straight" chatter.
        if (detail != VoiceDetailLevel.DETAILED && m.type == ManeuverType.STRAIGHT) return null

        val key = "${active.nextManeuverIndex}|${m.type.name}|${m.streetName.orEmpty()}|${m.exitNumber ?: 0}"
        if (key != lastManeuverKey) {
            lastManeuverKey = key
            spokenStages.clear()
        }

        val allowFarStage = when (detail) {
            VoiceDetailLevel.MINIMAL -> false
            VoiceDetailLevel.STANDARD -> m.type in HIGH_SPEED_FAR_MANEUVERS
            VoiceDetailLevel.DETAILED -> true
        }

        val stage = when {
            dist <= IMMEDIATE_THRESHOLD_M && AnnouncementStage.IMMEDIATE_NOW !in spokenStages -> AnnouncementStage.IMMEDIATE_NOW
            dist in NEAR_MIN_M..NEAR_MAX_M && AnnouncementStage.NEAR_200 !in spokenStages -> AnnouncementStage.NEAR_200
            allowFarStage && dist in FAR_MIN_M..FAR_MAX_M && AnnouncementStage.FAR_500 !in spokenStages -> AnnouncementStage.FAR_500
            else -> return null
        }
        spokenStages += stage
        val includeStreet = detail != VoiceDetailLevel.MINIMAL
        return buildTurnAnnouncement(m, stage, isTurkish, includeStreet = includeStreet)
    }

    companion object {
        private const val FAR_MIN_M = 420.0
        private const val FAR_MAX_M = 650.0
        private const val NEAR_MIN_M = 150.0
        private const val NEAR_MAX_M = 270.0
        private const val IMMEDIATE_THRESHOLD_M = 65.0
        private const val REROUTE_COOLDOWN_MS = 15_000L

        private val HIGH_SPEED_FAR_MANEUVERS = setOf(
            ManeuverType.RAMP_LEFT,
            ManeuverType.RAMP_RIGHT,
            ManeuverType.FORK_LEFT,
            ManeuverType.FORK_RIGHT,
            ManeuverType.MERGE,
            ManeuverType.ROUNDABOUT,
            ManeuverType.ROUNDABOUT_EXIT,
        )

        fun sampleAnnouncement(isTurkish: Boolean): NavigationAnnouncement = NavigationAnnouncement(
            clipId = "dist_200_right",
            chime = ChimeKind.TURN,
            spokenText = if (isTurkish) {
                "İki yüz metre sonra sağa dönün."
            } else {
                "In two hundred meters, turn right."
            },
            isTurkish = isTurkish,
        )

        internal fun buildTurnAnnouncement(
            maneuver: Maneuver,
            stage: AnnouncementStage,
            isTurkish: Boolean,
            includeStreet: Boolean = true,
        ): NavigationAnnouncement {
            val suffix = clipSuffix(maneuver.type)
            val clipId = when (stage) {
                AnnouncementStage.FAR_500 -> "dist_500_$suffix"
                AnnouncementStage.NEAR_200 -> "dist_200_$suffix"
                AnnouncementStage.IMMEDIATE_NOW -> {
                    val exit = maneuver.exitNumber
                    if ((maneuver.type == ManeuverType.ROUNDABOUT || maneuver.type == ManeuverType.ROUNDABOUT_EXIT) &&
                        exit != null && exit in 1..4
                    ) {
                        "now_roundabout_$exit"
                    } else {
                        "now_$suffix"
                    }
                }
            }
            val spoken = buildSpokenText(maneuver, stage, isTurkish, includeStreet)
            return NavigationAnnouncement(
                clipId = clipId,
                chime = ChimeKind.TURN,
                spokenText = spoken,
                isTurkish = isTurkish,
            )
        }

        private fun clipSuffix(type: ManeuverType): String = when (type) {
            ManeuverType.LEFT, ManeuverType.SHARP_LEFT -> "left"
            ManeuverType.RIGHT, ManeuverType.SHARP_RIGHT -> "right"
            ManeuverType.SLIGHT_LEFT, ManeuverType.FORK_LEFT -> "slight_left"
            ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK_RIGHT -> "slight_right"
            ManeuverType.U_TURN -> "uturn"
            ManeuverType.ROUNDABOUT, ManeuverType.ROUNDABOUT_EXIT -> "roundabout"
            ManeuverType.RAMP_LEFT -> "ramp_left"
            ManeuverType.RAMP_RIGHT -> "ramp_right"
            ManeuverType.MERGE -> "merge"
            else -> "straight"
        }

        private fun buildSpokenText(
            maneuver: Maneuver,
            stage: AnnouncementStage,
            isTurkish: Boolean,
            includeStreet: Boolean,
        ): String {
            val street = if (includeStreet) maneuver.streetName?.trim()?.takeIf { it.isNotEmpty() } else null
            if (isTurkish) {
                val distPrefix = when (stage) {
                    AnnouncementStage.FAR_500 -> "500 metre sonra "
                    AnnouncementStage.NEAR_200 -> "200 metre sonra "
                    AnnouncementStage.IMMEDIATE_NOW -> "Şimdi "
                }
                val streetClause = street?.let { "$it yönüne " } ?: ""
                val action = when (maneuver.type) {
                    ManeuverType.LEFT, ManeuverType.SHARP_LEFT -> "${streetClause}sola dönün."
                    ManeuverType.RIGHT, ManeuverType.SHARP_RIGHT -> "${streetClause}sağa dönün."
                    ManeuverType.SLIGHT_LEFT, ManeuverType.FORK_LEFT -> "${streetClause}hafif sola yönelin."
                    ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK_RIGHT -> "${streetClause}hafif sağa yönelin."
                    ManeuverType.U_TURN -> "U dönüşü yapın."
                    ManeuverType.ROUNDABOUT, ManeuverType.ROUNDABOUT_EXIT -> {
                        val exitOrd = when (maneuver.exitNumber) {
                            1 -> "birinci "
                            2 -> "ikinci "
                            3 -> "üçüncü "
                            4 -> "dördüncü "
                            else -> ""
                        }
                        "döner kavşaktan ${exitOrd}çıkıştan çıkın."
                    }
                    ManeuverType.RAMP_LEFT -> "${streetClause}soldaki çıkıştan ayrılın."
                    ManeuverType.RAMP_RIGHT -> "${streetClause}sağdaki çıkıştan ayrılın."
                    ManeuverType.MERGE -> "${streetClause}yola katılın."
                    else -> "${streetClause}düz devam edin."
                }
                return "$distPrefix$action"
            } else {
                val distPrefix = when (stage) {
                    AnnouncementStage.FAR_500 -> "In 500 meters, "
                    AnnouncementStage.NEAR_200 -> "In 200 meters, "
                    AnnouncementStage.IMMEDIATE_NOW -> ""
                }
                val onto = street?.let { " onto $it" } ?: ""
                val nowSuffix = if (stage == AnnouncementStage.IMMEDIATE_NOW) " now" else ""
                val action = when (maneuver.type) {
                    ManeuverType.LEFT, ManeuverType.SHARP_LEFT -> "turn left$onto$nowSuffix."
                    ManeuverType.RIGHT, ManeuverType.SHARP_RIGHT -> "turn right$onto$nowSuffix."
                    ManeuverType.SLIGHT_LEFT, ManeuverType.FORK_LEFT -> "keep left$onto."
                    ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK_RIGHT -> "keep right$onto."
                    ManeuverType.U_TURN -> "make a U-turn$nowSuffix."
                    ManeuverType.ROUNDABOUT, ManeuverType.ROUNDABOUT_EXIT -> {
                        val exitWord = when (maneuver.exitNumber) {
                            1 -> "the first exit"
                            2 -> "the second exit"
                            3 -> "the third exit"
                            4 -> "the fourth exit"
                            else -> "the exit"
                        }
                        "take $exitWord at the roundabout$onto."
                    }
                    ManeuverType.RAMP_LEFT -> "take the left exit$onto$nowSuffix."
                    ManeuverType.RAMP_RIGHT -> "take the right exit$onto$nowSuffix."
                    ManeuverType.MERGE -> "merge$onto$nowSuffix."
                    else -> "continue straight$onto."
                }
                val raw = "$distPrefix$action"
                return raw.replaceFirstChar { it.uppercaseChar() }
            }
        }
    }
}
