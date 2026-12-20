# Detection performance baseline

Where an analysed frame spends its time, per stage, so every speed change from 3.4.0 on is judged
against a number from the same phone and the same scene. The stage timing itself shipped in 3.4.0
(`app/ai/performance/PipelineStageTimers.kt`, docs/changelogs/android/v3.4.0.md §1).

## What the line shows

Every 10 s the `[METRIC] [PerfMetrics]` line ends with one more segment:

```
... | Csempe-újra: 31% | Szakasz p50/p90 ms: Másol 2.1/3.4, Pakol0 4.0/5.2, Pakol1 3.9/5.0, ORT0 30.2/41.0, ORT1 31.0/42.3, Utó 0.4/0.9, Overlay 0.3/0.6, UI 1.1/2.0
```

(The numbers above only show the format; they are not measurements.)

| Label | Stage | Where |
|---|---|---|
| Másol | ImageReader plane into the pooled frame bitmap, every accepted frame (also the ones later skipped as unchanged) | `ScreenFrameProcessor.copyImageToBitmap` |
| Pakol0 / Pakol1 | Region/tile pack per lane: fused native bitmap pack when available, otherwise Canvas/direct `getPixels` + `TilePack` | `ScreenContentDetector.packTile` |
| ORT0 / ORT1 | ONNX Runtime `run`, per lane; two grid regions (or two fallback tiles) run in parallel | `ModelRuntime.runLane` |
| Utó | Lane merge + NMS + mask rules + temporal confirm + plate memory | `PreciseSpatialDetector.detectFrame`, `SafetyCascadeEngine.processFrame` |
| Overlay | Policy evaluation + the overlay update call on the analysis lane | `ScreenFrameProcessor.processBitmap` |
| UI | Plate layout on the main thread (only when plates change) | `SafetyOverlayManager.applyMasksOnMainThread` |

Each stage keeps its last 64 samples; the time span depends on the frame and grid-slot rate. `-`
means fewer than 5 samples (an idle lane, UI on a clean screen). A lane kept by tile/region reuse
records nothing for that slot. Proof Room photos are never timed. Lanes run in parallel, so one
slot's wall time is about `max(Pakol0 + ORT0, Pakol1 + ORT1) + Utó + Overlay`, not the sum of all
stages; a full grid frame can contain several slots.

## Procedure (per reference phone)

1. Install the build to measure (release APK, protection on, usage access on, battery not charging,
   battery saver off). Note the phone model, Android version and battery temperature at start.
2. Let the phone sit for 2 minutes with the protection running (warm-up, first log windows).
3. Run the capture tool (needs `adb` on PATH, one phone connected; run from `SafeFrame-Android/`):

   ```
   python3 tools/device_perf_capture.py --label <build> --seconds 180
   ```

   It walks the four scenes below, captures `adb logcat -s PerfMetrics:I` per scene and writes,
   under the gitignored `runs/perf/<label>/` at the repository root (never the repo root):
   - `<scene>.log` — the raw logcat lines of the scene,
   - `<scene>.summary.json` — the numeric summary (medians over the last 12 PerfMetrics lines =
     2 minutes, per-stage p50/p90, CPU, heap RAM, battery, thermal, plus per-sensor
     known/unknown counts),
   - `summary.json` — all scenes of the run together.

   Parser tests (no phone needed): `python3 tools/test_device_perf_capture.py`.
4. Run each scene for 3 minutes, in this order, and note the clock time when each one starts:
   - **Video on top:** a video playing in the top third of a feed app (YouTube or TikTok).
   - **Typing:** a chat app with the keyboard up, typing continuously.
   - **Scrolling:** steady scroll in Instagram / a news feed, about one swipe per second.
   - **Still screen:** a static page, no touch.
5. Per scene the tool summarizes the last 12 lines (2 minutes): the median of each stage's p50 and
   p90, plus `Latency`, `p90`, `CPU` and the battery temperature from the same lines. Read the
   numbers from `<scene>.summary.json` (or the table the tool prints).
6. Fill the table below. Same phone, same scenes, same order for every later build.

### Reading the line honestly (3.7.12)

