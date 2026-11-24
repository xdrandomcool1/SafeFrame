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
- **Fallback Model:** `models/nudenet_320n.onnx` (~12.1 MB, FP32). Loaded if INT8 fails to load/run, **or** if the INT8 warm-up median exceeds 80 ms - then FP32 is warmed up too and the faster session is kept. (The INT8 model is *dynamically* quantized; its `ConvInteger` kernels measured ~13x slower than FP32 on an x86 host. ARM behaviour must be confirmed on-device.) The active model is shown on the Metrics screen.
- **Unused models** (`fine_tuned_safety_detector.onnx`, the two `.tflite` files) are not shipped in the APK; they live in `models/unused_assets/`. The TFLite runtime dependency was removed (it was never instantiated).
- **Warm-up:** model load + 1 untimed and 3 timed warm-up inferences run on the single inference lane when the service starts (frames are dropped meanwhile), never on the main thread.
- **Execution Providers:**
  - Enable NNAPI (`sessionOptions.addNnapi()`) wrapped in `try/catch` to offload to NPU/DSP when available.
  - CPU Threading: `setIntraOpNumThreads(2)` (2 performance cores). Do not use 4+ threads as it causes core thrashing and thermal buildup.

### B. Input Dimensions: Strict 320x320 Letterbox
- **Never feed dynamic $288 \times 640$ shapes to the model.** Dynamic $288 \times 640$ processes 184,320 pixels and generates 3,780 anchors, causing ~300ms latency and 8+ Watts power draw.
- **Always use fixed $320 \times 320$ letterbox:**
  - Standard square input (102,400 pixels, exactly 2,100 anchors).
  - Latency is ~35–50 ms.
  - Unletterbox coordinates back to normalized $[0..1]$ screen coordinates using padding offsets (`LetterboxGeometry` in `ai/DetectionMath.kt`), padding gray 114/255.
- **Two tiles on a phone screen (v2.4.0):** capture was half the screen (e.g. 540x1200; from 2.6.0 at most 800 px on the long side, §12). Letterboxed whole, a 9:20 frame fills only ~144x320 of the input. A frame with aspect >= 1.4 is analysed as two overlapping tiles along the long side (`FrameTiling` in `ai/DetectionMath.kt`: each 55% of it, 10% overlap), both tiles share one geometry (no re-allocation), candidates from both go into one NMS. Each tile gets ~262x320. Cost: two inference runs per analysed frame.
- **Zero per-frame allocation on the hot path:** the ONNX input and output tensors wrap reusable direct buffers (output via pinned outputs), letterbox padding is written once per geometry change, decode + NMS run on primitive arrays (`DetectionMath.greedyNms`).

### C. Frame Rate (FPS) & CPU Sleep (`SafetyCascadeEngine.recommendedFps`)
- **Active Motion / Scrolling:** Target **5 FPS** (`minFrameIntervalMs = 200ms`).
  - 40ms inference + 160ms CPU idle sleep = ~20% duty cycle.
  - Keeps battery temperature under 35°C even during prolonged use.
  - **Motion boost:** 8 FPS only while the measured battery temperature is <= 35 °C (unknown temperature never boosts).
- **Settling (4-10 static frames):** 5 FPS.
- **Still / Reading Mode (> 10 static frames, ~2 s):** **2 FPS** (`500ms`). Any changed frame resets the counter. Static frames skip inference via the temporal change detector (per-8x8-block delta, threshold 0.8); a forced full rescan still runs every 2 s.

### D. Parent-chosen apps & scan frequency (v2.0.0)
- The parent phone sends `protection_update` (`ScreenProtection` in `:core` `FamilyModels.kt`): on/off, all apps or a package list, and a `ScanFrequency`.
- `ScreenFrameProcessor` reads it from `FamilyStore` per frame (no allocation). Outside the watched apps (foreground app from `capture/ForegroundAppTracker.kt`, UsageStatsManager polled at most every 500 ms) no inference runs and plates are cleared at once. Unknown foreground app = watched (fail closed). SafeFrame's own screens are never scanned.
- `ScanFrequency.minIntervalMs` is a **floor** on the §3C policy: `REALTIME` 0 ms (policy unchanged, default), `BALANCED` 500 ms, `SAVER` 1 s, `LOW` 2 s. It never raises the rate. Plate persistence scales with it (max(1 s, 1.5 × interval)) so content cannot flash through between scans.
- A covered frame records an `EXPLICIT_IMAGE` signal (category + time only) at most every 10 min.

