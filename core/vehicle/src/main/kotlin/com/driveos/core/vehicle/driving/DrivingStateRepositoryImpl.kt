package com.driveos.core.vehicle.driving

import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DrivingState
import com.driveos.core.model.DrivingStateRepository
import com.driveos.core.model.Gear
import com.driveos.core.model.UxRestrictions
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VehicleState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * A-024 / COMPLIANCE §1.2 state machine (pure, unit-tested):
 * - MOVING when speed ≥ [movingKph] for ≥ [movingHoldMs].
 * - PARKED when speed < [parkedKph] for ≥ [parkedHoldMs], or a *real* (non-inferred) gear P is reported.
 * - UNKNOWN when no speed has been available for [unknownAfterMs] (consumers treat it as MOVING).
 * Between thresholds the previous state is kept (hysteresis).
 */
class DrivingStateMachine(
    private val movingKph: Float = 8f,
    private val movingHoldMs: Long = 2_000L,
    private val parkedKph: Float = 3f,
    private val parkedHoldMs: Long = 5_000L,
    private val unknownAfterMs: Long = 10_000L,
    private val treatInitialNoSignalAsParked: Boolean = false,
) {
    var state: DrivingState = if (treatInitialNoSignalAsParked) DrivingState.PARKED else DrivingState.UNKNOWN
        private set

    private var aboveSince: Long? = null
    private var belowSince: Long? = null
    private var lastSpeedAt: Long? = null

    fun update(speedKph: Float?, gear: Gear, gearInferred: Boolean, nowMs: Long): DrivingState {
        if (gear == Gear.P && !gearInferred) {
            aboveSince = null
            lastSpeedAt = nowMs
            state = DrivingState.PARKED
            return state
        }
        if (speedKph == null) {
            aboveSince = null
            belowSince = null
            // When launched indoors / without GPS permission or already parked in a garage,
            // do not force a driving lockout until real motion has been observed.
            // If signal drops while MOVING (e.g. entering a tunnel), still transition to UNKNOWN (locked).
            if (treatInitialNoSignalAsParked && state == DrivingState.PARKED) {
                return state
            }
            val last = lastSpeedAt
            if (last == null || nowMs - last >= unknownAfterMs) state = DrivingState.UNKNOWN
            return state
        }
        lastSpeedAt = nowMs
        when {
            speedKph >= movingKph -> {
                belowSince = null
                val since = aboveSince ?: nowMs.also { aboveSince = it }
                if (nowMs - since >= movingHoldMs) state = DrivingState.MOVING
            }
            speedKph < parkedKph -> {
                aboveSince = null
                val since = belowSince ?: nowMs.also { belowSince = it }
                if (nowMs - since >= parkedHoldMs) state = DrivingState.PARKED
            }
            else -> {
                // Dead band 3..8 kph: keep state; reset both timers.
                aboveSince = null
                belowSince = null
            }
        }
        return state
    }
}

/** [DrivingStateRepository] from fused vehicle speed (1 Hz re-evaluation so dwell times elapse without new fixes). */
@Singleton
class DrivingStateRepositoryImpl @Inject constructor(
    vehicle: VehicleRepository,
    private val clock: DriveClock,
    @ApplicationScope scope: CoroutineScope,
) : DrivingStateRepository {

    private val ticks = flow {
        while (true) {
            emit(Unit)
            delay(1_000L)
        }
    }

    override val drivingState: StateFlow<DrivingState> = run {
        val machine = DrivingStateMachine(treatInitialNoSignalAsParked = true)
        combine(vehicle.vehicleState, ticks) { v: VehicleState, _: Unit ->
            synchronized(machine) { machine.update(v.speedKph, v.gear, v.gearInferred, clock.elapsedRealtimeMs()) }
        }
            .catch { emit(DrivingState.UNKNOWN) }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), DrivingState.PARKED)
    }

    override val uxRestrictions: StateFlow<UxRestrictions> = drivingState
        .map { UxRestrictions.forState(it) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), UxRestrictions.Unrestricted)
}
