package com.driveos.core.vehicle.ambient

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/** Polar condition when the sun does not rise or set on a given date. */
enum class PolarCondition { NONE, POLAR_DAY, POLAR_NIGHT }

/**
 * Sunrise/sunset for a date at a location. Times are epoch millis (UTC instants); null in polar conditions.
 */
data class SunTimes(val sunriseEpochMs: Long?, val sunsetEpochMs: Long?, val polar: PolarCondition) {
    /** True when [nowEpochMs] is outside the [sunriseEpochMs, sunsetEpochMs] window (or polar night). */
    fun isNight(nowEpochMs: Long): Boolean = when (polar) {
        PolarCondition.POLAR_DAY -> false
        PolarCondition.POLAR_NIGHT -> true
        PolarCondition.NONE -> nowEpochMs < sunriseEpochMs!! || nowEpochMs >= sunsetEpochMs!!
    }
}

/**
 * NOAA solar calculator (Meeus-based, as published by NOAA ESRL GML "General Solar Position Calculations" /
 * sunrise.js): official sunrise/sunset with the 90.833° zenith (refraction + solar disc). Accuracy ≈ ±1 min for
 * latitudes within ±72°. Longitude positive east. Pure / no network (A-021).
 */
object SolarCalculator {
    private const val ZENITH_OFFICIAL = 90.833

    fun sunTimes(date: LocalDate, latitude: Double, longitude: Double): SunTimes {
        val jd = julianDay(date.year, date.monthValue, date.dayOfMonth)
        val midnightUtcMs = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val rise = eventUtcMinutes(true, jd, latitude, longitude)
        val set = eventUtcMinutes(false, jd, latitude, longitude)
        if (rise == null || set == null) {
            val t = julianCentury(jd + 0.5 - longitude / 360.0)
            val decl = sunDeclination(t)
            // Sun never sets when it stays above the horizon at lower culmination.
            val polarDay = latitude * decl > 0 && abs(latitude) > 90.0 - abs(decl) - 0.833
            return SunTimes(null, null, if (polarDay) PolarCondition.POLAR_DAY else PolarCondition.POLAR_NIGHT)
        }
        return SunTimes(
            sunriseEpochMs = midnightUtcMs + (rise * 60_000.0).toLong(),
            sunsetEpochMs = midnightUtcMs + (set * 60_000.0).toLong(),
            polar = PolarCondition.NONE,
        )
    }

    /** Minutes after 00:00 UTC of the date (may be < 0 or > 1440 far from Greenwich), null if no event. */
    private fun eventUtcMinutes(rise: Boolean, jd: Double, lat: Double, lon: Double): Double? {
        val first = eventUtcMinutesAt(rise, jd, lat, lon) ?: return null
        // Second iteration at the approximate event time (NOAA refinement).
        return eventUtcMinutesAt(rise, jd + first / 1440.0, lat, lon)
    }

    private fun eventUtcMinutesAt(rise: Boolean, jd: Double, lat: Double, lon: Double): Double? {
        val t = julianCentury(jd)
        val eqTime = equationOfTimeMinutes(t)
        val decl = sunDeclination(t)
        val haArg = cos(rad(ZENITH_OFFICIAL)) / (cos(rad(lat)) * cos(rad(decl))) - tan(rad(lat)) * tan(rad(decl))
        if (haArg < -1.0 || haArg > 1.0) return null
        var ha = acos(haArg)
        if (!rise) ha = -ha
        val delta = lon + deg(ha)
        return 720.0 - 4.0 * delta - eqTime
    }

    internal fun julianDay(year: Int, month: Int, day: Int): Double {
        var y = year
        var m = month
        if (m <= 2) {
            y -= 1
            m += 12
        }
        val a = floor(y / 100.0)
        val b = 2 - a + floor(a / 4.0)
        return floor(365.25 * (y + 4716)) + floor(30.6001 * (m + 1)) + day + b - 1524.5
    }

