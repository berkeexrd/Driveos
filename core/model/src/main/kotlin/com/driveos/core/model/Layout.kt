package com.driveos.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * The five adaptive dashboard layouts (PRODUCT_SPEC "Adaptive Layout Engine").
 *
 * Resolved at runtime by `:core:adaptive` from window metrics (WindowSizeClass + aspect-ratio buckets);
 * never from device models. Persisted by name, so never rename constants.
 */
@Serializable
enum class LayoutMode {
    /** e.g. 800x480, 1024x600 landscape: one compact glass card + bottom dock, secondary widgets collapsed. */
    COMPACT_LANDSCAPE,

    /** e.g. 1280x720, 1280x800, 1920x1080: left info panel, status pill, search, dock, mini player. */
    STANDARD_LANDSCAPE,

    /** Aspect ratio >= ~2.4:1 (1920x720, 2560x720): three zones with max-width constraints. */
    ULTRA_WIDE,

    /** e.g. 1080x2400, 1200x1920: top map (~55–60%), stacked info + media sheet, bottom dock. */
    PORTRAIT,

    /** Near-square / unusual ratios: deterministic fallback rule table (documented in :core:adaptive). */
    SQUARE_FALLBACK,
}

/**
 * Every arrangeable dashboard element. Persisted by name — never rename, only append.
 *
 * @property isEssential essential widgets are driver-safety critical and can never be hidden by the
 *   customization engine (they may only be re-ordered). [WidgetArrangement.normalized] enforces this.
 */
@Serializable
enum class DashboardWidget(val isEssential: Boolean) {
    /** Speed, speed limit, gear row, next turn, ETA, performance footer. */
    INFO_PANEL(isEssential = true),

    /** Top-center digital clock + ambient temperature pill. */
    STATUS_PILL(isEssential = false),

    /** "Where to?" search trigger. */
    SEARCH_BAR(isEssential = false),

    /** Home / Work chips with live ETA. */
    QUICK_DESTINATIONS(isEssential = false),

    /** Mini media player (artwork, title, artist, play/pause). */
    MEDIA_PLAYER(isEssential = false),

    /** Bottom-center 7-destination dock. */
    DOCK(isEssential = true),

    /** Favorite contacts quick-dial row. */
    QUICK_CALLS(isEssential = false),

    /** Distraction-safe message notification list. */
    MESSAGES(isEssential = false),

    /** OBD live gauges (rpm, coolant, ...). */
    VEHICLE_GAUGES(isEssential = false),

    /** Overspeed banner / visual alert. */
    SPEED_ALERT(isEssential = true),
}

/** The seven dock destinations, in display order. Persisted by name. */
@Serializable
enum class DockDestination {
    NAVIGATION,
    MEDIA,
    PHONE,
    VEHICLE,
    CAMERA,
    APPS,
    SETTINGS,
}

/**
 * A widget's position inside a [WidgetArrangement]; convenient for drag-and-drop UIs.
 *
 * @property index 0-based position within [WidgetArrangement.orderedVisibleWidgets], or -1 when hidden.
 */
@Immutable
data class WidgetSlot(
    val widget: DashboardWidget,
    val index: Int,
    val visible: Boolean,
)

/**
 * User customization of which widgets are shown, and in which priority order, for one [LayoutMode].
 *
 * Semantics:
 * - [orderedVisibleWidgets] is a priority order. The layout engine assigns widgets to its zones for the
 *   mode in this order (earlier = more prominent / placed first); widgets that do not fit a zone budget
 *   are collapsed by the layout engine, never silently dropped from this model.
 * - [hidden] widgets are not rendered in this mode.
 * - A *normalized* arrangement contains every [DashboardWidget] exactly once across both collections and
 *   all essential widgets are visible. Always persist/consume `normalized()` values.
 */
