package com.driveos.core.vehicle.location

import com.driveos.core.model.GeoPoint
import com.driveos.core.model.Gear
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.VehicleState
import com.driveos.core.vehicle.util.GeoMath
import kotlin.math.max

/**
 * Pure GNSS(+OBD) fusion pipeline. Not thread-safe: feed from a single coroutine.
 *
 * - Provider arbitration: GPS fixes always accepted; network/fused fixes only when GPS has been silent for
 *   [gpsSilenceMs] (tunnel, cold start) and the fix is not older than the last accepted one.
 * - Speed: provider `Location.speed` when present; otherwise haversine delta between consecutive accepted fixes
 *   (displacements inside the combined accuracy radius count as stationary, preventing GPS-jitter "creep").
 * - Heading: circular EMA of course over ground; frozen while slower than [headingMinSpeedKph].
 * - Gear: inferred only (no vehicle bus): D while moving, P after sustained standstill. R is unknowable.
 * - OBD speed overrides GNSS speed when a fresh reading exists ([SpeedSource.OBD]).
 */
class VehicleFusion(
    private val gpsSilenceMs: Long = 4_000L,
    private val headingMinSpeedKph: Float = 3f,
    private val headingAlpha: Double = 0.35,
    private val gear: GearInference = GearInference(),
) {
    private var lastAccepted: LocationFix? = null
    private var pendingOutlier: LocationFix? = null
    private var lastGpsElapsed: Long = Long.MIN_VALUE
    private var smoothedHeading: Double? = null
    private var gnssSpeedKph: Float? = null
    private var obdSpeedKph: Float? = null
    private var obdElapsed: Long = Long.MIN_VALUE

    /** Feeds a location fix. Returns false if the fix was rejected by provider arbitration or quality filtering. */
    fun onFix(fix: LocationFix): Boolean {
        val prev = lastAccepted
        val hadGps = lastGpsElapsed != Long.MIN_VALUE
        if (fix.isGps) {
            // Reject badly degraded multipath GPS fixes while we still have a fresh accurate fix.
            val prevAccurateAndFresh = prev != null &&
                prev.isGps &&
                (prev.accuracyM ?: 0f) <= GOOD_GPS_ACCURACY_M &&
                fix.elapsedMs - prev.elapsedMs <= DEGRADED_GPS_GUARD_MS
            if (prevAccurateAndFresh && (fix.accuracyM ?: 0f) > MAX_GPS_ACCURACY_M) {
                return false
            }
            lastGpsElapsed = fix.elapsedMs
        } else {
            val gpsRecent = hadGps && fix.elapsedMs - lastGpsElapsed < gpsSilenceMs
            if (gpsRecent) return false
            // Never let a coarse cell-tower/Wi-Fi fix (e.g. 500 m radius) hijack a locked GPS position.
            if (hadGps && (fix.accuracyM ?: Float.MAX_VALUE) > MAX_FALLBACK_ACCURACY_M) {
                return false
            }
        }
        if (prev != null && fix.elapsedMs < prev.elapsedMs) return false
        if (prev != null && fix.elapsedMs == prev.elapsedMs && fix.lat == prev.lat && fix.lon == prev.lon) return false

        // Single-fix multipath teleport guard: reject impossible instantaneous jumps unless a second fix confirms.
        if (prev != null) {
            val dtMs = fix.elapsedMs - prev.elapsedMs
            if (dtMs in OUTLIER_MIN_DT_MS..OUTLIER_MAX_DT_MS) {
                val jumpM = GeoMath.haversineMeters(prev.lat, prev.lon, fix.lat, fix.lon)
                val impliedKph = (jumpM / (dtMs / 1000.0) * 3.6).toFloat()
                val plausibleMaxKph = max((gnssSpeedKph ?: 50f) + OUTLIER_SPEED_MARGIN_KPH, OUTLIER_MIN_FLOOR_KPH)
                if (jumpM > OUTLIER_MIN_JUMP_M && impliedKph > plausibleMaxKph) {
                    val pending = pendingOutlier
                    val confirmedByPending = pending != null &&
                        fix.elapsedMs > pending.elapsedMs &&
                        fix.elapsedMs - pending.elapsedMs <= OUTLIER_MAX_DT_MS &&
                        (GeoMath.haversineMeters(pending.lat, pending.lon, fix.lat, fix.lon) /
                            ((fix.elapsedMs - pending.elapsedMs) / 1000.0) * 3.6) <= OUTLIER_MIN_FLOOR_KPH
                    if (!confirmedByPending) {
                        pendingOutlier = fix
                        return false
                    }
                }
            }
        }
        pendingOutlier = null

        val rawSpeedKph = estimateSpeedKph(prev, fix)
        val effectiveFix = filterPosition(prev, fix, rawSpeedKph)
        gnssSpeedKph = smoothSpeed(gnssSpeedKph, rawSpeedKph)
        updateHeading(prev, effectiveFix, gnssSpeedKph)
        lastAccepted = effectiveFix
        return true
    }

    /** Feeds an OBD speed sample (kph) taken at [elapsedMs]. */
    fun onObdSpeed(speedKph: Int?, elapsedMs: Long) {
        if (speedKph == null) return
        obdSpeedKph = speedKph.toFloat().coerceAtLeast(0f)
        obdElapsed = elapsedMs
    }

    fun clearObd() {
        obdSpeedKph = null
        obdElapsed = Long.MIN_VALUE
    }

    /** Builds the fused state as of [nowElapsedMs]. */
    fun state(nowElapsedMs: Long): VehicleState {
        val fix = lastAccepted
        val obdFresh = obdSpeedKph != null && nowElapsedMs - obdElapsed <= OBD_MAX_AGE_MS
        val fixFresh = fix != null && nowElapsedMs - fix.elapsedMs <= FIX_MAX_AGE_MS
        val speed: Float?
        val source: SpeedSource
        when {
            obdFresh -> {
                speed = obdSpeedKph
                source = SpeedSource.OBD
            }
            fixFresh && gnssSpeedKph != null -> {
                speed = gnssSpeedKph
                source = SpeedSource.GPS
            }
            else -> {
                speed = null
                source = SpeedSource.NONE
            }
        }
        val inferredGear = gear.update(speed, nowElapsedMs)
        if (fix == null && speed == null) return VehicleState.Unknown
        val timestamp = max(fix?.timeMs ?: 0L, 0L)
        return VehicleState(
            speedKph = speed,
            speedSource = source,
            gear = inferredGear,
            gearInferred = inferredGear != Gear.UNKNOWN,
            headingDeg = smoothedHeading?.toFloat(),
            location = fix?.let { GeoPoint(it.lat.coerceIn(-90.0, 90.0), it.lon.coerceIn(-180.0, 180.0)) },
            accuracyM = fix?.accuracyM,
            timestampMs = timestamp,
        )
    }

    private fun filterPosition(prev: LocationFix?, fix: LocationFix, rawSpeedKph: Float?): LocationFix {
        if (prev == null) return fix
        val dtMs = fix.elapsedMs - prev.elapsedMs
        if (dtMs <= 0L) return fix
        val distM = GeoMath.haversineMeters(prev.lat, prev.lon, fix.lat, fix.lon)

        // Stationary GPS-drift anchor: prevent the car icon from wandering/hopping around traffic lights.
        val providerStopped = fix.speedMps == null || fix.speedMps < STATIONARY_SPEED_MPS
        val speedStopped = (rawSpeedKph ?: 0f) < STATIONARY_SPEED_KPH && (gnssSpeedKph ?: 0f) < STATIONARY_SPEED_KPH
        if (providerStopped && speedStopped) {
            val anchorRadiusM = ((fix.accuracyM ?: 8f) * 0.65).coerceIn(STATIONARY_MIN_RADIUS_M, STATIONARY_MAX_RADIUS_M)
            if (distM <= anchorRadiusM) {
                return fix.copy(lat = prev.lat, lon = prev.lon)
            }
        }

        // Accuracy-weighted light smoothing only for noisy fixes (crisp <= 14 m GPS passes through untouched).
        val acc = fix.accuracyM ?: 0f
        if (acc > NOISY_GPS_ACCURACY_M && dtMs in 200L..2_500L && distM < 80.0) {
            val alpha = if (acc > VERY_NOISY_GPS_ACCURACY_M) 0.70 else 0.84
            val lat = prev.lat + (fix.lat - prev.lat) * alpha
            val lon = prev.lon + (fix.lon - prev.lon) * alpha
            return fix.copy(lat = lat, lon = lon)
        }
        return fix
    }

    private fun smoothSpeed(prevKph: Float?, rawKph: Float?): Float? {
        if (rawKph == null) return prevKph
        if (rawKph < 1.0f || prevKph == null || prevKph < 1.0f) return rawKph
        return prevKph + (rawKph - prevKph) * SPEED_EMA_ALPHA
    }

    private fun estimateSpeedKph(prev: LocationFix?, fix: LocationFix): Float? {
        val reportedMps = fix.speedMps
        if (reportedMps != null && reportedMps >= 0.4f) {
            return (reportedMps * 3.6f).coerceIn(0f, MAX_PLAUSIBLE_KPH)
        }
        if (prev != null) {
            val dtMs = fix.elapsedMs - prev.elapsedMs
            if (dtMs in 400L..15_000L) {
                val d = GeoMath.haversineMeters(prev.lat, prev.lon, fix.lat, fix.lon)
                val noise = ((prev.accuracyM ?: 10f) + (fix.accuracyM ?: 10f)) * 0.5
                val moveThreshold = max(noise, 6.0)
                if (d > moveThreshold) {
                    val kph = (d / (dtMs / 1000.0) * 3.6).toFloat()
                    if (kph <= MAX_PLAUSIBLE_KPH) return kph
                } else if (reportedMps == null) {
                    return 0f
                }
            }
        }
        return reportedMps?.let { (it * 3.6f).coerceIn(0f, MAX_PLAUSIBLE_KPH) }
    }

    private fun updateHeading(prev: LocationFix?, fix: LocationFix, speedKph: Float?) {
        if (speedKph == null || speedKph < headingMinSpeedKph) return // keep last heading while (nearly) stopped
        val raw: Double = fix.bearingDeg?.toDouble() ?: run {
            if (prev == null) return
            val d = GeoMath.haversineMeters(prev.lat, prev.lon, fix.lat, fix.lon)
            if (d < MIN_DISPLACEMENT_FOR_BEARING_M) return
            GeoMath.bearingDeg(prev.lat, prev.lon, fix.lat, fix.lon)
        }
        val current = smoothedHeading
        smoothedHeading = if (current == null) {
            GeoMath.normalizeDeg(raw)
        } else {
            GeoMath.normalizeDeg(current + headingAlpha * GeoMath.angleDiff(current, raw))
        }
    }

    companion object {
        const val OBD_MAX_AGE_MS = 3_000L
        const val FIX_MAX_AGE_MS = 10_000L
        const val MAX_PLAUSIBLE_KPH = 400f
        const val MIN_DISPLACEMENT_FOR_BEARING_M = 5.0

        private const val GOOD_GPS_ACCURACY_M = 30f
        private const val MAX_GPS_ACCURACY_M = 85f
        private const val DEGRADED_GPS_GUARD_MS = 8_000L
        private const val MAX_FALLBACK_ACCURACY_M = 65f

        private const val OUTLIER_MIN_DT_MS = 200L
        private const val OUTLIER_MAX_DT_MS = 4_500L
        private const val OUTLIER_MIN_JUMP_M = 45.0
        private const val OUTLIER_SPEED_MARGIN_KPH = 95f
        private const val OUTLIER_MIN_FLOOR_KPH = 180f

        private const val STATIONARY_SPEED_MPS = 0.65f
        private const val STATIONARY_SPEED_KPH = 2.4f
        private const val STATIONARY_MIN_RADIUS_M = 4.5
        private const val STATIONARY_MAX_RADIUS_M = 14.0

        private const val NOISY_GPS_ACCURACY_M = 14f
        private const val VERY_NOISY_GPS_ACCURACY_M = 24f
        private const val SPEED_EMA_ALPHA = 0.65f
    }
}

