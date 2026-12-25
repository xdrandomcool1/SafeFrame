# SafeFrame — Developer & AI Model Context

This document is the authoritative project context and guidelines for AI coding assistants and developers working on the SafeFrame codebase.

---

## 1. Project Overview & Identity
- **Name:** **SafeFrame** (Android OS / launcher label: `@string/app_name` = `"SafeFrame"`).
- **Purpose:** 100% on-device, offline real-time visual parental control and safety engine. Analyzes the screen via `MediaProjection` and dynamically covers adult, explicit, or inappropriate content using high-speed hardware overlays (`MaskPlateView`).
- **Target OS:** Android 10+ (minSdk 29). Built against API 34 (`compileSdk`/`targetSdk` 34); runs on every newer release, tested up to Android 16 (API 36).
- **Target Devices Tested:**
  - Xiaomi Poco X8 Pro / modern Dimensity/Snapdragon devices (Android 16).
  - Samsung Galaxy A33 5G (Android 14, One UI 6, Exynos 1280).

---

## 2. Build & APK Artifact Rules
- **Gradle Command:** `.\gradlew assembleDebug` (run from the repo root `D:\OTIO\SafeFrame`, Gradle project in `SafeFrame-Android/`).
- **APK Output Locations:**
  1. Default build directory: `app/build/outputs/apk/debug/SafeFrame-v<version>-debug.apk` (release: `SafeFrame-v<version>.apk`, universal: `-universal`; AGENTS.md 2, "Two builds")
  2. Repository root: `<repo>/SafeFrame-v<version>[-debug|-universal].apk`
  3. **Mandatory Storage Destination:** **`Z:\APKs`** when the drive is attached
     - Every build copies the APK to `Z:\APKs\SafeFrame-v<version>.apk` if `Z:` exists.
     - The copy is done by `gradle/rotate-signing.gradle` after signing, so it never carries the
       old-key-only APK (AGENTS.md 2). The build does not fail when `Z:` is missing.
- **Building on the Mac (the build machine since 3.7.4):** toolchain in the home folder: JDK 17
  (`~/Library/Java/JavaVirtualMachines/jdk-17*/Contents/Home`), Android SDK `~/Library/Android/sdk`
  (platform 34, build-tools 34.0.0, NDK 26.3.11579264), Rust in `~/.cargo/bin` with the three
  Android targets, XcodeGen in `~/.local/xcodegen/bin`, `gh` in `~/.local/bin`.
  `gradlew` has no exec bit and `gradle.properties` names a Windows JDK, so:
  ```sh
  cd SafeFrame-Android
  export JAVA_HOME=$(ls -d ~/Library/Java/JavaVirtualMachines/jdk-17*/Contents/Home | head -1)
  export ANDROID_HOME=$HOME/Library/Android/sdk SAFEFRAME_API_BASE_URL=https://safeframe-api.csg.technology
  sh ./gradlew -Dorg.gradle.java.home="$JAVA_HOME" :app:testDebugUnitTest
  sh ./gradlew -Dorg.gradle.java.home="$JAVA_HOME" :app:assembleRelease :app:assembleUniversal -PrequireRust=true
  ```
  Signing reads `local.properties` (gitignored, keys in `~/.safeframe/keys/`). `Z:` is missing on
  the Mac: the copy is skipped with a warning. An API 34 arm64 emulator (`sf34`) exists for smoke
  checks (`~/Library/Android/sdk/emulator/emulator -avd sf34`).
- **Versioning Authority & Strategy (AI Decides Versioning):**
  - **The AI assistant is fully responsible for determining and advancing the version numbers** based on the scope of changes:
  - **PATCH** (`x.y.z+1`): Bugfixes, minor threshold tweaks, logging adjustments.
    - **MINOR** (`x.y+1.0`): New capabilities, AI engine optimizations, UI overhauls.
    - **MAJOR** (`x+1.0.0`): Production-ready release baseline or a breaking protocol change.
  - `versionCode` in `app/build.gradle.kts`: strictly monotonically increasing integer, one global
    counter shared with `origin/main`. Bump it only after checking the remote — a rebase can collide
    (2.14.0 took 65, so 2.14.1 is 66). Must be incremented on every APK build so a device can update
    without uninstalling.
  - `versionName`: Semantic versioning `MAJOR.MINOR.PATCH` (e.g., `0.1.0`).
  - When releasing, synchronize version strings across:
    - `app/build.gradle.kts` (`versionCode`, `versionName`) and `wear/build.gradle.kts` (`1000 + versionCode`)
    - `README.md` (badges, release notes) and `docs/changelogs/android/v<version>.md`
    - (The old `ui/MainScreen.kt` header badge no longer exists; the version is shown on the Settings screen from `BuildConfig`.)