@Immutable
@Serializable
data class WidgetArrangement(
    val mode: LayoutMode,
    val orderedVisibleWidgets: List<DashboardWidget>,
    val hidden: Set<DashboardWidget> = emptySet(),
) {
    /** Slots for all widgets: visible ones in order followed by hidden ones (index = -1). */
    val slots: List<WidgetSlot>
        get() = orderedVisibleWidgets.mapIndexed { i, w -> WidgetSlot(w, i, visible = true) } +
            hidden.sortedBy { it.ordinal }.map { WidgetSlot(it, -1, visible = false) }

    fun isVisible(widget: DashboardWidget): Boolean = widget in orderedVisibleWidgets

    /**
     * Returns a canonical copy: duplicates removed (first occurrence wins), essential widgets forced
     * visible (appended if missing), any widget absent from both collections added to [hidden],
     * and [hidden] disjoint from the visible list.
     */
    fun normalized(): WidgetArrangement {
        val visible = LinkedHashSet<DashboardWidget>()
        orderedVisibleWidgets.forEach { visible += it }
        hidden.filter { it.isEssential }.forEach { visible += it }
        DashboardWidget.entries.filter { it.isEssential && it !in visible }.forEach { visible += it }
        val newHidden = DashboardWidget.entries.filter { it !in visible }.toSet()
        return copy(orderedVisibleWidgets = visible.toList(), hidden = newHidden)
    }

    /** Moves a visible widget from [fromIndex] to [toIndex] (drag-and-drop). Out-of-range indices are clamped. */
    fun move(fromIndex: Int, toIndex: Int): WidgetArrangement {
        if (fromIndex !in orderedVisibleWidgets.indices) return this
        val list = orderedVisibleWidgets.toMutableList()
        val item = list.removeAt(fromIndex)
        list.add(toIndex.coerceIn(0, list.size), item)
        return copy(orderedVisibleWidgets = list)
    }

    /** Hides [widget]; no-op for essential widgets. */
    fun hide(widget: DashboardWidget): WidgetArrangement {
        if (widget.isEssential) return this
        return copy(orderedVisibleWidgets = orderedVisibleWidgets - widget, hidden = hidden + widget)
    }

    /** Shows [widget] at [index] (default: end of the visible list). */
    fun show(widget: DashboardWidget, index: Int = orderedVisibleWidgets.size): WidgetArrangement {
        val list = (orderedVisibleWidgets - widget).toMutableList()
        list.add(index.coerceIn(0, list.size), widget)
        return copy(orderedVisibleWidgets = list, hidden = hidden - widget)
    }

    companion object {
        /** Spec-derived default arrangement for each mode (already normalized). */
        fun default(mode: LayoutMode): WidgetArrangement {
            val visible = when (mode) {
                LayoutMode.COMPACT_LANDSCAPE -> listOf(
                    DashboardWidget.INFO_PANEL,
                    DashboardWidget.SPEED_ALERT,
                    DashboardWidget.DOCK,
                    DashboardWidget.STATUS_PILL,
                )
                LayoutMode.STANDARD_LANDSCAPE -> listOf(
                    DashboardWidget.INFO_PANEL,
                    DashboardWidget.SPEED_ALERT,
                    DashboardWidget.STATUS_PILL,
                    DashboardWidget.SEARCH_BAR,
                    DashboardWidget.QUICK_DESTINATIONS,
                    DashboardWidget.DOCK,
                    DashboardWidget.MEDIA_PLAYER,
                )
                LayoutMode.ULTRA_WIDE -> listOf(
                    DashboardWidget.INFO_PANEL,
                    DashboardWidget.SPEED_ALERT,
                    DashboardWidget.STATUS_PILL,
                    DashboardWidget.SEARCH_BAR,
                    DashboardWidget.QUICK_DESTINATIONS,
                    DashboardWidget.DOCK,
                    DashboardWidget.MEDIA_PLAYER,
                    DashboardWidget.QUICK_CALLS,
                    DashboardWidget.MESSAGES,
                )
                LayoutMode.PORTRAIT -> listOf(
                    DashboardWidget.SEARCH_BAR,
                    DashboardWidget.INFO_PANEL,
                    DashboardWidget.SPEED_ALERT,
                    DashboardWidget.STATUS_PILL,
                    DashboardWidget.QUICK_DESTINATIONS,
                    DashboardWidget.MEDIA_PLAYER,
                    DashboardWidget.DOCK,
                )
                LayoutMode.SQUARE_FALLBACK -> listOf(
                    DashboardWidget.INFO_PANEL,
                    DashboardWidget.SPEED_ALERT,
                    DashboardWidget.STATUS_PILL,
                    DashboardWidget.DOCK,
                    DashboardWidget.MEDIA_PLAYER,
                )
            }
            return WidgetArrangement(mode, visible).normalized()
        }

        /** Defaults for all modes. */
        fun defaults(): Map<LayoutMode, WidgetArrangement> = LayoutMode.entries.associateWith { default(it) }
    }
}
