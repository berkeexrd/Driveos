package com.driveos.core.vehicle.speedlimit

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Parses OSM `maxspeed` values (https://wiki.openstreetmap.org/wiki/Key:maxspeed) into km/h.
 * Returns null for anything that is not a definite numeric limit ("none", "signals", "variable", "walk",
 * ambiguous lists, unknown implicit codes) — the app never guesses (A-015).
 */
object MaxSpeedParser {
    private const val MPH_TO_KPH = 1.609344
    private const val KNOTS_TO_KPH = 1.852

    private val numeric = Regex("""^(\d{1,3}(?:\.\d+)?)\s*(km/h|kmh|kph|mph|knots)?$""")
    private val zone = Regex("""^[A-Z]{2}:zone:?(\d{1,3})$""")

    /**
     * Implicit country/road-class limits (OSM wiki "Default speed limits", only well-established codes).
     * Values in km/h; null = no general limit (e.g. DE motorway).
     */
    private val implicit: Map<String, Int?> = mapOf(
        "TR:urban" to 50, "TR:rural" to 90, "TR:motorway" to 120, "TR:trunk" to 110,
        "DE:urban" to 50, "DE:rural" to 100, "DE:motorway" to null, "DE:living_street" to 7,
        "AT:urban" to 50, "AT:rural" to 100, "AT:motorway" to 130, "AT:trunk" to 100,
        "CH:urban" to 50, "CH:rural" to 80, "CH:trunk" to 100, "CH:motorway" to 120,
        "FR:urban" to 50, "FR:rural" to 80, "FR:motorway" to 130, "FR:walk" to null,
        "IT:urban" to 50, "IT:rural" to 90, "IT:trunk" to 110, "IT:motorway" to 130,
        "ES:urban" to 50, "ES:rural" to 90, "ES:motorway" to 120, "ES:trunk" to 100,
        "NL:urban" to 50, "NL:rural" to 80, "NL:trunk" to 100, "NL:motorway" to 100,
        "BE:urban" to 50, "BE-VLG:rural" to 70, "BE-WAL:rural" to 90, "BE:motorway" to 120,
        "PL:urban" to 50, "PL:rural" to 90, "PL:expressway" to 120, "PL:motorway" to 140,
        "RU:urban" to 60, "RU:rural" to 90, "RU:motorway" to 110, "RU:living_street" to 20,
        "UA:urban" to 50, "UA:rural" to 90, "UA:motorway" to 130, "UA:trunk" to 110,
        "GR:urban" to 50, "GR:rural" to 90, "GR:motorway" to 130, "GR:trunk" to 110,
        "BG:urban" to 50, "BG:rural" to 90, "BG:motorway" to 140, "BG:trunk" to 120,
        "RO:urban" to 50, "RO:rural" to 90, "RO:trunk" to 100, "RO:motorway" to 130,
        "GB:nsl_single" to 97, "GB:nsl_dual" to 113, "GB:motorway" to 113,
        "IE:urban" to 50, "IE:rural" to 80, "IE:national" to 100, "IE:motorway" to 120,
        "AZ:urban" to 60, "AZ:rural" to 90, "GE:urban" to 60, "GE:rural" to 80,
    )

    fun parseKph(raw: String?): Int? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.contains(';') || value.contains('|')) return null // multiple/lane values: ambiguous
        val lower = value.lowercase(Locale.ROOT)
        if (lower in setOf("none", "signals", "variable", "walk", "unknown", "implicit", "no")) return null
        numeric.matchEntire(lower)?.let { m ->
            val n = m.groupValues[1].toDoubleOrNull() ?: return null
            val kph = when (m.groupValues[2]) {
                "mph" -> n * MPH_TO_KPH
                "knots" -> n * KNOTS_TO_KPH
                else -> n
            }
            val rounded = kph.roundToInt()
            return rounded.takeIf { it in 5..200 }
        }
        zone.matchEntire(value)?.let { m -> return m.groupValues[1].toIntOrNull()?.takeIf { it in 5..200 } }
        if (implicit.containsKey(value)) return implicit[value]
        return null
    }
}