/**
 * Honest gear inference without vehicle-bus access (A-017): emits [Gear.D] while moving and [Gear.P] after a
 * sustained standstill. Stops shorter than [parkAfterMovingMs] (traffic lights) keep D. Before the first motion
 * since start a shorter [parkAtStartMs] applies. Reverse/neutral cannot be observed → never emitted.
 * Consumers must render it as inferred (`VehicleState.gearInferred = true`).
 */
class GearInference(
    private val movingKph: Float = 3f,
    private val parkAtStartMs: Long = 5_000L,
    private val parkAfterMovingMs: Long = 60_000L,
) {
    private var hasMoved = false
    private var stationarySince: Long? = null
    private var current: Gear = Gear.UNKNOWN

    fun update(speedKph: Float?, nowElapsedMs: Long): Gear {
        if (speedKph == null) {
            stationarySince = null
            current = Gear.UNKNOWN
            return current
        }
        if (speedKph >= movingKph) {
            hasMoved = true
            stationarySince = null
            current = Gear.D
            return current
        }
        val since = stationarySince ?: nowElapsedMs.also { stationarySince = it }
        val threshold = if (hasMoved) parkAfterMovingMs else parkAtStartMs
        if (nowElapsedMs - since >= threshold) current = Gear.P
        // While stopping briefly, keep the previous inference (D after motion, UNKNOWN at start).
        return current
    }
}
