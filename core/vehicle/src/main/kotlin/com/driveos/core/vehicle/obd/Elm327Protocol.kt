package com.driveos.core.vehicle.obd

import java.util.Locale

/** Supported OBD-II mode 01 PIDs and their SAE J1979 formulas. */
enum class ObdPid(val code: Int, val dataBytes: Int) {
    ENGINE_LOAD(0x04, 1),
    COOLANT_TEMP(0x05, 1),
    RPM(0x0C, 2),
    SPEED(0x0D, 1),
    INTAKE_AIR_TEMP(0x0F, 1),
    THROTTLE(0x11, 1),
    FUEL_LEVEL(0x2F, 1),
    CONTROL_MODULE_VOLTAGE(0x42, 2),
    AMBIENT_AIR_TEMP(0x46, 1),
    ;

    /** ELM327 request string, e.g. "010D". */
    val command: String get() = String.format(Locale.ROOT, "01%02X", code)

    /** Decodes the data bytes A, B… into engineering units. */
    fun decode(bytes: IntArray): Number = when (this) {
        SPEED -> bytes[0]
        RPM -> (bytes[0] * 256 + bytes[1]) / 4
        COOLANT_TEMP, INTAKE_AIR_TEMP, AMBIENT_AIR_TEMP -> bytes[0] - 40
        ENGINE_LOAD, THROTTLE, FUEL_LEVEL -> bytes[0] * 100f / 255f
        CONTROL_MODULE_VOLTAGE -> (bytes[0] * 256 + bytes[1]) / 1000f
    }
}

/** Outcome of one ELM327 response parse. */
sealed interface ElmResponse {
    data class Data(val bytes: IntArray) : ElmResponse
    data object NoData : ElmResponse
    data class Error(val message: String) : ElmResponse
}

/**
 * ELM327 command layer (pure string protocol; transport-agnostic, unit-tested with captured responses).
 *
 * Initialization: `ATZ` (reset) → `ATE0` (echo off) → `ATL0` (linefeeds off) → `ATS0` (spaces off, optional) →
 * `ATH0` (headers off) → `ATSP0` (automatic protocol) → `0100` (forces the protocol search, also returns the
 * supported-PID bitmap) → `ATDP` (describe protocol).
 */
object Elm327Protocol {
    val INIT_SEQUENCE: List<String> = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")
    const val PROMPT = '>'

    private val errorTokens = listOf(
        "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS INIT: ...ERROR", "BUFFER FULL", "FB ERROR",
        "DATA ERROR", "STOPPED", "ACT ALERT", "LV RESET", "LP ALERT", "ERR",
    )

    /**
     * Normalizes a raw response: strips the prompt, echo of [command], "SEARCHING...", "BUS INIT: ...OK" and
     * whitespace noise; returns individual non-empty upper-case lines.
     */
    fun cleanLines(raw: String, command: String? = null): List<String> = raw
        .replace(PROMPT.toString(), "")
        .replace("\r", "\n")
        .split('\n')
        .map { it.trim().uppercase(Locale.ROOT) }
        .map { it.replace("SEARCHING...", "").replace("BUS INIT: ...OK", "").replace("BUS INIT:...OK", "").trim() }
        .filter { it.isNotEmpty() }
        .filter { command == null || it.replace(" ", "") != command.uppercase(Locale.ROOT) }

    /** True when an AT command response acknowledges success ("OK" or, for ATZ/ATI, an ELM identifier). */
    fun isOk(raw: String, command: String): Boolean {
        val lines = cleanLines(raw, command)
        if (command.equals("ATZ", true) || command.equals("ATI", true)) return lines.any { it.contains("ELM") }
        return lines.any { it == "OK" }
    }

    /** Extracts the ELM version string from an ATZ/ATI response, e.g. "ELM327 v1.5". */
    fun version(raw: String): String? = cleanLines(raw).firstOrNull { it.contains("ELM") }
        ?.let { Regex("ELM\\S*\\s*V?[0-9.]+").find(it)?.value }

    /**
     * Parses a mode-01 response for [pidCode]. Accepts spaced/unspaced hex, with or without CAN headers
     * (11-bit `7E8 03 41 0D 32`, 29-bit `18DAF110 03 41 0D 32`) and multiple ECUs (first valid answer wins).
     */
    fun parseMode01(raw: String, pidCode: Int, dataBytes: Int): ElmResponse {
        val lines = cleanLines(raw)
        if (lines.isEmpty()) return ElmResponse.NoData
        if (lines.any { it.contains("NO DATA") }) return ElmResponse.NoData
        lines.firstOrNull { line -> errorTokens.any { line.contains(it) } }?.let { return ElmResponse.Error(it) }
        if (lines.all { it == "?" }) return ElmResponse.Error("Unknown command")
        val marker = String.format(Locale.ROOT, "41%02X", pidCode)
        for (line in lines) {
            val hex = line.replace(" ", "").replace(":", "")
            if (!hex.all { it.isDigit() || it in 'A'..'F' }) continue
            var idx = hex.indexOf(marker)
            while (idx >= 0) {
                // Response bytes must start on a byte boundary relative to the line start.
                if (idx % 2 == 1 && !hasOddHeader(hex)) {
                    idx = hex.indexOf(marker, idx + 1)
                    continue
                }
                val start = idx + marker.length
                val end = start + dataBytes * 2
                if (end <= hex.length) {
                    val bytes = IntArray(dataBytes) { i -> hex.substring(start + 2 * i, start + 2 * i + 2).toInt(16) }
                    return ElmResponse.Data(bytes)
                }
                idx = hex.indexOf(marker, idx + 1)
            }
        }
        return ElmResponse.NoData
    }

    /** 11-bit CAN headers are 3 hex chars ("7E8"), which shifts the byte alignment by one nibble. */
    private fun hasOddHeader(hex: String): Boolean = hex.length % 2 == 1

    /**
     * Parses the supported-PID bitmap answer of `0100`/`0120`/`0140` (4 data bytes) into the set of supported PID
     * codes in `base+1 .. base+0x20`.
     */
    fun parseSupportedPids(raw: String, basePid: Int): Set<Int>? {
        val res = parseMode01(raw, basePid, 4) as? ElmResponse.Data ?: return null
        val out = HashSet<Int>()
        for (i in 0 until 32) {
            val byte = res.bytes[i / 8]
            val bit = 7 - (i % 8)
            if (byte shr bit and 1 == 1) out += basePid + i + 1
        }
        return out
    }

    /** Maps an `ATDP` answer like "AUTO, ISO 15765-4 (CAN 11/500)" to a display string. */
    fun protocolName(raw: String): String? = cleanLines(raw, "ATDP").firstOrNull { it != "OK" }
        ?.removePrefix("AUTO,")?.trim()
}