- **Cryptographic Release Signing (Keystore):**
  - 3.7.4: **new key set** (owner's decision 2026-12-18, the earlier keys were unavailable), same file names and aliases, both RSA 4096, in `~/.safeframe/keys/` on the build Mac and mirrored in GitHub secrets (§40). It cannot update installs signed with the earlier set.
  - 2.6.0: keys outside the repo in `%USERPROFILE%\.safeframe\keys\` (old: `safeframe-release.jks`, alias `safeframe`, RSA 2048; new: `safeframe-release-2.jks`, alias `safeframe2`, RSA 4096; `safeframe-lineage.bin`). Paths and passwords only in the gitignored `local.properties` (or CI environment). The old key and its password were in git history up to 2.5.0, so it was rotated.
  - AGP signs with the old key (`signingConfigs.create("release")`); `gradle/rotate-signing.gradle` (`rotateReleaseSigning`, after `assembleRelease`, in :app and :wear) re-signs with apksigner: v1/v2 old key, v3/v4 new key + lineage (rollback off: once updated, a phone refuses APKs signed only with the old key).
  - Both debug and release builds are signed with this key to eliminate Play Protect / Xiaomi security warnings and guarantee update compatibility across all builds.

---

## 3. AI Architecture, Latency & Thermal Management
The phone's battery temperature must stay cool (~32–35°C) and avoid 42°C thermal throttling. To ensure this, strictly follow these model execution guidelines:

### A. Model Asset (one model on every phone, v2.11.0)
- **The only model:** `app/ai/model/safeframe_vision_320.onnx` (~12.1 MB, FP32, output `1x22x2100`), packaged as the asset `safeframe_vision_320.onnx` = `ModelRuntime.MODEL_ASSET`. Every phone runs the same file, so the same screen gets the same scores on every phone.
- **Name and origin:** "SafeFrame Vision" is the app's name for NudeNet 320n (Ultralytics YOLOv8 export). Only the file name changed; the bytes and SHA-256 are the same. The model is AGPL-3.0 (its own ONNX metadata): keep `assets/licenses/MODEL-NOTICE.txt`, `assets/licenses/AGPL-3.0.txt`, the metadata and the attribution on the Integrity screen.
- **Why not INT8 any more (owner decision, 2.11.0):** until 2.10.x a per-phone race picked between a *dynamically* quantized INT8 file (3.2 MB, 64 `ConvInteger` nodes) and the FP32 file, so detection and speed differed per phone. The dynamic INT8 graph does not even load on ONNX Runtime 1.22.0 x86 (`NOT_IMPLEMENTED ... ConvInteger(10)`), and its behaviour on the app's ORT 1.17.0 on ARM was never verified. It was removed from the APK. A later INT8 build may only come back as **one static QDQ model for every phone** (real screenshot calibration, detection head kept in FP32, per-class score and box agreement with FP32, measured on ARM with the app's ORT, 1.23.2 since 3.4.0), never as a second file or a race.
- **Runtime (3.4.0):** `onnxruntime-android` 1.23.2 (was 1.17.0; minSdk 24 vs the app's 29). The model is memory-mapped from the uncompressed APK entry and handed to `createSession(ByteBuffer)` (the 12 MB `ByteArray` heap copy is gone); the SHA-256 pin runs on the mapped bytes. Why 1.23.2 and not the newest 1.3x: from 1.24 the native library roughly doubles (arm64 `libonnxruntime.so` 19 MB at 1.23.2, 36 MB at 1.32.0) with no PC speed gain over 1.23.2; outputs bit-identical to 1.17.0 on the bench inputs (docs/changelogs/android/v3.4.0.md).
- **Execution providers (3.4.0, #5):** NNAPI off (deprecated from Android 15). XNNPACK **off** in every shipped build; `-Pxnnpack=true` makes an A/B test build (`BuildConfig.XNNPACK`, own thread memo). Its thread pool is separate from ORT's, so its `intra_op_num_threads` gets the same measured 1/2; with SEQUENTIAL execution only one pool works at a time. Measured with the app's exact options (`OrtSessionOptions`, androidTest `OrtEpBenchTest`, two lanes in parallel, 2 × 200 pairs) on the x86_64 emulator (4 vCPU, ORT 1.23.2): CPU EP pair p50 76–93 ms / p90 153–183 ms, XNNPACK +50 % p50 / +75–79 % p90 slower; outputs agree (class scores max |diff| 1.8e-7, boxes 2.1e-4 px). The PC Python wheels have no XNNPACK EP. Turn it on only if an owner phone shows ORT p90 −15 % or better with no warmer battery (the `ORT0`/`ORT1` stages of `[PerfMetrics]`, docs/PERFORMANCE_BENCHMARK_GUIDE.md).
- **Per phone only the thread count is measured:** 2 vs 1 intra-op threads on the same model; the faster is kept and remembered in `sf_model_runtime` (key `Build.MODEL` + `versionCode` + `BuildConfig.MODEL_SHA256`). Threads change speed and heat, never a score.
- **Pinning:** `BuildConfig.MODEL_SHA256` is computed from the asset at build time; `app/build.gradle.kts` **fails the build** if the file is missing (with one model a missing file is a silent loss of protection). `ModelRuntime` refuses a session whose bytes do not match. Self-heal (5 failed runs) reloads the same model.
- **Risk to watch:** on phones that ran INT8 before, FP32 can be slower or warmer (weak and armv7 phones especially). Check `[METRIC] [PerfMetrics]` latency/p90 and battery temperature on a canary before a full release (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Single model"). Since 2.12.0 there is no thermal guard — nothing slows the phone down for you, so read these numbers deliberately.
- **Unused models** (`fine_tuned_safety_detector.onnx`, the two `.tflite` files) are not shipped in the APK; they live in `models/unused_assets/`. The TFLite runtime dependency was removed (it was never instantiated).
- **Warm-up:** model load + 1 untimed and 3 timed warm-up inferences per lane when the service
  starts (both lanes are built and warmed at load since 2.13.0; frames are dropped meanwhile), never
  on the main thread.
- **Execution Providers:**
  - Enable NNAPI (`sessionOptions.addNnapi()`) wrapped in `try/catch` to offload to NPU/DSP when available.
  - CPU Threading: `setIntraOpNumThreads(2)` (2 performance cores). Do not use 4+ threads as it causes core thrashing and thermal buildup.

### B. Input Dimensions: Strict 320x320 Letterbox
- **Never feed dynamic $288 \times 640$ shapes to the model.** Dynamic $288 \times 640$ processes 184,320 pixels and generates 3,780 anchors, causing ~300ms latency and 8+ Watts power draw.
- **Always use fixed $320 \times 320$ letterbox:**
  - Standard square input (102,400 pixels, exactly 2,100 anchors).
  - Latency is ~35–50 ms.
  - Unletterbox coordinates back to normalized $[0..1]$ screen coordinates using padding offsets (`LetterboxGeometry` in `app/ai/detector/DetectionMathAndSkinFilter.kt`), padding gray 114/255.
- **Two tiles on a phone screen (v2.4.0; legacy `scheduler: 0` fallback):** live capture targets a 640 px short side (1080x2400 → 640x1424), not half the screen; the default since 3.5.9 is the 11-region grid (§33). On the tile fallback a frame with aspect >= 1.4 is analysed as two overlapping tiles along the long side (`FrameTiling` in `app/ai/detector/DetectionMathAndSkinFilter.kt`: each 55% of it, 10% overlap), both tiles share one geometry (no re-allocation), candidates from both go into one NMS. Tall tiles are stretched to 320x320 (`FrameTiling.STRETCH_TALL_TILES`). Cost: two inference runs per analysed frame — **run in parallel since 2.13.0**: `ModelRuntime` holds two `Lane`s (own session + pinned tensors + own lock each), the detector runs one pack+run+collect task per tile and merges (`LaneMerge.merge` since 2.13.1, which also applies the portrait rule with both tiles' faces). PC measurement: parallel pair 17 ms vs 31 ms sequential at phone thread settings; batch-2 gives no win; phone-side p90 unmeasured (docs/changelogs/android/v2.13.0.md). **2.13.1:** the tile tasks run on `LaneWorkers` (one reusable thread per lane, no per-frame allocation, 2 s bounded join → fail closed, stopped in `PreciseSpatialDetector.close()`); every session create/close path takes both lane locks in the fixed order lane 0 → lane 1 → `ModelRuntime` monitor; each lane tracks which layout its padding was written for (`ModelRuntime.preparePadding`), so another detector's layout can no longer leave pixels in the live padding (docs/changelogs/android/v2.13.1.md).
- **Zero per-frame allocation on the hot path:** the ONNX input and output tensors wrap reusable direct buffers (output via pinned outputs), letterbox padding is written once per geometry change, decode + NMS run on primitive arrays (`DetectionMath.greedyNms`).
- **Tile pack (3.4.0, #6):** `TilePack.pack` fills three plane rows per pixel row and writes each with one bulk `FloatBuffer.put(float[], off, len)` (scratch rows per lane, no allocation). The 3.3.0 loop did three absolute `put(index, v)` per pixel into the direct buffer: 5.2–9.1 ms per 320x320 tile on the x86_64 emulator vs 0.51–0.65 ms now, tensor bit-identical (`TilePackTest`, and on the device in androidTest `PackBenchTest`). Never go back to per-element absolute puts on a direct buffer in the hot path.

### C. Frame Rate (FPS) & CPU Sleep (`SafetyCascadeEngine.recommendedFps`)
- **Changing screens (0–3 consecutive static frames):** **15 FPS** (~66 ms) when `PerformanceMonitor.boostAllowed()` is true; otherwise **10 FPS** (100 ms). Battery saver or low battery without charging disables the boost; temperature never gates it (§11).
- **Settling (4–10 static frames):** **10 FPS** (100 ms).
- **Still / Reading Mode (> 10 static frames):** **4 FPS** (250 ms). Any changed frame resets the counter. Static frames skip inference via the temporal change detector (per-8x8-block delta, threshold 0.8; reuse needs < 2.5); a forced full rescan still runs every 4 s (2.8.0). From 2.18.3 our own plates do not count as a change and a weak box waiting for confirmation forces the next analysis (§27). Compare latency, battery and temperature only in a same-phone canary; no thermal win is implied by these targets.

### D. Parent-chosen apps & scan frequency (v2.0.0)
- The parent phone sends `protection_update` (`ScreenProtection` in `:core` `core/family-rules/FamilySettingsAndStateModels.kt`): on/off, all apps or a package list, and a `ScanFrequency`.
- `ScreenFrameProcessor` reads it from `FamilyStore` per frame (no allocation). Outside the watched apps (foreground app from `app/ai/screen-capture/TrackCurrentOpenApp.kt`, UsageStatsManager polled at most every 500 ms) no inference runs and plates are cleared at once. Unknown foreground app = watched (fail closed). SafeFrame's own screens are never scanned.
- `ScanFrequency.minIntervalMs` is a **floor** on the §3C policy: `REALTIME` 0 ms (policy unchanged, default), `BALANCED` 500 ms, `SAVER` 1 s, `LOW` 2 s. It never raises the rate. Plate persistence scales with it (max(1 s, 1.5 × interval)) so content cannot flash through between scans.
- A covered frame records an `EXPLICIT_IMAGE` signal (category + time only) at most every 10 min.

---

## 4. False Positive Prevention & Threshold Tuning
To prevent false alarms on everyday benign content (crop tops, t-shirts, swimwear, athletic photos), the per-class thresholds in `app/ai/detector/ScreenContentDetector.kt` are:

| Class ID | Description | Threshold | Action |
| :--- | :--- | :--- | :--- |
| `4, 14, 6` | Exposed Genitalia / Anus | **0.30f** | Solid Shield / Fullscreen Block |
| `3, 2` | Exposed Female Breasts / Buttocks | **0.32f** | Solid Shield |
| `0, 15` | Covered Genitalia / Covered Anus | **0.35f** | Solid Shield |
| `16, 17` | Covered Breasts / Covered Buttocks | **0.38f** | Solid Shield |
| `5` | Male Breast Exposed | **0.50f** | Solid Shield (filters shirtless sports/beach) |
| `13` | Belly Exposed | **0.55f** | Solid Shield (filters crop tops, normal bellies) |

> These are the values actually in code (`PreciseSpatialDetector.getPerClassThreshold`), confirmed by the owner in v0.3.0. v2.2.1 tried 0.95 for every class: the detection log from a real phone showed a maximum score of 0.84, so nothing was masked; v2.3.1 restored this table. Change a value only from detection-log data (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Detection log").

> Weapons: `SafetyCategory.WEAPONS` and its rule exist, but no model produces it. NudeNet has no weapon class, so weapons are never masked.

> Debug: Beállítások → Védelem (parent view on the child's phone) → "Debug: biztonság a takarásokon" (`app/ai/black-overlay/MaskDebugLabelsToggle.kt`, this phone only). Each black plate then shows the category, the model's confidence, the score this box needed and the skin share in the box, e.g. `MALE_CHEST 62% (≥50%) bőr 41%` (from 2.5.0; `bőr –` = colour could not decide). The needed score is the class threshold, raised by the size rule on small boxes (§11).

> From 2.5.0 a detection over its class threshold must also pass the size rule and the skin filter (§11). The table above is unchanged.

---

## 5. Logging Standard
- Discard all verbose `DEBUG`, `INFO`, `WARN`, and `ERROR` logs.
- Only emit standardized `METRIC` lines:
  ```text
  [HH:mm:ss.SSS] [METRIC] [PerfMetrics] [<Device> (Android <version>)] CPU: X% | RAM: XMB (Free: XMB) | Akku: X.XW (XmV, XmA, X°C) | FPS: X/X | Latency: Xms | Mozgáskihagyás: X% | Csempe: used/allowed (p90 Xms[, 1 csempe])
  ```
  `RAM` is app heap usage (Runtime total − free), never PSS. Known values keep this format; since
  3.7.12 an unavailable battery voltage/current/power/temperature or Android thermal status uses
  the stable token `?` (for example `Akku: ?W (3850mV, ?mA, ?°C)`, `Termál: ?`), never a fabricated
  380 mA / watt estimate or a plausible zero. `tools/device_perf_capture.py` records these as null
  with per-sensor availability counts.
  (`Csempe` from 2.5.0: tiles on the last frame / tiles allowed. From 2.12.0 the one-tile suffix reads "1 csempe"; the old "hővédelem" named the thermal guard, which 2.12.0 removed, §11.)
  From 3.2.0 the line ends with `| Csempe-újra: N%` (§ tile reuse); from 3.4.0 after that `| Szakasz p50/p90 ms: Másol a/b, Pakol0 a/b, Pakol1 a/b, ORT0 a/b, ORT1 a/b, Utó a/b, Overlay a/b, UI a/b` (`-` = fewer than 5 samples): per-stage frame timing from `app/ai/performance/PipelineStageTimers.kt`, no allocation per frame. Stage meanings and the measuring procedure: docs/PERFORMANCE_BENCHMARK_GUIDE.md.

---

## 6. Overlay & Screen Frame Processing
- **Capture Resolution:** 640 px short side, long side proportional and aligned up to 8 px (1080x2400 → 640x1424; long-side cap 2048). The default live path analyses 3 big + 8 small true-square grid regions (§33).
- **Plate Margins:** `MARGIN_X = 6px`, `MARGIN_Y = 8px` around the policy-padded box, minimum plate 32 px, compositor snap 4 px; scroll/video growth is handled separately by `PolicyEngine.growAhead` and `PlateSettle`.
- **Plate Persistence:** 400 ms debounce by default, raised to `max(400 ms, 1.5 × ScanFrequency.minIntervalMs)`; unmatched plates expire after 350 ms, immediately on a real scene cut, with a still-screen expiry callback.
- **Matching:** `RegionMatcher` accepts IoU > 0.35, or compatible box sizes with centre distance below both 8% of the screen's short side and 65% of the smaller box's span. It is not the old anisotropic-hypot matcher.

---

## 7. UI Design System (the site's forest style, v2.16.0; burner style 2.0–2.15)
- Since 2.16.0 the app follows the website (`SafeFrame-Backend/web/`): near-black forest green, off-white text, sand "light moment" cards, sage, terracotta accent `#C96F4F` (buttons `#A8543A`), the sandstone arch, olive-branch shadow, film grain, Inter headlines (650, −0.045 em) and the Anton wordmark. Spec: `docs/DESIGN_SYSTEM.md`.
- Tokens in `app/screens/theme/ForestColorAndFontTheme.kt` (`SfPalette` keeps the old token names), backgrounds/cards in `app/screens/theme/CardAndPageSurfaces.kt`, the site's images in `app/screens/theme/ForestBackgroundImages.kt` (`res/drawable-nodpi/sf_*`), components in `app/screens/components/` (`app/screens/components/SharedUiComponents.kt`, `app/screens/components/ForestHeroVisuals.kt`, `app/screens/components/ScreenAnimationsAndMotion.kt`). Dark only.
- The page background is drawn once per size (`drawWithCache`); nothing in it moves. The protection plate stays black (signature).
- Scrolled content fades out under the status bar and above the tab bar / bottom button (`Modifier.edgeFade`, one offscreen layer) instead of a hard cut.
- Motion: see §23. Nothing loops; every animation settles or follows a finger / the scroll.
- Premium surfaces (3.7.4 / iOS 1.7.1, §40): cards are lit from above with a light-catching rim and
  a soft shadow, the ring runs sand → terracotta, quick tiles hop once on tap, one sheen crosses the
  hero card. All of it lives in the shared modifiers and components, so screens need no change.
## 8. Startup & sync performance (v2.1.0)
- `Application.onCreate` must stay cheap. `FamilySync.init` only reads whether a family is stored (`SecureVault.contains`, no Keystore); the identity, relay client, engine and WorkManager schedule are built on the `SafeFrame-SyncInit` thread (`ensureReady()`, also called lazily by `api`, `identity`, `send`, `runSync`). Measured on the emulator: main-thread init 350-590 ms → 2 ms.
- `FamilySync.family` and `isPaired` are in-memory (the secrets are decrypted once and cached; `SecureVault` keeps its Keystore key handle). They are safe to read from composition and per-minute loops.
- Relay clock skew: a `stale` answer carries `serverTime`; `RelayApi` learns the offset and re-signs once (docs/PAIRING_PROTOCOL.md §2).
- The relay answers `POST /families/:id/messages` before sending pushes, so a slow FCM call never stalls the sender's sync round.

## 9. Self-update (v2.2.0)
- `app/family-and-protection/security-and-updates/SelfUpdateDownloader.kt`: on `MainActivity.onResume` (max every 30 min) `GET /app/android/latest` on the relay; newer `versionCode` → download (auto on unmetered, asks on metered), verify SHA-256 + package name + version + signing certificate, install via `PackageInstaller` with `USER_ACTION_NOT_REQUIRED` (API 31+). `app/screens/AppUpdateDialog.kt` shows the state as a dialog over every screen.
- 2.18.1: `app/family-and-protection/security-and-updates/BackgroundUpdateCheckWorker.kt` runs the same check every 6 h in the background (WorkManager `SafeFrameUpdate`, KEEP, unmetered + battery not low); only a 404 from `/app/android/latest` means "nothing published", any other failure resets the 30-min window; `AppUpdater.checkNow` behind "Frissítés keresése" in both settings screens (the only path that shows "up to date").
- Relay side: `SafeFrame-Backend/src/releases/app-update-releases.ts`, `GET /app/android/latest` and `GET /app/android/apk/:versionCode`, files from `SAFEFRAME_RELEASES_DIR`. Publishing: `./gradlew publishUpdate` → `dist/update/`, see docs/OPERATIONS_AND_DEPLOY_GUIDE.md "App updates".
- Every release that phones should receive must go through `publishUpdate` and be signed with the same keystore; otherwise Android refuses the update.

## 10. Detection log for threshold tuning (v2.3.0)
- `app/ai/performance/AnonymousDetectionLogUploader.kt`: always on on current Android; neither the parent nor a legacy remote `detectionLog=false` can disable it. `PreciseSpatialDetector.decode` keeps candidates from 0.25 (`LOG_MIN_SCORE`), records every NMS survivor (class, score, area, masked) into a primitive ring (no per-frame allocation) and masks only those ≥ the class threshold. Identical repeats from the 2 s forced rescan are dropped (same class, score and box within 3 s). Upload every 30 s, signed, to `POST /debug/detections`; the child sees the always-on state in "Mit lát?".
- Numbers only, never pixels (docs/PRIVACY.md). The child sees the state in "Mit lát?". The settings row shows how many were sent and when, or that sending fails. Frames whose app the phone cannot tell (no usage access) appear as `(unknown)` in the summary.
- Relay: `SafeFrame-Backend/src/telemetry/detection-log-storage.ts`, NDJSON per day under `SAFEFRAME_DETECTIONS_DIR`, 30-day retention; `GET /debug/detections/summary?days=&app=&format=text` on the server only. See docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Detection log".

## 11. Skin filter, size rule, canary, remote config (v2.5.0; thermal guard removed in 2.12.0)
Owner's report (log of 2026-11-23, one phone): 909 detections from only 156 distinct boxes; 99% of the masks were under 1% of the screen; small boxes score lower (median 0.53 under 0.2% vs 0.73 at 0.5–1%); text on Instagram and men in T-shirts were masked. "Where there is no skin, do not mask."

- **Skin filter** (`SkinTone` in `app/ai/detector/DetectionMathAndSkinFilter.kt`): integer YCbCr rule, skin when `y > 40 && cb in 77..127 && cr in 133..173`; gray when `max-min < 16`. `collect()` samples each candidate's box on a 12×12 grid of the tile's letterbox content (`contentPixels`, model space minus `padX/padY`, stride `drawWidth`) into the pre-allocated `candSkin`. More than 70% gray samples or an empty box → `-1` (colour decides nothing, the mask stays). Minimum skin share: 0.20, male chest (5) and belly (13) 0.30.
- **Size rule** (`SizeRule`): a box under 1% of the screen needs class threshold + 0.20 (max 0.90); under 0.3% at least 0.80.
- **Decision** (`MaskRules.decide`, used by `finish()`): class threshold → (bare genitalia/anus 4, 14, 6 at ≥ 0.80: always mask) → size rule → skin filter. The result (`MASK`, `BELOW`, `SKIP_SKIN`, `SKIP_SIZE`) goes to the detection log as `why`. The per-class thresholds (§4) are unchanged.
- **Remote config** (`app/ai/safety-rules/RemoteDetectionConfig.kt`, `DetectionTuning`): `GET /app/android/config` (relay `releases/config.json`) at most hourly while the protection runs, own thread, cached in SharedPreferences. Fields `smallBoxBoost, smallBoxArea, tinyBoxArea, tinyBoxMinScore, minSkin, minSkinTorso, tiles`. `DetectionTuning.clamped()` holds them inside limits (skin ≤ 0.4, boost ≤ 0.3, tiny min score ≤ 0.9, areas ≤ 2× default, tiles 1|2, NaN → default) so a compromised relay cannot switch the protection off. Class thresholds are never remote. One snapshot (`DetectionTuning.current`) is read per frame.
- **Thermal guard — REMOVED in 2.12.0** (owner decision for the demo build, docs/changelogs/android/v2.12.0.md): until 2.11.0 it ran one tile over 38 °C battery or a p90 over 170 ms and went back to two under 35 °C / 130 ms. Since 2.12.0 `ThermalGuard` does not exist: both tiles always run (the remote `tiles` cap can still force one), the 15 FPS boost is not temperature-gated, the guard's per-frame p90 sort is gone, `PerformanceMonitor` computes the display p90 from its own ring once per second (raw frame latency, no two-tile equivalence), and the child banner has no `DegradedHeat` state. Watch the battery temperature on real phones by hand — nothing intervenes any more.
- **Canary** (`app/family-and-protection/security-and-updates/SelfUpdateDownloader.kt`, relay `src/releases/app-update-releases.ts`): paired phones ask `GET /app/android/latest` signed (`FamilySync.api`); the relay answers the `canary` block of `latest.json` to listed devices, stable to everyone else and to unsigned requests. `publishUpdate -Pcanary=true -PcanaryDevices=…` writes only the canary block. docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Canary release", "Going back".
- **Detection log 2.5.0**: batch `device` (manufacturer + model); per event `k` (skin share), `tl` (tiles), `why` (`skin`/`size`); per minute `perf` {p50, p90, temp, tl}. The relay learnt these first (1.5.0); its summary counts the same box once per 10 s and breaks down by phone type.
- **Tools**: `tools/eval/detection_log_replay.py` (old logs with the size rule; the skin filter cannot be replayed from 2.4.0 logs), `tools/eval/false_positive_eval.py` (false masks on generated harmless screens, 2.4.0 vs 2.5.0 rules, images only in memory), `SafeFrame-Backend/scripts/deploy-relay.sh` (backup, `--no-same-owner`, health check, automatic rollback, never chown).

## 12. Temporal check, per-app rules, usage access status, PR checks (v2.6.0)
- **Temporal check** (`TemporalConfirm` in `app/ai/detector/DetectionMathAndSkinFilter.kt`): a detection that `MaskRules.decide` would mask but that scores under its effective threshold + `confirmMargin` (default 0.15, remote 0..0.3, 0 = off) is masked only if the previous analysed frame (at most 2.5 s earlier, so the slowest scan frequency still confirms) had a box of the same body part (covered and exposed match) with IoU >= 0.30. Strong detections and bare genitalia/anus >= 0.80 are masked at once. Fixed arrays swapped per frame, no allocation. Logged as `why: "wait"` (relay 1.6.0+).
- **Per-app rules** (`AppRules`, remote config `apps`): `{"com.zhiliaoapp.musically": {"16": 0.25}}` raises a class threshold in one app by at most 0.30, capped at 0.90; never for 4/14/6. Only raises, so a compromised relay can make the protection stricter, not weaker than these limits. `PreciseSpatialDetector.foregroundApp` is set by the frame processor.
- **Usage access status**: the child's heartbeat carries `usageAccess`; the parent's AI protection screen warns when it is false (without it the app choice is ignored and every app is watched). The detection log writes `(no-usage-access)` instead of an empty app name.
- **PR checks**: Codemagic `android-checks` on pull requests into `main`: unit tests and `tools/eval/false_positive_eval.py --max-false-rate 0.13` (150 generated screens, FP32). `--dir tools/eval/screens` adds real harmless screenshots (git-ignored, `tools/eval/collect_screens.sh`).

## 13. Detector refinements and family features (v2.7.0, relay 1.7.0)
Full list: docs/changelogs/android/v2.7.0.md. Class thresholds unchanged.
- **Part-aware NMS**: `greedyNms(..., group = candPart)`; a box suppresses only boxes of the same `TemporalConfirm.part`. Covered/exposed of one part still collapse.
- **Portrait rule** never applies to classes 4/14/6.
- **Shape rule** (`MaskRules.SKIP_SHAPE`, log `why: "shape"`, relay 1.7.0+): box aspect in screen pixels > `MAX_ASPECT` (6) is not masked, except bare genitalia/anus ≥ 0.80. Checked after the size rule, before the skin filter.
- **Temporal check** also confirms a box moved by a scroll (`TemporalConfirm.scrolled`: size within 30 %, ≤ 1 box height vertically, ≤ ¼ width sideways). On a foreground-app change the cascade calls `onAppChanged()` (change detector + temporal reset, on the inference lane).
- **Thermal guard — removed in 2.12.0** (it took `PowerManager.currentThermalStatus` ≥ SEVERE to one tile). Motion boost (15 FPS) still needs `PerformanceMonitor.boostAllowed()` (no battery saver, battery > 20 % or charging).
- **Blank frames** (`ChangeDetector.lastFrameBlank`, luma spread ≤ 3) skip the model only where it would have run (after the static short-cut), so a static black FLAG_SECURE frame still returns cached detections as before.
- **Model pinning**: SHA-256 of the model asset at build time; mismatch → the model is not loaded. From 2.11.0 there is one field, `BuildConfig.MODEL_SHA256`, for the one model (§3A), and a missing file fails the build. **Self-heal**: 5 failed runs in a row drop the session, the retry loader rebuilds it from the same model.
- **Policy**: `PolicyEngine.isDense` (> 50 % of the screen, 3+ plates or explicit) → full-screen cover; 25 % padding (0.03–0.10) for 4/14/6.
- **Plates** ≥ 140×56 dp draw a dark-gray "SafeFrame" mark (not with the debug label).
- **Heartbeat** (child → parent) adds `versionCode`, `versionName`, `battery` (5 % steps), `charging`, `coveredToday` and a real 7-day `week` (cached 15 min in `SyncRunner`). Parent keeps it in `FamilyState.child` (`ChildStatus`); last seen = message `sentAt` (≤ now).
- **Wire additions** (older apps ignore them): limits `weekendLimitMinutes` (-1 = weekday), `downtimeWeekends`; quick action `minutes` for PAUSE_NOW; reasons READING, FAMILY. `RequestStatus.EXPIRED` is local only (2 h, `TimeRequest.EXPIRY_MS`).
- **Store**: signals and finished requests older than 30 days pruned on load; agreement ≤ 20 rules × 140 chars; child name cleaned (`cleanChildName`).
- **LimitPolicy**: `dailyLimitFor`, `limitToday` (use these, not `dailyLimitMinutes + bonus`), `minutesUntilDowntime`, `unlockAt`, `streak`. Fri/Sat nights are free when `downtimeWeekends` is off.
- **Guard**: the default dialer is in `ignoredPackages()` (never blocked); heads-up notifications at 5 min left and 10 min before downtime.
- **Relay 1.7.0**: `/ready`, ETag/304 on `/app/android/config` and `/latest`, security headers + `x-request-id`, duration histogram, pairing/purge counters, pairing 20/min/device, envelopes > 1 day ahead refused, `more` on message pages, `?format=csv` summary, `_comment` in `config.json`, `RATE_LIMIT_PER_MINUTE`.

## 14. Cost, feedback and health (v2.8.0, relay 1.8.0)
Full list: docs/changelogs/android/v2.8.0.md. Class thresholds unchanged. Every new detection rule is reachable
only through a defaulted parameter, so the 2.7.0 decisions remain the default.
- **`PerfBreakdown`** (`metrics/PerfBreakdown.kt`): capture / pack / infer / post per frame, p50+p90 per
  stage, one `[METRIC] [Breakdown]` line every 10 s. Measure before optimising; the split is the
  input of every latency decision below. **Removed in 2.12.0** along with the rest of the dead
  telemetry (docs/changelogs/android/v2.12.0.md) — `PerfMetrics` is the surviving metric line (§5).
- **`ModelRuntime`** (`app/ai/detector/SafeFrameVisionRuntime.kt`): the `OrtEnvironment` + `OrtSession` + shared tensors live
  for the process, so `PreciseSpatialDetector.close()` no longer re-reads the model. The thread
  count and a key of `Build.MODEL` + `versionCode` + model SHA are remembered in
  `sf_model_runtime`; the warm-up measurement runs only when the key changes (2.11.0: one model,
  so only 2 vs 1 threads are measured, §3A). ORT: `allow_spinning=0`,
  `SEQUENTIAL`, NNAPI and XNNPACK behind `ENABLE_NNAPI` / `ENABLE_XNNPACK` (both **off** until
  measured on a phone). The model is memory-mapped from the uncompressed asset.
- **Zero-copy tensors**: `packTile` writes into the input `FloatBuffer`; `collect` reads the pinned
  output `FloatBuffer` by absolute index. Faces are de-duplicated across overlapping tiles (IoU 0.5).
- **Capture**: `CaptureScale` = 3 (screen/3, multiple of 8, short side ≥ 360, long side ≤ 1600), one
  constant to flip back. Two change thresholds (the sensitive one keeps resetting the static counter,
  the higher one decides "reuse cached detections"). Forced rescan 4 s. Wake lock only while the
  screen is on. Foreground poll 1.5 s and skipped when the frame did not change. `ScreenProtection`
  snapshot cached per frame. Release uses a latch, not a poll loop. Boot preload on the startup thread.
- **Detection rules (all defaulted, off by default)**: skin saturation (chromatic ≥ 24, 16–23 =
  undecided), `SkinTone.ratioWeighted`, flatness (spread), per-class max area, per-class aspect,
  `EdgeDensity` for small boxes, `ScreenBands` (top 6 % / bottom 8 %). New decision codes
  `SKIP_HUGE`, `SKIP_ASPECT`, `SKIP_EDGE`, `SKIP_CHROME` are appended; the existing codes keep their
  byte values because the detection log stores them as bytes.
- **Overlay**: `MaskMerge` unions adjacent regions, at most 3 plates per frame; `RegionMatcher` is the
  single IoU/distance matcher (threshold scales with the screen); 8 px grid; snap on large scroll
  moves. Long press on a plate shows category + score with "Rendben" / "Ez téves" (→ `FalseMask`,
  numbers only). Plates over 40 % of the screen draw a 2 dp coral line.
- **`FalseMask`** (`app/ai/performance/ReportFalseMaskHelper.kt`): daily counter of "this was wrong" reports, 7 days kept.
- **Parent**: `ProtectionHealthCard` (from the heartbeat), `TuningSheet` (lenient/normal/strict,
  persisted locally in `sf_tuning_parent` until the wire carries per-child tuning), `WeeklyReportCard`,
  quiet hours (`sf_quiet_hours`), relay transparency page, log sharing.
- **Child**: "why we ask" screen before the capture dialog, degraded-protection banner, one-tap +15
  and "Szünetet kérek", persisted onboarding step (`sf_onboarding_step`).
- **Relay 1.8.0**: `latest.json` `rollout: {percent}` (deterministic device hash, canary lists first,
  unsigned requests always stable), `/health/deep`, `?format=json` detection summary, gzip after 2
  days + `SAFEFRAME_DETECTIONS_RETENTION_DAYS`, per-device detection-upload rate limit,
  `scripts/verify-deploy.sh`.
- **Build**: release APK is arm-only (x86_64 debug only); Kotlin incremental and the Gradle
  configuration/build cache are back on.

## 15. Universal APK, download page, publishing from the web (v2.9.0, relay 1.9.0)
Full list: docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Universal APK", "Download page", "Publishing from the website".
- **`universal` build type** (`app/build.gradle.kts`): `initWith(release)` + `arm64-v8a` +
  `armeabi-v7a` + `x86_64`, same R8 rules, same key. `SafeFrame-v<version>-universal.apk` goes to the
  repository root and `Z:\APKs`; the arm-only `release` build stays what the self-update serves. Both
  share `versionCode`/`versionName`; the relay refuses a universal upload that differs.
- **Copy-out fix**: the root/`Z:\APKs` copy moved from `assembleRelease`'s `doLast` into
  `gradle/rotate-signing.gradle` (`ext.apkCopyDirs`), because `doLast` runs *before*
  `rotateReleaseSigning`. Until 2.9.0 the copy handed to parents was an old-key-only APK, which a
  2.6.0+ phone refuses. Debug builds still copy from `assembleDebug`.
- **Website** (`SafeFrame-Backend/web/`, served by the relay): `/` is the landing and download page,
  `/admin` is the upload page (token in `localStorage`). Since relay 1.11.1 `/` and `/adatvedelem`
  have their own web design (`static/site.css`, `static/site.js`, `static/img/`): dark moss green,
  sand and terracotta, Inter + Anton (self-hosted, OFL), scroll animations that switch off with
  reduced motion or without JavaScript. This is deliberately not the app's design system. Since
  relay 1.13.0 `/admin`, `/allapot`, the no-release page and `/admin` without a token use
  `static/plain.css` (the same forest tokens, no motion); the navy `style.css` is gone. The site
  follows the nothing-loops rule too: the sand canvases settle ~7 s after load or the last scroll
  and then request no frame; the scroll cue pulses three times. Icons and the link preview:
  `static/favicon.svg`, `apple-touch-icon.png`, `og-image.jpg` (`scripts/render-website-images.mjs`).
  Browser-side behaviour of `/admin` and the download page is covered by `test/web-pages.test.ts`
  (a fake DOM, no browser). Relay 1.16.1 added a "Gyakori kérdések" section (`#gyik`, plain
  `<details>`, no script; answers only state what the code does) between the family section and
  the download, a shorter phone hero (arch and phone on the first screen at 390 × 844), and a
  "Próbáld ki" button to `/demo` that starts `hidden` and is shown only after `HEAD /demo` answers
  2xx, so the page never links to a missing demo.
  Relay 1.17.0 added `/demo` (`demo.html`, `static/demo-model.js` +
  `demo.js` + `demo.css`): an interactive simulation of a child phone and a parent phone with a
  test panel and an envelope log, drawn pictures only, CSP `connect-src 'none'`; `/demo.html` is
  not served directly. `demo-model.js` is pure state and follows the app's wire types; tested in
  `test/demo-page.test.ts`. See docs/changelogs/backend/v1.17.0.md.
- **`GET /app/android/download`**: the page's JSON (`versionCode`, `versionName`, `notes`, `file`,
  `sha256`, `size`, `downloadPath`, `abis`). Never the canary. `GET /app/android/universal/:code`
  serves the all-ABI APK.
