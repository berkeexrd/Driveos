# DriveOS

**A native, adaptive, low-overhead Android automotive operating environment for aftermarket head units, phones, phone-to-head-unit projection, and Android Automotive OS (AAOS).**

DriveOS delivers a Tesla-inspired dark frosted-glass driving dashboard with zero Google Mobile Services (GMS) dependency, deterministic 5-mode adaptive layouts without Activity recreation, thermal-aware performance scaling (including 2 GB RAM / GLES 2.0 Lite Mode), a hardware-accelerated Mode B projection pipeline, and a Mode D Car App Library / AAOS target.

---

## Showcase

[![DriveOS 1080p Showcase](showcase/preview.png)](showcase/DriveOS-Showcase.mp4)

▶ **[Watch DriveOS Showcase Video (1080p MP4)](showcase/DriveOS-Showcase.mp4)**

---

## Operating Modes

| Mode | Target | Entry Point / APK | Summary |
|---|---|---|---|
| **Mode C (P1)** | Aftermarket Android Head Units (Android 8.0+ / API 26+) | `:app` (`app-release.apk`) | Native standalone APK with optional `HOME` / `CAR_DOCK` launcher support, GMS-free GPS (`LocationManager`), bundled Inter fonts, automatic Lite Mode & GLES 2.0 Canvas map fallback. |
| **Mode A (P1)** | Android Phones (Portrait, Landscape, Split-Screen, Foldables) | `:app` (`app-release.apk`) | Same APK & adaptive UI tree as Mode C; zero device-model checks; zero Activity recreation on rotation/resize. |
| **Mode B (P2)** | Phone → Head-Unit Projection (DriveOS ↔ DriveOS) | `:app` + `:core:projection` | **B1 (Primary)**: Private `VirtualDisplay` + `Presentation` rendering live `DashboardRoute` → HW `MediaCodec` H.264/HEVC → USB AOA 1.0/2.0, TCP (NSD), or Wi-Fi Direct + rootless touch/key/rotary back-channel. **B2 (Opt-in)**: `MediaProjection` screen mirror. |
| **Mode D (P3)** | Android Auto Hosts & Factory Google Built-in AAOS | `:app` (projected) / `:automotive` (`automotive-release.apk`, `minSdk 29`) | `androidx.car.app` `NavigationTemplate` service (`DriveOsCarAppService`), custom dark vector map surface renderer (`CarMapSurfaceRenderer`), and `CarHardwareManager` telemetry adapter. Requires Google Automotive App Host on AAOS. |

---

## Architecture & 14-Module Map

Clean Architecture multi-module Gradle project (Kotlin `2.1.0`, AGP `8.7.3`, KSP — zero `kapt`, Jetpack Compose BOM `2024.12.01`, Hilt `2.54`, Room `2.6.1`, Proto DataStore `1.1.1`, Media3 `1.5.1` incl. ExoPlayer RTSP, MapLibre `11.7.1`, Car App `1.4.0`):

```
DriveOS/
├── app/                   # Phone & head-unit APK (Modes A, C, B sender/receiver, AA CarApp, Secondary Cluster Display)
├── automotive/            # AAOS APK (minSdk 29, CarAppActivity, CarHardwareVehicleAdapter, MVT CarMap bridge)
├── benchmark/             # Macrobenchmark (Startup, FrameTiming) & BaselineProfileGenerator
├── build-logic/           # Shared Gradle convention plugins
├── core/
│   ├── model/             # Pure @Immutable domain models & contracts (Layout, Vehicle, Camera, Voice, Filter, Widgets)
│   ├── designsystem/      # Exact tokens, WCAG AA+ contrast, Inter fonts, 1.5dp icons, cached glass blur, focus rings
│   ├── adaptive/          # ADR-005 5-mode LayoutModeResolver, foldable postures, insets, LookaheadScope transitions
│   ├── camera/            # USB UVC Camera2 (LENS_FACING_EXTERNAL) + Media3 RTSP reverse/dashcam viewer & guidelines
│   ├── data/              # Proto DataStore (app_settings.proto), Room DriveDatabase (v1), SAF JSON backup
│   ├── map/               # MapLibre GL dark/day styles, Lite MVT Canvas renderer, MvtViewportProjector, OSRM/Valhalla/Nominatim
│   ├── media/             # NotificationListenerService + MediaSessionManager, LRU artwork, SmartNotificationPriorityFilter
│   ├── projection/        # Wire v1, HW MediaCodec, ABR, AOA/TCP/Wi-Fi Direct, AES-256-GCM 6-digit PIN link encryption
│   └── vehicle/           # GNSS/OBD fusion, ELM327 (BT SPP + BLE GATT + Wi-Fi TCP), thermal policy, Offline Voice (EN+TR) + TTS
└── feature/
    ├── dashboard/         # Adaptive 5-mode DashboardScreen, live Camera/Projection/Voice/Widgets/Apps/Settings, EN+TR i18n
    └── carapp/            # DriveOsCarAppService, Navigation/Places/Settings/Permission screens, real MVT CarMapSurfaceRenderer
```

---

## Adaptive Layout & Design System Highlights

