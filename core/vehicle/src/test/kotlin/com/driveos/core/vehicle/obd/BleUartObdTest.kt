package com.driveos.core.vehicle.obd

import com.driveos.core.model.DriveClock
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.ObdDevice
import com.driveos.core.model.ObdTransport
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BleUartObdTest {

    @Test
    fun `matches HM-10 FFF0 profile`() {
        val services = listOf(
            BleServiceSpec(
                uuid = BleGattProfileSelector.PROFILE_FFF0.serviceUuid,
                characteristics = listOf(
                    BleCharacteristicSpec(BleGattProfileSelector.PROFILE_FFF0.notifyUuid, canNotify = true),
                    BleCharacteristicSpec(BleGattProfileSelector.PROFILE_FFF0.writeUuid, canWrite = true),
                ),
            ),
        )
        val endpoint = BleGattProfileSelector.select(services)
        assertThat(endpoint).isNotNull()
        assertThat(endpoint!!.profileName).isEqualTo(BleGattProfileSelector.PROFILE_FFF0.name)
        assertThat(endpoint.notifyUuid).isEqualTo(BleGattProfileSelector.PROFILE_FFF0.notifyUuid)
        assertThat(endpoint.writeUuid).isEqualTo(BleGattProfileSelector.PROFILE_FFF0.writeUuid)
        assertThat(endpoint.preferWriteNoResponse).isFalse()
    }

    @Test
    fun `matches Nordic UART NUS profile with write-no-response`() {
        val services = listOf(
            BleServiceSpec(
                uuid = BleGattProfileSelector.PROFILE_NUS.serviceUuid,
                characteristics = listOf(
                    BleCharacteristicSpec(BleGattProfileSelector.PROFILE_NUS.writeUuid, canWriteNoResponse = true),
                    BleCharacteristicSpec(BleGattProfileSelector.PROFILE_NUS.notifyUuid, canNotify = true),
                ),
            ),
        )
        val endpoint = BleGattProfileSelector.select(services)
        assertThat(endpoint).isNotNull()
        assertThat(endpoint!!.profileName).isEqualTo(BleGattProfileSelector.PROFILE_NUS.name)
        assertThat(endpoint.notifyUuid).isEqualTo(BleGattProfileSelector.PROFILE_NUS.notifyUuid)
        assertThat(endpoint.writeUuid).isEqualTo(BleGattProfileSelector.PROFILE_NUS.writeUuid)
        assertThat(endpoint.preferWriteNoResponse).isTrue()
    }

    @Test
    fun `matches Microchip ISSC Transparent UART profile`() {
        val services = listOf(
            BleServiceSpec(
                uuid = BleGattProfileSelector.PROFILE_ISSC.serviceUuid,
                characteristics = listOf(
                    BleCharacteristicSpec(BleGattProfileSelector.PROFILE_ISSC.notifyUuid, canNotify = true),
                    BleCharacteristicSpec(BleGattProfileSelector.PROFILE_ISSC.writeUuid, canWrite = true, canWriteNoResponse = true),
                ),
            ),
        )
        val endpoint = BleGattProfileSelector.select(services)
        assertThat(endpoint).isNotNull()
        assertThat(endpoint!!.profileName).isEqualTo(BleGattProfileSelector.PROFILE_ISSC.name)
        assertThat(endpoint.serviceUuid).isEqualTo(BleGattProfileSelector.PROFILE_ISSC.serviceUuid)
        assertThat(endpoint.preferWriteNoResponse).isFalse()
    }

    @Test
    fun `matches FFE0 shared characteristic profile`() {
        val ffe1 = BleGattProfileSelector.PROFILE_FFE0.notifyUuid
        val services = listOf(
            BleServiceSpec(
                uuid = BleGattProfileSelector.PROFILE_FFE0.serviceUuid,
                characteristics = listOf(
                    BleCharacteristicSpec(ffe1, canNotify = true, canWriteNoResponse = true),
                ),
            ),
        )
        val endpoint = BleGattProfileSelector.select(services)
        assertThat(endpoint).isNotNull()
        assertThat(endpoint!!.profileName).isEqualTo(BleGattProfileSelector.PROFILE_FFE0.name)
        assertThat(endpoint.notifyUuid).isEqualTo(ffe1)
        assertThat(endpoint.writeUuid).isEqualTo(ffe1)
        assertThat(endpoint.preferWriteNoResponse).isTrue()
    }

    @Test
    fun `falls back to generic service exposing notify and write characteristics while skipping standard SIG services`() {
        val genericAccess = UUID.fromString("00001800-0000-1000-8000-00805f9b34fb")
        val customService = UUID.fromString("12345678-0000-1000-8000-00805f9b34fb")
        val customNotify = UUID.fromString("12345679-0000-1000-8000-00805f9b34fb")
        val customWrite = UUID.fromString("1234567a-0000-1000-8000-00805f9b34fb")

        val services = listOf(
            BleServiceSpec(
                uuid = genericAccess,
                characteristics = listOf(
                    BleCharacteristicSpec(UUID.randomUUID(), canNotify = true, canWrite = true),
                ),
            ),
            BleServiceSpec(
                uuid = customService,
                characteristics = listOf(
                    BleCharacteristicSpec(customNotify, canIndicate = true),
                    BleCharacteristicSpec(customWrite, canWriteNoResponse = true),
                ),
            ),
        )

        val endpoint = BleGattProfileSelector.select(services)
        assertThat(endpoint).isNotNull()
        assertThat(endpoint!!.profileName).isEqualTo("Generic BLE UART")
        assertThat(endpoint.serviceUuid).isEqualTo(customService)
        assertThat(endpoint.notifyUuid).isEqualTo(customNotify)
        assertThat(endpoint.writeUuid).isEqualTo(customWrite)
        assertThat(endpoint.useIndication).isTrue()
        assertThat(endpoint.preferWriteNoResponse).isTrue()
    }

    @Test
    fun `returns null when no compatible UART service exists`() {
        val services = listOf(
            BleServiceSpec(
                uuid = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"),
                characteristics = listOf(
                    BleCharacteristicSpec(UUID.randomUUID(), canNotify = true, canWrite = true),
                ),
            ),
            BleServiceSpec(
                uuid = UUID.fromString("99990001-0000-1000-8000-00805f9b34fb"),
                characteristics = listOf(
                    BleCharacteristicSpec(UUID.randomUUID(), canNotify = true),
                ),
            ),
        )
        assertThat(BleGattProfileSelector.select(services)).isNull()
    }

    @Test
    fun `chunks outgoing commands according to negotiated MTU minus ATT header`() {
        val assembler = BleFrameAssembler()

        // Default MTU 23 -> 20-byte ATT payload
        val singleChunk = assembler.chunkCommand("010D", mtu = 23)
        assertThat(singleChunk).hasSize(1)
        assertThat(singleChunk[0].toString(Charsets.US_ASCII)).isEqualTo("010D\r")

        // Small MTU 7 -> 4-byte ATT payload; "ATSP0\r" (6 bytes) splits into 4 + 2
        val splitChunks = assembler.chunkCommand("ATSP0", mtu = 7)
        assertThat(splitChunks).hasSize(2)
        assertThat(splitChunks[0].toString(Charsets.US_ASCII)).isEqualTo("ATSP")
        assertThat(splitChunks[1].toString(Charsets.US_ASCII)).isEqualTo("0\r")

        // Negotiated MTU 185 -> 182-byte payload fits long AT commands in one chunk
        val longCmd = "ATSH7E0"
        val largeMtuChunks = assembler.chunkCommand(longCmd, mtu = 185)
        assertThat(largeMtuChunks).hasSize(1)
        assertThat(largeMtuChunks[0].toString(Charsets.US_ASCII)).isEqualTo("ATSH7E0\r")
    }

    @Test
    fun `reassembles MTU-fragmented notifications until ELM327 prompt`() = runTest {
        val assembler = BleFrameAssembler()

        val deferred = async { assembler.awaitPrompt(timeoutMs = 1_000L) }
        assembler.onNotification("SEARCH".toByteArray(Charsets.US_ASCII))
        assembler.onNotification("ING...\r\u000041 0D ".toByteArray(Charsets.US_ASCII))
        assembler.onNotification("3C\r>".toByteArray(Charsets.US_ASCII))

        val response = deferred.await()
        assertThat(response).isEqualTo("SEARCHING...\r41 0D 3C\r")

        // Two frames packed inside a single notification packet
        assembler.onNotification("OK\r>41 0C 1A F8\r>".toByteArray(Charsets.US_ASCII))
        assertThat(assembler.awaitPrompt(500L)).isEqualTo("OK\r")
        assertThat(assembler.awaitPrompt(500L)).isEqualTo("41 0C 1A F8\r")

        // clearPending drops stale partial and queued frames
        assembler.onNotification("STALE\r>PARTIAL".toByteArray(Charsets.US_ASCII))
        assembler.clearPending()
        assembler.onNotification("FRESH\r>".toByteArray(Charsets.US_ASCII))
        assertThat(assembler.awaitPrompt(500L)).isEqualTo("FRESH\r")
    }

    @Test
    fun `times out when ELM327 prompt never arrives and propagates disconnect errors`() = runTest {
        val assembler = BleFrameAssembler()
        assembler.onNotification("41 0D 3C".toByteArray(Charsets.US_ASCII)) // no '>' prompt

        var timedOut = false
        try {
            assembler.awaitPrompt(timeoutMs = 50L)
        } catch (_: TimeoutCancellationException) {
            timedOut = true
        }
        assertThat(timedOut).isTrue()

        val disconnectErr = async {
            runCatching { assembler.awaitPrompt(timeoutMs = 1_000L) }
        }
        assembler.onDisconnected(IOException("GATT link dropped"))
        val res = disconnectErr.await()
        assertThat(res.isFailure).isTrue()
        assertThat(res.exceptionOrNull()).isInstanceOf(IOException::class.java)
    }

    @Test
    fun `obd repository connects and polls over BLUETOOTH_LE transport`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bgScope = TestScope(dispatcher)
        val assembler = BleFrameAssembler()

        val fakeBleLink = object : ObdLink {
            override suspend fun open() = Unit
            override suspend fun send(command: String) {
                assembler.clearPending()
                val chunks = assembler.chunkCommand(command, mtu = 23)
                val full = chunks.joinToString("") { it.toString(Charsets.US_ASCII) }.trim()
                val reply = when (full) {
                    "ATZ" -> "ELM327 v2.1\r>"
                    "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0" -> "OK\r>"
                    "0100" -> "41 00 00 18 00 00\r>" // 0x0C (RPM), 0x0D (SPEED)
                    "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)\r>"
                    "010D" -> "41 0D 64\r>" // 100 kph
                    "010C" -> "41 0C 27 10\r>" // 2500 rpm
                    else -> "NO DATA\r>"
                }
                // Simulate fragmented BLE notifications (5 bytes each)
                reply.chunked(5).forEach { part ->
                    assembler.onNotification(part.toByteArray(Charsets.US_ASCII))
                }
            }

            override suspend fun readUntilPrompt(timeoutMs: Long): String = assembler.awaitPrompt(timeoutMs)
            override fun close() = assembler.close()
        }

        val clock = object : DriveClock {
            override fun nowEpochMs(): Long = 1_700_000_000_000L
            override fun elapsedRealtimeMs(): Long = 10_000L
        }

        val repo = ObdRepositoryImpl(
            context = null,
            settings = null,
            clock = clock,
            io = dispatcher,
            scope = bgScope,
            linkFactory = { fakeBleLink },
        )

        val bleDevice = ObdDevice("AA:BB:CC:DD:EE:FF", "Vgate iCar Pro (BLE)", ObdTransport.BLUETOOTH_LE)
        val connected = repo.connect(bleDevice)
        assertThat(connected.isSuccess).isTrue()
        assertThat(repo.connectionState.value).isEqualTo(
            ObdConnectionState.Connected(bleDevice, "ISO 15765-4 (CAN 11/500)"),
        )
        val reading = repo.readings.first()
        assertThat(reading.speedKph).isEqualTo(100)
        assertThat(reading.rpm).isEqualTo(2500)

        repo.disconnect()
        assertThat(repo.connectionState.value).isEqualTo(ObdConnectionState.Disconnected)
    }
}
