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
   - From 2.6.0 a weak detection (score under its threshold + 0.15) is masked only if the previous analysed frame had the same body part there (`TemporalConfirm`); strong ones and bare genitalia/anus >= 0.80 at once. The remote config may raise (never lower) class thresholds per app (`apps`, max +0.30, never for classes 4/14/6). See GEMINI.md §12.
   - From 2.5.0 the thermal guard (`ThermalGuard`) drops to one tile when the battery is over 38 °C or the analysis p90 (two-tile equivalent) over 170 ms, and goes back to two under 35 °C and 130 ms (2.6.0; 2.5.0 used 120/80 ms and got stuck on one tile on a real phone). A detection over its class threshold is masked only if it also passes the size rule (box < 1% of the screen: +0.20, max 0.90; < 0.3%: at least 0.80) and the skin filter (skin share ≥ 0.20, male chest/belly ≥ 0.30; gray boxes keep the mask; bare genitalia/anus ≥ 0.80 always masked). The size rule and skin minimums (not the class thresholds) can be tuned remotely within hard limits. See GEMINI.md §11.
   - From 2.7.0: NMS only within one body part, a shape rule (aspect > 6 not masked, except bare genitalia/anus ≥ 0.80), scroll-tolerant temporal check, Android thermal status in the thermal guard, no motion boost in battery saver / low battery, model files pinned by SHA-256 at build time. Use `LimitPolicy.limitToday` / `dailyLimitFor` (weekend limit). See GEMINI.md §13 and docs/CHANGES_2.7.0.md. Deploy relay 1.7.0 before app 2.7.0 (`why: "shape"`).
4. **Sensitivity Tuning:** Per-class thresholds as in code: explicit 0.30, exposed breast/buttocks 0.32, covered genitalia 0.35, covered breast/buttocks 0.38, male chest 0.50, belly 0.55. Do not change without the owner. (2.2.1 tried 0.95 for all: on real phones no score reached it, nothing was masked; reverted in 2.3.1. Tune with the detection log, docs/RUNBOOK.md.)
5. **Logging:** Only log `[METRIC] [PerfMetrics]` lines, suppress all other logs.
6. **Versioning Authority:** The AI assistant decides and increments the version numbers (`SemVer` `MAJOR.MINOR.PATCH` and incrementing `versionCode` integer) for the project.
8. **UI design system (v2.0.0, burner style):** night navy, static light curtain, glass frames, Instrument Serif + JetBrains Mono, white pills, coral accent; tokens in `ui/theme/`, components in `ui/components/`. No animated decoration. See docs/DESIGN_SYSTEM.md and GEMINI.md §7.
7. **Release Keystore (2.6.0+):** The signing keys are never in the repo. They live in `%USERPROFILE%\.safeframe\keys\` (old key `safeframe-release.jks`, new key `safeframe-release-2.jks`, proof-of-rotation `safeframe-lineage.bin`); paths and passwords are in the gitignored `SafeFrame-Android/local.properties`. Release APKs get v1/v2 with the old key and v3 (+v4) with the new key and the lineage (`gradle/rotate-signing.gradle`). Never write a password into a tracked file. See docs/RUNBOOK.md "Signing keys".
