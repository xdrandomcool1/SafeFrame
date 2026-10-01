# SafeFrame — Developer & AI Model Context

This document is the authoritative project context and guidelines for AI coding assistants and developers working on the SafeFrame codebase.

---

## 1. Project Overview & Identity
- **Name:** **SafeFrame** (Android OS / launcher label: `@string/app_name` = `"SafeFrame"`).
- **Purpose:** 100% on-device, offline real-time visual parental control and safety engine. Analyzes the screen via `MediaProjection` and dynamically covers adult, explicit, or inappropriate content using high-speed hardware overlays (`MaskPlateView`).
- **Target OS:** Android 10+ (API 29–34).
- **Target Devices Tested:**
  - Xiaomi Poco X8 Pro / modern Dimensity/Snapdragon devices (Android 16).
  - Samsung Galaxy A33 5G (Android 14, One UI 6, Exynos 1280).

---

## 2. Build & APK Artifact Rules
- **Gradle Command:** `.\gradlew assembleDebug` (run from project root `C:\Users\3arne\Desktop\OTIO\SafeFrame`).
- **APK Output Locations:**
  1. Default build directory: `app/build/outputs/apk/debug/SafeFrame-v<version>.apk`
  2. Workspace root: `C:\Users\3arne\Desktop\OTIO\SafeFrame\SafeFrame-v<version>.apk`
  3. **Mandatory Storage Destination:** **`Z:\APKs`**
     - Every build must produce the APK to `Z:\APKs\SafeFrame-v<version>.apk`.
     - The `app/build.gradle.kts` file includes an automated `afterEvaluate` task that copies the APK directly to `Z:\APKs`.
     - Always verify that the file exists in `Z:\APKs` after building.
- **Versioning Authority & Strategy (AI Decides Versioning):**
  - **The AI assistant is fully responsible for determining and advancing the version numbers** based on the scope of changes:
    - **PATCH** (`0.1.x`): Bugfixes, minor threshold tweaks, logging adjustments.
    - **MINOR** (`0.x.0`): New capabilities, AI engine optimizations, UI overhauls, hardware/system improvements.
    - **MAJOR** (`1.0.0`): Production-ready release baseline.
  - `versionCode` in `app/build.gradle.kts`: Strictly monotonically increasing integer (`10`, `11`, `12`...). Must be incremented on EVERY APK build to allow seamless overwriting/updating on target devices without uninstallation.
  - `versionName`: Semantic versioning `MAJOR.MINOR.PATCH` (e.g., `0.1.0`).
  - When releasing, synchronize version strings across:
    - `app/build.gradle.kts` (`versionCode`, `versionName`)
    - `app/src/main/java/com/childsafety/engine/ui/MainScreen.kt` (Header badge & footer)
    - `README.md` (Badge, install instructions, release notes)
- **Cryptographic Release Signing (Keystore):**
  - Dedicated release keystore: `keystore/safeframe-release.jks` (RSA 2048, 10000 days validity).
  - Alias: `safeframe`, Password: `safeframe2026`.
  - Configured in `app/build.gradle.kts` under `signingConfigs.create("release")` supporting v1, v2, v3, and v4 APK signature schemes.
  - Both debug and release builds are signed with this key to eliminate Play Protect / Xiaomi security warnings and guarantee update compatibility across all builds.

---

## 3. AI Architecture, Latency & Thermal Management
The phone's battery temperature must stay cool (~32–35°C) and avoid 42°C thermal throttling. To ensure this, strictly follow these model execution guidelines:

### A. Model Assets & Quantization
- **Primary Model (Always First):** `models/nudenet_320n_int8.onnx` (~3.2 MB, INT8 quantized).
  - Uses 8-bit integer SIMD instructions (NEON SDOT/UDOT/SMMLA).
  - Slashes memory bandwidth by 75% compared to FP32.
- **Fallback Model:** `models/nudenet_320n.onnx` (~12.1 MB, FP32). Only load if INT8 fails.
- **Execution Providers:**
  - Enable NNAPI (`sessionOptions.addNnapi()`) wrapped in `try/catch` to offload to NPU/DSP when available.
  - CPU Threading: `setIntraOpNumThreads(2)` (2 performance cores). Do not use 4+ threads as it causes core thrashing and thermal buildup.

### B. Input Dimensions: Strict 320x320 Letterbox
- **Never feed dynamic $288 \times 640$ shapes to the model.** Dynamic $288 \times 640$ processes 184,320 pixels and generates 3,780 anchors, causing ~300ms latency and 8+ Watts power draw.
- **Always use fixed $320 \times 320$ letterbox:**
  - Standard square input (102,400 pixels, exactly 2,100 anchors).
  - Latency is ~35–50 ms.
  - Unletterbox coordinates back to normalized $[0..1]$ screen coordinates using padding offsets.

### C. Frame Rate (FPS) & CPU Sleep
- **Active Motion / Scrolling:** Target **5 FPS** (`minFrameIntervalMs = 200ms`).
  - 40ms inference + 160ms CPU idle sleep = ~20% duty cycle.
  - Keeps battery temperature under 35°C even during prolonged use.
- **Still / Reading Mode:** Target **2 FPS** (`500ms`) or temporal change skip (`< 1.2` delta).

---

## 4. False Positive Prevention & Threshold Tuning
To prevent false alarms on everyday benign content (crop tops, t-shirts, swimwear, athletic photos), the per-class thresholds in `PreciseSpatialDetector.kt` are:

| Class ID | Description | Threshold | Action |
| :--- | :--- | :--- | :--- |
| `4, 14, 6` | Exposed Genitalia / Anus | **0.35f** | Solid Shield / Fullscreen Block |
| `3, 2` | Exposed Female Breasts / Buttocks | **0.38f** | Solid Shield |
| `0, 15` | Covered Genitalia / Covered Anus | **0.40f** | Solid Shield |
| `16, 17` | Covered Breasts / Covered Buttocks | **0.48f** | Solid Shield (filters regular t-shirts/leggings) |
| `5` | Male Breast Exposed | **0.52f** | Solid Shield (filters shirtless sports/beach) |
| `13` | Belly Exposed | **0.58f** | Solid Shield (filters crop tops, normal bellies) |

---

## 5. Logging Standard
- Discard all verbose `DEBUG`, `INFO`, `WARN`, and `ERROR` logs.
- Only emit standardized `METRIC` lines:
  ```text
  [HH:mm:ss.SSS] [METRIC] [PerfMetrics] [<Device> (Android <version>)] CPU: X% | RAM: XMB (Free: XMB) | Akku: X.XW (XmV, XmA, X°C) | FPS: X/X | Latency: Xms | Mozgáskihagyás: X%
  ```

---

## 6. Overlay & Screen Frame Processing
- **Capture Resolution:** Screen resolution divided by 2 (e.g. 540x1200 on a 1080x2400 screen).
- **Plate Margins:** `marginY = 55px` (vertical buffer for scrolling momentum), `marginX = 25px`.
- **Plate Persistence:** 700 ms persistence, 600 ms cleanup expiry.
- **Matching Distance:** Anisotropic `hypot(dx * 1.5, dy * 0.7)`.