- **Publishing** (`src/releases/admin-release-publisher.ts`, `src/releases/apk-reader.ts`): `POST /admin/releases/{release,universal}`,
  multipart, `Authorization: Bearer $SAFEFRAME_ADMIN_TOKEN` (constant-time compare). `src/releases/apk-reader.ts`
  reads the zip + binary `AndroidManifest.xml` itself, so the version comes from the file, not from a
  form field. Refused: wrong package, downgrade, a second build under a used version, a universal
  build whose version differs from the published release, a non-APK. Signature is **not** verified
  here — the phone checks the signer (`AppUpdater.signedLikeMe`) before installing.
- **Atomicity**: APK first, `latest.json` last, both via temp file + fsync + rename; APKs the
  manifest no longer mentions are pruned after a successful publish. A phone polling mid-publish
  sees the old or the new answer, never a half one.
- **Deployment**: the same relay process and the same Cloudflare tunnel. `releases/` is **writable**
  since 1.9.0 (it was `:ro`) and must be `chown 1000:1000` on the server. `SAFEFRAME_ADMIN_TOKEN`
  unset = `/admin` answers 404 and the upload routes do not exist. `web` is in the image and in the
  deploy script's file list.
- **Tests**: `test/publish.test.ts` (11) builds real zips with a real AXML manifest, so the reader
  is exercised rather than stubbed.

## 16. Provable protection (v2.10.0, relay 1.10.0)

2.10.0 changes no detection rule, no threshold and no frame rate. It exists so the claim the app
already makes can be **checked on the device**, by someone who does not trust it.

- **Decision tokens stay shared.** `app/ai/detector/DetectionReasonExplainer.kt` keeps
  `Explanation.decisionToken` and `TOKENS`, the stable reason strings used by the live Decision
  Ledger and the detection log. The removed photo-lab trace and its `detect(bitmap, lab)` overload
  are not part of the live detector.
- **Per-lane locking (2.13.0+).** Each lane has its own `OrtSession`, its own pinned input/output
  tensors and its own `ReentrantLock`; `laneLock(i)` guards pack + run + collect for one tile.
  Every detector instance takes it, so two live paths never analyse concurrently on the same lane.
  Every path that creates or closes a session takes the locks in one fixed order — lane 0, lane 1,
  then the `ModelRuntime` monitor — each with a bounded wait (2.13.1, §19).
- **`telemetry/DecisionLedger`** is the local-only counterpart of `DetectionLog`: always on, in
  memory only, **no upload path of any kind** and no persistence. It is the wall the parent scrolls
  through in the Decision Ledger screen. Anything that gives it a network path or a file breaks the
  privacy claim it exists to demonstrate.
- **Screens** (both behind the parent PIN, under Beállítások → Bizonyíték): Decision Ledger
  (`app/screens/parent/MaskDecisionHistoryScreen.kt`) and Integrity
  (`app/screens/parent/AppIntegrityAndLicensesScreen.kt`). The shared offline notice reads the real
  `ConnectivityManager` state; the Integrity screen's byte counter reads real `TrafficStats` and
  says "nem mérhető" when the platform refuses rather than showing a fake zero.
- **Never fabricate a measurement.** Missing data is shown as missing. This applies to the digest
  card, the download counter and the egress meter alike.
