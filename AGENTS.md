# SafeFrame — Agents & Model Context

See [GEMINI.md](GEMINI.md) for full architecture details. Android only (the iOS app was removed in 2.0.0).

## Quick Summary for AI Assistants:
1. **App Name:** `SafeFrame` (configured in `app/src/main/res/values/strings.xml`).
2. **APK Output Rule:** Whenever compiling the debug or release APK, ALWAYS ensure the resulting APK is copied to **`Z:\APKs`** in addition to the project root and `app/build/outputs/apk/debug/`.
3. **AI Performance & Thermals:**
   - Always load INT8 model `models/nudenet_320n_int8.onnx` first (FP32 fallback if INT8 fails or its warm-up median > 80 ms; the faster session wins).
   - Use fixed `320x320` letterboxing (never dynamic 288x640) and `setIntraOpNumThreads(2)` to keep inference ~35-50ms and battery temp cool (~32-35°C, eliminating 42°C overheating).
   - Frame rate: **5 FPS** default/motion (`200ms`), 8 FPS motion boost only at battery <= 35 °C, **2 FPS** when still. See GEMINI.md §3C.
   - The parent's scan frequency (`ScanFrequency`) and watched apps only ever lower that rate or skip frames (GEMINI.md §3D).
   - The capture/inference hot path must not allocate per frame (reused direct tensors, primitive-array NMS).
4. **Sensitivity Tuning:** Per-class thresholds as in code: explicit 0.30, exposed breast/buttocks 0.32, covered genitalia 0.35, covered breast/buttocks 0.38, male chest 0.50, belly 0.55. Do not change without the owner.
5. **Logging:** Only log `[METRIC] [PerfMetrics]` lines, suppress all other logs.
6. **Versioning Authority:** The AI assistant decides and increments the version numbers (`SemVer` `MAJOR.MINOR.PATCH` and incrementing `versionCode` integer) for the project.
8. **UI design system (v0.4.0):** IMPSBL/LAB tokens and components live in `ui/theme/`. Decorative animation only via the shared `DecorClock` in draw/graphicsLayer lambdas, no blur, paused when not resumed / reduced motion / battery saver. See GEMINI.md §7.
7. **Release Keystore:** All APKs are signed with `keystore/safeframe-release.jks` (alias `safeframe`, pass `safeframe2026`) with v1, v2, v3, v4 schemes.
