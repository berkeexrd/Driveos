package com.driveos.core.vehicle.ambient

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.driveos.core.model.AmbientRepository
import com.driveos.core.model.AmbientSource
import com.driveos.core.model.AmbientState
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.ObdRepository
import com.driveos.core.model.TemperatureSource
import com.driveos.core.model.VehicleRepository
import com.driveos.core.vehicle.VehicleServiceSettings
import com.driveos.core.vehicle.util.GeoMath
import com.driveos.core.vehicle.util.SimpleHttp
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Open-Meteo current temperature (keyless; CC-BY 4.0 "Weather data by Open-Meteo.com", A-018). */
@Singleton
class OpenMeteoClient @Inject constructor(
    private val settings: VehicleServiceSettings,
    @Dispatcher(DriveDispatchers.IO) private val io: CoroutineDispatcher,
) {
    @Serializable
    internal data class Response(val current: Current? = null)

    @Serializable
    internal data class Current(@SerialName("temperature_2m") val temperature2m: Double? = null)

    /** Coordinates are rounded to 2 decimals (~1 km) before leaving the device (A-030). */
    suspend fun currentTemperatureC(point: GeoPoint): Float? = withContext(io) {
        val url = buildUrl(settings.config.value.openMeteoUrl, point)
        parse(SimpleHttp.request(url, settings.userAgent, readTimeoutMs = 10_000))
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun buildUrl(base: String, point: GeoPoint): String = String.format(
            Locale.ROOT,
            "%s?latitude=%.2f&longitude=%.2f&current=temperature_2m&temperature_unit=celsius",
            base,
            point.lat,
            point.lon,
        )

        fun parse(body: String): Float? =
            json.decodeFromString(Response.serializer(), body).current?.temperature2m?.toFloat()
    }
}

/**
 * [AmbientRepository]:
 * - Day/night: NOAA sunrise/sunset at the last known position for the local date ([SolarCalculator]), refined by
 *   the ambient light sensor ([LuxHysteresis]) when present. Without any fix: time-of-day fallback (07–19 h day).
 * - Outside temperature: OBD PID 0x46 when an adapter is connected, else Open-Meteo (≤ 1 request / 15 min or after
 *   > 10 km movement; value dropped after 60 min without refresh), else null.
 */