- **Mask shape-following is built but NOT wired.** `app/ai/detector/MaskBoxOutlineGeometry.kt` and `app/ai/detector/SmoothMaskBoxes.kt` are
  pure, tested, and unused. `MaskPlateView` is one opaque window per plate sized to its box; drawing
  a polygon needs one full-screen translucent window, which gives up the single-opaque-pass
  optimisation and changes the touch and `FLAG_SECURE` behaviour. That is an owner decision, not an
  integration detail — do not wire it without a phone measurement of latency and touch.
- **Relay 1.10.0**: download counter (atomic file next to the manifest, memory-first), `GET
  /status`, retention page. Deploy the relay before the app.

## 17. The family line merged in (v2.10.1)

Until 2.10.0 the repository had **two divergent lines from 2.5.0** and neither contained the other:
`origin/main` had the family features with a 2.6.0-level detector, the `feature/*` line had the
modern detector without them. 2.10.1 ports the family subsystems onto the 2.10.0 engine.

**It is a port, not a merge, on purpose.** A real merge is 33 conflicted files, and the decisive
fact is that `origin/main`'s detector has **zero** occurrences of `TemporalConfirm`, `AppRules`,
`candPart`, `confirmMargin`, `ModelRuntime`, `PerfBreakdown`, `MaskMerge`, `RegionMatcher`. Taking
main as the base silently drops four detector generations. Do not attempt the merge; add modules.

**Every new model field has a default that preserves 2.10.0 behaviour**, so an existing install
behaves identically until a parent switches something on. Keep it that way:
- `Limits.school` / `schoolBlocked` — off by default, weekdays only.
- `ScreenProtection.familyDns` — `""` = off, independent of the AI protection toggle.
- `FamilyState.places` / `insidePlaces` — parent's phone only, never sent anywhere.
- `SignalCategory.SOS` — HIGH, bypasses quiet hours.

**`LimitPolicy.Block.SCHOOL`** is an additional block reason, not a replacement: it never shortens
the daily limit or the downtime, `alwaysAllowed` still wins, and it never applies at the weekend.
`FamilyExtrasTest` is the acceptance spec for this.

**`core/family-rules/SosPlacesAndSchoolModels.kt`** (`Geofence`, `AgePreset`, `CoverageCounter`, `LimitWarnings`, `WeeklySummary`)
is pure Kotlin with no Android imports — keep it that way so it stays unit-testable.

**FramePolicy / PlateMemory verdict.** `ai/FramePolicy.kt` was deleted in 2.12.0 — its five rules
(`CaptureSize`, `ContentCrop`, `SkinGate`, `ScanPolicy`, `EngineChoice`) and `TileCache` had no
production caller. `app/ai/detector/RememberCoveredPlates.kt` had no production caller until **2.18.3 wired it** (with a
ring rule, §27) on the owner's go-ahead; `ScrollEstimator` in the same file is still parked.

## 18. One detector model on every phone (v2.11.0)

Full list: docs/changelogs/android/v2.11.0.md. No threshold, size/skin rule, `TemporalConfirm`, `FrameTiling`,
letterbox, FPS target or thermal-guard limit changed in 2.11.0 (the guard itself was removed in
2.12.0, §11); the model weights are the same FP32 file that shipped before.
- `ModelRuntime.ensureLoaded(context)` loads `MODEL_ASSET` only. The INT8/FP32 race,
  `INT8_SLOW_THRESHOLD_MS`, the second-model path and the `ModelChoice` enum are gone (also from
  `PreciseSpatialDetector`, `PerformanceMonitor`, the Metrics and Integrity screens).
- Kept: 2 vs 1 thread measurement, the memo, SHA-256 check, the process-wide session,
  `laneLock` pair, pinned output, the allocation-free hot path.
- `tools/eval/false_positive_eval.py` runs FP32 only (`--model fp32` is still accepted for old command lines).
- Release order: canary first (`gradlew publishUpdate -Pcanary=true`), then everyone, because FP32
  can be slower or warmer where INT8 ran before (§3A, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Single model").

## 19. Parallel tiles, and the 2.13.1 fix (v2.13.0 / v2.13.1)

Full lists: docs/changelogs/android/v2.13.0.md, docs/changelogs/android/v2.13.1.md. No threshold, size/skin rule,
`TemporalConfirm`, `FrameTiling`, letterbox, NMS, mask rule, detection log or Decision Ledger output
changed. One model (`app/ai/model/safeframe_vision_320.onnx`, FP32, SHA-256 pinned), no thermal guard (§11).

- **2.13.0 — two lanes.** `ModelRuntime` holds two `Lane`s, each with its own `OrtSession`, its own
  pinned input/output tensors and its own lock. The detector schedules one pack+run+collect task per
  tile and merges the candidates (`LaneMerge.merge`) before the single NMS. PC measurement at phone
  thread settings: parallel pair 17 ms vs 31 ms sequential; batch-2 gives no win. Phone-side p90 is
  still unmeasured — check it on a canary before trusting the win.
- **2.13.1 — three fixes.** (B1) the fixed 2-thread pool created per detector leaked two daemon
  threads on every capture restart; replaced by `LaneWorkers` (one
  reusable thread per lane, no per-frame allocation, `TILE_JOIN_TIMEOUT_MS` = 2 s bounded join that
  fails closed, workers stopped in `PreciseSpatialDetector.close()`; a closed detector restarts its
  workers on the next two-tile frame). (B2) the lane locks are `ReentrantLock`s taken in one fixed
  order — lane 0, lane 1, then the `ModelRuntime` monitor — so `invalidate()` can no longer close a
  session mid-run; a busy lane makes it return `false` and the detector's self-heal retries. (B3)
  each lane remembers which layout its padding was written for (`ModelRuntime.preparePadding`), so
  another detector's layout can no longer leave pixels in the live padding.
- Tests: `LaneMergeTest`, `LaneWorkersTest`, `ModelRuntimeTest` (two concurrent healers included).

## 20. Feedback motion (v2.14.0)

Full list: docs/changelogs/android/v2.14.0.md. Detection, thresholds, frame rate and relay protocol unchanged.
(2.16.0: superseded by the motion system in §23; these feedback animations are part of it.)

- `app/screens/components/ScreenAnimationsAndMotion.kt` holds `rememberReduceMotion` (moved out of `OnboardingFlow`).
- `QuickTile` morphs its icon when the state changes (pause/play, moon/sun).
- `PinPad` shakes the dots and the message once on a rejected PIN; the `errorCount` parameter makes
  a second identical wrong PIN shake again.
- `CopyButton` (new) shows a check plus the "copied" text for 1.5 s and announces it through a live
  region; it replaces the Toast on the fingerprint and diagnostics copy buttons.
- With the system "Remove animations" setting on, the swaps become a 150 ms fade and the PIN does
  not shake.

## 21. Robustness fixes (v2.14.1)

Fourteen defects from a four-way code review, fixed without changing intended behaviour.
Full list: docs/changelogs/android/v2.14.1.md. Relay 1.10.0 and the wire protocol unchanged.

- **The family sync can no longer be wedged by malformed relay data.** `SyncEngine.pull` skips
  a bad row (cursor still advances), `FileSyncStore.load` drops a damaged outbox row, a 2xx
  with a non-JSON body becomes `RelayException(...,"parse")`, and `FamilySync.runSync` wraps
  `flush`. Before, one bad row meant no SOS, no heartbeat, no limits — forever. Tests:
  `SyncEngineRobustnessTest`.
- **Enforcement survives a long-lived foreground app.** The usage guard remembers the last
  app past `queryEvents`' 5-minute window (cleared on screen-off); the daily limit, downtime,
  pause and category blocks keep applying to the app already on screen.
- **Detection:** `TemporalConfirm.MAX_GAP_MS` 2500 → 4500 ms (the 2.8.0 4 s forced rescan
  wiped the temporal history on every static frame, so weak detections were never confirmed);
  `PreciseSpatialDetector.detect` is `@Synchronized` on both overloads; a failed image copy
  drops the frame instead of re-analysing the previous one.
- **Lifecycle:** the wipe runs on `ChildSafetyApplication.appScope` (an activity-scoped
  coroutine could leave admin off with the family key still on the phone); a second projection
  grant releases the old capture first; `RemoteConfig.maybeRefresh` uses compare-and-set.
- **Small ones:** keyboard nudge no longer crashes without an input view, backspace repeat
  dies with its key, DNS falls through to the second resolver, the watch bedtime chip mirrors
  the 16-hour bound, heartbeat mirror fields are coerced, the streak counts calendar days.

## 22. Gboard-style keyboard and one family PIN (v2.15.0, relay 1.11.0, iOS parent 1.2.0)

Full list: docs/changelogs/android/v2.15.0.md. Detection, thresholds, frame rate and the family wire messages
are unchanged. **Deploy relay 1.11.0 before the apps.**

- **Keyboard** (`keyboard/`): pure logic in `model/` (`Layouts`, `KeyGeometry` — gap-free hit
  areas), `logic/` (`ShiftState`, `TextRules`, `ClipHistory`), `suggest/` (`WordList`, `Suggester`
  — accent folding, proximity edit distance, autocorrect rules) and `glide/GlideDecoder` (shape
  matching); all JVM-tested (`KeyboardLayoutTest`, `KeyboardSuggestTest`). `ui/KeyboardView` draws
  every key on one canvas and tracks 10 pointers (rollover: a key types on lift, or when the next
  finger lands); `ui/PopupLayer` draws previews, long-press choices and the glide trail over the
  strip. Nothing allocates per touch or frame. Keep the safety path exactly as in 2.14.1:
  classification debounced on `SafeFrame-TextRisk`, `recordSignal` with category + severity only,
  no classification in password fields, the Enter gate, no repeat/long press outliving its key.
- **Private fields** (password variations, `IME_FLAG_NO_PERSONALIZED_LEARNING`): no suggestions,
  glide, learning, clipboard capture or emoji recents. Personal words are off by default, on this
  phone only (`sf_keyboard`), clearable. The clipboard history is memory only.
- **Word lists** `assets/keyboard/{hu,en}.txt` are small and hand-written (1 319 / 482 words);
  the format is a plain frequency list so a licensed list can replace them (recommendation in the
  changelog). Do not download dictionaries into the build.
- **Voice**: only a hand-over to an installed voice IME (`switchInputMethod`); no RECORD_AUDIO.
- **Family PIN** (docs/PAIRING_PROTOCOL.md §3a): set once on the child's phone (setup), proven by
  the parent at pairing. QR carries `p` (16 random bytes); the relay stores
  HMAC(p, PBKDF2 hash) and checks the parent's proof (5 per session, then a doubling child-device
  lockout from 15 min to 24 h); the child checks a second HMAC bound to the parent's x25519 key.
  The relay never sees the PIN or `p`. The parent's phone (Android, iOS) has no PIN-create step
  (`OnboardingPlan`); it keeps the proven PIN. Old relay / old child / old parent combinations fail
  with a message, never pair without the check; 2.14.x ↔ 2.14.x pairing keeps working until
  `SAFEFRAME_REQUIRE_PIN_PAIRING=true`.

## 23. Redesign and motion system (v2.16.0)

Full list: docs/changelogs/android/v2.16.0.md (hotfix: docs/changelogs/android/v2.16.1.md — app fonts load OptionalLocal, the AGSL sheen has a crash-loop guard, crop math is clamped; keep it that way for new device-dependent paths). Detection, thresholds, model, frame rate, protection logic,
sync message bodies, privacy and logging are unchanged; this is a UI release.

- Every screen follows the site (§7, docs/DESIGN_SYSTEM.md). Keyboard, mask/block overlays, widget
  and launcher icons got the new colours only (keyboard logic, layout metrics and overlay
  behaviour untouched).
- **The one motion rule: nothing loops.** Each animation ends within a few seconds (entrance clock
  ≤ 3.6 s, arch stage 2.7 s, sand ≤ 5.2 s, plate sweep 3.4 s, success 2.6 s, waiting dots 6 s) or
  is driven by touch, scroll or the back gesture. Indeterminate spinners and bars were replaced by
  `SettlingDots`.
- **Why (detector evidence):** `ScreenFrameProcessor.isWatched` returns false for
  `foreground == ownPackage`, so with usage access the app's own frames are closed right after
  `acquireLatestImage` (no copy, no inference); each changed frame still costs an ImageReader
  callback and a throttled usage-stats poll (`ForegroundAppTracker.POLL_MS` = 1.5 s). Without
  usage access `ForegroundAppTracker.current` is null and `ScreenProtection.watches(null)` is true
  (fail closed): the app's own screens are analysed, and changing screens can raise the capture rate
  (10 FPS default, 15 FPS motion boost) while still screens fall to 4 FPS and skip inference in the change detector
  (§3C). Settling animations keep that cost to the first seconds of a screen.
- Ambient clocks (`rememberSettlingClock`) advance only while the screen is RESUMED;
  `rememberReduceMotion()` (system "Remove animations" **or battery saver**) shows final states.
- Animated values are read in `graphicsLayer` / draw lambdas; static layers are cached; particle
  and plate draws allocate nothing per frame. AGSL (`RuntimeShader`) is used only for the arch's
  one-shot sheen on API 33+, with a gradient fallback.
- Images: the site's arch, sand, branch shadow, grain and feed photo, decoded at half size off the
  main thread into soft references (≈ 3.2 MB).

## 24. Remote management of the child's phone (v2.17.0, iOS parent 1.3.0)

Full list and inventory: docs/changelogs/android/v2.17.0.md. Wire: docs/PAIRING_PROTOCOL.md §8.

- Model: `core/family-rules/PendingRemoteSettingsTracker.kt` (`ChildSettings`, `Caps`, `AppliedRevisions`,
  `ChildDeviceStatus`, `ApplyState`) mirrored in SafeFrameParentKit `SafeFrameParentKit/code/Model/PendingRemoteSettingsTracker.swift`.
  `FamilyState` gains `childSettings`, `sent`, `applied`, `childCaps`, `childDevice`,
  `appliedLimitsRev`, `parentCaps`, `parentSeenAt`.
- Child: `SyncRunner.heartbeat()` builds the report with `ChildDeviceProbe` (each probe guarded;
  booleans and enums only) and sends it again right after applying a parent change, so the parent
  sees "applied" within one round. `ChildSettingsChanged` applies the debug switches.
- Parent: `ApplyStatusLine` (Android `app/screens/parent/RemoteSettingsPendingStatusUi.kt`; iOS `ApplyStatusSection` in `ChildPhoneScreen.swift` since 1.4.0)
  under limits, AI protection and the child's phone. `ChildPhoneScreen` holds the switches and the
  device checklist; `AlwaysAllowedPicker` uses the child's `app_list`. `helloIfDue` sends
  `parent_hello` after pairing, daily and (Android) after an update.
- Child PIN area: `app/screens/parent/ChildPhoneLocalAdminScreen.kt`. The fallback switches show only while
  `!Caps.parentManagesChild(parentCaps)`.
- Rules: never adopt the child's reported values for an area with a pending edit; never send
  `allowedApps` or `child_settings` to a child that did not announce the cap; never read a 2.16
  parent's `alwaysAllowed`; "not reported" is never shown as "off".
