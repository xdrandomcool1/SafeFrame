# SafeFrame — Agents & Model Context

See [GEMINI.md](GEMINI.md) for full architecture details. Android only (the iOS app was removed in 2.0.0).

## Quick Summary for AI Assistants:
1. **App Name:** `SafeFrame` (configured in `app/src/main/res/values/strings.xml`).
2. **APK Output Rule:** Whenever compiling the debug or release APK, ALWAYS ensure the resulting APK is copied to **`Z:\APKs`** in addition to the project root and `app/build/outputs/apk/debug/`.
3. **AI Performance & Thermals:**
   - Always load INT8 model `models/nudenet_320n_int8.onnx` first (FP32 fallback if INT8 fails or its warm-up median > 80 ms; the faster session wins).
   - Use fixed `320x320` letterboxing (never dynamic 288x640) and `setIntraOpNumThreads(2)` to keep inference ~35-50ms per run and battery temp cool (~32-35°C, eliminating 42°C overheating).
   - From 2.4.0 a tall/wide frame (aspect >= 1.4) runs as two overlapping tiles (`FrameTiling`, 55% of the long side each), one NMS over both: ~262 px content width instead of ~144. Two runs per frame; check latency and temperature on the phone.
   - Frame rate: **5 FPS** default/motion (`200ms`), 8 FPS motion boost only at battery <= 35 °C, **2 FPS** when still. See GEMINI.md §3C.
   - The parent's scan frequency (`ScanFrequency`) and watched apps only ever lower that rate or skip frames (GEMINI.md §3D).
   - The capture/inference hot path must not allocate per frame (reused direct tensors, primitive-array NMS).
   - From 2.6.0 (GEMINI.md §12): capture ≤ 800 px on the long side (`CaptureSize`), letterbox bars cut (`ContentCrop`), skin-less colourful frames skipped (`SkinGate`, full scan still every 2 s), unchanged tiles reused (`TileCache`), XNNPACK tried for the winning model and the winner cached per phone build (`EngineChoice`, the INT8-first rule is unchanged), ONNX Runtime 1.20.0. Plates are in the capture: `PlateMemory` keeps a masked box while our black plate covers it, `ScrollEstimator` moves plates with the content. Battery saver / ≤ 20% battery: scan floor 1 s (`ScanPolicy`).
   - From 2.5.0 the thermal guard (`ThermalGuard`) drops to one tile when the battery is over 38 °C or the analysis p90 over 120 ms, and goes back to two under 35 °C and 80 ms. A detection over its class threshold is masked only if it also passes the size rule (box < 1% of the screen: +0.20, max 0.90; < 0.3%: at least 0.80) and the skin filter (skin share ≥ 0.20, male chest/belly ≥ 0.30; gray boxes keep the mask; bare genitalia/anus ≥ 0.80 always masked). The size rule and skin minimums (not the class thresholds) can be tuned remotely within hard limits. See GEMINI.md §11.
4. **Sensitivity Tuning:** Per-class thresholds as in code: explicit 0.30, exposed breast/buttocks 0.32, covered genitalia 0.35, covered breast/buttocks 0.38, male chest 0.50, belly 0.55. Do not change without the owner. (2.2.1 tried 0.95 for all: on real phones no score reached it, nothing was masked; reverted in 2.3.1. Tune with the detection log, docs/RUNBOOK.md.)
5. **Logging:** Only log `[METRIC] [PerfMetrics]` lines, suppress all other logs.
6. **Versioning Authority:** The AI assistant decides and increments the version numbers (`SemVer` `MAJOR.MINOR.PATCH` and incrementing `versionCode` integer) for the project.
8. **UI design system (v2.0.0, burner style):** night navy, static light curtain, glass frames, Instrument Serif + JetBrains Mono, white pills, coral accent; tokens in `ui/theme/`, components in `ui/components/`. No animated decoration. See docs/DESIGN_SYSTEM.md and GEMINI.md §7.
7. **Release Keystore:** All APKs are signed with `keystore/safeframe-release.jks` (alias `safeframe`, pass `safeframe2026`) with v1, v2, v3, v4 schemes.