- `RAM:` is the app's **heap** usage (Runtime total − free), never PSS.
- Since 3.7.12 a sensor the phone did not provide is logged as the stable unknown token `?`
  (`Akku: ?W (3850mV, ?mA, 32.5°C)`, `Termál: ?`) instead of a fabricated number — the old
  380 mA / estimated-watts fallback and the `pssUsedMb = heapUsedMb` mislabel are gone. This
  includes battery temperature: a missing reading is `?°C`, never a plausible `0.0°C`. The
  capture tool records those samples as unknown (null), counts them per sensor in
  `availability`, and computes medians over the known samples only. Legacy sentinels are unknown
  too: `0.0°C`, `Termál: 0` (`THERMAL_STATUS_NONE`) and negative p90 (`-1` = not enough samples).
  "Unknown" can also mean that an older build did not report the segment at all. Known nonzero
  values keep the exact older format; a known segment that fails the allowlisted numeric parser
  rejects the whole line (counted in `malformed_lines`), it is never silently dropped.

## Device microbenchmark: production geometry, stated limits

`app/tests/device-benchmarks/TilePixelPackingBenchmarkTest.kt` (`PackBenchTest`) has a current-geometry
case for the 640x1424 capture of a 1080x2400 phone and all 11 `GridRegions` squares. It checks the
row-pack tensor bit-for-bit per region and logs copy/scale/`getPixels`/pack/ORT percentiles; it never
asserts a speed gate. A second case covers the current `scheduler: 0` fallback with the same 640x1424
capture and two overlapping tiles; neither case uses the historical 360x800 geometry as current.

Run it on a connected phone with:

```
sh ./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.childsafety.engine.PackBenchTest
```

This microbenchmark measures Kotlin scale/`getPixels` plus `TilePack` (`TilePack` itself can use the
native ARGB→CHW pack). It does **not** measure the fused `nativePackBitmapTile` shortcut or two-lane
wall time, so it is not an end-to-end production benchmark. Use the same-phone `PerfMetrics` capture
above for that. No on-device run is claimed until the logcat output exists.

## Baseline: 3.3.0 + stage timing (to fill on canary)

No phone was connected while 3.4.0 was prepared (no adb device), so no phone numbers exist yet.
They are to be measured on the first canary of 3.4.0 with the procedure above; that build carries
the 3.3.0 detection path unchanged plus the timing hooks (#4's runtime upgrade is the one change
that touches the ORT stage, so measure it against this table, not against older logs).

Reference phone(s): _to fill_ (owner's phone; a second, weaker phone if available).

| Scene | Másol | Pakol0 | Pakol1 | ORT0 | ORT1 | Utó | Overlay | UI | Latency p90 | CPU | Temp |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Video on top | | | | | | | | | | | |
| Typing | | | | | | | | | | | |
| Scrolling | | | | | | | | | | | |
| Still screen | | | | | | | | | | | |

Gate for #6 (cheaper preprocessing): `(Másol + max(Pakol0, Pakol1)) / Latency` at p50 ≥ 15 %.

## 3.6.0: native engine and anti-flicker on a phone

3.6.0 was prepared without a phone (no adb device). What was measured, and where:

- **Host, pure Rust kernels (no JNI):** `cargo run --release --example bench_kernels` in
  `SafeFrame-Android/rust-core`; CI prints it for `panic=unwind` and `panic=abort` in the run summary.
- **Host, Kotlin vs Rust through JNI:** `RustParityAndSpeedBenchmarkTest` (needs the host library:
  `cargo build --release --lib`); CI writes the table into the run summary (`-PbenchOut=`).
- **`.so` size per ABI** for `panic=unwind` (shipped) and `panic=abort` (3.5.9): CI run summary.

Not measured, phone only: frame latency per stage, CPU, temperature, and the flicker itself.

Phone procedure (same phone, same scenes, 3.5.9 first, then 3.6.0):

1. `python SafeFrame-Android/tools/device_perf_capture.py --label 3.5.9` with 3.5.9 installed,
   then the same with `--label 3.6.0`. The script runs the four scenes above, keeps the raw logs
   and the numeric summaries under `runs/perf/<label>/` (gitignored) and prints the median
   p50/p90 per stage. The engine path is the same in both builds (Rust since 3.5.9), so
   differences come from the 3.6.0 changes, not from Kotlin vs Rust.
2. Flicker check: open a still photo that gets masked, then the same with a looping video next to
   it. `adb shell screenrecord --bit-rate 8000000 --time-limit 30 /sdcard/flicker.mp4`, pull it and
   step through it frame by frame: on 3.5.9 a plate disappears for one frame when a scroll settles
   (about 320 ms after the last motion) or when a merged plate splits; on 3.6.0 no frame may show
   the content. `adb shell dumpsys gfxinfo com.childsafety.engine` gives jank numbers for the same run.
3. Write the numbers into the table above (one table per build).