- Owner update in 3.7.13: `ProtectionPauseBackup` is Android-local only (desired limits + real
  wire revision, persisted and round-trip tested). Deliberate edits update that snapshot; heartbeat
  zeros and pause-shaped re-sends never replace it. Remote resume completes on the child only when
  protection and keyboard warnings are both on, in either message order. iOS `ParentState` keeps only
  the local `protectionPauseActive` flag, not a second limits snapshot; both iOS heartbeat adoption
  paths mirror the same guard and adopt restored limits only after a confirmed resume. An upgrade-era
  approved pause with no snapshot shows an honest "limits must be set again" action instead of
  promising unrecoverable pre-pause values.

## 25. iOS parent app rework (iOS parent 1.4.0, build 4)

Full list with the 1.3.0 evidence: docs/changelogs/ios-parent/v1.4.0.md. UI only: `SafeFrameParentKit`,
the wire bodies, the relay and the Android side are unchanged (Android 2.17.0 children work as with
1.3.0).

- Structure: the system `TabView` (Ma, Hol van?, Védelem, Korlátok, Beállítások), each tab a
  `NavigationStack(path:)` held in `AppModel` (`todayPath` …), sub-pages as `Route` values
  (`App/Screens/MainTabNavigationScreen.swift`); `AppModel.open(_:)` jumps anywhere. AI protection is a tab; the
  agreement moved under Korlátok. Sheets use system detents and glass.
- Never go back to hand-made navigation, tab bars, switches or radio buttons: system controls carry
  Dynamic Type, VoiceOver, the back swipe and Liquid Glass. Glass buttons only in bars over the
  content (`sfButtonSurface = .bar`) and on the lock keypad; never in scrolling content (the scroll
  edge effect does not blur glass, so it collides with the navigation bar). Side-by-side layouts use
  `AdaptiveStack` so they stack at the accessibility text sizes.
- Fonts: Inter by `UIFontDescriptor` variation axes (`wght`, `opsz`), scaled by `UIFontMetrics`;
  never `Font.custom(..., fixedSize:)`.
