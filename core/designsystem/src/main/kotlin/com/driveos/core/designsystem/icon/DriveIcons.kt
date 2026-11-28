package com.driveos.core.designsystem.icon

import androidx.compose.ui.graphics.vector.ImageVector
import com.driveos.core.model.IconPack
import com.driveos.core.model.ManeuverType
import java.util.concurrent.ConcurrentHashMap

/**
 * Every DriveOS glyph. All artwork is original, drawn in code on a 24×24 grid in a minimalist line style
 * (round caps/joins). No Material icon assets are used.
 */
enum class DriveGlyph {
    NAVIGATION, MEDIA, PHONE, VEHICLE, CAMERA, APPS, SETTINGS,
    SEARCH, HOME, WORK, STAR, CLOCK, LOCATION,
    PLAY, PAUSE, NEXT, PREVIOUS, MIC,
    CHEVRON_LEFT, CHEVRON_RIGHT, CHEVRON_UP, CHEVRON_DOWN,
    ARROW_UP, ARROW_DOWN, PLUS, MINUS, CHECK, CLOSE, EDIT, DRAG_HANDLE, MORE,
    THERMAL, LOCK, BLUETOOTH, GAUGE, MESSAGE, USER, EYE, EYE_OFF, RESET, EXPORT, IMPORT,
    SUN, MOON, LAYOUT, WARNING, INFO, CALL_END, SPEAKER, SPEAKER_OFF,
    MY_LOCATION, ROUTE_OVERVIEW, COMPASS, FUEL, CHARGER, PARKING, HOSPITAL, COFFEE, LAYERS,

    // Maneuvers
    TURN_STRAIGHT, TURN_SLIGHT_LEFT, TURN_SLIGHT_RIGHT, TURN_LEFT, TURN_RIGHT, TURN_SHARP_LEFT, TURN_SHARP_RIGHT,
    TURN_U_TURN, TURN_MERGE, TURN_FORK_LEFT, TURN_FORK_RIGHT, TURN_RAMP_LEFT, TURN_RAMP_RIGHT,
    TURN_ROUNDABOUT, TURN_ROUNDABOUT_EXIT, TURN_DEPART, TURN_ARRIVE,
}

/** Stroke/geometry parameters of an icon pack (strokes in 24-unit viewport = dp at 24dp render size). */
internal data class PackStyle(val strokeWidth: Float, val cornerFactor: Float)

internal fun IconPack.style(): PackStyle = when (this) {
    IconPack.LINE -> PackStyle(strokeWidth = 1.5f, cornerFactor = 1f)
    IconPack.ROUNDED -> PackStyle(strokeWidth = 1.75f, cornerFactor = 1.8f)
    IconPack.BOLD -> PackStyle(strokeWidth = 2.25f, cornerFactor = 0.75f)
}

/** Glyph used for a navigation maneuver. */
fun ManeuverType.glyph(): DriveGlyph = when (this) {
    ManeuverType.DEPART -> DriveGlyph.TURN_DEPART
    ManeuverType.STRAIGHT, ManeuverType.UNKNOWN -> DriveGlyph.TURN_STRAIGHT
    ManeuverType.SLIGHT_LEFT -> DriveGlyph.TURN_SLIGHT_LEFT
    ManeuverType.SLIGHT_RIGHT -> DriveGlyph.TURN_SLIGHT_RIGHT
    ManeuverType.LEFT -> DriveGlyph.TURN_LEFT
    ManeuverType.RIGHT -> DriveGlyph.TURN_RIGHT
    ManeuverType.SHARP_LEFT -> DriveGlyph.TURN_SHARP_LEFT
    ManeuverType.SHARP_RIGHT -> DriveGlyph.TURN_SHARP_RIGHT
    ManeuverType.U_TURN -> DriveGlyph.TURN_U_TURN
    ManeuverType.MERGE -> DriveGlyph.TURN_MERGE
    ManeuverType.FORK_LEFT -> DriveGlyph.TURN_FORK_LEFT
    ManeuverType.FORK_RIGHT -> DriveGlyph.TURN_FORK_RIGHT
    ManeuverType.RAMP_LEFT -> DriveGlyph.TURN_RAMP_LEFT
    ManeuverType.RAMP_RIGHT -> DriveGlyph.TURN_RAMP_RIGHT
    ManeuverType.ROUNDABOUT -> DriveGlyph.TURN_ROUNDABOUT
    ManeuverType.ROUNDABOUT_EXIT -> DriveGlyph.TURN_ROUNDABOUT_EXIT
    ManeuverType.ARRIVE -> DriveGlyph.TURN_ARRIVE
}

