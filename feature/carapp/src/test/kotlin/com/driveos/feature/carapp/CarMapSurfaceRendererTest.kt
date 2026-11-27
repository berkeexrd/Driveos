package com.driveos.feature.carapp

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import com.driveos.core.model.Gear
import com.driveos.core.model.GeoPoint
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.VehicleState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Test

class CarMapSurfaceRendererTest {

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun rendersProvidedMvtVectorPolygonsWithoutFallbackGrid() {
        val sampleLayer = CarMapVectorLayer(
            waterPolygons = listOf(listOf(0f to 0f, 300f to 0f, 300f to 200f, 0f to 200f)),
            parkPolygons = listOf(listOf(320f to 50f, 480f to 50f, 480f to 180f)),
            buildingPolygons = listOf(listOf(100f to 300f, 200f to 300f, 200f to 420f, 100f to 420f)),
            minorRoads = listOf(listOf(10f to 500f, 600f to 500f)),
            majorRoads = listOf(listOf(0f to 360f, 1280f to 360f)),
        )
        var requestedPoint: GeoPoint? = null
        val provider = object : CarMapVectorProvider {
            override suspend fun loadViewportVectors(
                center: GeoPoint,
                widthPx: Int,
                heightPx: Int,
                bearingDeg: Float,
            ): CarMapVectorLayer {
                requestedPoint = center
                return sampleLayer
            }
        }
        val vehicleRepo = FakeVehicleRepository(
            VehicleState(
                speedKph = 50f,
                speedSource = SpeedSource.GPS,
                gear = Gear.D,
                gearInferred = false,
                headingDeg = 45f,
                location = GeoPoint(41.022633, 28.974502),
                accuracyM = 4f,
                timestampMs = 1_000L,
            ),
        )
        val deps = createFakeDeps(vehicle = vehicleRepo).copy(mapVectorProvider = provider)
        val renderer = CarMapSurfaceRenderer(deps, testScope)

        renderer.requestVectorsIfNeeded(widthPx = 1280, heightPx = 720)
        assertThat(requestedPoint).isEqualTo(GeoPoint(41.022633, 28.974502))
        assertThat(renderer.latestVectors).isEqualTo(sampleLayer)

        val canvas = RecordingCanvas()
        renderer.drawMapFrame(canvas, width = 1280, height = 720, dpi = 160)

        // 5 vector layers (water, park, building, minorRoads, majorRoads) + 1 vehicle chevron = 6 paths.
        assertThat(canvas.drawPathCount).isEqualTo(6)
        // Fallback grid lines must NOT be drawn when real MVT vectors are present.
        assertThat(canvas.drawLineCount).isEqualTo(0)
        assertThat(canvas.drawRectCount).isEqualTo(1)
        assertThat(canvas.drawCircleCount).isEqualTo(1)
    }

    @Test
    fun fallsBackToSubtleDarkGridWhenVectorProviderReturnsNull() {
        val deps = createFakeDeps().copy(
            mapVectorProvider = object : CarMapVectorProvider {
                override suspend fun loadViewportVectors(
                    center: GeoPoint,
                    widthPx: Int,
                    heightPx: Int,
                    bearingDeg: Float,
                ): CarMapVectorLayer? = null
            },
        )
        val renderer = CarMapSurfaceRenderer(deps, testScope)
        renderer.setVectorLayerForTest(null)

        val canvas = RecordingCanvas()
        renderer.drawMapFrame(canvas, width = 1280, height = 720, dpi = 160)

        // Fallback grid draws horizontal + vertical lines, plus chevron path.
        assertThat(canvas.drawLineCount).isGreaterThan(0)
        assertThat(canvas.drawPathCount).isEqualTo(1) // vehicle chevron only

        // Verify DriveOS dark map palette color tokens match PRODUCT_SPEC.
        assertThat(CarMapSurfaceRenderer.COLOR_WATER).isEqualTo(0xFF0A1420.toInt())
        assertThat(CarMapSurfaceRenderer.COLOR_PARK).isEqualTo(0xFF0F1814.toInt())
        assertThat(CarMapSurfaceRenderer.COLOR_BUILDING).isEqualTo(0xFF12161B.toInt())
        assertThat(CarMapSurfaceRenderer.COLOR_MINOR_ROADS).isEqualTo(0xFF1A1F26.toInt())
        assertThat(CarMapSurfaceRenderer.COLOR_MAJOR_ROADS).isEqualTo(0xFF232933.toInt())
    }

    private class RecordingCanvas : Canvas() {
        var drawRectCount = 0
        var drawPathCount = 0
        var drawLineCount = 0
        var drawCircleCount = 0

        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
            drawRectCount++
        }

        override fun drawPath(path: Path, paint: Paint) {
            drawPathCount++
        }

        override fun drawLine(startX: Float, startY: Float, stopX: Float, stopY: Float, paint: Paint) {
            drawLineCount++
        }

        override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
            drawCircleCount++
        }
    }
}