---

## 4. False Positive Prevention & Threshold Tuning
To prevent false alarms on everyday benign content (crop tops, t-shirts, swimwear, athletic photos), the per-class thresholds in `PreciseSpatialDetector.kt` are:

| Class ID | Description | Threshold | Action |
| :--- | :--- | :--- | :--- |
| `4, 14, 6` | Exposed Genitalia / Anus | **0.30f** | Solid Shield / Fullscreen Block |
| `3, 2` | Exposed Female Breasts / Buttocks | **0.32f** | Solid Shield |
| `0, 15` | Covered Genitalia / Covered Anus | **0.35f** | Solid Shield |
| `16, 17` | Covered Breasts / Covered Buttocks | **0.38f** | Solid Shield |
| `5` | Male Breast Exposed | **0.50f** | Solid Shield (filters shirtless sports/beach) |
| `13` | Belly Exposed | **0.55f** | Solid Shield (filters crop tops, normal bellies) |

> These are the values actually in code (`PreciseSpatialDetector.getPerClassThreshold`), confirmed by the owner in v0.3.0. v2.2.1 tried 0.95 for every class: the detection log from a real phone showed a maximum score of 0.84, so nothing was masked; v2.3.1 restored this table. Change a value only from detection-log data (docs/RUNBOOK.md "Detection log").

> Weapons: `SafetyCategory.WEAPONS` and its rule exist, but no model produces it. NudeNet has no weapon class, so weapons are never masked.

