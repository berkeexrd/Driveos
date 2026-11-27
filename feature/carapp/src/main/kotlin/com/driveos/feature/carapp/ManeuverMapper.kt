package com.driveos.feature.carapp

import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import com.driveos.core.model.Maneuver
import com.driveos.core.model.ManeuverType
import com.driveos.core.model.SpeedUnit
import kotlin.math.roundToInt

/**
 * Pure mapper converting DriveOS domain navigation maneuvers and distances into
 * `androidx.car.app` template models (Mode D).
 */
object ManeuverMapper {

    fun toCarManeuverType(type: ManeuverType): Int = when (type) {
        ManeuverType.DEPART -> CarManeuver.TYPE_DEPART
        ManeuverType.STRAIGHT -> CarManeuver.TYPE_STRAIGHT
        ManeuverType.SLIGHT_LEFT -> CarManeuver.TYPE_TURN_SLIGHT_LEFT
        ManeuverType.SLIGHT_RIGHT -> CarManeuver.TYPE_TURN_SLIGHT_RIGHT
        ManeuverType.LEFT -> CarManeuver.TYPE_TURN_NORMAL_LEFT
        ManeuverType.RIGHT -> CarManeuver.TYPE_TURN_NORMAL_RIGHT
        ManeuverType.SHARP_LEFT -> CarManeuver.TYPE_TURN_SHARP_LEFT
        ManeuverType.SHARP_RIGHT -> CarManeuver.TYPE_TURN_SHARP_RIGHT
        ManeuverType.U_TURN -> CarManeuver.TYPE_U_TURN_LEFT
        ManeuverType.MERGE -> CarManeuver.TYPE_MERGE_SIDE_UNSPECIFIED
        ManeuverType.FORK_LEFT -> CarManeuver.TYPE_FORK_LEFT
        ManeuverType.FORK_RIGHT -> CarManeuver.TYPE_FORK_RIGHT
        ManeuverType.RAMP_LEFT -> CarManeuver.TYPE_OFF_RAMP_NORMAL_LEFT
        ManeuverType.RAMP_RIGHT -> CarManeuver.TYPE_OFF_RAMP_NORMAL_RIGHT
        ManeuverType.ROUNDABOUT -> CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        ManeuverType.ROUNDABOUT_EXIT -> CarManeuver.TYPE_ROUNDABOUT_EXIT_CCW
        ManeuverType.ARRIVE -> CarManeuver.TYPE_DESTINATION
        ManeuverType.UNKNOWN -> CarManeuver.TYPE_UNKNOWN
    }

    fun toCarManeuver(maneuver: Maneuver): CarManeuver {
        val carType = toCarManeuverType(maneuver.type)
        val builder = CarManeuver.Builder(carType)
        val exitNum = maneuver.exitNumber
        if (exitNum != null && exitNum > 0 && carType == CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW) {
            builder.setRoundaboutExitNumber(exitNum)
        }
        return builder.build()
    }

    /** Formats a meter distance into Car App Library [Distance] using metric or imperial units. */
    fun toCarDistance(meters: Double, unit: SpeedUnit = SpeedUnit.KPH): Distance {
        val safeMeters = meters.coerceAtLeast(0.0)
        return when (unit) {
            SpeedUnit.KPH -> when {
                safeMeters >= 10_000.0 -> Distance.create(safeMeters / 1_000.0, Distance.UNIT_KILOMETERS)
                safeMeters >= 1_000.0 -> Distance.create(safeMeters / 1_000.0, Distance.UNIT_KILOMETERS_P1)
                else -> Distance.create(safeMeters.roundToInt().toDouble(), Distance.UNIT_METERS)
            }
            SpeedUnit.MPH -> {
                val miles = safeMeters / 1609.344
                val feet = safeMeters * 3.28084
                when {
                    miles >= 10.0 -> Distance.create(miles, Distance.UNIT_MILES)
                    miles >= 0.2 -> Distance.create(miles, Distance.UNIT_MILES_P1)
                    else -> Distance.create(feet.roundToInt().toDouble(), Distance.UNIT_FEET)
                }
            }
        }
    }

    fun formatCue(maneuver: Maneuver): String =
        maneuver.instruction?.takeIf { it.isNotBlank() }
            ?: maneuver.streetName?.takeIf { it.isNotBlank() }
            ?: maneuver.type.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}
