package com.driveos.core.map.geo

import com.driveos.core.map.MapFixtures
import com.driveos.core.map.lite.LiteCamera
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GeoAndLiteCameraTest {
    @Test
    fun `web mercator round trip and istanbul tile index`() {
        val p = MapFixtures.KARAKOY
        val x = WebMercator.x(p.lon)
        val y = WebMercator.y(p.lat)
        assertThat(WebMercator.lon(x)).isWithin(1e-6).of(p.lon)
        assertThat(WebMercator.lat(y)).isWithin(1e-6).of(p.lat)

        val tile = WebMercator.tileOf(p, 14)
        assertThat(tile.z).isEqualTo(14)
        assertThat(tile.x).isIn(9510..9511)
        assertThat(tile.y).isIn(6140..6141)
    }

    @Test
    fun `angle math shortest delta wraps cleanly across 0 and 360`() {
        assertThat(AngleMath.shortestDelta(350f, 10f)).isWithin(0.01f).of(20f)
        assertThat(AngleMath.shortestDelta(10f, 350f)).isWithin(0.01f).of(-20f)
        assertThat(AngleMath.unwrappedTarget(350f, 10f)).isWithin(0.01f).of(370f)
        assertThat(AngleMath.normalize(370f)).isWithin(0.01f).of(10f)
    }

    @Test
    fun `lite camera projects vehicle at follow anchor and computes visible tiles`() {
        val cam = LiteCamera.compute(
            viewW = 1280f,
            viewH = 720f,
            density = 1f,
            vehicle = MapFixtures.KARAKOY,
            headingDeg = 45f,
            route = MapFixtures.SAMPLE_ROUTE.geometry,
            follow = true,
        )
        assertThat(cam).isNotNull()
        val (sx, sy) = cam!!.project(MapFixtures.KARAKOY.lat, MapFixtures.KARAKOY.lon)
        assertThat(sx).isWithin(1f).of(cam.anchorX)
        assertThat(sy).isWithin(1f).of(cam.anchorY)

        val tiles = cam.visibleTiles(1280f, 720f, maxTileZoom = 14)
        assertThat(tiles).isNotEmpty()
        assertThat(tiles.first().z).isEqualTo(14)

        val fitCam = LiteCamera.compute(
            viewW = 1280f,
            viewH = 720f,
            density = 1f,
            vehicle = null,
            headingDeg = 0f,
            route = MapFixtures.SAMPLE_ROUTE.geometry,
            follow = false,
        )
        assertThat(fitCam).isNotNull()
        assertThat(fitCam!!.bearingDeg).isEqualTo(0f)
    }
}
