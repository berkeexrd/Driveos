package com.driveos.core.model

import javax.inject.Qualifier
import kotlinx.coroutines.CoroutineDispatcher

/**
 * Time source abstraction for testability. Inject instead of calling `System.currentTimeMillis()` /
 * `SystemClock.elapsedRealtime()` directly. Production binding: `SystemDriveClock` in :core:data.
 */
interface DriveClock {
    /** Wall-clock epoch milliseconds. */
    fun nowEpochMs(): Long

    /** Monotonic milliseconds since boot (for durations, media position estimation). */
    fun elapsedRealtimeMs(): Long
}

/** Dispatchers known to the app; use with the [Dispatcher] qualifier. */
enum class DriveDispatchers { DEFAULT, IO, MAIN }

/**
 * Hilt/Dagger qualifier for injecting a `CoroutineDispatcher`:
 * `@Dispatcher(DriveDispatchers.IO) private val io: CoroutineDispatcher`.
 * Bindings are provided by `CoroutinesModule` in :core:data.
 */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class Dispatcher(val dispatcher: DriveDispatchers)

/**
 * Qualifier for the process-wide `CoroutineScope` (SupervisorJob + Default dispatcher) used to keep
 * hot `StateFlow`s alive independently of any screen. Provided by `CoroutinesModule` in :core:data.
 */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class ApplicationScope

/** Non-DI alternative to the [Dispatcher] qualifier (e.g. for plain classes/tests). */
interface DispatcherProvider {
    val default: CoroutineDispatcher
    val io: CoroutineDispatcher
    val main: CoroutineDispatcher
}
