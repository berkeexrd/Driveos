package com.driveos.core.map.gl

import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class MapStyleAssetsTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun loadStyle(filename: String): JsonObject {
        val candidates = listOf(
            File("src/main/assets/map/$filename"),
            File("core/map/src/main/assets/map/$filename"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not find map style asset $filename from ${File(".").absolutePath}")
        return json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun JsonObject.layers(): List<JsonObject> =
        getValue("layers").jsonArray.map { it.jsonObject }

    private fun JsonObject.id(): String = getValue("id").jsonPrimitive.content

    private fun JsonObject.type(): String = getValue("type").jsonPrimitive.content

    private fun findLegacyFilters(node: JsonElement): List<String> {
        val arr = node as? JsonArray ?: return emptyList()
        if (arr.isEmpty()) return emptyList()
        val op = (arr[0] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return emptyList()
        val issues = mutableListOf<String>()
        if (op == "!has") {
            issues += "Legacy operator !has in $arr"
        } else if (op in setOf("in", "!in", "==", "!=", "<", "<=", ">", ">=") && arr.size >= 2) {
            val second = arr[1] as? JsonPrimitive
            if (second != null && second.isString) {
                issues += "Legacy property filter [$op, \"${second.content}\", ...]"
            }
        }
        for (i in 1 until arr.size) {
            issues += findLegacyFilters(arr[i])
        }
        return issues
    }

    @Test
    fun `all map styles parse cleanly with pure expressions and valid route label anchor`() {
        for (filename in listOf("style_day.json", "style_dark.json", "style_satellite.json")) {
            val style = loadStyle(filename)
            val layers = style.layers()
            val ids = layers.map { it.id() }
            assertThat(ids).containsNoDuplicates()

            val anchorId = PREFERRED_ROUTE_LABEL_ANCHORS.firstOrNull { it in ids }
            assertThat(anchorId).isNotNull()
            val anchorIdx = ids.indexOf(anchorId)

            // Every symbol label (except road-deck one-way arrows) must render strictly at/above the route anchor.
            for ((index, layer) in layers.withIndex()) {
                val id = layer.id()
                if (layer.type() == "symbol" && id != ONEWAY_ARROWS_LAYER_ID) {
                    assertThat(index).isAtLeast(anchorIdx)
                }
                layer["filter"]?.let { filter ->
                    assertThat(findLegacyFilters(filter)).isEmpty()
                }
            }

            // Road labels and highway shields must outrank POIs during MapLibre top-down collision placement.
            if ("poi-major" in ids && "road-label-major" in ids) {
                assertThat(ids.indexOf("road-label-major")).isGreaterThan(ids.indexOf("poi-major"))
            }
            if ("highway-shield-motorway" in ids && "road-label-major" in ids) {
                assertThat(ids.indexOf("highway-shield-motorway")).isGreaterThan(ids.indexOf("road-label-major"))
            }
        }
    }

    @Test
    fun `day and dark 3D styles include sculpted water, dams, elevated bridges, opaque 3D buildings, and detail layers`() {
        for (filename in listOf("style_day.json", "style_dark.json")) {
            val layers = loadStyle(filename).layers()
            val byId = layers.associateBy { it.id() }
            val ids = layers.map { it.id() }

            // Sculpted shoreline sits underneath water fill so ocean<->river/dam seams stay invisible.
            assertThat(ids.indexOf("water-coast-halo")).isLessThan(ids.indexOf("water-shoreline"))
            assertThat(ids.indexOf("water-shoreline")).isLessThan(ids.indexOf("water-ocean"))
            assertThat(ids.indexOf("water-ocean")).isLessThan(ids.indexOf("water"))

            // Dam wall structure + ferry routes + elevated bridge stack exist in proper order.
            for (required in listOf(
                "waterway-river-casing",
                "waterway",
                "waterway-dam-shadow",
                "waterway-dam-casing",
                "waterway-dam",
                "waterway-dam-crest",
                "ferry-route",
                "bridge-shadow-minor",
                "bridge-shadow",
                "bridge-ramp-casing",
                "bridge-ramp",
                "bridge-primary-casing",
                "bridge-primary",
                "bridge-motorway-casing",
                "bridge-motorway",
                "bridge-motorway-median",
                ONEWAY_ARROWS_LAYER_ID,
                "building-3d",
                "water-label-sea",
                "water-label-point",
                "water-label-line",
                "waterway-label",
                "ferry-label",
                "housenumber-label",
                "poi-dam-ferry",
                "poi-major",
                "poi-detail",
                "mountain-peak-label",
                "highway-shield-motorway",
                "highway-shield",
            )) {
                assertThat(byId).containsKey(required)
            }

            // Bridges render strictly above water and surface motorways, and below 3D buildings & labels.
            assertThat(ids.indexOf("bridge-shadow")).isGreaterThan(ids.indexOf("road-motorway"))
            assertThat(ids.indexOf("bridge-motorway")).isLessThan(ids.indexOf("building-3d"))
            assertThat(ids.indexOf("building-3d")).isLessThan(ids.indexOf("water-label-sea"))

            // 3D buildings stay 100% opaque to avoid offscreen FBO passes on mid-range automotive GPUs.
            val buildingOpacity = byId.getValue("building-3d")
                .getValue("paint").jsonObject
                .getValue("fill-extrusion-opacity").jsonPrimitive.double
            assertThat(buildingOpacity).isEqualTo(1.0)

            // Every layer toggled by MapLibreMapRenderer's live detail switch exists in both styles.
            for (detailId in STANDARD_DETAIL_LAYER_IDS) {
                assertThat(byId).containsKey(detailId)
            }
        }
    }
}