- **5 Deterministic Layout Modes (ADR-005, pure `dp`/`sp`, zero model checks)**:
  1. **Compact Landscape** (`800×480`, `1024×600`) — full-bleed map, compact info card, bottom dock.
  2. **Standard Landscape** (`1280×720`, `1280×800`, `1920×1080`) — left info panel, top-center status pill, top-right `"Where to?"` + mic trigger + Home/Work ETA chips, 7-item dock (`>= 76dp` targets), bottom-right mini media player.
  3. **Ultra-Wide** (`1920×720`, `2560×720`) — 3-zone layout with `400dp` side caps, external widget cards, and `720dp` centered dock.
  4. **Portrait** (`1080×2400`, `1200×1920`) — 58% top map, stacked glass info + media sheet, bottom dock.
  5. **Square Fallback** (`720×720`, `50/50` split-screen) — deterministic fallback + tabletop/book foldable posture support.
- **Exact Design Tokens**: Map `#0C0F13` / `#12161B` / `#1A1F26` / `#232933` / `#0A1420` / `#0F1814`; Glass `rgba(20,23,28,0.74)` + `24dp` cached downsampled blur (`StackBlur` / panel-scoped `RenderEffect`) + `1dp` `rgba(255,255,255,0.08)` border; Inter `104sp` Light speed / `40sp` turn / `26sp` ETA; user-customizable accent (default `#4C8DFF`, `9dp` route over `#0F2A66` casing); WCAG AA+ (`>= 4.5:1`) verified in both Night and Day themes.
- **Phase 2 Features Fully Implemented**:
  - **ELM327 OBD-II**: Bluetooth Classic SPP, **Bluetooth LE GATT** (HM-10/FFF0, Nordic NUS, ISSC, FFE0 + generic fallback), and Wi-Fi TCP.
  - **Offline Voice Assistant (EN + TR) + TTS**: On-device `SpeechRecognizer` (`EXTRA_PREFER_OFFLINE`) + bilingual English/Turkish driving command grammar (`VoiceCommandParser`) + `TextToSpeech` audio-ducked confirmations.
  - **Smart Notification Priority Filter**: In-memory priority ranking (favorites > calls/navigation > messaging) with quiet-while-moving suppression.
  - **Live Camera Viewer (`:core:camera`)**: USB UVC external `Camera2` + low-latency Media3 ExoPlayer RTSP streams, reverse parking guidelines, `Gear.R` auto-trigger, and `MOVING` dashcam video lockout.
  - **Third-Party Widget Host**: Glanceable `com.driveos.plugin.WIDGET` plugin discovery (driving-safe filtered) + parked-only Android `AppWidgetHost` bridge.
  - **Mode B Encrypted Link & Mode D Real MVT Map**: Optional AES-256-GCM + HKDF-SHA256 6-digit PIN encryption for Mode B; real OpenFreeMap MVT vector geometry bridge (`MvtViewportProjector`) for Mode D; Secondary/Instrument Cluster display `Presentation`.
  - **Localization**: Full English (`values`) and Turkish (`values-tr`) UI localization.

---

## Build, Test & Verification Commands

> **Prerequisites:** JDK 21 (bytecode target JVM 17), Android SDK with platforms 34/35 and build-tools `35.0.0` (`local.properties` pointing `sdk.dir`).

### Build APKs
```bash
# Debug APK (Modes A, C, B, Android Auto projected)
./gradlew :app:assembleDebug

# Release APK (R8 full mode + resource shrinking, 1 single DEX, 45.80 MB)
./gradlew :app:assembleRelease

# Android Automotive OS (AAOS) Release APK (minSdk 29, R8 full mode)
./gradlew :automotive:assembleRelease

# Android Automotive OS (AAOS) Debug APK (minSdk 29)
./gradlew :automotive:assembleDebug

# Macrobenchmark & Baseline Profile test APK
./gradlew :benchmark:assembleBenchmarkRelease
```

### Run Automated Tests, Visual Regression & Lint
```bash
# All unit & Robolectric tests across all 13 tested modules (49 suites, 194 tests)
./gradlew testDebugUnitTest

# Verify all 16 Roborazzi golden screenshots (5 layout modes + Day/Night/Lite/Overspeed)
./gradlew verifyRoborazziDebug

# Re-record Roborazzi golden screenshots after intentional UI updates
./gradlew recordRoborazziDebug

# Run Android Lint across all 14 modules
./gradlew lint

# Full CI verification gate
./gradlew assembleDebug :app:assembleRelease :automotive:assembleDebug \
  :benchmark:assembleBenchmarkRelease testDebugUnitTest verifyRoborazziDebug lint
```

### On-Device Benchmarks & Baseline Profiles (Requires Physical Android Device / Head Unit)
```bash
# Generate Baseline Profile & Startup Profile (API 33+ device, or rooted API 28+)
./gradlew :app:generateBaselineProfile

# Run Startup (Cold/Warm/Hot) & Frame Timing (60 FPS / jank) Macrobenchmarks
./gradlew :benchmark:connectedBenchmarkReleaseAndroidTest

# Generate Compose compiler stability & skippability reports
./gradlew :feature:dashboard:compileReleaseKotlin -Pdriveos.composeReports=true
```