    private fun julianCentury(jd: Double): Double = (jd - 2451545.0) / 36525.0

    private fun geomMeanLongSun(t: Double): Double {
        var l0 = 280.46646 + t * (36000.76983 + t * 0.0003032)
        l0 %= 360.0
        if (l0 < 0) l0 += 360.0
        return l0
    }

    private fun geomMeanAnomalySun(t: Double): Double = 357.52911 + t * (35999.05029 - 0.0001537 * t)

    private fun eccentricityEarthOrbit(t: Double): Double = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)

    private fun sunEqOfCenter(t: Double): Double {
        val m = rad(geomMeanAnomalySun(t))
        return sin(m) * (1.914602 - t * (0.004817 + 0.000014 * t)) +
            sin(2 * m) * (0.019993 - 0.000101 * t) +
            sin(3 * m) * 0.000289
    }

    private fun sunApparentLong(t: Double): Double {
        val trueLong = geomMeanLongSun(t) + sunEqOfCenter(t)
        val omega = 125.04 - 1934.136 * t
        return trueLong - 0.00569 - 0.00478 * sin(rad(omega))
    }

    private fun meanObliquityOfEcliptic(t: Double): Double {
        val seconds = 21.448 - t * (46.8150 + t * (0.00059 - t * 0.001813))
        return 23.0 + (26.0 + seconds / 60.0) / 60.0
    }

    private fun obliquityCorrection(t: Double): Double {
        val omega = 125.04 - 1934.136 * t
        return meanObliquityOfEcliptic(t) + 0.00256 * cos(rad(omega))
    }

    private fun sunDeclination(t: Double): Double {
        val sint = sin(rad(obliquityCorrection(t))) * sin(rad(sunApparentLong(t)))
        return deg(asin(sint))
    }

    private fun equationOfTimeMinutes(t: Double): Double {
        val epsilon = obliquityCorrection(t)
        val l0 = geomMeanLongSun(t)
        val e = eccentricityEarthOrbit(t)
        val m = geomMeanAnomalySun(t)
        var y = tan(rad(epsilon) / 2.0)
        y *= y
        val sin2l0 = sin(2.0 * rad(l0))
        val sinm = sin(rad(m))
        val cos2l0 = cos(2.0 * rad(l0))
        val sin4l0 = sin(4.0 * rad(l0))
        val sin2m = sin(2.0 * rad(m))
        val eTime = y * sin2l0 - 2.0 * e * sinm + 4.0 * e * y * sinm * cos2l0 -
            0.5 * y * y * sin4l0 - 1.25 * e * e * sin2m
        return deg(eTime) * 4.0
    }

    private fun rad(d: Double): Double = d * PI / 180.0

    private fun deg(r: Double): Double = r * 180.0 / PI
}

/**
 * Lux → night/day decision with hysteresis and dwell time so passing shadows/headlights don't flip the theme:
 * night when lux < [nightBelowLux] for [dwellMs], day when lux > [dayAboveLux] for [dwellMs].
 */
class LuxHysteresis(
    private val nightBelowLux: Float = 10f,
    private val dayAboveLux: Float = 40f,
    private val dwellMs: Long = 5_000L,
) {
    private var decided: Boolean? = null
    private var candidate: Boolean? = null
    private var candidateSince = 0L

    /** @return current decision (true = night) or null until the first stable reading. */
    fun update(lux: Float, nowMs: Long): Boolean? {
        val wanted: Boolean? = when {
            lux < nightBelowLux -> true
            lux > dayAboveLux -> false
            else -> null // in the dead band: keep the current decision
        }
        if (wanted == null || wanted == decided) {
            candidate = null
            return decided
        }
        if (candidate != wanted) {
            candidate = wanted
            candidateSince = nowMs
        }
        if (nowMs - candidateSince >= dwellMs || decided == null && nowMs - candidateSince >= dwellMs / 2) {
            decided = wanted
            candidate = null
        }
        return decided
    }
}
