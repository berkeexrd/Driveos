package com.driveos.core.map.lite

import com.driveos.core.map.MapFixtures
import com.driveos.core.map.net.UrlConnectionTransport
import com.driveos.core.map.tiles.TileSource
import com.driveos.core.model.GeoPoint
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Test

class MvtViewportProjectorTest {

    private class FileFixtureTileSource(
        private val root: File = File("src/main/assets/map/fixtures"),
    ) : TileSource {
        override val id: String = "test-fixture"
        override val maxZoom: Int = 14

        override suspend fun loadTile(z: Int, x: Int, y: Int): ByteArray? {
            val file = File(root, "$z/$x/$y.pbf")
            if (!file.isFile) return null
            val raw = file.readBytes()
            return if (UrlConnectionTransport.isGzip(raw)) {
                GZIPInputStream(raw.inputStream()).use { it.readBytes() }
            } else {
                raw
            }
        }
    }

    private object EmptyTileSource : TileSource {
        override val id: String = "empty"
        override suspend fun loadTile(z: Int, x: Int, y: Int): ByteArray? = null
    }

    @Test
    fun projectsRealIstanbulFixtureTilesIntoViewportScreenCoordinates() = runBlocking {
        val projector = MvtViewportProjector(
            primarySource = EmptyTileSource,
            fallbackSource = FileFixtureTileSource(),
            zoom = 15.5,
            density = 1f,
        )

        val vectors = projector.projectViewport(
            center = MapFixtures.KARAKOY,
            widthPx = 1280,
            heightPx = 720,
            bearingDeg = 0f,
        )

        assertThat(vectors).isNotNull()
        val layer = requireNotNull(vectors)
        assertThat(layer.isEmpty).isFalse()
        // Karaköy Istanbul fixture tiles contain Bosphorus/Golden Horn water, buildings, and roads.
        assertThat(layer.waterPolygons).isNotEmpty()
        assertThat(layer.buildingPolygons).isNotEmpty()
        assertThat(layer.majorRoads.size + layer.minorRoads.size).isGreaterThan(0)

        // Verify projected coordinates are finite numbers near the viewport.
        val samplePoint = layer.buildingPolygons.first().first()
        assertThat(samplePoint.first.isFinite()).isTrue()
        assertThat(samplePoint.second.isFinite()).isTrue()

        // Verify heading rotation transforms projected screen coordinates cleanly.
        val rotated = projector.projectViewport(
            center = MapFixtures.KARAKOY,
            widthPx = 1280,
            heightPx = 720,
            bearingDeg = 90f,
        )
        assertThat(rotated).isNotNull()
        assertThat(rotated!!.buildingPolygons).isNotEmpty()
        assertThat(rotated.buildingPolygons.first().first()).isNotEqualTo(samplePoint)
    }

    @Test
    fun returnsNullWhenNoTilesAvailableForLocationOrZeroViewport() = runBlocking {
        val projector = MvtViewportProjector(
            primarySource = EmptyTileSource,
            fallbackSource = FileFixtureTileSource(),
        )

        // Coordinates outside the Istanbul fixture area -> honest null for graceful fallback.
        val outside = projector.projectViewport(
            center = GeoPoint(0.0, 0.0),
            widthPx = 1280,
            heightPx = 720,
            bearingDeg = 0f,
        )
        assertThat(outside).isNull()

        // Degenerate viewport dimensions -> null.
        val zeroViewport = projector.projectViewport(
            center = MapFixtures.KARAKOY,
            widthPx = 0,
            heightPx = 720,
            bearingDeg = 0f,
        )
        assertThat(zeroViewport).isNull()
    }
}
