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
    private var lastGpsElapsed: Long = Long.MIN_VALUE
    private var smoothedHeading: Double? = null
    private var gnssSpeedKph: Float? = null
    private var obdSpeedKph: Float? = null
    private var obdElapsed: Long = Long.MIN_VALUE

    /** Feeds a location fix. Returns false if the fix was rejected by provider arbitration. */
    fun onFix(fix: LocationFix): Boolean {
        val prev = lastAccepted
        if (fix.isGps) {
            lastGpsElapsed = fix.elapsedMs
        } else {
            val gpsRecent = lastGpsElapsed != Long.MIN_VALUE && fix.elapsedMs - lastGpsElapsed < gpsSilenceMs
            if (gpsRecent) return false
        }
        if (prev != null && fix.elapsedMs < prev.elapsedMs) return false

        gnssSpeedKph = estimateSpeedKph(prev, fix)
        updateHeading(prev, fix, gnssSpeedKph)
        lastAccepted = fix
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

    private fun estimateSpeedKph(prev: LocationFix?, fix: LocationFix): Float? {
        fix.speedMps?.let { return (it * 3.6f).coerceIn(0f, MAX_PLAUSIBLE_KPH) }
        if (prev == null) return null
        val dtMs = fix.elapsedMs - prev.elapsedMs
        if (dtMs < 500 || dtMs > 15_000) return null
        val d = GeoMath.haversineMeters(prev.lat, prev.lon, fix.lat, fix.lon)
        val noise = ((prev.accuracyM ?: 10f) + (fix.accuracyM ?: 10f)) * 0.5
        if (d <= noise) return 0f
        val kph = (d / (dtMs / 1000.0) * 3.6).toFloat()
        return if (kph > MAX_PLAUSIBLE_KPH) null else kph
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
