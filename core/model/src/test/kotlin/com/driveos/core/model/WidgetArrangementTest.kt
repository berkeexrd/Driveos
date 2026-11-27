package com.driveos.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WidgetArrangementTest {

    @Test
    fun defaults_areNormalized_andCoverAllWidgets() {
        LayoutMode.entries.forEach { mode ->
            val a = WidgetArrangement.default(mode)
            assertThat(a.mode).isEqualTo(mode)
            assertThat(a.normalized()).isEqualTo(a)
            assertThat((a.orderedVisibleWidgets + a.hidden).toSet()).containsExactlyElementsIn(DashboardWidget.entries)
            assertThat(a.orderedVisibleWidgets).containsAtLeast(
                DashboardWidget.INFO_PANEL, DashboardWidget.DOCK, DashboardWidget.SPEED_ALERT,
            )
        }
    }

    @Test
    fun essentialWidgets_cannotBeHidden() {
        val a = WidgetArrangement.default(LayoutMode.STANDARD_LANDSCAPE)
        assertThat(a.hide(DashboardWidget.DOCK)).isEqualTo(a)
        val forced = WidgetArrangement(LayoutMode.PORTRAIT, emptyList(), setOf(DashboardWidget.INFO_PANEL)).normalized()
        assertThat(forced.isVisible(DashboardWidget.INFO_PANEL)).isTrue()
        assertThat(forced.hidden).doesNotContain(DashboardWidget.INFO_PANEL)
    }

    @Test
    fun normalized_removesDuplicates_andFillsHidden() {
        val a = WidgetArrangement(
            LayoutMode.ULTRA_WIDE,
            listOf(DashboardWidget.MEDIA_PLAYER, DashboardWidget.MEDIA_PLAYER),
            setOf(DashboardWidget.MEDIA_PLAYER),
        ).normalized()
        assertThat(a.orderedVisibleWidgets.first()).isEqualTo(DashboardWidget.MEDIA_PLAYER)
        assertThat(a.orderedVisibleWidgets.count { it == DashboardWidget.MEDIA_PLAYER }).isEqualTo(1)
        assertThat(a.hidden).doesNotContain(DashboardWidget.MEDIA_PLAYER)
        assertThat(a.hidden).contains(DashboardWidget.VEHICLE_GAUGES)
    }

    @Test
    fun move_show_hide() {
        val a = WidgetArrangement.default(LayoutMode.COMPACT_LANDSCAPE)
        val moved = a.move(0, 99)
        assertThat(moved.orderedVisibleWidgets.last()).isEqualTo(a.orderedVisibleWidgets.first())
        val shown = a.show(DashboardWidget.MEDIA_PLAYER, 0)
        assertThat(shown.orderedVisibleWidgets.first()).isEqualTo(DashboardWidget.MEDIA_PLAYER)
        assertThat(shown.hidden).doesNotContain(DashboardWidget.MEDIA_PLAYER)
        assertThat(shown.hide(DashboardWidget.MEDIA_PLAYER).normalized()).isEqualTo(a)
        assertThat(a.slots.size).isEqualTo(DashboardWidget.entries.size)
    }
}
