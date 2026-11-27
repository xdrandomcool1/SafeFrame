# SafeFrame 2.11.0 — one detector model on every phone

Until 2.10.1 each phone chose its own detector model. `ModelRuntime.race()` loaded the dynamic
INT8 file (`nudenet_320n_int8.onnx`, 3.2 MB) first, and raced the FP32 file (`nudenet_320n.onnx`,
12.1 MB) when INT8 failed or was slower than 80 ms. Two phones could therefore score the same
screen differently, and at different speeds.

From 2.11.0 **every phone runs the same file: `models/nudenet_320n.onnx` (FP32)**. This is the
owner's decision and replaces the earlier "INT8 first" rule (AGENTS.md 3., GEMINI.md §3A).

Not changed: class thresholds, the size and skin rules, `TemporalConfirm`, `FrameTiling`, the
320x320 letterbox, the FPS targets, the `ThermalGuard` limits. The FP32 weights are the same file
that shipped before (not converted, not retrained).

## Why not INT8

Measured on 2026-11-27 on a PC, **not on a phone**:

- The INT8 model has 64 `ConvInteger` nodes. ONNX Runtime 1.22.0 (x86 CPU) does not load it:
  `NOT_IMPLEMENTED : Could not find an implementation for ConvInteger(10)`. ONNX Runtime 1.31.0
  loads it. The app uses 1.17.0; its behaviour on ARM was never verified.
- FP32 loads on 1.22.0 and takes about 14 ms per run on 2 threads on that PC (output `1x22x2100`).
- A trial static QDQ INT8 (random calibration, whole graph) was 3.4 MB and about 11 ms, but the
  highest class score on random input fell from 0.024 to 0.0. Not usable.

## What changed

### `ai/ModelRuntime.kt`
- `MODEL_ASSET = "models/nudenet_320n.onnx"` is the only model. `ensureLoaded(context)` takes no
  asset paths.
- Removed: the two-model race, `INT8_SLOW_THRESHOLD_MS`, the second-model path, the
  `ModelChoice` enum and `modelChoice`.
- Kept: 2 vs 1 intra-op thread measurement on the same model (`measureThreads`, the model bytes
  are read once for both sessions), the memo (key `Build.MODEL` + `versionCode` +
  `MODEL_SHA256`; it stores only the thread count and the warm-up), the SHA-256 check, the
  process-wide session, `inferenceLock`, pinned output, the allocation-free hot path.
- The memo write clears the pre-2.11.0 keys (`memo_asset`, `memo_choice`). The new key never
  matches an old memo (`versionCode` changed), so the first start after the update measures again.

### `ai/PreciseSpatialDetector.kt`
- No primary/fallback asset parameters and no `ModelChoice`. The self-heal after 5 failed runs
  invalidates the session and the memo; the reload reads the same model again.

### Build
- `app/build.gradle.kts`: one `BuildConfig.MODEL_SHA256` field. When
  `src/main/assets/models/nudenet_320n.onnx` is missing or empty the build stops with
  `Detector model missing` (with one model a missing file would be a silent loss of protection).
- `app/src/main/assets/models/nudenet_320n_int8.onnx` deleted. The APK holds one `.onnx` file.

### Screens and metrics
- `PerformanceMonitor`: `modelChoice` removed; `setActiveModel(path, warmup)`.
- Metrics screen (Védelem → Teljesítmény): the "why this model" subtitle under the warm-up row is
  gone.
- Integrity screen: the model title is always "NudeNet 320n · FP32"; the "Miért ez fut / Why this
  one runs" row is gone; the idle check verifies `MODEL_ASSET` against `MODEL_SHA256`.
- Proof Room (`DetectorLab`): the receipt hashes `ModelRuntime.MODEL_ASSET` when no session runs.
- Removed strings (hu + en): `screen_perf_choice_int8`, `screen_perf_choice_fp32_faster`,
  `screen_perf_choice_fp32_fallback`, `integrity10_model_int8`, `integrity10_model_choice`,
  `integrity10_choice_int8`, `integrity10_choice_fp32_faster`, `integrity10_choice_fp32_fallback`,
  `integrity10_choice_none`.

### Tools
- `tools/eval/benign_eval.py`: FP32 only. `--model fp32` is still accepted, so the
  `codemagic.yaml` gate line works unchanged.

### Version
- App 2.11.0 (`versionCode` 61), Wear 2.11.0 (`versionCode` 1061).

## Risk: speed and heat on real phones

Where INT8 ran before, FP32 can be slower or warmer, mostly on weak and armv7 phones. This was
**not measured on a phone**. Before releasing to everyone, run a canary
(`gradlew publishUpdate -Pcanary=true -PcanaryDevices=...`, docs/RUNBOOK.md "Single model") and
check on each phone:

- `[METRIC] [PerfMetrics]` latency and p90;
- battery temperature;
- the active tile count (`ThermalGuard` drops to one tile over 38 °C or a p90 over 170 ms).

## Later, separate task

Static QDQ INT8 as the one model for every phone: real screenshot calibration, the detection head
kept out of quantization, per-class score and box agreement with FP32, measured on ARM with
ONNX Runtime 1.17.0.
