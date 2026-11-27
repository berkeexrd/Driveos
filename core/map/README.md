# `:core:map` — Map Rendering, Routing, Geocoding & Handoff

## Renderers (`DriveMap`)

`DriveMap(state: DriveMapState, modifier: Modifier, onMapReady: () -> Unit)` supports two renderers behind one Compose contract:

1. **MapLibre GL Renderer** (`gl/MapLibreMapRenderer.kt`)
   - Loads DriveOS-owned vector styles (`assets/map/style_dark.json` and `assets/map/style_day.json`) targeting OpenFreeMap OpenMapTiles tiles (`MapServiceSettings.endpoints.value.tileJsonUrl`).
   - Exact night tokens: bg `#0C0F13`, buildings `#12161B`, minor roads `#1A1F26`, major roads `#232933`, water `#0A1420`, parks `#0F1814`, labels `#8E97A3`.
   - Route stroke: `9dp` user accent over `13dp` `#0F2A66` casing with round caps/joins; accent updates dynamically without reloading the style.
   - Smooth heading-up follow camera, `setMaximumFps(state.maxFps)` thermal/policy cap, directional vehicle chevron marker with radial halo, and visible OSM/OpenFreeMap attribution.

2. **Lite Canvas MVT Renderer** (`lite/LiteMapRenderer.kt`)
   - Automatically selected when `state.useLiteRenderer == true`, when GLES 3.0 / MapLibre native initialization is unavailable (e.g., low-end Mali-400 head units or JVM/Robolectric tests), or when `LocalMapTileSource` provides a custom/fixture source.
   - Decodes real MVT v2 vector tiles (`mvt/MvtDecoder.kt` -> `lite/TileGeometry.kt`) and draws water, parks, buildings, roads, route casing/fill, smoothly interpolated vehicle chevron, and OSM attribution on Compose `Canvas`.

### Offline Fixture Tiles for Screenshot & Unit Tests

Real z14 OpenFreeMap vector tiles around Karaköy / Galata / Taksim, Istanbul are bundled at:
`src/main/assets/map/fixtures/14/9510..9511/6140..6141.pbf` (see `assets/map/NOTICE.txt`).

Inject them in Robolectric/Roborazzi tests without network access:
```kotlin
CompositionLocalProvider(LocalMapTileSource provides AssetFixtureTileSource(context)) {
    DriveMap(
        state = DriveMapState(
            vehicle = VehicleState.Unknown.copy(location = MapFixtures.KARAKOY, headingDeg = 35f),
            route = MapFixtures.SAMPLE_ROUTE,
            accentArgb = ThemeSettings.DEFAULT_ACCENT_ARGB,
            isNight = true,
            followVehicle = true,
            maxFps = 60,
            useLiteRenderer = true,
        ),
    )
}
```

## Navigation, Geocoding & Handoff (`nav/`)

- **Nominatim (`NominatimClient`)**: Forward/reverse geocoding on explicit submit only (no autocomplete), client-side ≤ 1 req/s rate limit, identifying User-Agent, bounded LRU cache, switchable endpoint.
- **OSRM & Valhalla (`RoutingClient`)**: FOSSGIS OSRM default (`routing.openstreetmap.de/routed-car`) and FOSSGIS Valhalla alternate (`valhalla1.openstreetmap.de` with `X-Client-Id: driveos`), ≤ 1 req/s rate limit, full maneuver mapping.
- **Guidance (`NavigationRepositoryImpl` + `RouteProgressTracker`)**: Polyline snapping, remaining distance, next maneuver, ETA/arrival clock, off-route rerouting (≥ 60 m deviation, ≤ 1 reroute / 20 s), arrival detection (≤ 35 m), and throttled Home/Work quick destination ETAs (≤ 1 refresh / 2 min).
- **External Handoff (`NavigationHandoffImpl`)**: Google Maps, Waze, Yandex Navi, OsmAnd deep links + `geo:` fallback, filtered via `PackageManager` + `<queries>`.