@Singleton
class AmbientRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    vehicle: VehicleRepository,
    obd: ObdRepository,
    private val weather: OpenMeteoClient,
    private val settings: VehicleServiceSettings,
    private val clock: DriveClock,
    @ApplicationScope private val scope: CoroutineScope,
) : AmbientRepository {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val lightSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val luxHysteresis = LuxHysteresis()

    /** Last known position, rounded to ~100 m so day/night recomputation is not triggered every fix. */
    private val lastLocation: StateFlow<GeoPoint?> = vehicle.vehicleState
        .map { it.location }
        .filterNotNull()
        .map { GeoPoint(Math.round(it.lat * 1000) / 1000.0, Math.round(it.lon * 1000) / 1000.0) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private val lux: Flow<Float?> = if (lightSensor == null) {
        flowOf(null)
    } else {
        callbackFlow {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    trySend(event.values.firstOrNull())
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            sensorManager!!.registerListener(listener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL, 1_000_000)
            awaitClose { sensorManager.unregisterListener(listener) }
        }.onStart { emit(null) }
    }

    private val minuteTicks: Flow<Long> = flow {
        while (true) {
            emit(clock.nowEpochMs())
            delay(30_000L)
        }
    }

    private val obdAmbient: StateFlow<Float?> = obd.connectionState
        .map { it is ObdConnectionState.Connected }
        .distinctUntilChanged()
        .flatMapLatest { connected ->
            if (connected) obd.readings.map { it.ambientAirTempC?.toFloat() } else flowOf(null)
        }
        .catch { emit(null) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private val weatherTemp: Flow<Float?> = flow {
        var lastFetchMs = Long.MIN_VALUE
        var lastPoint: GeoPoint? = null
        var lastValue: Float? = null
        var failureBackoffUntil = 0L
        emit(null)
        while (true) {
            val now = clock.elapsedRealtimeMs()
            val point = lastLocation.value
            val enabled = settings.config.value.weatherLookupEnabled
            val needed = obdAmbient.value == null && enabled && point != null
            if (needed && now >= failureBackoffUntil) {
                val moved = lastPoint?.let {
                    GeoMath.haversineMeters(it.lat, it.lon, point!!.lat, point.lon) > REFETCH_DISTANCE_M
                } ?: true
                val due = lastFetchMs == Long.MIN_VALUE || now - lastFetchMs >= WEATHER_INTERVAL_MS
                if (due || (moved && now - lastFetchMs >= MIN_GAP_MS)) {
                    val result = runCatching { weather.currentTemperatureC(point!!) }
                    result.onSuccess {
                        lastValue = it
                        lastFetchMs = now
                        lastPoint = point
                    }.onFailure { failureBackoffUntil = now + FAILURE_BACKOFF_MS }
                }
            }
            if (!enabled || (lastFetchMs != Long.MIN_VALUE && now - lastFetchMs > STALE_MS)) lastValue = null
            emit(lastValue)
            delay(LOOP_MS)
        }
    }.distinctUntilChanged()

    override val state: StateFlow<AmbientState> = combine(
        lastLocation,
        minuteTicks,
        lux,
        obdAmbient,
        weatherTemp,
    ) { location, now, luxValue, obdTemp, weatherValue ->
        compute(location, now, luxValue, obdTemp, weatherValue)
    }
        .catch { emit(initial()) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), initial())

    private fun compute(
        location: GeoPoint?,
        now: Long,
        luxValue: Float?,
        obdTemp: Float?,
        weatherValue: Float?,
    ): AmbientState {
        val zone = ZoneId.systemDefault()
        val (temp, tempSource) = when {
            obdTemp != null -> obdTemp to TemperatureSource.OBD
            weatherValue != null -> weatherValue to TemperatureSource.WEATHER_SERVICE
            else -> null to TemperatureSource.NONE
        }
        val sensorNight = luxValue?.let { synchronized(luxHysteresis) { luxHysteresis.update(it, clock.elapsedRealtimeMs()) } }
        if (location == null) {
            val hour = Instant.ofEpochMilli(now).atZone(zone).hour
            val fallbackNight = hour < 7 || hour >= 19
            return AmbientState(
                outsideTempC = temp,
                temperatureSource = tempSource,
                isNight = sensorNight ?: fallbackNight,
                sunriseEpochMs = null,
                sunsetEpochMs = null,
                lux = luxValue,
                source = if (sensorNight != null) AmbientSource.LIGHT_SENSOR else AmbientSource.TIME_OF_DAY_FALLBACK,
            )
        }
        val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val sun = SolarCalculator.sunTimes(date, location.lat, location.lon)
        val solarNight = sun.isNight(now)
        return AmbientState(
            outsideTempC = temp,
            temperatureSource = tempSource,
            isNight = sensorNight ?: solarNight,
            sunriseEpochMs = sun.sunriseEpochMs,
            sunsetEpochMs = sun.sunsetEpochMs,
            lux = luxValue,
            source = if (sensorNight != null) AmbientSource.LIGHT_SENSOR else AmbientSource.SOLAR_CALCULATION,
        )
    }

    private fun initial(): AmbientState = compute(null, clock.nowEpochMs(), null, null, null)

    private companion object {
        const val WEATHER_INTERVAL_MS = 15 * 60_000L
        const val MIN_GAP_MS = 15 * 60_000L / 3
        const val REFETCH_DISTANCE_M = 10_000.0
        const val FAILURE_BACKOFF_MS = 5 * 60_000L
        const val STALE_MS = 60 * 60_000L
        const val LOOP_MS = 30_000L
    }
}
