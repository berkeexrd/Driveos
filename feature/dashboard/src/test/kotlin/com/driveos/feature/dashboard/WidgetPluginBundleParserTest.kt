package com.driveos.feature.dashboard

import com.driveos.feature.dashboard.widget.WidgetPluginBundleParser
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WidgetPluginBundleParserTest {

    @Test
    fun parse_extractsValidDrivingSafeCardWithHexAccent() {
        val card = WidgetPluginBundleParser.parse(
            packageName = "com.example.ev",
            serviceName = "com.example.ev.BatteryWidgetService",
            fallbackLabel = "Fallback",
            metaData = mapOf(
                WidgetPluginBundleParser.META_TITLE to "Battery SoC",
                WidgetPluginBundleParser.META_PRIMARY_VALUE to "82%",
                WidgetPluginBundleParser.META_SUBTITLE to "Range 310 km",
                WidgetPluginBundleParser.META_ACCENT_ARGB to "#2ED573",
                WidgetPluginBundleParser.META_DRIVING_SAFE to true,
            ),
            nowEpochMs = 12_345L,
        )

        assertThat(card).isNotNull()
        assertThat(card!!.pluginId).isEqualTo("com.example.ev/com.example.ev.BatteryWidgetService")
        assertThat(card.title).isEqualTo("Battery SoC")
        assertThat(card.primaryValue).isEqualTo("82%")
        assertThat(card.subtitle).isEqualTo("Range 310 km")
        assertThat(card.accentArgb).isEqualTo(0xFF2ED573L)
        assertThat(card.drivingSafe).isTrue()
        assertThat(card.updatedAtEpochMs).isEqualTo(12_345L)
    }

    @Test
    fun parse_enforcesLengthCapsAndStripsNewlinesToPreventTextWalls() {
        val longTitle = "Very Long Plugin Title\nWith Newlines That Exceeds Limit"
        val longValue = "123456789012345678901234567890"
        val longSubtitle = "Line1\nLine2\tLine3 " + "x".repeat(80)

        val card = WidgetPluginBundleParser.parse(
            packageName = "com.spam.plugin",
            serviceName = ".SpamService",
            fallbackLabel = "Spam",
            metaData = mapOf(
                WidgetPluginBundleParser.META_TITLE to longTitle,
                WidgetPluginBundleParser.META_PRIMARY_VALUE to longValue,
                WidgetPluginBundleParser.META_SUBTITLE to longSubtitle,
                WidgetPluginBundleParser.META_DRIVING_SAFE to "false",
            ),
        )

        assertThat(card).isNotNull()
        assertThat(card!!.title.length).isAtMost(WidgetPluginBundleParser.MAX_TITLE_LENGTH)
        assertThat(card.title).doesNotContain("\n")
        assertThat(card.primaryValue.length).isAtMost(WidgetPluginBundleParser.MAX_PRIMARY_VALUE_LENGTH)
        assertThat(card.subtitle.length).isAtMost(WidgetPluginBundleParser.MAX_SUBTITLE_LENGTH)
        assertThat(card.subtitle).doesNotContain("\n")
        assertThat(card.drivingSafe).isFalse()
    }

    @Test
    fun parse_returnsNullWhenPackageOrServiceBlankAndDefaultsMissingPrimaryValue() {
        assertThat(
            WidgetPluginBundleParser.parse("", ".Svc", "Label", emptyMap()),
        ).isNull()
        assertThat(
            WidgetPluginBundleParser.parse("com.pkg", "  ", "Label", emptyMap()),
        ).isNull()

        val fallbackCard = WidgetPluginBundleParser.parse(
            packageName = "com.pkg",
            serviceName = ".Svc",
            fallbackLabel = "Tire Pressure",
            metaData = mapOf(WidgetPluginBundleParser.META_ACCENT_ARGB to 0xFF4C8DFF.toInt()),
        )
        assertThat(fallbackCard).isNotNull()
        assertThat(fallbackCard!!.title).isEqualTo("Tire Pressure")
        assertThat(fallbackCard.primaryValue).isEqualTo("—")
        assertThat(fallbackCard.accentArgb).isEqualTo(0xFF4C8DFFL)
        assertThat(fallbackCard.drivingSafe).isFalse()
    }
}