- Motion follows the 2.16 rule (nothing loops; Reduce Motion and Low Power Mode show final states).
- Build number: `xtool/build.sh` reads `CURRENT_PROJECT_VERSION` from `project.yml`; raise it with
  every iOS release (1.3.0 had shipped as build 1, below 1.2.0's 2).
- Screenshots without a Mac: `.github/workflows/ios-parent-screens.yml` (simulator build on
  `macos-26`, no signing) + `tools/screens/capture_ios_screenshots.py`, driven by the launch arguments `-sfDemo`,
  `-sfTab`, `-sfPage`, `-sfSheet`, `-sfLock`, `-sfScrollBottom`. Check those screens before shipping
  an iOS UI change; the xtool build alone proves only that it compiles.

## 26. Several children, Google restore on the iPhone (v2.18.0, iOS parent 1.5.0, relay 1.14.0)

Full list: docs/changelogs/android/v2.18.0.md, docs/changelogs/backend/v1.14.0.md; protocol: docs/PAIRING_PROTOCOL.md
§3 "Several children" and "Restore with Google" step 4. Owner decisions taken by default (the plan's
five questions): direction A, Google only for restoring, one family PIN, a second parent pairs per
child, at most 8 children.

- **One family per child.** The relay never mixes siblings: `newFamily` on the claim, a fresh key
  for the new child (or the child's own key for a second parent). Older parent apps keep the old
  path while the parent is in one family and get `409 family_required` in two. New parent apps
  refuse a relay without `separateFamilies` (or a claim answered with the sibling's family) once a
  child is on the phone: never weaken this, a shared key would let one child's phone read the
  other's positions.
- **Storage.** The first child keeps the single-child storage on both platforms (no migration ever);
  others are named after the family id; removing the first promotes the next into those names.
  `Household` (Android core, SafeFrameParentKit) is the one place for order, selection, cap and names.
- **Sync and replies.** Every family is pulled in turn; what a message changes, its notification and
  any answer belong to that child's family (Android `HouseholdScope`, iOS `AppModel.update(_:)` /
  `mutate(in:)`), whichever child is on screen. `pin_update` goes to every family.
- **UI.** Android: a chip row, hidden with one child. iOS: the avatar in the navigation bar becomes a
  system `Menu` + `Picker` (§25: no hand-made controls). Both: "Gyerekek" in Beállítások, and a
  warning card for a family paired earlier that holds two children (fix: unpair the second child on
  its phone, add it again).
- **Google, optional and parent-only.** One restore code seals every child's family key
  (`FamilyBackup`, same bytes in Kotlin and Swift, docs/test-vectors/backup.json); the derived key
  is kept in the secure store so a later child is backed up without the code. iOS signs in without
  the Google SDK: an iOS OAuth client, PKCE, `openid` only, `webAuthenticationSession`; the ID token
  goes once to the relay and is never stored. No button unless the build has the client id
  (`GOOGLE_WEB_CLIENT_ID` on Android, `GOOGLE_IOS_CLIENT_ID` on iOS) and the relay lists it in
  `GOOGLE_CLIENT_IDS` (docs/OPERATIONS_AND_DEPLOY_GUIDE.md).

## 27. Still screen: the plate stays put (v2.18.3, relay 1.14.1)

Full list: docs/changelogs/android/v2.18.3.md, docs/changelogs/backend/v1.14.1.md. Thresholds, size/skin/shape
rules, `TemporalConfirm`, tiling, letterbox and threads unchanged.

- **Why.** The MediaProjection capture includes our `TYPE_APPLICATION_OVERLAY` plates. On the next
  analysis the model sees black under its own plate (measured: 0 of 67 boxes found again, also
  with a 15 % smaller plate), so until 2.18.2 the plate expired after debounce + expiry (~2 s),
  the content flashed, the model found it again: ~28 flashes a minute on a still screen.
- **Plate memory** (`PlateMemory`, `SafetyCascadeEngine.memory`, inference lane only): after a
  successful analysis, a remembered box the model did not see is kept while it is black inside
  (6×6 samples, luma ≤ 8), no scene cut (`ChangeDetector.lastChangedShare` ≥ 0.60 clears all),
  confirmed less than `holdMaxMs` ago, and its **ring** is unchanged: 24 luma samples just outside
  the plate that holds the box's centre (`plateFor`, `ringSignature`, gap 0.012 of the frame),
  taken on the first held analysis, compared with a mean difference ≤ `ringTolerance`. Black or
  off-frame samples are skipped; fewer than 6 comparable → the ring decides nothing (fail closed).
  A box the model sees again is refreshed and gets a new ring later. `onAppChanged` and a blank
  frame clear it; a failed inference leaves it (fail closed).
- **Own plates are not change.** `SafetyOverlayManager.plateRegions` (normalized l,t,r,b; a new
  array only when a plate came, went or moved) → `ScreenFrameProcessor` → `setPlateRegions` →
  `ChangeDetector.setExemptRegions`: those low-res pixels (+1 px slack) are left out; a partly
  covered block is averaged over its open pixels. Without plates the score is bit-for-bit the
  2.18.2 one. A plate going away is a change (its pixels are no longer exempt).
- **Second look next frame.** `PreciseSpatialDetector.pendingConfirmation` (set on
  `SKIP_UNCONFIRMED`, live path only) bypasses the cached short cut for one frame.
- **Tuning.** `DetectionTuning.holdMaxMs` (0…120000, default 30000, 0 = all of the above off except
  the second look) and `ringTolerance` (2…32, default 8); relay 1.14.1 accepts both in
  `config.json`. The trade-off: content that changes only under the plate stays covered up to
  `holdMaxMs` (over-blocking, the safe side).
- **Not phone-measured** at release. Measure on a phone with a harmless picture the model masks
  falsely (debug label): flashes/min via `adb shell screenrecord`, stale plate after a swap, model
  runs/min, p90, battery temperature (plan in the project files).
- Tests: `StillScreenHoldTest`, `PlateMemoryTest`; relay `releases.test.ts`.

## 28. Day summary, state-change motion, offline rows (v2.19.0, iOS parent 1.6.0)

Full list: docs/changelogs/android/v2.19.0.md. UI only: no wire, relay or detection change.

- **Mai összefoglaló.** `core/family-rules/DailySummaryCalculator.kt` = SafeFrameParentKit `SafeFrameParentKit/code/Model/DailySummaryCalculator.swift`
  (same cases in `DaySummaryTest` / `DaySummaryTests`; change both together). Unknown stays null
  (cover count from an older child, no limit), never 0; `quiet` is said, not hidden. Android:
  `DaySummaryCard` (in `app/screens/parent/DailySummaryCard.kt`, which keeps `signalsSinceMidnight` /
  `coversToday`) and `DaySummaryScreen`; iOS: `Screens/DaySummaryScreen.swift`, `Route.daySummary`.
- **Motion.** Android `app/screens/components/ScreenAnimationsAndMotion.kt` adds `subPageTransform` (the "Ma" sub-pages are one
  `AnimatedContent` over `TodaySub` in `TodayScreen`), `statusSwapTransform` (protection status,
  time request card), `cardEnter` / `cardExit`; all take `rememberReduceMotion()` and fall back to
  a 150 ms fade. iOS "Ma" gates its card transitions with Reduce Motion / Low Power Mode.
- **Offline.** Android `app/screens/parent/RelayConnectionStatusUi.kt` (`rememberOnline`, default-network callback, errs
  towards online; `OfflineNotice`); iOS `OfflineNotice` on `model.offline`.
- **iOS.** `sfPageBackground` uses the hard top scroll edge; ChildPhoneScreen status words do not wrap.
- **CI.** `android-check.yml` compiles and unit-tests `claude/**` branches without a local SDK.

## 29. Unprotected use, calmer choices, signal guide (v3.0.0, iOS parent 1.7.0)

Full list: docs/changelogs/android/v3.0.0.md. No wire, relay or detection change.

- **Unprotected use.** `core/family-rules/UnprotectedScreenTimeWatcher.kt` (`UnprotectedUseWatch`, `UnprotectedUseTest`)
  fed by `UsageGuardService.countCoverage`: 2 min of screen-on use without the wanted protection
  -> one SCREEN_PROTECTION_OFF (MEDIUM) per episode, unless `MediaProjectionService` already
  recorded one for the same stop. This is the answer to Android 15 QPR1+ stopping the capture on
  lock; do not "fix" it by restarting the projection (impossible without consent).
- **Keyboard.** 3.0.0 added "Átírom" / "Mégis elküldöm"; in 3.6.3 (§36) this was simplified at the
  owner's request to a single right-aligned "OK" button (`R.string.nudge_ok`: closes and acknowledges
  risk nudges without auto-sending, closes swearing warnings). The Enter gate still checks
  `isAcknowledged()`, not the nudge's visibility, and self-harm still adds ACTION_DIAL to 116111.
- **Covers.** `MaskPlateView` second row "Bezárom" / "Szólok valakinek" only where it fits;
  `FullScreenBlockView` second button and the Kék Vonal line.
- **Signal guide.** Android `app/screens/parent/ParentSignalAdviceGuide.kt` + `strings_signal_guide.xml`; iOS
  `SafeFrameParentKit/code/Model/ParentSignalAdviceGuide.swift` (same Hungarian text) + `SignalGuideSheet`. From the
  category only: never add a sentence that implies the parent sees the content.

## 30. Fairer skin filter, "2 of the last 3" (v3.1.0, relay 1.16.0)

Full list: docs/changelogs/android/v3.1.0.md. Class thresholds, size/shape rules, model, letterbox, tiles,
threads, plate memory unchanged. Both changes only add masks; `{"skinRule": 1, "confirmWindow": 1}`
in the remote config restores the 3.0.0 decisions exactly (relay 1.16.0 accepts both keys).

- **Fair skin share** (`SkinTone.ratioFair`, `ratioFor`, `isDarkSkin`; `DetectionTuning.skinRule`,
  default `RULE_FAIR` = 2): only clearly non-skin colour counts against a box; skin, dark skin, gray
  and undecided samples count for it; mostly gray still gives -1. The 3.0.0 share missed Monk
  Skin Tone 1-2 and 9-10 (synthetic swatches: 29 % of correct boxes dropped → 2.7 %), and dropped
  boxes are missed masks. `tools/eval/skin_fairness.py` mirrors both rules; `false_positive_eval.py`
  uses the fair share by default (`--skin-rule 2.5` for the old one, `--transform` for gray,
  sepia, warm, cool, invert, rot90, dim).
- **2 of the last 3** (`TemporalConfirm` window, `DetectionTuning.confirmWindow`, default 2): a
  weak detection is confirmed by either of the two previous analysed frames (each ≤ 4.5 s), so a
  borderline hit-miss-hit image is masked; consecutive hits are as fast as before. Three fixed
  array sets rotate in `end()`. `tools/eval/temporal_confirm_sim.py` measures false plates on scrolled
  harmless screens (60 → 61 of 1 200) and the latency Monte Carlo.
- Not done, with reasons in docs/changelogs/android/v3.1.0.md: covered classes kept, no extra tiling, no INT8, no
  XNNPACK default, rotation/inversion recall not measurable without explicit images (never
  collected, downloaded or generated). No phone measurement yet.

## 31. 70 % skin, no box under 60 % (v3.2.0, owner's request)

Full list: docs/changelogs/android/v3.2.0.md. Class threshold table, size/shape rules, model, letterbox, tiles,
threads, plate memory, "2 of the last 3" unchanged; no wire or relay change.

- **60 % floor** (`MaskRules.MIN_MASK_SCORE`, `floorThreshold`): `decide` and
  `PreciseSpatialDetector.finish()` raise every class threshold to 0.60 before the size rule, the
  temporal check and the ledger. Not remote-tunable. Bare genitalia/anus ≥ 0.80 unchanged.
- **Skin-coloured share** (`SkinTone.ratioSkin`, `isLightSkin`, 3.4.0 #9 `isChromaticSkin` /
  `isDenoisedSkin`; default `skinRule` 3 = `RULE_SKIN`; `MIN_SKIN` = `MIN_SKIN_TORSO` = 0.70,
  `MAX_MIN_SKIN` 0.70): only skin samples count for the box, so clothing of any non-skin colour,
  gray and undecided samples count against it; mostly gray = -1 = mask kept. Since 3.4.0 (#9),
  `ratioSkin` counts chromatic skin immediately (`isChromaticSkin`) and averages low-chroma samples
  (< 48) in three luma buckets (stack primitives only, zero allocation) so σ = 7 sensor noise no
  longer drops Monk Skin Tone 1–2 and 9–10 (`isDenoisedSkin`); clothing with skin at the neck still
  drops. Skin-coloured fabric is skin by colour. `skinRule` 2 / 1 and a lower `minSkin` from the
  relay restore 3.1.0 / 3.0.0.
- **No covered classes** (`MaskRules.MASKED_CLASSES` = 2, 3, 4, 5, 6, 13, 14; owner's decision):
  covered genitalia/anus/breast/buttocks (0, 15, 16, 17) are not candidates, so clothing is never
  masked. Underwear and swimwear are not masked either. No switch.

## 32. Real-display plates, tile reuse, no silent stop (v3.3.0, owner's request)

Full list: docs/changelogs/android/v3.3.0.md. Owner decisions (thresholds, 0.60 floor, size rule, 70 % skin,
masked classes, model, 320 input, 2 threads, no thermal guard) unchanged; no wire or relay change.

- **`CaptureMapping`**: boxes go from the capture frame to the real display before the plates are
  laid out; in landscape only the screen's band of the portrait capture is tiled.
- **Tile reuse** (`TileReuse`, `ChangeDetector.markAnalysed` / `changedSince`, per-lane keyframes):
  a still tile keeps its lane's candidates for at most 4 s; never both lanes, a one-tile frame, a
  pending weak box. `[PerfMetrics]` ends with `Csempe-újra: N%`.
- **ONNX session**: batch/height/width pinned with `setSymbolicDimensionValue` (same file).
- **Bounded single tile** (`LaneWorkers.runOne`): no tile runs inline any more; a stuck run fails
  closed after 2 s instead of stopping the analysis.
- **Fail-closed cover** (`PolicyEngine.FAIL_CLOSED_BLOCK_MS` = 8 s): no analysed frame for that long
  covers the whole screen until one is analysed; `PolicyDecision.failClosed` keeps it out of the
  covered count and the parent's signals.
- **No silent process death**: `ScreenFrameProcessor` (capture thread and frame lane), the model
  loader thread and the overlay's main-thread update catch `Throwable`; a thrown frame is a failed
  analysis (`failFrame`). A sticky restart of `UsageGuardService` (null intent = the process was
  killed) shows the capture reminder at once.

## 33. Grid scheduler with hot-zone tracking, shipped OFF (v3.5.0, relay 1.18.0)

Full list: docs/changelogs/android/v3.5.0.md. Owner's decision (2026-12-08): default `scheduler: 0`, the 3.4.0
tile path; `"scheduler": 1` in the relay's config.json (relay 1.18.0+) turns the grid on for canary
phones, `0` or no field turns it off again without an APK. Thresholds, 0.60 floor, 70 % skin,
masked classes, model, 320 input, 2 threads, frame rates and the fail-closed cover are unchanged.

- **Regions** (`GridRegions`, core; `GridGeometry`, app): 8 cells (2 columns x 4 rows) and 3 big
  tiles (full-width bands of rows 1-2, 2-3, 3-4), each scaled to 320x320 and run on lane 0 through
  `LaneWorkers.runOne` (2 s bounded join, fail closed). A landscape band turns the grid.
- **`GridScheduler`** (core, pure, injected clock, no allocation): search = c1r1..c2r4, big 1-2,
  2-3, 3-4 (11 slots). A cell result >= `HOT_SCORE` (0.60) starts tracking: hot cells take every
  2nd slot, the background rounds give each neighbour of a hot cell a run every 2 rounds and every
  other region every 4; 10 misses in a row cool a cell down. A big-tile hit in search starts
  big-tile mode: the big tiles in turn, every 4th slot a cell (`BIG_CELL_EVERY_SLOTS`). 60 s
  without a hit anywhere returns to search at c1r1. `revisitSlots` gives each region's revisit bound.
- **Score that counts** (`RegionHotScore`): the best candidate `MaskRules.decide` would mask
  (before the temporal check), never the raw model score.
- **State per region**: `RegionBoard` keeps each region's boxes until it is analysed again (a new
  look replaces boxes lying fully inside it); `RegionTemporal` keeps "2 of the last 3" per region
  with a window of the revisit bound x slot interval (slot capped at 2 s, never under 4.5 s).
- **`GridSweep`**: a strong change marks all 11 regions due; the cascade skips its still-screen
  cache (`sweepPending`) until each was analysed; a flat frame clears it.
- **Switching** (`DetectionTuning.scheduler`, clamped to 0/1; `usesGrid()`): a path switch, an
  app change or a stop resets the grid state.
- `[PerfMetrics]` ends with `Rács: keres|követ|nagy, forró N, kör Nms` (`Rács: ki` on tiles).
- Simulated (Python port of the scheduler, no phone): worst unmasked window 2.2 s search, 5.6 s
  tracking, 6.4 s big-tile mode at 5 FPS (3.4.0: 0.2 s); model runs −50 % when scrolling.
  Known open (3.5.0): the confirm window uses the last slot interval, so it is too short when the
  frame rate drops (weak boxes only). **Fixed** (3.5.4–3.5.9 slot floor + 3.6.1, below).
- **Confirm-window floor (3.6.1, today's 11-square scheduler).** `RegionTemporal.expect` is called
  with `max(revisitSlots, GridScheduler.MAX_HOT_REVISIT_SLOTS)` (= 11: a hot square that stays
  eligible runs again within 11 slots whatever the other squares do; a square holding a weak box is
  always hot) and the slot floored at `RegionTemporal.slowSlotMs(scanFloorMs)` = max(250 ms still
  pace, the parent's `ScanFrequency.minIntervalMs`), capped at 2 s, never under 4.5 s. The run before
  last keeps twice that window (two slow revisits). At REALTIME the window stays 4.5 s (no change);
  at BALANCED/SAVER/LOW it grows to 6/12/24 s. Strong boxes and bare genitalia/anus >= 0.80 never
  wait; no threshold changed; the `scheduler: 0` tile path is untouched. Tests:
  `GridRegionStateTest` (3.6.1 block).

## 34. Native crash breaker (v3.6.1 draft)

Full list: docs/changelogs/android/v3.6.1.md. No wire, relay, threshold or model change.

- **Why.** `catch_unwind` in `rust-core/src/jni_bridge.rs` catches panics, not a SIGSEGV or an
  abort on an unsafe path; such a crash kills the process and the protection can restart into the
  same crash.
- **`NativeCrashBreaker`** (core `native-bridge/`, pure, injected clock + `NativeCrashStore`):
  evaluated once per process in `ChildSafetyApplication.onCreate` before anything can call native
  code (`NativeCrashGuard`, app `ai/performance/`; marker = one line in
  `noBackupFilesDir/native_crash_marker.txt`). Unclean start rule: on Android 11+ the platform's
  `ApplicationExitInfo` for the previous main process decides (only `REASON_CRASH_NATIVE` counts,
  any other end resets the chain; a record older than the previous run is ignored); without a
  record (Android 10) a run counts only if it was neither stopped cleanly nor alive 60 s.
  2 in a row → `SafeFrameNative.disableByCrashBreaker()` (every caller takes its Kotlin path) for
  24 h or until the versionCode changes; a clock set back ends the cool-down; nothing is counted
  while off; a corrupt marker reads as none.
- **Runs.** Process start opens a run; `ScreenFrameProcessor` construction reopens one (60 s
  rule); `ScreenFrameProcessor.release` and `MediaProjectionService.stopCapture` close it cleanly.
  A few small writes per run, none per frame; no in-progress flag on the hot path.
- **Diagnostic.** One `[METRIC] [PerfMetrics] Natív motor: ki (...)` line per process while off
  (numbers only). No heartbeat field fits, so nothing reaches the parent; no remote switch exists
  for the native engine and none was added.
- Tests: core `NativeCrashBreakerTest`.

## 35. Plates that follow scrolls and videos, swear-word warning (v3.6.2)

Full list: docs/changelogs/android/v3.6.2.md. No threshold, mask rule, skin rule or model change;
no wire change. Relay 1.19.0 only adds the optional `motion` switch.

- **Scroll = translation, not a scene cut.** `ScrollMotion` (app `ai/detector/EstimateScrollMotion.kt`)
  fills a 256-row luma profile from 16 columns of the capture (`Bitmap.getPixels`, one buffer that
  grows once; black samples, e.g. our plates, left out) on changed frames and asks the existing
  `ScrollEstimator` for a clear, unique shift (now refined to a fraction of a row). A measured
  shift: `PreciseSpatialDetector.onTranslation` moves every kept board box (`RegionBoard.shift`;
  a square not analysed for `PlateMemory.MOTION_HOLD_MS` 1.5 s loses its boxes, boxes off the
  frame go) and makes every square due; `PlateMemory.shift` moves the held boxes (held at most
  1.5 s after the model last saw them, still only while black). Anything else is handled as in 3.6.1.
- **Incoming edge.** While a scroll is latched in portrait, the big square where new content comes
  in (bottom when the content moves up) runs on lane 0 in every slot; lane 1 alternates through every
  other eligible big OR small square, so precise small regions never drop out during motion.
- **Grow ahead.** `CascadeEvaluationResult.motionLeadY` = speed x (processing time + 150 ms), at
  most 12 % of the frame; `PolicyEngine` adds it to every plate on the leading side only, after
  the dense check (it never turns plates into a full-screen cover).
- **Busy video.** On a scene cut without a scroll the board keeps its boxes until their square is
  analysed again, at most `CUT_KEEP_MS` (250 ms) after their own analysis (`RegionBoard.dropStale`);
  a cut within `CONTINUOUS_CUT_MS` (400 ms) of the previous one is continuous motion, and the plate
  memory marks its boxes moved (`markMoved`, ≤ 1.5 s, only while black) instead of clearing them.
  A first cut after calm (a page switch) still clears the memory and reaches policy/overlay as
  `sceneCut`; measured scroll and continuous video do not clear and re-add the precise plates.
- **Kill switch.** `DetectionTuning.motion` (`"motion": 0`) disables measured translation, grow-ahead
  and video hold; plate geometry remains precise in every mode.
- **Keyboard.** `HungarianProfanity` (core `text-safety/`): per-word stem + allowed-prefix +
  allowed-ending rules over accent-folded text (accent kept where it decides: "szár", "Pócs"),
  stretched letters, spaced / dotted / split words, digits and symbols, `*`/`#` for letters, q/w
  spellings, compounds and inflections. Runs on the keyboard's classification thread only when
  no risk nudge is due; shows `nudge_profanity` with a single "OK" (closes it until the text is
  clean again). No parent signal, no Enter gate, nothing stored. Owner's decision: the lexicon's
  swear words (`RiskLexicon.swearWords`, mirrored in `text_risk.rs`) count only when aimed at
  someone ("te geci"); alone they only warn, and a bare "baszd meg" is no longer a phrase. Other
  insults, threats, grooming, personal data and self-harm (Kék Vonal) are unchanged and take
  precedence.
- Tests: app `ScrollAndVideoMotionTest` (units + a timeline simulation, numbers labelled
  simulated), core `HungarianProfanityTest`.

## 36. Precise small plates in every motion mode, anti-flicker & placement accuracy

Historical base: v3.6.3 (`versionCode 91`, Wear `1091`, docs/changelogs/android/v3.6.3.md). The
owner's later precise-box request explicitly supersedes that release's large motion shields. No
threshold, mask rule, skin rule, model or wire change is made by this UI/geometry policy update.

- **Keyboard single "OK" & seamless bottom (unchanged).** Risk nudges and swearing warnings share
  one right-aligned `"OK"` (`R.string.nudge_ok`); there is no left `"Átírom"` button. Risk nudges
  acknowledge and close without auto-sending; Kék Vonal (`116-111`) on self-harm and the Enter gate
  remain intact. `applyWindowChrome()` matches the IME navigation bar, divider and `inputArea` to
  `theme.background`, with `isNavigationBarContrastEnforced = false`.
- **Precise geometry in every mode** (`SafetyMaskDecisionEngine.kt`): `PolicyEngine` always uses the
  tight still padding and up to `MaskMerge.MAX_REGIONS` (28) small plates. The old moving-candidate
  merge, `scrollPadX/Y`, `SCROLL_MERGE_GAP_SHARE`, `SCROLL_EXTRA_PADDING_PX` and the 72% scroll dense
  threshold are removed. Measured scroll may still add only the leading-edge `growAhead` (max 12%).
- **No artificial first-frame motion** (`DetectScreenChanges.kt`, `rust-core/src/change_detector.rs`):
  the first frame forces a full analysis but reports zero changed share, strong share, strong rows
  and block mask. It is not a broad scroll or scene cut; a later genuinely broad frame still is.
- **Small regions stay alive during motion** (`ScreenContentDetector.kt`): every eligible big and
  small square remains eligible and `RegionBoard` entries are not cleared merely because
  `scrollMode` is true. `incomingEdgePartner` can pair the incoming edge with a small high-resolution
  square. `MotionModeLatch` (320 ms / 2_500 ms) schedules analysis and follow-ups only; it never
  changes visible plate geometry.
- **Hard cuts are distinct from content motion** (`ScreenAnalysisCoordinator.kt`, `PlateSettle.kt`):
  `hardOverlayCut` reaches policy/overlay only for a genuine first hard cut. Measured scroll and
  continuous video do not clear and re-add precise plates. First hard cuts still clear `RegionBoard`
  immediately (`onSceneCut(keepBriefly = continuousCut)`); blank frames and app changes still clear.
- **Attachment and anti-flicker** (`BlackOverlayWindowManager.kt`, `RememberCoveredPlates.kt`): a
  `TrackedPlate` is published only after a successful `WindowManager.addView()`, so a failed add is
  retried instead of refreshing an invisible window. `PlateMemory.APPEAR_GRACE_MS` (220 ms) bridges
  brand-new unrendered plates; `PlateLookup` + `RING_PLATE_EPS` re-anchors rings on resize/settle;
  `onPlateRemoved()` invalidates rings; shifted boxes ignore moving rings and expire strictly at
  `MOTION_HOLD_MS`. Debounce/expiry durations are not raised to conceal flicker.
- **Physical placement (unchanged).** Display bounds use
  `WindowManager.maximumWindowMetrics.bounds` (API 30+, fallback `Display.getRealSize`), and plates
  use `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` with `Gravity.TOP or Gravity.LEFT`.
- Tests: `PolicyEngineTest.motionModesKeepTheSamePreciseSmallBoxes`,
  `GridRegionStateTest.incomingScrollEdgeKeepsSmallSquaresAsPartners`,
  `DetectionMathTest` first/later-frame checks, `MaskFlickerRegressionTest` hard-cut checks,
  `ScrollAndVideoMotionTest`, `StillScreenHoldTest`, Rust `vectors_and_parity`.

## 37. Video hold around a covered spot (v3.6.4)

Owner's request (2026-12-17): when a video plays around a covered spot, the plate must not flicker;
it should stay longer, but only when it is surely the same video playing and not a scroll.
Full list: docs/changelogs/android/v3.6.4.md. `versionCode 92` (Wear `1092`). No threshold, mask
rule, model, frame-rate or wire change.

- `PlateMemory` (`RememberCoveredPlates.kt`) keeps, per held box, the previous ring reading
  (`prevRing`, the 24 luma samples just outside the plate at `RING_GAP` = 1.2 % of the frame) besides
  the baseline. `checkRing` returns `RING_MOVING` when the ring differs from the baseline **and**
  from the previous reading (or the previous one is older than `VIDEO_GAP_MS`, 1 s): the plate is
  held up to `VIDEO_HOLD_MS` (6 s in production, capped by `holdMaxMs`; 15 s only with the default-OFF local/test steady flag ON, §43) after the model last saw the box, never
  extending `confirmedAt`. Changed against the baseline but not against the previous reading = the
  content was replaced and stopped (carousel swap, page change) -> `RING_CHANGED`, released, one
  analysis later than before. Back at the baseline -> the ordinary still hold.
- Only on frames where `videoOk` (`ScreenAnalysisCoordinator`): motion rules on, no measured scroll
  (`translationDy == 0`), no scene cut, not `lastFrameBroadScroll`, not `motionLatch.continuousBroad`.
  Otherwise a changed ring releases the plate as before, and screen-wide continuous motion still
  marks every box moved (1.5 s), because it may be a scroll the row profile could not measure.
  A measured scroll moves the boxes (`shift`) and resets their motion state.
- Replaces 3.6.3's `markMovedIn` (8x8 block mask, one block of margin, 1.5 s cap) and
  `MotionModeLatch.continuousLocalMask`.
- Tests: `ScrollAndVideoMotionTest` (video held to 6 s, scroll never held, change-then-stop released
  one look later, paused video keeps the still hold).

## 38. Protection pause request ("Szünet") and 5-second multi-stream SOS alert (v3.7.0)

Owner's request (2026-12-18). `versionCode 93` (Wear `1093`). Full list:
docs/changelogs/android/v3.7.0.md.

- **Protection pause request (`RequestKind.PROTECTION_PAUSE`, `pause_request` / `pause_answer`):**
  - "Szünetet kérek" on the child's "Ma" screen calls `FamilyActions.requestProtectionPause()`,
    sending `WireMessage.PAUSE_REQUEST` (`{"id", "requestedAt"}`) instead of a 5-minute time
    request. `TimeRequest.kind` (`MORE_TIME` vs `PROTECTION_PAUSE`) keeps extra screen-time
    requests and protection-pause requests independent on both child and parent phones.
  - Parent cards, approval sheets, notifications, widget, Wear OS, and iOS Parent (`TodayScreen`,
    `LocalNotificationsHelper`, `ParentReducer.answerAll`) explicitly warn
    `"A szünetnél kikapcsolódik a védelem."` with no minute stepper or `+15` action.
  - Approving sends `WireMessage.PAUSE_ANSWER` (`{"requestId", "approved": true}`) and
    `WireMessage.PROTECTION_UPDATE` (`enabled = false`), updates `sent.protection`, never grants
    bonus minutes, and immediately stops capture via `ProtectionController.onParentChanged`.
- **Unmistakable 5-second SOS alert & background parent listener:**
  - `SosBuzzSynth` (`ParentSosAlertPlayer.kt`) generates a seamlessly loopable 16-bit PCM raw
    vibration buzz (160 Hz fundamental + speaker-band harmonics + 20 Hz rattle, peak-normalized).
  - `SosAlertPlayer` holds a short `PARTIAL_WAKE_LOCK`, requests transient alarm audio focus,
    temporarily raises `STREAM_ALARM`, `STREAM_MUSIC`, and `STREAM_NOTIFICATION` to max volume
    (restoring them in `finally`), plays the buzz simultaneously on all three `AudioTrack` usages
    (`USAGE_ALARM`, `USAGE_MEDIA`, `USAGE_NOTIFICATION`), and vibrates continuously at max
    amplitude (`USAGE_ALARM`) for 5 seconds.
  - `SosAlertService` (`mediaPlayback` FGS) runs `SosAlertPlayer` in the foreground whether the
    parent app is open or closed (falling back to direct playback on the calling thread if FGS
    start is refused), and is triggered in `SyncNotifications.show` before the
    `POST_NOTIFICATIONS` check.
  - `ParentSyncService` (`specialUse` FGS, silent `IMPORTANCE_MIN` notification, `START_STICKY`)
    runs on paired parent phones and polls via `SyncRunner.runIfDue` every `max(5 s, families * 3 s)`
    so SOS alerts sound within seconds even when the app is closed and FCM is not configured.
    `SosSender.send` flushes the outbox immediately (`FamilySync.flushOnly()`) before `syncNow()`.
- **3.7.1 (`versionCode 94`, Wear `1094`, docs/changelogs/android/v3.7.1.md) — SOS audio fix:**
  - Fixed the `MODE_STATIC` `AudioTrack` bug where checking `track.state != STATE_INITIALIZED`
    before `write()` (`STATE_NO_STATIC_DATA` on static tracks) rejected all 3 audio tracks on real
    Android hardware so SOS only vibrated with no sound.
  - Bundled an uncompressed 44.1 kHz high-SPL custom emergency alarm WAV (`res/raw/sf_sos_alert.wav`,
    `noCompress += "wav"`, alternating 852–3,160 Hz peak speaker-band chords + 28 Hz tremor,
    RMS > 22,000, click-free 1 s loop).
  - `SosAlertPlayer` plays `R.raw.sf_sos_alert` simultaneously across 3 looping `MediaPlayer`
    instances (`USAGE_ALARM`, `USAGE_MEDIA`, `USAGE_NOTIFICATION`, staggered offsets so streams
    reinforce), with automatic per-stream `MODE_STREAM` `AudioTrack` fallback and last-resort
    system alarm `Ringtone` fallback; unmutes and maximizes each stream independently (so DND
    `SecurityException` on `STREAM_NOTIFICATION` never blocks `STREAM_ALARM` or `STREAM_MUSIC`) and
    restores them on completion; drives continuous 5 s max-amplitude vibration with a looping
    `VibrationEffect.createWaveform` (`USAGE_ALARM`).
  - `SosAlertController.trigger` calls `SosAlertPlayer.startAsync` immediately (with WakeLock)
    and best-effort starts `SosAlertService` (`specialUse` FGS, guarded `startForeground`) to hold
    foreground priority until `ensurePlayingAndAwait` completes.
  - Upgraded `CHANNEL_SOS` to `sos_v3` (deleting legacy `sos`/`sos_v2`) with `R.raw.sf_sos_alert`
    on `USAGE_ALARM`, `setBypassDnd(true)`, and 5 s vibration pattern; `SyncNotifications.show`
    posts `notifySos` first and triggers `SosAlertController` unconditionally afterwards so the
    notification cannot preempt the 5 s vibration.
- **3.7.2 (`versionCode 95`, Wear `1095`, docs/changelogs/android/v3.7.2.md) — SOS stop button, interactive map notification & dedicated child/parent widgets:**
  - **Instant SOS stop:** `SosAlertPlayer.stopNow` wakes `sessionLock.notifyAll()` and interrupts
    the active playback thread immediately; `SosStopReceiver` (`ACTION_STOP_SOS`) behind the
    **"Leállítás"** action button on both the SOS notification and the short-lived `SosAlertService`
    banner stops all 3 audio streams + vibration immediately before the 5 s window completes.
  - **Interactive map/location SOS notification (`SosMapSnapshotRenderer.kt`):** `notifySos` uses
    `BigPictureStyle` (`showBigPictureWhenCollapsed(true)` on API 31+) with an instant stylized map
    preview (0 ms wait) silently upgraded in-place via OpenStreetMap tiles (reusing osmdroid's cache
    first, zero API key) showing the child's pin, accuracy circle, place/motion and coordinates,
    plus **"Leállítás"**, **"Térkép"** (deep-links to `Tab.LOCATION`) and **"Útvonal"** (`geo:` URI).
  - **Dedicated home-screen widgets:**
    - `ChildSosWidget` (`SafeFrame – SOS`): two-tap safety flow (arm 6 s → confirm send via
      `SosSender.send`), child-only.
    - `ChildTimeRequestWidget` (`SafeFrame – Időkérés`): shows time left today, open request status,
      and one-tap `+15 p` / `+30 p` / `+60 p` request buttons, child-only.
    - `ParentAlertsWidget` (`SafeFrame Szülő – Riasztások`): shows open time/pause requests with
      inline `Mehet` / `+15` / `Kikapcsolom` / `Nem` buttons, recent alerts (each row deep-links to
      `SignalsScreen` with that alert's `SignalGuideDialog` open), and one-tap `+15 p` / `+30 p` /
      `Térkép` / `Jelzések` actions, parent-only.
    - `SafeFrameWidget.requestUpdate` refreshes all 4 widgets together; `PendingNavigation` handles
      notification & widget deep-links (`LOCATION`, `SIGNALS` + `openSignalAt`, `TODAY`).
- Tests: `TimeRequestTest`, `FamilyActionsMessagesTest`, `SosAlertTest` (including byte-verified
  `sf_sos_alert.wav` and `SosMapTiles` Web Mercator math), `WatchContractTest`, `DaySummaryTest`,
  and iOS `ParentReducerTests.swift`.

## 39. Widgets only where they belong, instant widget updates (v3.7.3)

Owner's requests (2026-12-18). `versionCode 96` (Wear `1096`). Full list:
docs/changelogs/android/v3.7.3.md.

- `ParentAlertsWidgetReceiver` is `android:enabled="false"` in the manifest; `LauncherIcon.syncWidgets`
  (from `LauncherIcon.apply`, `ChildSafetyApplication.onCreate`, `BootReceiver`,
  `SafeFrameWidget.updateAllNow`) enables it only when `onboarded && role == PARENT`, and disables
  `ChildSosWidget` / `ChildTimeRequestWidget` on a parent phone. A widget picker never offers the
  other role's widgets.
- `SafeFrameWidget.updateAllNow` (no debounce) runs after every sync round that changed state,
  every remaining-minute change in `UsageGuardService` and every widget action. The child syncs
  every 15 s with the screen on, 4 s while a time / pause request is open.
- The SOS widget shows "SOS elküldve" for 3 s, then resets (`goAsync()` + `AlarmManager` /
  `ChildSosResetReceiver` backup for the 3 s sent and 6 s armed windows).

## 40. Premium look, built-in relay, new signing keys (v3.7.4, iOS parent 1.7.1)

Owner's requests (2026-12-18): "keep the forest style, make it premium, with good animations", the
same on Android, **appearance only**; bake the relay address into the iPhone app; generate new
signing keys and use them from now on. `versionCode 97` (Wear `1097`), iOS 1.7.1 build 16. Full
lists: docs/changelogs/android/v3.7.4.md, docs/changelogs/ios-parent/v1.7.1.md. No model,
threshold, mask rule, wire body, relay, string or navigation change.

- **Android surfaces** (`app/screens/theme/CardAndPageSurfaces.kt`): `Modifier.surface` = 10 dp
  black shadow, vertical gradient fill (`#223027` → card bottom), a sage radial glow from the top
  left (`drawWithCache`), a gradient rim (bright on top, fading down). `Modifier.paper` = warm
  14 dp shadow, white radial light at the top right, white → clear rim.
- **Android components** (`app/screens/components/`): `TimeRing` arc is a `Brush.sweepGradient`
  sand → arc colour, remembered per target (no brush per frame), over a wider faint glow arc, drawn
  inside `rotate(-90f)`. `QuickTile` glyph is terracotta on a 16 % terracotta disc and hops once
  per tap (an `Animatable` read in `graphicsLayer`, skipped under reduced motion). `StatTile` is a
  gradient well with a rim. `entrance()` also scales 0.975 → 1 from the top edge.
  `Modifier.sheenOnce(delayMs, strength, tint)` draws one band of light across a card once;
  `SurfaceCard(sheen = true)` uses it on the parent "Ma" hero card and the child's sand day card.
- **iOS** (`SafeFrame-iOS-Parent/App/Design/`): `SfCardFill` (gradient, sage glow, rim, shadow)
  behind `sfCard` and `SfTile`; brighter `sfPaper`; `sfSheenOnce` (day card, protection card,
  wordmark); `sfReveal` adds rise 22 pt, 0.975 scale and a 6 pt blur → sharp, staggered 75 ms;
  `TimeRing` 138 pt with an `AngularGradient` arc and a lamp; quick-action glyphs bounce
  (`symbolEffect(.bounce)`); "Mai összefoglaló" and "Jelzések" open with
  `navigationTransition(.zoom)` from their cards (`sfZoomSource` / `sfZoomDestination`,
  `MainTabNavigationScreen.swift`). The day card is first on Ma; the demo banner is a compact
  dashed strip.
- **Built-in relay (iOS):** `https://safeframe-api.csg.technology` in `project.yml`
  (`SAFEFRAME_API_BASE_URL`, CI may override), the `xtool/build.sh` default and
  `RelayService.builtInURL` (used when the Info.plist value is empty). The welcome screen no longer
  asks for an address; a `relay_url` typed in earlier still wins.
- **New signing keys:** `~/.safeframe/keys/` on the build Mac (`safeframe-release.jks` alias
  `safeframe`, `safeframe-release-2.jks` alias `safeframe2`, `safeframe-lineage.bin`), passwords in
  `SafeFrame-Android/local.properties`. Certificate SHA-256 of the signing key `safeframe2`:
  `2B:B0:94:58:71:94:0A:C2:6F:FA:1C:3F:EF:F9:1E:5F:F6:4C:49:88:E3:43:4B:29:A4:5A:50:B6:1E:82:92:A4`.
  `SelfUpdateDownloader.signedLikeMe` compares the update with the installed app's key, so phones
  with an earlier SafeFrame never take 3.7.4 as an update: they uninstall, install and pair again.
  Never publish an APK signed with the earlier set again. GitHub repository secrets mirror the set
  (`SAFEFRAME_KEYSTORE_BASE64`, `SAFEFRAME_NEXT_KEYSTORE_BASE64`, `SAFEFRAME_LINEAGE_BASE64` +
  passwords and aliases under the `local.properties` names); no workflow uses them yet, and they
  cannot be read back, so they are not a backup (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Signing keys").
- **iPhone builds on the Mac:** `xcodegen generate`, then `xcodebuild … -destination
  'id=<UDID>' -allowProvisioningUpdates DEVELOPMENT_TEAM=FSWN7FX62N CODE_SIGN_STYLE=Automatic` and
  `xcrun devicectl device install app --device <UDID> <app>` (free team: 3 apps, 7 days). The
  release IPA is archived unsigned (`CODE_SIGNING_ALLOWED=NO`), ad-hoc `codesign -s -`, zipped as
  `SafeFrame-Szulo-v<version>.ipa`; Sideloadly / AltStore sign it on install.
- Verified: `:app:testDebugUnitTest` 370 / 0, `swift test` 77 / 0, iPhone 18 Pro simulator (demo,
  approve a time request, zoom into the summary), API 34 emulator (welcome and role screens).
  Not checked: the Android parent "Ma" and child home on a real paired phone, Reduce Motion and the
  accessibility text sizes on iOS.

## 41. Reactive Glance widgets, 2-tap + cooldown child SOS, persistent waiting & inline parent hub (v3.7.5)

Owner's requests (2026-12-18). `versionCode 98` (Wear `1098`). Full list:
docs/changelogs/android/v3.7.5.md. No AI model, threshold, mask rule, or wire-protocol change.

- **Glance 1.1.0 reactive rendering (`WidgetStateAndFeed.kt`):** in Glance 1.1.0, `updateAll()`
  reuses an active `AppWidgetSession` (~45 s lifetime) without re-running `provideGlance()`. All
  four widgets now collect `FamilyStore.revision`, `FamilySync.paired`, and `WidgetRefreshBus.tick`
  inside `provideContent` and serialize redraws via `SafeFrameWidget`'s `Mutex`, eliminating stale
  session reverts. `FamilyStore.commitNow()` persists background widget actions synchronously, and
  `FamilyActions.requestMoreTime`/`requestProtectionPause` detect new requests by id (not list size).
- **Child SOS widget (`ChildSosWidget.kt`, `SosWidgetStateMachine`):**
  - Tap 1 (`IDLE` → `PRE_ARMED`, 5 s): visually identical to `IDLE` (`shouldRedraw = false`).
  - Tap 2 (`PRE_ARMED` → `CONFIRMING`, 8 s): turns red asking `"Biztos?"` with `"Igen, SOS"` /
    `"Küldés"` and `"Mégse"`.
  - Tap 3 (confirm): sends SOS once and enters a 5 s `COOLDOWN` (60 s until 3.7.7; `"SOS elküldve"`, `"Újra küldhető:
    X mp"`), ignoring all taps until expiry (backed by periodic ticks + `AlarmManager` /
    `ChildSosResetReceiver`).
- **Child time-request widget (`ChildTimeRequestWidget.kt`):** commits & redraws immediately before
  flushing and stays in `"Kérés elküldve · Várakozás a szülő válaszára"` until the parent answers.
- **Parent hub widget (`ParentAlertsWidget.kt`, `SafeFrameWidget.kt`, `ParentWidgetFeedBuilder`):**
  scrollable `LazyColumn` showing ALL open time & pause requests, protection off/stopped notices,
  active SOS alarm stop banner (`SosAlertPlayer.isPlaying`), and recent alerts across ALL children,
  with every action handled inline without launching `MainActivity` (`ParentAnswerRequestCallback`,
  `ParentGrantTimeCallback`, `ParentQuickActionCallback`, `ParentEnableProtectionCallback`,
  `ParentAckSignalCallback`, `ParentAckAllSignalsCallback`, `ParentStopSosCallback`).

## 42. Widgets, answer notes, check-ins, quiet-hours summary, watch tile (v3.7.6, iOS parent 1.7.2)

Owner's request (2026-12-18). `versionCode 99` (Wear `1099`), iOS 1.7.2 build 17. Full lists:
docs/changelogs/android/v3.7.6.md, docs/changelogs/ios-parent/v1.7.2.md. No AI model, threshold or
mask rule change; the wire protocol gained optional parts (docs/PAIRING_PROTOCOL.md §9), the relay is
unchanged.

- **Rules in core (`core/family-rules/`):** `ChildWidgetRules.kt` (streak, `BedtimeCountdown`,
  `TimeLeftTone`, `WarnSteps`), `QuietNightAndEveningDigest.kt` (`QuietHold`, `EveningDigest`),
  `CheckInsAndAnswerNotes.kt` (`AnswerNote`, `CheckIns`). Swift mirror of the last one:
  `SafeFrameParentKit/code/Model/CheckInsAndAnswerNotes.swift`.
- **New Android widgets (`app/widgets/`):** `ChildStreakWidget`, `ChildBedtimeWidget`,
  `ChildCheckInWidget`, `ParentLocationWidget`, `ParentWeekWidget`, with `ParentWidgetConfigActivity`
  choosing the child per widget. Role gating in `LauncherIcon.syncWidgets`, redraw in
  `SafeFrameWidget.updateAllNow`.
- **Check-ins:** child `FamilyActions.checkIn` → `checkin` → parent `Effect.NewCheckIn` →
  `notifyCheckIn` (held by `ParentDigestDelivery` in quiet hours). Shown in `ParentWidgetFeedBuilder`
  and on "Ma" for 12 hours. The child's widget shows its buttons only when a parent announced
  `checkin` (`Caps.parentTakesCheckIns`).
- **Quiet hours:** `QuietHold` queues signals under HIGH and check-ins; a WorkManager job posts one
  silent summary when quiet hours end. The evening digest runs at 20:00.
- **Location widget map (4×2):** OpenStreetMap tiles on the parent's phone, after a move of at least
  80 m, at most once per 10 minutes per child, at most 6 tiles per picture, cache shared with the SOS map.
- **Watch:** `WatchGlance.of` (core/watch-contract) turns a `WatchSnapshot` into what the tile,
  complication and watch app show; a snapshot from an earlier day or `usedKnown = false` has no
  number. Protection and rest time are optional fields; an older phone sends none.
- **iOS:** `Widgets/Extension` (WidgetKit, ActivityKit, App Intents), `Widgets/Shared`, snapshot built
  by `WidgetSnapshotBuilder` in the kit and written by `App/Services/WidgetBridge.swift` to the App
  Group. No App Group: everything but the widgets works.

## 43. Steady/friendly plate experiment (v4.0.1 WIP, default OFF in v4.0.2)

The 4.0.1 / `versionCode 108` work is preserved as history in docs/changelogs/android/v4.0.1.md.
In the integrated 4.0.2 / `versionCode 109` tree, `SteadyPlateTuning.steadyEnabled` and
`friendlyArtEnabled` are **local/test-only and default false**; neither is parsed from relay config.
Production therefore keeps the legacy 8d0900d behavior: ordinary confirmed-plate expiry, strict
1.5 s `MOTION_HOLD_MS` for shifted boxes, 6 s `videoOk`-gated video hold, scene-cut clearing,
re-detection replacement and solid-black plates.

- **ON only by explicit test injection:** the no-timer/live-plate path, longer scroll/video holds,
  34 % ring threshold and baseline absorption, scene-cut survival, relapse doubling and grow-only
  `steadyBox` may be exercised in tests. Production enablement needs a new owner decision and device
  evidence; the review found wrong-position and blind-spot risks in these paths.
- **`DebounceFilter` entries are plain classes**, not `data class`: this identity-equality bug fix is
  unconditional in both flag states.
- **`PlateArt` is also default OFF.** When explicitly enabled it is static night-blue artwork with a
  sleeping moon/star details; at least 55 % of samples must remain at luma <= `PLATE_LUMA` (16), in
  Kotlin and Rust, with no skin-like colours. Run `PlateArtRenderTest` and a device canary before any
  production enablement.
- **Tests:** `SteadyPlateFlagTest` proves the default and legacy OFF branches; `SteadyPlateTest` and
  `PlateArtRenderTest` inject ON explicitly. The pre-existing no-analysed-frame fail-closed watchdog
  gap remains open and is not claimed as fixed. See docs/changelogs/android/v4.0.2.md.

## 44. Big motion shields back, no blinking, quieter background (v4.0.3)

Supersedes the geometry part of §36 and one point of §43. Moving content is merged into at most
`SCROLL_MAX_REGIONS` (6) large shields and a scroll analyses only the 3 big squares until
`SCROLL_REFINE_MS`; still content keeps the precise plates. A confirmed (`live`) plate has no expiry
timer in production either. Details, crash causes and what was not verified:
docs/changelogs/android/v4.0.3.md; rules: AGENTS.md 37.

## 45. Parent onboarding and free-text SOS chat (Android 4.0.6 / 113, iOS parent 4.0.5 / 23)

Owner requests, 2026-12-21; supersedes the Google-optional part of §26 and the free-text-default-OFF
part of the SOS 2.0 sections. **No detector, model, threshold, skin/mask, grid/scheduler or plate
change.** New parent flow: child setup/PIN/QR → mandatory parent Google → QR/PIN → the parent's OWN
name → one-shot animated personalized welcome → existing Limits daily/downtime/school review → app.
The child has no Google or initial name step. Existing real parents are gated too but never pair
again; explicit demo mode may bypass. This is app-level UX policy, not relay enforcement, and
background SOS/sync is not silently stopped. Missing Google client IDs block honestly; real OAuth
still needs IDs and device verification. `ParentProfile` stores the local parent name/completion and
uses the existing SOS `alias`; Android adds its preference file to `LocalDataWipe`, iOS migrates
`sos_parent_alias`. Sign-in and optional backup are separate.

Free text works on both sides (E2E, max 280, quick replies retained). New builds announce
`sos2_free_text`; the child reads its own `Caps.ALL` and must own the incident. Parents authorize only
the incident creator's authenticated device from the local per-child `sosFreeTextChildIds` set plus a
positive, non-future `sosFreeTextHeartbeatAt` high-water timestamp. Raw nonpositive timestamps never
become `now`; future-dated reports never grant or advance high-water and future proofs are denied at
the gate. Stale reports cannot resurrect a grant, equal timestamps revoke fail-closed, and absent/capless
newer heartbeats remove that sender. ParentCaps, family-wide childCaps and another child's cap never authorize
free text. Android parent also gained a composer. No wire body changed; the derived set and timestamps
are persisted and mirrored in SafeFrameParentKit. `docs/test-vectors/sos2.json` and
`remote-control.json` were updated. Rules: AGENTS.md 39; details:
docs/changelogs/android/v4.0.6.md and docs/changelogs/ios-parent/v4.0.5.md.

## 46. Dispatcher cases (Android 4.3.0 / 118, relay 1.23.0)

Replaces the QR invite. A parent's switch per child lives on the relay; on an SOS the child's phone queues,
in this order, the legacy `location` + `signal`, `sos_incident` (now with the case key for the parents) and the
opening of the dispatcher's case. `OutboxItem.case` routes case envelopes to their own endpoints: a case that
is refused is dropped and reported (`dispatcherCaseRefused`), never a dead letter, and its messages wait for
its opening. `SyncEngine.pull` opens envelopes with the family key or, failing that, the keys in
`FamilyState.dispatcherCases`, and lets only `case_*` types through the latter. `pendingOutboxCount` ignores case
envelopes, so "a szüleid megkapták" does not wait for the dispatcher. `LocationReporter.requestForSos` asks for a
fresh position at sending and once a minute from the guard. Rules: AGENTS.md 44; protocol:
docs/PAIRING_PROTOCOL.md §12.

## 47. Harmless surroundings in the keyboard's text classifier (Android 4.3.1 / 119)

`rust-core/src/benign_context.rs` = `core/text-safety/BenignContext.kt`: `LOOKALIKES` lists words that only
start like a stem ("vagyok" for "vág"), `GUARDS` the surroundings in which a rule does not count, with veto
words that keep it ("leszúrlak, mint a filmben"). A guard may only lower a score. Shared cases are in
`docs/test-vectors/text-risk.json`; `TextRiskVectorsTest` checks that Kotlin and Rust agree on each. Measuring:
docs/TEXT_RISK_EVAL.md. Rules: AGENTS.md 30 and 45; details: docs/changelogs/android/v4.3.1.md.

## 48. Indirect wording and half sentences (Android 4.3.2 / 120)

`rust-core/src/indirect_wording.rs` = `core/text-safety/IndirectWording.kt`: one table of ideas, the same word
for word in both files (`TextRiskVectorsTest.indirectWordingIsTheSameTableInRust`). An idea is two to four groups
of cues that must stand close together, with harmless words that cancel it ("Senkinek nem hiányoznék, ha
eltűnnék"). It lifts a category to its weight and never adds to other rules, so it cannot turn a MEDIUM into a
HIGH by counting twice. The syntax is described at the top of the Rust file.

The keyboard classifies 150 ms after a keystroke, so it also judges half sentences. Until 4.3.1 that sent the
parent a signal for "kinyírlak" before "Fortnite-ban" was typed: of 5000 harmless benchmark sentences 27 warn when
finished, but 263 did at some word on the way. `SignalHold` (app/keyboard/typing-rules) now keeps the parent
signal back until typing pauses for 3 s (15 s at most). It is dropped only when the risky words are still in the
text and the whole text is harmless; deleting, sending, clearing or leaving the field records it. The child's
nudge and the Enter gate are as immediate as before. Nothing on the wire changed.

What it cannot do: a theme without a row in the table stays unseen (1 of 18 on the second control round), and a
mistyped key word often hid the threat (57 % recognized on the benchmark; §49 improves that). Numbers: docs/TEXT_RISK_EVAL.md.

## 49. Mistyped words in the keyboard's text classifier (Android 4.3.3 / 121)

`rust-core/src/typo_repair.rs` = `core/text-safety/TypoRepair.kt`. A text without a warning is judged a second time
with its mistyped words repaired: "megvrelek" as "megverlek". A word is repaired when exactly one mistake (letters
swapped, one missing, one extra, one from a neighbouring key) separates it from a word of the lexicon with at least
7 letters (5 or 6 for a swap). The first letter has to be right, a word that only ends early may still be typed, and
`REAL_WORDS` lists beginnings that are real words: "megvédlek" is one letter from "megverlek", "kinyitjuk" from
"kinyírjuk", "szerverünk" from "szétverünk". The repair may only add a warning, never take one away. Shorter words stay
unrepaired on purpose: too many real ones are one letter apart.

After adding a word of 7 or more letters to the lexicon, look for new collisions with
`cargo run --release --example typo_collisions` (docs/TEXT_RISK_EVAL.md) and put them into `REAL_WORDS` in both files.

## 50. Cross-scale check and skin-first order (Android 4.3.5 / 123, relay 1.23.3)

**Why.** On harmless screens most false masks came from the 8 small squares: 384 px of the 640 px capture, magnified
to the model's 320 px input, without the surroundings. A smooth skin-coloured blob scored 0.45-0.89 there while the big
square, which shows the same blob 60-170 px large, gave it next to nothing.

**`CrossScaleCheck`** (app `ai/detector`, pure) keeps what each big square found on its last run, down to a score of 0.10
(`collectLow`, inside the lane lock), with the plates that were up at that moment. `finish()` asks it about every box of
a small square that the mask rules would mask: SUPPORTED or NO_VIEW → mask, REFUTED → `SKIP_SCALE` (16, `why: "scale"`),
STALE → the big and the small square run together in the next slot, and a second STALE is masked. A big square's look
counts against a box only if the picture under it has not moved since (`TileChangeSource`) or it is the same slot; in a
slot with both kinds the big square is committed first. A place seen at both scales is believed for 2 s, so a moving
picture does not make a plate blink. A scene cut, scroll shift, blank frame or app change clears everything.

Boxes match by IoU 0.30 or when 60 % of the small square's box lies in the other one. The second half matters: a small
square often shows only a part of a body, and with IoU alone 44 of 131 test faces would have been lost.

**`SkinFirstOrder`** counts skin-coloured samples (every 8th pixel, every skin tone, only where the brightness changes)
per square. `GridScheduler.nextPair(…, priority)` pairs the best big square with the best small one in search mode and
sweeps the cool squares in that order in tracking mode. `contentChanged()` restarts the round, but never twice before a
full one, so no square waits more than 11 slots.

**Tried and dropped:** skipping flat squares (at most 5 % of them), a mirrored or a wider second look (the model sees the
same body in the remaining false masks), a skin gate in front of the model (would miss line drawings).

Measuring: `tools/eval/grid_eval.py`; on a device `GridPipelineTest`. Rules: AGENTS.md 46.