/**
 * Icon registry. `DriveIcons.vector(glyph, pack)` returns a cached [ImageVector]; vectors are built lazily
 * once per (glyph, pack) and are immutable, so they can be shared freely (also by :core:map for maneuvers).
 */
object DriveIcons {
    private val cache = ConcurrentHashMap<Pair<DriveGlyph, IconPack>, ImageVector>()

    fun vector(glyph: DriveGlyph, pack: IconPack = IconPack.LINE): ImageVector =
        cache.getOrPut(glyph to pack) { build(glyph, pack) }

    fun maneuver(type: ManeuverType, pack: IconPack = IconPack.LINE): ImageVector = vector(type.glyph(), pack)

    private fun build(glyph: DriveGlyph, pack: IconPack): ImageVector {
        val s = pack.style()
        val (mirror, base) = when (glyph) {
            DriveGlyph.TURN_SLIGHT_RIGHT -> true to DriveGlyph.TURN_SLIGHT_LEFT
            DriveGlyph.TURN_RIGHT -> true to DriveGlyph.TURN_LEFT
            DriveGlyph.TURN_SHARP_RIGHT -> true to DriveGlyph.TURN_SHARP_LEFT
            DriveGlyph.TURN_FORK_RIGHT -> true to DriveGlyph.TURN_FORK_LEFT
            DriveGlyph.TURN_RAMP_RIGHT -> true to DriveGlyph.TURN_RAMP_LEFT
            DriveGlyph.CHEVRON_RIGHT -> true to DriveGlyph.CHEVRON_LEFT
            DriveGlyph.NEXT -> true to DriveGlyph.PREVIOUS
            else -> false to glyph
        }
        return buildGlyph("${pack.name.lowercase()}_${glyph.name.lowercase()}", s.strokeWidth, s.cornerFactor, mirror) {
            draw(base)
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun GlyphScope.draw(glyph: DriveGlyph) {
        when (glyph) {
            DriveGlyph.NAVIGATION -> stroke { m(12f, 3f); l(19f, 20f); l(12f, 16.2f); l(5f, 20f); z() }
            DriveGlyph.MEDIA -> stroke {
                m(9f, 17.5f); v(5.8f); l(19f, 3.8f); v(15.5f)
                circle(6.5f, 17.5f, 2.5f)
                circle(16.5f, 15.5f, 2.5f)
            }
            DriveGlyph.PHONE -> stroke {
                m(6f, 3.5f); h(8.6f); l(10.2f, 7.8f); l(8.2f, 9.4f)
                c(9.3f, 11.8f, 12.2f, 14.7f, 14.6f, 15.8f)
                l(16.2f, 13.8f); l(20.5f, 15.4f); v(18f)
                c(20.5f, 19.4f, 19.4f, 20.5f, 18f, 20.5f)
                c(10.2f, 20.1f, 3.9f, 13.8f, 3.5f, 6f)
                c(3.5f, 4.6f, 4.6f, 3.5f, 6f, 3.5f); z()
            }
            DriveGlyph.VEHICLE -> stroke {
                rrect(3f, 10.5f, 21f, 17.5f, 2.5f)
                m(5.2f, 10.5f); l(7.1f, 6.3f); c(7.4f, 5.6f, 8.1f, 5f, 8.9f, 5f); h(15.1f)
                c(15.9f, 5f, 16.6f, 5.6f, 16.9f, 6.3f); l(18.8f, 10.5f)
                m(6f, 17.5f); v(19.5f); m(18f, 17.5f); v(19.5f)
                circle(7f, 14f, 1f); circle(17f, 14f, 1f)
            }
            DriveGlyph.CAMERA -> stroke {
                rrect(3f, 7f, 21f, 19f, 2.5f)
                m(8.5f, 7f); l(10f, 4.5f); h(14f); l(15.5f, 7f)
                circle(12f, 13f, 3.5f)
            }
            DriveGlyph.APPS -> stroke {
                rrect(4f, 4f, 10.5f, 10.5f, 1.8f); rrect(13.5f, 4f, 20f, 10.5f, 1.8f)
                rrect(4f, 13.5f, 10.5f, 20f, 1.8f); rrect(13.5f, 13.5f, 20f, 20f, 1.8f)
            }
            DriveGlyph.SETTINGS -> stroke {
                m(4f, 6f); h(12.5f); m(17.5f, 6f); h(20f); circle(15f, 6f, 2.5f)
                m(4f, 12f); h(6f); m(11f, 12f); h(20f); circle(8.5f, 12f, 2.5f)
                m(4f, 18f); h(10.5f); m(15.5f, 18f); h(20f); circle(13f, 18f, 2.5f)
            }
            DriveGlyph.SEARCH -> stroke { circle(10.5f, 10.5f, 6.5f); m(15.4f, 15.4f); l(20.5f, 20.5f) }
            DriveGlyph.HOME -> stroke {
                m(3.5f, 11f); l(12f, 3.8f); l(20.5f, 11f)
                m(6f, 9f); v(19.5f); h(18f); v(9f)
                m(10f, 19.5f); v(14.5f); h(14f); v(19.5f)
            }
            DriveGlyph.WORK -> stroke {
                rrect(3.5f, 7.5f, 20.5f, 19.5f, 2.5f)
                m(9f, 7.5f); v(5.5f); c(9f, 4.9f, 9.4f, 4.5f, 10f, 4.5f); h(14f)
                c(14.6f, 4.5f, 15f, 4.9f, 15f, 5.5f); v(7.5f)
                m(3.5f, 12.5f); h(20.5f)
            }
            DriveGlyph.STAR -> stroke {
                m(12f, 3.5f); l(14.6f, 8.9f); l(20.5f, 9.6f); l(16.1f, 13.6f); l(17.3f, 19.5f)
                l(12f, 16.5f); l(6.7f, 19.5f); l(7.9f, 13.6f); l(3.5f, 9.6f); l(9.4f, 8.9f); z()
            }
            DriveGlyph.CLOCK -> stroke { circle(12f, 12f, 8.5f); m(12f, 7f); v(12f); l(15.5f, 14f) }
            DriveGlyph.LOCATION, DriveGlyph.TURN_ARRIVE -> stroke {
                m(12f, 21f); c(12f, 21f, 5.5f, 15f, 5.5f, 10f)
                a(6.5f, large = false, sweep = true, x = 18.5f, y = 10f)
                c(18.5f, 15f, 12f, 21f, 12f, 21f); z()
                circle(12f, 10f, 2.5f)
            }
            DriveGlyph.PLAY -> fill { m(8f, 5.5f); l(18.5f, 12f); l(8f, 18.5f); z() }
            DriveGlyph.PAUSE -> stroke { m(8.5f, 5.5f); v(18.5f); m(15.5f, 5.5f); v(18.5f) }
            DriveGlyph.PREVIOUS -> {
                fill { m(18f, 6f); l(9.5f, 12f); l(18f, 18f); z() }
                stroke { m(6f, 6f); v(18f) }
            }
            DriveGlyph.MIC -> stroke {
                rrect(9f, 3.5f, 15f, 14f, 3f)
                m(5.5f, 11f); c(5.5f, 14.6f, 8.4f, 17.5f, 12f, 17.5f); c(15.6f, 17.5f, 18.5f, 14.6f, 18.5f, 11f)
                m(12f, 17.5f); v(20.5f); m(9f, 20.5f); h(15f)
            }
            DriveGlyph.CHEVRON_LEFT -> stroke { m(14.5f, 5.5f); l(8f, 12f); l(14.5f, 18.5f) }
            DriveGlyph.CHEVRON_UP -> stroke { m(5.5f, 14.5f); l(12f, 8f); l(18.5f, 14.5f) }
            DriveGlyph.CHEVRON_DOWN -> stroke { m(5.5f, 9.5f); l(12f, 16f); l(18.5f, 9.5f) }
            DriveGlyph.ARROW_UP -> stroke { m(12f, 19.5f); v(4.5f); m(6.5f, 10f); l(12f, 4.5f); l(17.5f, 10f) }
            DriveGlyph.ARROW_DOWN -> stroke { m(12f, 4.5f); v(19.5f); m(6.5f, 14f); l(12f, 19.5f); l(17.5f, 14f) }
            DriveGlyph.PLUS -> stroke { m(12f, 5f); v(19f); m(5f, 12f); h(19f) }
            DriveGlyph.CHECK -> stroke { m(5f, 12.5f); l(9.5f, 17f); l(19f, 7f) }
            DriveGlyph.CLOSE -> stroke { m(6f, 6f); l(18f, 18f); m(18f, 6f); l(6f, 18f) }
            DriveGlyph.EDIT -> stroke {
                m(4f, 20f); l(5f, 15.5f); l(15.5f, 5f); c(16.3f, 4.2f, 17.7f, 4.2f, 18.5f, 5f); l(19f, 5.5f)
                c(19.8f, 6.3f, 19.8f, 7.7f, 19f, 8.5f); l(8.5f, 19f); z()
                m(13.5f, 7f); l(17f, 10.5f)
            }
            DriveGlyph.DRAG_HANDLE -> stroke { m(5f, 9f); h(19f); m(5f, 15f); h(19f) }
            DriveGlyph.THERMAL -> stroke {
                m(10f, 14f); v(5.5f); a(2f, large = false, sweep = true, x = 14f, y = 5.5f); v(14f)
                a(4f, large = true, sweep = true, x = 10f, y = 14f); z()
                m(12f, 9f); v(16.5f)
            }
            DriveGlyph.LOCK -> stroke {
                rrect(5f, 10.5f, 19f, 20f, 2.5f)
                m(8f, 10.5f); v(7.5f); a(4f, large = false, sweep = true, x = 16f, y = 7.5f); v(10.5f)
                m(12f, 14.5f); v(16f)
            }
            DriveGlyph.BLUETOOTH -> stroke {
                m(7f, 7.5f); l(17f, 16.5f); l(12f, 20.5f); v(3.5f); l(17f, 7.5f); l(7f, 16.5f)
            }
            DriveGlyph.GAUGE -> stroke {
                m(4.6f, 17f); a(8.5f, large = true, sweep = true, x = 19.4f, y = 17f)
                m(12f, 15f); l(16f, 10f)
                circle(12f, 15.5f, 1.2f)
            }
            DriveGlyph.MESSAGE -> stroke {
                m(4f, 6.5f); c(4f, 5.4f, 4.9f, 4.5f, 6f, 4.5f); h(18f); c(19.1f, 4.5f, 20f, 5.4f, 20f, 6.5f); v(14.5f)
                c(20f, 15.6f, 19.1f, 16.5f, 18f, 16.5f); h(10f); l(5.5f, 20f); v(16.5f)
                c(4.7f, 16.3f, 4f, 15.5f, 4f, 14.5f); z()
                m(8f, 9f); h(16f); m(8f, 12.5f); h(13f)
            }
            DriveGlyph.USER -> stroke {
                circle(12f, 8.5f, 4f)
                m(4.5f, 20f); c(5.3f, 16.5f, 8.3f, 14.5f, 12f, 14.5f); c(15.7f, 14.5f, 18.7f, 16.5f, 19.5f, 20f)
            }
            DriveGlyph.EYE -> stroke {
                m(2.5f, 12f); c(4.5f, 8f, 8f, 5.5f, 12f, 5.5f); c(16f, 5.5f, 19.5f, 8f, 21.5f, 12f)
                c(19.5f, 16f, 16f, 18.5f, 12f, 18.5f); c(8f, 18.5f, 4.5f, 16f, 2.5f, 12f); z()
                circle(12f, 12f, 3f)
            }
            DriveGlyph.EYE_OFF -> stroke {
                m(2.5f, 12f); c(4.5f, 8f, 8f, 5.5f, 12f, 5.5f); c(16f, 5.5f, 19.5f, 8f, 21.5f, 12f)
                c(19.5f, 16f, 16f, 18.5f, 12f, 18.5f); c(8f, 18.5f, 4.5f, 16f, 2.5f, 12f); z()
                m(4f, 4f); l(20f, 20f)
            }
            DriveGlyph.RESET -> stroke {
                m(5.2f, 9f); a(7.5f, large = true, sweep = true, x = 4.6f, y = 13.8f)
                m(4.5f, 4.5f); v(9f); h(9f)
            }
            DriveGlyph.EXPORT -> stroke {
                m(12f, 15f); v(3.5f); m(7.5f, 8f); l(12f, 3.5f); l(16.5f, 8f)
                m(4.5f, 14f); v(18.5f); c(4.5f, 19.6f, 5.4f, 20.5f, 6.5f, 20.5f); h(17.5f)
                c(18.6f, 20.5f, 19.5f, 19.6f, 19.5f, 18.5f); v(14f)
            }
            DriveGlyph.IMPORT -> stroke {
                m(12f, 3.5f); v(15f); m(7.5f, 10.5f); l(12f, 15f); l(16.5f, 10.5f)
                m(4.5f, 14f); v(18.5f); c(4.5f, 19.6f, 5.4f, 20.5f, 6.5f, 20.5f); h(17.5f)
                c(18.6f, 20.5f, 19.5f, 19.6f, 19.5f, 18.5f); v(14f)
            }
            DriveGlyph.SUN -> stroke {
                circle(12f, 12f, 4f)
                m(12f, 2.5f); v(4.5f); m(12f, 19.5f); v(21.5f); m(2.5f, 12f); h(4.5f); m(19.5f, 12f); h(21.5f)
                m(5.3f, 5.3f); l(6.7f, 6.7f); m(17.3f, 17.3f); l(18.7f, 18.7f)
                m(5.3f, 18.7f); l(6.7f, 17.3f); m(17.3f, 6.7f); l(18.7f, 5.3f)
            }
            DriveGlyph.MOON -> stroke {
                m(19.5f, 14.5f); a(8f, large = true, sweep = false, x = 9.5f, y = 4.5f)
                a(6.5f, large = false, sweep = true, x = 19.5f, y = 14.5f); z()
            }
            DriveGlyph.LAYOUT -> stroke {
                rrect(3.5f, 4.5f, 20.5f, 19.5f, 2.5f)
                m(9.5f, 4.5f); v(19.5f); m(9.5f, 12f); h(20.5f)
            }
            DriveGlyph.WARNING -> stroke {
                m(12f, 4f); l(21f, 19.5f); h(3f); z()
                m(12f, 10f); v(14f); m(12f, 16.8f); v(16.9f)
            }
            DriveGlyph.INFO -> stroke { circle(12f, 12f, 8.5f); m(12f, 11f); v(16.5f); m(12f, 7.6f); v(7.7f) }
            DriveGlyph.CALL_END -> stroke {
                m(3.5f, 13.5f); c(8.2f, 9.2f, 15.8f, 9.2f, 20.5f, 13.5f); l(19f, 16.5f); l(15.5f, 15f); v(12.8f)
                c(13.2f, 12.1f, 10.8f, 12.1f, 8.5f, 12.8f); v(15f); l(5f, 16.5f); z()
            }
            DriveGlyph.SPEAKER -> stroke {
                m(4f, 9.5f); h(7.5f); l(12.5f, 5f); v(19f); l(7.5f, 14.5f); h(4f); z()
                m(16f, 9f); c(17.3f, 10.6f, 17.3f, 13.4f, 16f, 15f)
                m(18.5f, 6.5f); c(21f, 9.6f, 21f, 14.4f, 18.5f, 17.5f)
            }
            DriveGlyph.SPEAKER_OFF -> stroke {
                m(4f, 9.5f); h(7.5f); l(12.5f, 5f); v(19f); l(7.5f, 14.5f); h(4f); z()
                m(16f, 9f); l(21f, 15f)
                m(21f, 9f); l(16f, 15f)
            }
            DriveGlyph.MINUS -> stroke { m(5f, 12f); h(19f) }
            DriveGlyph.MORE -> {
                fill { circle(6f, 12f, 1.7f); circle(12f, 12f, 1.7f); circle(18f, 12f, 1.7f) }
            }
            DriveGlyph.MY_LOCATION -> stroke {
                circle(12f, 12f, 6.2f)
                circle(12f, 12f, 2f)
                m(12f, 2.5f); v(5.5f); m(12f, 18.5f); v(21.5f)
                m(2.5f, 12f); h(5.5f); m(18.5f, 12f); h(21.5f)
            }
            DriveGlyph.ROUTE_OVERVIEW -> stroke {
                circle(6.5f, 18f, 2.2f)
                circle(17.5f, 6f, 2.2f)
                m(6.5f, 15.8f); v(9.5f); c(6.5f, 7.5f, 8f, 6f, 10f, 6f); h(15.3f)
            }
            DriveGlyph.COMPASS -> stroke {
                circle(12f, 12f, 8.8f)
                m(15.2f, 8.8f); l(13.2f, 13.2f); l(8.8f, 15.2f); l(10.8f, 10.8f); z()
            }
            DriveGlyph.FUEL -> stroke {
                rrect(4.5f, 4f, 14.5f, 20f, 2f)
                m(7f, 8f); h(12f); v(12f); h(7f); z()
                m(14.5f, 9.5f); h(17f); c(18.1f, 9.5f, 19f, 10.4f, 19f, 11.5f); v(16.5f)
                c(19f, 17.6f, 18.1f, 18.5f, 17f, 18.5f); h(16f)
            }
            DriveGlyph.CHARGER -> stroke {
                m(13.5f, 3f); l(6.5f, 13f); h(12f); l(10.5f, 21f); l(17.5f, 11f); h(12f); z()
            }
            DriveGlyph.PARKING -> stroke {
                rrect(4f, 4f, 20f, 20f, 3.5f)
                m(9.5f, 16.5f); v(7.5f); h(13f); c(14.7f, 7.5f, 16f, 8.8f, 16f, 10.3f)
                c(16f, 11.8f, 14.7f, 13f, 13f, 13f); h(9.5f)
            }
            DriveGlyph.HOSPITAL -> stroke {
                rrect(4f, 4f, 20f, 20f, 3.5f)
                m(12f, 8f); v(16f); m(8f, 12f); h(16f)
            }
            DriveGlyph.COFFEE -> stroke {
                m(4.5f, 9.5f); h(16.5f); v(14.5f); c(16.5f, 17.5f, 14.2f, 19.5f, 11.2f, 19.5f)
                h(9.8f); c(6.8f, 19.5f, 4.5f, 17.5f, 4.5f, 14.5f); z()
                m(16.5f, 11f); h(18.2f); c(19.5f, 11f, 20.5f, 12f, 20.5f, 13.3f)
                c(20.5f, 14.6f, 19.5f, 15.6f, 18.2f, 15.6f); h(16.5f)
                m(8.5f, 5f); v(7f); m(12.5f, 5f); v(7f)
            }
            DriveGlyph.LAYERS -> stroke {
                m(12f, 4f); l(20.5f, 8.5f); l(12f, 13f); l(3.5f, 8.5f); z()
                m(3.5f, 12.5f); l(12f, 17f); l(20.5f, 12.5f)
                m(3.5f, 16.5f); l(12f, 21f); l(20.5f, 16.5f)
            }

            // ---- Maneuvers (right-hand variants are mirrored from the left ones) ----
            DriveGlyph.TURN_STRAIGHT -> stroke { m(12f, 20.5f); v(4.5f); m(7f, 9.5f); l(12f, 4.5f); l(17f, 9.5f) }
            DriveGlyph.TURN_SLIGHT_LEFT -> stroke {
                m(14.5f, 20.5f); v(13.5f); l(7.5f, 6.5f)
                m(7.5f, 12f); v(6.5f); h(13f)
            }
            DriveGlyph.TURN_LEFT -> stroke {
                m(16f, 20.5f); v(12f); c(16f, 10.1f, 14.4f, 8.5f, 12.5f, 8.5f); h(5f)
                m(9f, 4.5f); l(5f, 8.5f); l(9f, 12.5f)
            }
            DriveGlyph.TURN_SHARP_LEFT -> stroke {
                m(16f, 20.5f); v(8f); q(16f, 4.5f, 12.5f, 6.5f); l(6.5f, 15f)
                m(6.5f, 10f); v(15f); h(11.5f)
            }
            DriveGlyph.TURN_U_TURN -> stroke {
                m(16.5f, 20.5f); v(9f); a(4.25f, large = false, sweep = false, x = 8f, y = 9f); v(17.5f)
                m(4.5f, 14f); l(8f, 17.5f); l(11.5f, 14f)
            }
            DriveGlyph.TURN_MERGE -> stroke {
                m(6.5f, 20.5f); q(6.5f, 13.5f, 12f, 10.5f); v(4.5f)
                m(17.5f, 20.5f); q(17.5f, 13.5f, 12f, 10.5f)
                m(8f, 8.5f); l(12f, 4.5f); l(16f, 8.5f)
            }
            DriveGlyph.TURN_FORK_LEFT -> {
                stroke(alpha = 0.45f) { m(12f, 13f); l(17f, 6f) }
                stroke { m(12f, 20.5f); v(13f); l(7f, 6f); m(7f, 11f); v(6f); h(12f) }
            }
            DriveGlyph.TURN_RAMP_LEFT -> {
                stroke(alpha = 0.45f) { m(15f, 20.5f); v(4f) }
                stroke { m(15f, 20.5f); v(14.5f); l(8f, 7.5f); m(8f, 12.5f); v(7.5f); h(13f) }
            }
            DriveGlyph.TURN_ROUNDABOUT -> stroke {
                circle(12f, 10f, 4f)
                m(12f, 20.5f); v(14f)
                m(14.8f, 7.2f); l(18.5f, 3.5f)
                m(14f, 3.5f); h(18.5f); v(8f)
            }
            DriveGlyph.TURN_ROUNDABOUT_EXIT -> stroke {
                circle(11f, 11f, 4f)
                m(11f, 20.5f); v(15f)
                m(15f, 11f); h(20.5f)
                m(17.5f, 8f); l(20.5f, 11f); l(17.5f, 14f)
            }
            DriveGlyph.TURN_DEPART -> stroke {
                circle(12f, 18f, 2.2f)
                m(12f, 15.8f); v(4.5f); m(7.5f, 9f); l(12f, 4.5f); l(16.5f, 9f)
            }
            // Mirrored bases are mapped in build(); these branches are never reached directly.
            DriveGlyph.TURN_SLIGHT_RIGHT, DriveGlyph.TURN_RIGHT, DriveGlyph.TURN_SHARP_RIGHT,
            DriveGlyph.TURN_FORK_RIGHT, DriveGlyph.TURN_RAMP_RIGHT, DriveGlyph.CHEVRON_RIGHT, DriveGlyph.NEXT,
            -> error("mirrored glyph $glyph must be resolved by build()")
        }
    }
}
