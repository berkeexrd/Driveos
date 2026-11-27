package com.driveos.core.vehicle.obd

import com.driveos.core.model.DriveClock
import com.driveos.core.model.ObdConnectionState
import com.driveos.core.model.ObdDevice
import com.driveos.core.model.ObdTransport
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Elm327ProtocolTest {
    @Test
    fun `parses AT responses and version strings`() {
        assertThat(Elm327Protocol.isOk("ATZ\r\rELM327 v1.5\r\r", "ATZ")).isTrue()
        assertThat(Elm327Protocol.version("ATZ\rELM327 v1.5")).isEqualTo("ELM327 V1.5")
        assertThat(Elm327Protocol.isOk("ATE0\rOK\r", "ATE0")).isTrue()
        assertThat(Elm327Protocol.protocolName("AUTO, ISO 15765-4 (CAN 11/500)")).isEqualTo("ISO 15765-4 (CAN 11/500)")
    }

    @Test
    fun `parses mode 01 speed rpm and temp across header formats`() {
        val speedSpaced = Elm327Protocol.parseMode01("41 0D 3C", ObdPid.SPEED.code, ObdPid.SPEED.dataBytes)
        assertThat(speedSpaced).isInstanceOf(ElmResponse.Data::class.java)
        assertThat(ObdPid.SPEED.decode((speedSpaced as ElmResponse.Data).bytes)).isEqualTo(60)

        // 11-bit CAN header (3 nibbles "7E8")
        val rpmCan11 = Elm327Protocol.parseMode01("7E8 04 41 0C 1A F8", ObdPid.RPM.code, ObdPid.RPM.dataBytes)
        assertThat(rpmCan11).isInstanceOf(ElmResponse.Data::class.java)
        assertThat(ObdPid.RPM.decode((rpmCan11 as ElmResponse.Data).bytes)).isEqualTo(1726)

        // 29-bit CAN header
        val ambientCan29 = Elm327Protocol.parseMode01(
            "18DAF110 03 41 46 3E",
            ObdPid.AMBIENT_AIR_TEMP.code,
            ObdPid.AMBIENT_AIR_TEMP.dataBytes,
        )
        assertThat(ambientCan29).isInstanceOf(ElmResponse.Data::class.java)
        assertThat(ObdPid.AMBIENT_AIR_TEMP.decode((ambientCan29 as ElmResponse.Data).bytes)).isEqualTo(22)

        assertThat(Elm327Protocol.parseMode01("NO DATA", 0x0D, 1)).isEqualTo(ElmResponse.NoData)
        assertThat(Elm327Protocol.parseMode01("UNABLE TO CONNECT", 0x0D, 1)).isInstanceOf(ElmResponse.Error::class.java)
    }

    @Test
    fun `parses supported PID bitmap`() {
        // 0xBE1FA813 -> bit 1 (0x01), 3 (0x03), 4 (0x04), 5 (0x05), ..., 12 (0x0C), 13 (0x0D)
        val pids = Elm327Protocol.parseSupportedPids("SEARCHING...\r41 00 BE 1F A8 13", 0x00)
        assertThat(pids).isNotNull()
        assertThat(pids).containsAtLeast(0x04, 0x05, 0x0C, 0x0D)
    }

    @Test
    fun `obd repository initializes adapter and streams decoded readings`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bgScope = TestScope(dispatcher)
        val scripted = object : ObdLink {
            private var lastCmd = ""
            override suspend fun open() = Unit
            override suspend fun send(command: String) {
                lastCmd = command
            }

            override suspend fun readUntilPrompt(timeoutMs: Long): String = when (lastCmd) {
                "ATZ" -> "ELM327 v1.5\r"
                "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0" -> "OK\r"
                "0100" -> "41 00 18 18 00 00" // supports 0x04, 0x05, 0x0C, 0x0D
                "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
                "010D" -> "41 0D 50" // 80 kph
                "010C" -> "41 0C 1F 40" // 2000 rpm
                "0105" -> "41 05 82" // 90 C
                "0104" -> "41 04 80" // ~50.2%
                else -> "NO DATA"
            }

            override fun close() = Unit
        }
        val clock = object : DriveClock {
            override fun nowEpochMs(): Long = 1_700_000_000_000L
            override fun elapsedRealtimeMs(): Long = 5_000L
        }
        val repo = ObdRepositoryImpl(
            context = null,
            settings = null,
            clock = clock,
            io = dispatcher,
            scope = bgScope,
            linkFactory = { scripted },
        )
        val device = ObdDevice("192.168.0.10:35000", "Wi-Fi ELM327", ObdTransport.WIFI)
        val result = repo.connect(device)
        assertThat(result.isSuccess).isTrue()
        assertThat(repo.connectionState.value).isEqualTo(
            ObdConnectionState.Connected(device, "ISO 15765-4 (CAN 11/500)"),
        )
        val reading = repo.readings.first()
        assertThat(reading.speedKph).isEqualTo(80)
        assertThat(reading.rpm).isEqualTo(2000)
        assertThat(reading.coolantTempC).isEqualTo(90)

        repo.disconnect()
        assertThat(repo.connectionState.value).isEqualTo(ObdConnectionState.Disconnected)
    }
}
