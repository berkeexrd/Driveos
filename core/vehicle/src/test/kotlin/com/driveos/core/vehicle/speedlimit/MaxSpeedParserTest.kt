package com.driveos.core.vehicle.speedlimit

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MaxSpeedParserTest {
    @Test
    fun `parses numeric kmh mph and knots`() {
        assertThat(MaxSpeedParser.parseKph("50")).isEqualTo(50)
        assertThat(MaxSpeedParser.parseKph("90 km/h")).isEqualTo(90)
        assertThat(MaxSpeedParser.parseKph("60 mph")).isEqualTo(97)
        assertThat(MaxSpeedParser.parseKph("30 mph")).isEqualTo(48)
        assertThat(MaxSpeedParser.parseKph("10 knots")).isEqualTo(19)
    }

    @Test
    fun `parses zone and country implicit codes`() {
        assertThat(MaxSpeedParser.parseKph("DE:zone:30")).isEqualTo(30)
        assertThat(MaxSpeedParser.parseKph("TR:urban")).isEqualTo(50)
        assertThat(MaxSpeedParser.parseKph("TR:motorway")).isEqualTo(120)
        assertThat(MaxSpeedParser.parseKph("DE:motorway")).isNull()
    }

    @Test
    fun `returns null for non-numeric variable or ambiguous values`() {
        assertThat(MaxSpeedParser.parseKph(null)).isNull()
        assertThat(MaxSpeedParser.parseKph("")).isNull()
        assertThat(MaxSpeedParser.parseKph("none")).isNull()
        assertThat(MaxSpeedParser.parseKph("signals")).isNull()
        assertThat(MaxSpeedParser.parseKph("variable")).isNull()
        assertThat(MaxSpeedParser.parseKph("50|70")).isNull()
        assertThat(MaxSpeedParser.parseKph("50;80")).isNull()
        assertThat(MaxSpeedParser.parseKph("ZZ:unknown")).isNull()
    }
}
