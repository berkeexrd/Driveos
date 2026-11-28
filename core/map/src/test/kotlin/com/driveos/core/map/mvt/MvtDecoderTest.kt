package com.driveos.core.map.mvt

import com.driveos.core.map.net.UrlConnectionTransport
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Test

class MvtDecoderTest {
    @Test
    fun `decodes real bundled Istanbul OpenFreeMap MVT fixture tile`() {
        val file = File("src/main/assets/map/fixtures/14/9510/6141.pbf")
        assertThat(file.isFile).isTrue()
        val raw = file.readBytes()
        val bytes = if (UrlConnectionTransport.isGzip(raw)) {
            GZIPInputStream(raw.inputStream()).use { it.readBytes() }
        } else {
            raw
        }

        val tile = MvtDecoder.decode(bytes, com.driveos.core.map.lite.TileGeometryBuilder.SOURCE_LAYERS)
        assertThat(tile.layers).isNotEmpty()
        assertThat(tile["transportation"]?.features).isNotEmpty()
        assertThat(tile["building"]?.features).isNotEmpty()
        assertThat(tile["water"]?.features).isNotEmpty()

        val geom = com.driveos.core.map.lite.TileGeometryBuilder.build(tile)
        assertThat(geom.labels).isNotEmpty()
    }
}