> Debug: Beállítások → Védelem (parent view on the child's phone) → "Debug: biztonság a takarásokon" (`overlay/OverlayDebug.kt`, this phone only). Each black plate then shows the category, the model's confidence, the score this box needed and the skin share in the box, e.g. `MALE_CHEST 62% (≥50%) bőr 41%` (from 2.5.0; `bőr –` = colour could not decide). The needed score is the class threshold, raised by the size rule on small boxes (§11).

> From 2.5.0 a detection over its class threshold must also pass the size rule and the skin filter (§11). The table above is unchanged.

---

## 5. Logging Standard
- Discard all verbose `DEBUG`, `INFO`, `WARN`, and `ERROR` logs.
- Only emit standardized `METRIC` lines:
  ```text
  [HH:mm:ss.SSS] [METRIC] [PerfMetrics] [<Device> (Android <version>)] CPU: X% | RAM: XMB (Free: XMB) | Akku: X.XW (XmV, XmA, X°C) | FPS: X/X | Latency: Xms | Mozgáskihagyás: X% | Csempe: used/allowed (p90 Xms[, hővédelem])
  ```
  (`Csempe` from 2.5.0: tiles on the last frame / tiles the thermal guard allows, §11.)

---

## 6. Overlay & Screen Frame Processing
- **Capture Resolution:** at most 800 px on the long side and at most half the screen, width aligned to 16 px (`CaptureSize`, 2.6.0: 352x782 on a 1080x2400 screen; was half the screen, 540x1200).
- **Plate Margins:** `marginY = 55px` (vertical buffer for scrolling momentum), `marginX = 25px`.
- **Plate Persistence:** 700 ms persistence, 600 ms cleanup expiry.
- **Matching Distance:** Anisotropic `hypot(dx * 1.5, dy * 0.7)`.

---

## 7. UI Design System (burner style, v2.0.0)
- Follows burner.njszg.com: night navy with a static blue light curtain and a warm bottom glow, glass frames around navy or paper cards, Instrument Serif + JetBrains Mono (+ system sans), white pill buttons, coral accent `#FF8A5C`. Spec: `docs/DESIGN_SYSTEM.md`.
- Tokens in `ui/theme/Theme.kt`, curtain/frame/paper in `ui/theme/Surfaces.kt`, components in `ui/components/`. Dark only.
- The curtain is rendered once per size into a half-resolution bitmap (`Surfaces.kt`) and blitted afterwards; it is never animated, so the UI never feeds the change detector. The protection plate stays black (signature).
- Scrolled content fades out under the status bar and above the tab bar / bottom button (`Modifier.edgeFade`, one offscreen layer) instead of a hard cut.

## 8. Startup & sync performance (v2.1.0)
- `Application.onCreate` must stay cheap. `FamilySync.init` only reads whether a family is stored (`SecureVault.contains`, no Keystore); the identity, relay client, engine and WorkManager schedule are built on the `SafeFrame-SyncInit` thread (`ensureReady()`, also called lazily by `api`, `identity`, `send`, `runSync`). Measured on the emulator: main-thread init 350-590 ms → 2 ms.
- `FamilySync.family` and `isPaired` are in-memory (the secrets are decrypted once and cached; `SecureVault` keeps its Keystore key handle). They are safe to read from composition and per-minute loops.
- Relay clock skew: a `stale` answer carries `serverTime`; `RelayApi` learns the offset and re-signs once (docs/PAIRING_PROTOCOL.md §2).
- The relay answers `POST /families/:id/messages` before sending pushes, so a slow FCM call never stalls the sender's sync round.

## 9. Self-update (v2.2.0)
- `update/AppUpdater.kt`: on `MainActivity.onResume` (max every 30 min) `GET /app/android/latest` on the relay; newer `versionCode` → download (auto on unmetered, asks on metered), verify SHA-256 + package name + version + signing certificate, install via `PackageInstaller` with `USER_ACTION_NOT_REQUIRED` (API 31+). `ui/UpdatePrompt.kt` shows the state as a dialog over every screen.
- Relay side: `SafeFrame-Backend/src/releases.ts`, `GET /app/android/latest` and `GET /app/android/apk/:versionCode`, files from `SAFEFRAME_RELEASES_DIR`. Publishing: `./gradlew publishUpdate` → `dist/update/`, see docs/RUNBOOK.md "App updates".
- Every release that phones should receive must go through `publishUpdate` and be signed with the same keystore; otherwise Android refuses the update.

## 10. Detection log for threshold tuning (v2.3.0)
- `telemetry/DetectionLog.kt`: off by default; parent view on the child's phone → "Debug: detekciók küldése a szerverre". While on, `PreciseSpatialDetector.decode` keeps candidates from 0.25 (`LOG_MIN_SCORE`), records every NMS survivor (class, score, area, masked) into a primitive ring (no per-frame allocation) and masks only those ≥ the class threshold. Identical repeats from the 2 s forced rescan are dropped (same class, score and box within 3 s). Upload every 30 s, signed, to `POST /debug/detections`.
- Numbers only, never pixels (docs/PRIVACY.md). The child sees the state in "Mit lát?". The settings row shows how many were sent and when, or that sending fails. Frames whose app the phone cannot tell (no usage access) appear as `(unknown)` in the summary.
- Relay: `SafeFrame-Backend/src/telemetry.ts`, NDJSON per day under `SAFEFRAME_DETECTIONS_DIR`, 30-day retention; `GET /debug/detections/summary?days=&app=&format=text` on the server only. See docs/RUNBOOK.md "Detection log".

## 11. Skin filter, size rule, canary, remote config, thermal guard (v2.5.0)
Owner's report (log of 2026-11-23, one phone): 909 detections from only 156 distinct boxes; 99% of the masks were under 1% of the screen; small boxes score lower (median 0.53 under 0.2% vs 0.73 at 0.5–1%); text on Instagram and men in T-shirts were masked. "Where there is no skin, do not mask."

- **Skin filter** (`SkinTone` in `ai/DetectionMath.kt`): integer YCbCr rule, skin when `y > 40 && cb in 77..127 && cr in 133..173`; gray when `max-min < 16`. `collect()` samples each candidate's box on a 12×12 grid of the tile's letterbox content (`contentPixels`, model space minus `padX/padY`, stride `drawWidth`) into the pre-allocated `candSkin`. More than 70% gray samples or an empty box → `-1` (colour decides nothing, the mask stays). Minimum skin share: 0.20, male chest (5) and belly (13) 0.30.
- **Size rule** (`SizeRule`): a box under 1% of the screen needs class threshold + 0.20 (max 0.90); under 0.3% at least 0.80.
- **Decision** (`MaskRules.decide`, used by `finish()`): class threshold → (bare genitalia/anus 4, 14, 6 at ≥ 0.80: always mask) → size rule → skin filter. The result (`MASK`, `BELOW`, `SKIP_SKIN`, `SKIP_SIZE`) goes to the detection log as `why`. The per-class thresholds (§4) are unchanged.
- **Remote config** (`config/RemoteConfig.kt`, `DetectionTuning`): `GET /app/android/config` (relay `releases/config.json`) at most hourly while the protection runs, own thread, cached in SharedPreferences. Fields `smallBoxBoost, smallBoxArea, tinyBoxArea, tinyBoxMinScore, minSkin, minSkinTorso, tiles`. `DetectionTuning.clamped()` holds them inside limits (skin ≤ 0.4, boost ≤ 0.3, tiny min score ≤ 0.9, areas ≤ 2× default, tiles 1|2, NaN → default) so a compromised relay cannot switch the protection off. Class thresholds are never remote. One snapshot (`DetectionTuning.current`) is read per frame.
- **Thermal guard** (`ThermalGuard`): battery > 38 °C or analysis p90 > 120 ms → 1 tile; back to 2 only when < 35 °C and p90 < 80 ms. Latencies are stored as two-tile equivalents (time / tiles × 2) so one tile does not look fast enough to flip back at once; unknown temperature lets the latency decide. State in the `PerfMetrics` line and, per minute, in the detection log.
- **Canary** (`update/AppUpdater.kt`, relay `releases.ts`): paired phones ask `GET /app/android/latest` signed (`FamilySync.api`); the relay answers the `canary` block of `latest.json` to listed devices, stable to everyone else and to unsigned requests. `publishUpdate -Pcanary=true -PcanaryDevices=…` writes only the canary block. docs/RUNBOOK.md "Canary release", "Going back".
- **Detection log 2.5.0**: batch `device` (manufacturer + model); per event `k` (skin share), `tl` (tiles), `why` (`skin`/`size`); per minute `perf` {p50, p90, temp, tl}. The relay learnt these first (1.5.0); its summary counts the same box once per 10 s and breaks down by phone type.
- **Tools**: `tools/eval/replay.py` (old logs with the size rule; the skin filter cannot be replayed from 2.4.0 logs), `tools/eval/benign_eval.py` (false masks on generated harmless screens, 2.4.0 vs 2.5.0 rules, images only in memory), `SafeFrame-Backend/scripts/deploy-relay.sh` (backup, `--no-same-owner`, health check, automatic rollback, never chown).

## 12. Engine and family features of 2.6.0
Branch `claude/festive-shannon-wlp5po`, app **2.6.0 (versionCode 54)**, relay **1.6.0**. Device numbers for everything below still have to come from the phones (latency, temperature, `Bőrkihagyás`, flashes).

### Engine (all in `ai/`, `capture/`)
- **Capture size** (`CaptureSize`, `ai/FramePolicy.kt`): long side ≤ 800 px, ≤ half the screen, width aligned to 16 (one bulk row copy). A tile still has ≥ 430 px to scale down to 320.
- **Change detector in the capture's orientation**: 36x64 on a portrait phone (was 64x36 squashed). Per frame it also gives the brightest luma per row/column, skin and gray share, changed blocks and `regionChanged(x0,y0,x1,y1)`. Same block-delta threshold (0.8).
- **Letterbox crop** (`ContentCrop`): rows/columns whose brightest low-res pixel is ≤ 16 are bars; one cell margin, only when the bars are ≥ 15% of that side; grows at once, shrinks after 3 equal frames. The tiles cover only the content (a landscape video gets ~2x the model resolution).
- **Skin gate** (`SkinGate`): a changed, colourful frame (gray share < 0.35) with skin < 0.4% of the low-res pixels is not run through the model (no mask could pass the skin rule). The forced full scan every 2 s ignores the gate. Shown as `Bőrkihagyás: X%` in the metric line.
- **Tile cache** (`TileCache`): a tile whose blocks did not change since its last analysis (< 2 s, same rectangle and tile count) reuses that analysis. The thermal guard counts only real model runs.
- **Model / EP** (`EngineChoice`): AGENTS 3. rule unchanged (INT8 first, FP32 only if INT8 fails or > 80 ms, faster wins). Then the winner is tried on **XNNPACK** (ORT intra threads 1 + XNNPACK 2 = still 2 threads) and kept only if ≥ 15% faster. The result is stored per `Build.FINGERPRINT` + versionCode, so later starts warm up only the winner. All sessions: `session.intra_op.allow_spinning = 0`. ONNX Runtime **1.20.0** (was 1.17.0).
- **Thermal guard**: also hot when Android's `getThermalHeadroom(10)` ≥ 0.85 or the thermal status ≥ MODERATE; back to two tiles also needs headroom < 0.70 and status ≤ LIGHT. No 8 FPS motion boost while the headroom is ≥ 0.70.
- **Low power** (`ScanPolicy`): battery saver, or ≤ 20% battery while not charging, raises the scan floor to 1 s (only ever slower, like the parent's frequency); plate persistence follows the floor.
- **Detached capture**: 3 s outside the watched apps the virtual display's surface is detached (`setSurface(null)`), the foreground app is polled every 0.7 s (2.1 s while the screen is off) and the surface comes back when a watched app is in front.
- **Wake lock** only while the screen is on (released on SCREEN_OFF, 4 h cap per screen-on).
- **Plate memory** (`PlateMemory`): the capture contains our own black plates, so the frame after a plate appears shows black and the model finds nothing; before 2.6.0 the plate came down after ~2–3 s and the content flashed through. Now a masked box stays masked while ≥ 80% of a 6x6 grid 15% inside it is black (our plate), no scene cut happened (≥ 60% of the blocks changed without a scroll) and the model confirmed it < 30 s ago. Cleared when another app comes to the front.
- **Scroll tracking** (`ScrollEstimator`): while plates are up, every captured frame (also the ones not analysed) gives a row profile straight from the RGBA plane (every 2nd row, 24 samples, black samples ignored); the best SAD shift within ±¼ of the rows is accepted only if it is ≤ half the no-shift cost and unique. Plates, the debounce filter and the plate memory move with it at once; boxes from a frame are moved by the scroll that happened during its analysis.
- **Remote tuning** (`DetectionTuning`, `GET /app/android/config`): `confirmFrames` (2 = a new covered/torso box under threshold + 0.25 waits for a second look; default 1 = off) and `blockAreaShare` (plates covering this share become a full-screen block; default 0 = off, else clamped 0.2–0.6). Both can only make it stricter or delay by one analysis.
- **Mistake report**: a long press on a plate shows "Köszi, jelezted: tévedés"; the plate stays. Counted on the phone (parent view → debug rows), and sent as `reports` with the detection log when that is on (relay 1.6.0).
- Release APK: arm64-v8a + armeabi-v7a only (x86_64 only in debug).

### Family features
- **SOS** (child): a row on "Ma" (asks once) and a two-tap Quick Settings tile; `sos` message with the last known position (≤ 15 min old); parent: max-priority notification, SOS signal, the map position.
- **Places** (parent): save the child's current position as Otthon / Iskola (150 m radius); arrive/leave notices from the `location` messages (`Geofence`, exit needs radius + max(40 m, accuracy); fixes worse than 150 m are ignored). Places stay on the parent's phone.
- **Heartbeat**: battery (5% steps) + charging → one low-battery notice at ≤ 15%; protection coverage of today's screen-on time (`CoverageCounter` in the limit guard); the last 7 days' minutes (`UsageRepository.week`, hourly) → "Az elmúlt 7 nap" card and a Sunday 18:00+ notification (`WeeklySummary`).
- **School time** (`Limits.school`, weekdays): games / social / video (editable) are blocked (`Block.SCHOOL`); apps without a category are not touched.
- **Age presets** (`AgePreset`): 6–9, 10–12, 13–15, 16+ set daily time, bedtime, blocked categories, school time and the AI protection (REALTIME, 16+ BALANCED).
- **Timed pause** 30 min / 1 h (`PAUSE_FOR`); **"Még 10 / 5 perc"** notifications on the child's phone (`LimitWarnings`); request reasons READING, CHORES.
- **Family DNS** (`dns/`): DNS-only VPN (`FamilyDnsService`), virtual DNS 10.111.222.2 is the only routed address; lookups go to the parent's choice (CleanBrowsing Family / AdGuard Family with safe search, Cloudflare for Families without) on a protected socket. Off by default; consent once on the child's phone (`DnsConsentActivity`); revoking it records `PROTECTION_OFF`. Bypassed by browsers' own DoH and strict Private DNS; one VPN at a time.

