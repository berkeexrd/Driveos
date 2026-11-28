package com.driveos.core.vehicle.obd

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.ObdDevice
import com.driveos.core.model.ObdReading
import com.driveos.core.model.ObdRepository
import com.driveos.core.model.ObdTransport
import com.driveos.core.vehicle.VehicleServiceSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Factory seam so unit tests can inject a scripted in-memory [ObdLink]. */
internal fun interface ObdLinkFactory {
    fun create(device: ObdDevice): ObdLink
}

/**
 * ELM327 OBD-II repository supporting Bluetooth Classic SPP, Bluetooth LE GATT UART, and Wi-Fi TCP adapters.
 *
 * - Runs the standard AT initialization sequence (`ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATSP0`), probes
 *   supported PIDs (`0100`/`0120`/`0140`) and protocol (`ATDP`), then polls speed every cycle (~250 ms) and
 *   secondary gauges (RPM, coolant, ambient air temp, load, throttle, fuel, voltage) at a slower cadence.
 * - Reports honest [ObdConnectionState.Unavailable] when Bluetooth hardware or runtime permission is missing.
 */
@Singleton
class ObdRepositoryImpl internal constructor(
    private val context: Context?,
    private val settings: VehicleServiceSettings?,
    private val clock: DriveClock,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val linkFactory: ObdLinkFactory?,
) : ObdRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        settings: VehicleServiceSettings,
        clock: DriveClock,
        @Dispatcher(DriveDispatchers.IO) io: CoroutineDispatcher,
        @ApplicationScope scope: CoroutineScope,
    ) : this(context, settings, clock, io, scope, null)

    private val bluetoothManager: BluetoothManager? =
        context?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val connectivityManager: ConnectivityManager? =
        context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _connectionState = MutableStateFlow(initialState())
    override val connectionState: StateFlow<ObdConnectionState> = _connectionState.asStateFlow()

    private val _readings = MutableSharedFlow<ObdReading>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val readings: Flow<ObdReading> = _readings.asSharedFlow()

    private val mutex = Mutex()
    private var activeLink: ObdLink? = null
    private var pollJob: Job? = null

    private fun initialState(): ObdConnectionState {
        val bt = bluetoothAdapter()
        if (bt == null) {
            return ObdConnectionState.Unavailable("Bluetooth adapter not present; Wi-Fi ELM327 still configurable")
        }
        if (!hasBluetoothConnectPermission()) {
            return ObdConnectionState.Unavailable("BLUETOOTH_CONNECT permission not granted")
        }
        return ObdConnectionState.Disconnected
    }

    private fun bluetoothAdapter(): BluetoothAdapter? = runCatching { bluetoothManager?.adapter }.getOrNull()

    private fun hasBluetoothConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            (settings?.hasPermission(Manifest.permission.BLUETOOTH_CONNECT) == true)

    @SuppressLint("MissingPermission")
    override suspend fun availableDevices(): List<ObdDevice> = withContext(io) {
        val result = ArrayList<ObdDevice>()
        val cfg = settings?.config?.value
        if (cfg != null && cfg.obdWifiHost.isNotBlank() && cfg.obdWifiPort in 1..65535) {
            result += ObdDevice(
                address = "${cfg.obdWifiHost}:${cfg.obdWifiPort}",
                name = "Wi-Fi ELM327 (${cfg.obdWifiHost})",
                transport = ObdTransport.WIFI,
            )
        }
        val adapter = bluetoothAdapter()
        if (adapter != null && hasBluetoothConnectPermission()) {
            if (_connectionState.value is ObdConnectionState.Unavailable) {
                _connectionState.value = ObdConnectionState.Disconnected
            }
            val bonded = runCatching { adapter.bondedDevices }.getOrNull().orEmpty()
            bonded.sortedByDescending { isLikelyObdName(it.name) }.forEach { dev ->
                val address = dev.address ?: return@forEach
                val name = dev.name?.takeIf { it.isNotBlank() } ?: address
                val deviceType = runCatching { dev.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN)
                when (deviceType) {
                    BluetoothDevice.DEVICE_TYPE_LE -> {
                        result += ObdDevice(
                            address = address,
                            name = formatBleLabel(name),
                            transport = ObdTransport.BLUETOOTH_LE,
                        )
                    }
                    BluetoothDevice.DEVICE_TYPE_DUAL -> {
                        result += ObdDevice(
                            address = address,
                            name = name,
                            transport = ObdTransport.BLUETOOTH_CLASSIC,
                        )
                        result += ObdDevice(
                            address = address,
                            name = formatBleLabel(name),
                            transport = ObdTransport.BLUETOOTH_LE,
                        )
                    }
                    else -> {
                        result += ObdDevice(
                            address = address,
                            name = name,
                            transport = ObdTransport.BLUETOOTH_CLASSIC,
                        )
                    }
                }
            }
        }
        result
    }

    override suspend fun connect(device: ObdDevice): Result<Unit> = withContext(io) {
        mutex.withLock {
            stopInternal()
            val linkResult = createLink(device)
            val link = linkResult.getOrElse { err ->
                if (err is ObdUnavailableException) {
                    _connectionState.value = ObdConnectionState.Unavailable(err.message ?: "OBD unavailable")
                } else {
                    _connectionState.value = ObdConnectionState.Error(device, err.message ?: "Unable to create link")
                }
                return@withContext Result.failure(err)
            }
            _connectionState.value = ObdConnectionState.Connecting(device)
            activeLink = link
            try {
                link.open()
                val session = initializeAdapter(link)
                _connectionState.value = ObdConnectionState.Connected(device, session.protocol)
                pollJob = scope.launch(io) { pollLoop(device, link, session.supportedPids) }
                Result.success(Unit)
            } catch (ce: CancellationException) {
                link.close()
                activeLink = null
                _connectionState.value = ObdConnectionState.Disconnected
                throw ce
            } catch (e: Exception) {
                link.close()
                activeLink = null
                _connectionState.value = ObdConnectionState.Error(device, e.message ?: e.javaClass.simpleName)
                Result.failure(e)
            }
        }
    }

    override suspend fun disconnect() = withContext(io) {
        mutex.withLock {
            stopInternal()
            _connectionState.value = ObdConnectionState.Disconnected
        }
    }

    private fun stopInternal() {
        pollJob?.cancel()
        pollJob = null
        activeLink?.close()
        activeLink = null
    }

    private data class InitSession(val protocol: String?, val supportedPids: Set<ObdPid>)

    private suspend fun initializeAdapter(link: ObdLink): InitSession {
        for (cmd in Elm327Protocol.INIT_SEQUENCE) {
            val timeout = if (cmd == "ATZ") RESET_TIMEOUT_MS else AT_TIMEOUT_MS
            link.send(cmd)
            val raw = link.readUntilPrompt(timeout)
            // ATS0 is optional on some clones; ATZ/ATE0/ATSP0 should succeed.
            if (cmd != "ATS0" && cmd != "ATL0" && !Elm327Protocol.isOk(raw, cmd)) {
                throw IOException("ELM327 init failed on $cmd: ${raw.trim()}")
            }
        }
        val supportedCodes = HashSet<Int>()
        for (base in listOf(0x00, 0x20, 0x40)) {
            val cmd = String.format(java.util.Locale.ROOT, "01%02X", base)
            link.send(cmd)
            val raw = runCatching { link.readUntilPrompt(PID_INIT_TIMEOUT_MS) }.getOrNull() ?: break
            val parsed = Elm327Protocol.parseSupportedPids(raw, base) ?: break
            supportedCodes.addAll(parsed)
            // Bit 0x20 indicates whether the next range is supported.
            if ((base + 0x20) !in parsed) break
        }
        val protocol = runCatching {
            link.send("ATDP")
            Elm327Protocol.protocolName(link.readUntilPrompt(AT_TIMEOUT_MS))
        }.getOrNull()
        val supportedPids = if (supportedCodes.isEmpty()) {
            // Some ECUs don't answer 0100 cleanly; probe core PIDs conservatively.
            setOf(ObdPid.SPEED, ObdPid.RPM, ObdPid.COOLANT_TEMP, ObdPid.AMBIENT_AIR_TEMP)
        } else {
            ObdPid.entries.filterTo(LinkedHashSet()) { it.code in supportedCodes }
        }
        return InitSession(protocol = protocol, supportedPids = supportedPids)
    }

    private suspend fun pollLoop(device: ObdDevice, link: ObdLink, supportedPids: Set<ObdPid>) {
        val fastPids = listOf(ObdPid.SPEED, ObdPid.RPM).filter { it in supportedPids }
        val slowPids = listOf(
            ObdPid.COOLANT_TEMP,
            ObdPid.INTAKE_AIR_TEMP,
            ObdPid.AMBIENT_AIR_TEMP,
            ObdPid.ENGINE_LOAD,
            ObdPid.THROTTLE,
            ObdPid.FUEL_LEVEL,
            ObdPid.CONTROL_MODULE_VOLTAGE,
        ).filter { it in supportedPids }

        var slowIndex = 0
        var consecutiveErrors = 0
        var lastCoolant: Int? = null
        var lastIntake: Int? = null
        var lastAmbient: Int? = null
        var lastLoad: Float? = null
        var lastThrottle: Float? = null
        var lastFuel: Float? = null
        var lastVoltage: Float? = null

        try {
            while (scope.isActive) {
                var speed: Int? = null
                var rpm: Int? = null
                var hadSuccess = false

                for (pid in fastPids) {
                    val decoded = queryPid(link, pid)
                    if (decoded != null) {
                        hadSuccess = true
                        when (pid) {
                            ObdPid.SPEED -> speed = decoded.toInt()
                            ObdPid.RPM -> rpm = decoded.toInt()
                            else -> Unit
                        }
                    }
                }

                if (slowPids.isNotEmpty()) {
                    val pid = slowPids[slowIndex % slowPids.size]
                    slowIndex++
                    val decoded = queryPid(link, pid)
                    if (decoded != null) {
                        hadSuccess = true
                        when (pid) {
                            ObdPid.COOLANT_TEMP -> lastCoolant = decoded.toInt()
                            ObdPid.INTAKE_AIR_TEMP -> lastIntake = decoded.toInt()
                            ObdPid.AMBIENT_AIR_TEMP -> lastAmbient = decoded.toInt()
                            ObdPid.ENGINE_LOAD -> lastLoad = decoded.toFloat()
                            ObdPid.THROTTLE -> lastThrottle = decoded.toFloat()
                            ObdPid.FUEL_LEVEL -> lastFuel = decoded.toFloat()
                            ObdPid.CONTROL_MODULE_VOLTAGE -> lastVoltage = decoded.toFloat()
                            else -> Unit
                        }
                    }
                }

                if (hadSuccess) {
                    consecutiveErrors = 0
                    _readings.tryEmit(
                        ObdReading(
                            timestampMs = clock.nowEpochMs(),
                            speedKph = speed,
                            rpm = rpm,
                            coolantTempC = lastCoolant,
                            intakeAirTempC = lastIntake,
                            ambientAirTempC = lastAmbient,
                            engineLoadPct = lastLoad,
                            throttlePct = lastThrottle,
                            fuelLevelPct = lastFuel,
                            controlModuleVoltage = lastVoltage,
                        ),
                    )
                } else {
                    consecutiveErrors++
                    if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                        throw IOException("OBD adapter stopped responding")
                    }
                }
                delay(POLL_DELAY_MS)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            link.close()
            _connectionState.value = ObdConnectionState.Error(device, e.message ?: "OBD link lost")
        }
    }

    private suspend fun queryPid(link: ObdLink, pid: ObdPid): Number? {
        link.send(pid.command)
        val raw = link.readUntilPrompt(PID_TIMEOUT_MS)
        return when (val res = Elm327Protocol.parseMode01(raw, pid.code, pid.dataBytes)) {
            is ElmResponse.Data -> pid.decode(res.bytes)
            ElmResponse.NoData -> null
            is ElmResponse.Error -> throw IOException(res.message)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createLink(device: ObdDevice): Result<ObdLink> {
        linkFactory?.let { return Result.success(it.create(device)) }
        return when (device.transport) {
            ObdTransport.BLUETOOTH_CLASSIC -> {
                val adapter = bluetoothAdapter()
                    ?: return Result.failure(ObdUnavailableException("Bluetooth adapter is unavailable on this device"))
                if (!hasBluetoothConnectPermission()) {
                    return Result.failure(ObdUnavailableException("BLUETOOTH_CONNECT permission is required"))
                }
                if (!adapter.isEnabled) {
                    return Result.failure(ObdUnavailableException("Bluetooth is turned off"))
                }
                val btDevice = runCatching { adapter.getRemoteDevice(device.address) }
                    .getOrElse { return Result.failure(it) }
                Result.success(BluetoothSppLink(btDevice))
            }
            ObdTransport.WIFI -> {
                val (host, port) = parseHostPort(device.address)
                Result.success(TcpObdLink(host, port, findWifiNetwork()))
            }
            ObdTransport.BLUETOOTH_LE -> {
                val appContext = context
                    ?: return Result.failure(ObdUnavailableException("Android context unavailable for BLE GATT"))
                val adapter = bluetoothAdapter()
                    ?: return Result.failure(ObdUnavailableException("Bluetooth adapter is unavailable on this device"))
                if (!hasBluetoothConnectPermission()) {
                    return Result.failure(ObdUnavailableException("BLUETOOTH_CONNECT permission is required"))
                }
                if (!adapter.isEnabled) {
                    return Result.failure(ObdUnavailableException("Bluetooth is turned off"))
                }
                val btDevice = runCatching { adapter.getRemoteDevice(device.address) }
                    .getOrElse { return Result.failure(it) }
                Result.success(BleUartObdLink(appContext, btDevice))
            }
        }
    }

    private fun parseHostPort(address: String): Pair<String, Int> {
        val parts = address.split(':')
        val cfg = settings?.config?.value
        val host = parts.getOrNull(0)?.takeIf { it.isNotBlank() }
            ?: cfg?.obdWifiHost ?: com.driveos.core.vehicle.VehicleServiceConfig.DEFAULT_OBD_WIFI_HOST
        val port = parts.getOrNull(1)?.toIntOrNull()
            ?: cfg?.obdWifiPort ?: com.driveos.core.vehicle.VehicleServiceConfig.DEFAULT_OBD_WIFI_PORT
        return host to port
    }

    private fun findWifiNetwork(): Network? {
        val cm = connectivityManager ?: return null
        return runCatching {
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
        }.getOrNull()
    }

    private fun isLikelyObdName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val u = name.uppercase(java.util.Locale.ROOT)
        return listOf("OBD", "ELM", "VGATE", "VEEPEAK", "CARISTA", "OBDLINK", "KONNWEI").any { u.contains(it) }
    }

    private fun formatBleLabel(name: String): String {
        val upper = name.uppercase(java.util.Locale.ROOT)
        return if (upper.contains("BLE")) name else "$name (BLE)"
    }

    internal class ObdUnavailableException(message: String) : IllegalStateException(message)

    private companion object {
        const val RESET_TIMEOUT_MS = 3_000L
        const val AT_TIMEOUT_MS = 1_500L
        const val PID_INIT_TIMEOUT_MS = 5_000L
        const val PID_TIMEOUT_MS = 1_200L
        const val POLL_DELAY_MS = 200L
        const val MAX_CONSECUTIVE_ERRORS = 5
    }
}
