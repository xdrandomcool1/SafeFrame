# 3.4.0 — faster analysis, the last frame is never skipped, fair skin filter on every skin tone

versionCode 80 (Wear unchanged). Owner's request (2026-12-07): make detection faster and more
accurate, use the agents, ship 3.4.0. Owner decisions on the way: the FP32 model stays (INT8 "not
yet", docs/INT8_DECISION.md); the skin filter is fixed for the darkest and lightest skin while the
70 % minimum stays.

Unchanged: per-class thresholds, the 0.60 floor, the 70 % skin minimum, the masked class set, the
single model `safeframe_vision_320.onnx` (same file, SHA-256 and licence files), 320x320 input,
`setIntraOpNumThreads(2)`, no thermal guard, the lane lock order. No wire, relay or iOS change.

Not measurable here (no phone was connected): phone p90 per stage, battery temperature, heap peak at
model load. Fill docs/PERF_BASELINE.md on a canary and compare `[PerfMetrics]` with 3.3.0.

## Accuracy diff tool (`tools/eval/accuracy_diff.py`)

One command shows what a detection change adds and drops, per NudeNet class, without any explicit
image: `python tools/eval/accuracy_diff.py --old <preset|config.json> --new <preset|config.json>
[--model-b <onnx>] [--log <ndjson>...]`. It decides every detection-log line again with both
configs, runs the 150 harmless generated screens of `benign_eval.py` through both sides (every mask
there is a false mask) and measures the skin swatches of `skin_fairness.py`. With `--model-b` it
also gives the per-class score drift between the shipped model and a candidate. Configs use the
remote-config fields (clamped as the app clamps them) plus three built-in rules for comparing app
versions; presets `default` (3.3.0), `3.2.0`, `3.1.0`. Checks: `tools/eval/test_accuracy_diff.py`.
How to use it: docs/RUNBOOK.md "Accuracy diff".

First numbers (this PC, seed 2026):

- `--old default --new default`: 0 dropped, 0 added on every part (sanity check).
- `--old 3.2.0 --new default` (the 3.3.0 tile-geometry fix alone): false masks on the harmless
  screens 1 → 2 images of 150 (one BUTTOCKS_EXPOSED box added; both false masks are weak, so they
  show only after a second frame confirms them).
- `--old 3.1.0 --new default` on the local log (2026-11-23/24, app 2.3.0–2.5.0, 1 059 detections
  after the repeat rule): masks 319 → 44; dropped are the covered classes (221), and exposed classes
  under the 0.60 floor or the 70 % skin share (54); nothing added.
- Skin swatches, 90 % skin boxes, 3.2.0+ rule: dropped 67 / 66 / 56 / 39 / 28 / 7 / 14 / 36 / 92 / 97 %
  for MST 1–10 (already noted in CHANGES_3.2.0.md; the tool now shows it on every comparison).

No app, relay or wire change.

## Per-stage timing in `[PerfMetrics]` (#2, `metrics/StageTimes.kt`)

The `[PerfMetrics]` line gave only the total latency and its p90, so nobody could say whether a
frame's time goes to copying, packing, the model or the overlay. Every analysed live frame now
records eight stages into fixed primitive rings (64 samples each, `System.nanoTime` at the call
site, nothing allocated per frame; a unit test checks that 100 000 records allocate nothing): the
frame copy, the tile pack and the ORT run per lane, the post stage (lane merge, NMS, mask rules,
temporal confirm, plate memory), the policy + overlay call on the lane and the plate layout on the
main thread. The 10 s line ends with `Szakasz p50/p90 ms: Másol …, Pakol0 …, Pakol1 …, ORT0 …,
ORT1 …, Utó …, Overlay …, UI …` (appended last, like `Csempe-újra`). Proof Room photos are not
timed; a lane kept by tile reuse records nothing for that frame. Detection behaviour is unchanged.

No phone was connected while this was built, so the 3.3.0 baseline is a measuring procedure with
an empty table in `docs/PERF_BASELINE.md`, to fill on the first 3.4.0 canary.

## The last change before a still screen is analysed (`FrameThrottle`, #3)

The VirtualDisplay only produces an image when the screen changes. `ScreenFrameProcessor` closed
every image arriving within the frame interval of the last analysed one, and every image arriving
while the lane was busy. When the last change of a burst landed there and the screen then stayed
still, no later image came, so that content was never analysed: only the 8 s fail-closed cover
(3.3.0 §6) would have covered it. Same at 2 FPS still mode and under a slower parent `ScanFrequency`.

Now the newest such image is held (the `Image` itself, no copy) and analysed when its interval ends
or the lane turns idle, unless a newer image replaced it or was analysed first. It goes through
every gate again (pause, watched apps, current interval). At most one image is held, so the
ImageReader's 3 buffers still leave two for the compositor and `acquireLatestImage`. Holding was
chosen over an eager copy: a copy costs one bitmap copy per dropped frame (up to ~55 per second
while scrolling at 60 Hz), and a closed buffer cannot be re-read at the deadline.

- Change at t, change at t+50 ms, silence (5 FPS): the t+50 ms content is analysed at t+200 ms
  (before: never until the fail-closed cover). Same at 500 ms and 2 s intervals.
- 60 Hz scrolling for 3 s at 5 FPS: 16 analyses, never two within one interval, the last one on
  the last content shown. The rate never goes above the throttle's.
- The throttle now uses `SystemClock.uptimeMillis` (the wake is a Handler delay on that clock), so
  a wall-clock change no longer stalls it.
- The wake runs on the capture thread and catches everything; pause, frames outside the watched
  apps and `release()` close the held image. No per-frame allocation (the wake is one reused
  `Runnable`, re-posted only when its deadline changes).

FPS values and the throttle policy are unchanged. Tests: `FrameThrottleTest` (8). On a phone:
not yet confirmed (no device connected); check that a picture opened and left still is masked
within one interval, and that `[PerfMetrics]` FPS does not rise while scrolling.

## ONNX Runtime 1.23.2, the model memory-mapped (#4, `ModelRuntime`)

`onnxruntime-android` 1.17.0 → 1.23.2. Every session option is unchanged (ALL_OPT, memory pattern,
arena, SEQUENTIAL, no spinning, pinned symbolic dims, 2/1 measured intra-op threads, 1 inter-op
thread, no EP). 1.23.2 has `createSession(ByteBuffer)`, so the model is now a read-only memory map
of the uncompressed APK entry instead of a 12.1 MB `ByteArray` on the Java heap; the SHA-256 pin is
checked on the mapped bytes (a unit test checks the buffer digest equals the array digest and moves
nothing). The runtime keeps the mapping referenced while a session lives. Fallback for a compressed
asset: read and copied into a direct buffer. minSdk: the 1.23.2 AAR needs API 24, the app is 29.

Why 1.23.2 and not the newest (1.32.0): from 1.24 the native library roughly doubles (arm64
`libonnxruntime.so` 16.0 MB at 1.17.0, 19.3 MB at 1.23.2, 36.3 MB at 1.32.0) and on the PC 1.32.0 is
not faster than 1.23.2.

PC A/B (`tools/eval/ort_bench.py --dump/--compare`, new: one venv per runtime, 4 alternating
rounds × 150 two-lane pairs, 150 ms gap, the app's options; Windows, 12 threads, PC shared with
other builds, so read the trend, not the decimals):

| Runtime | Pair wall p50 | Pair wall p90 | vs 1.17.0 |
|---|---|---|---|
| 1.17.0 | 33.2 ms | 57.3 ms | — |
| 1.23.2 | 28.3 ms | 47.0 ms | −14.8 % p50, −17.9 % p90 |
| 1.32.0 | 30.3 ms | 51.1 ms | −8.9 % p50, −10.8 % p90 |

The CPU-time column of the bench is not usable on Windows (`process_time` ticks in 15.6 ms).
Outputs on the bench inputs (uniform noise and the app's screen-like warm-up pattern): bit-identical
to 1.17.0 for both 1.23.2 and 1.32.0, max |diff| 0.

APK size: release (arm64 + armv7) +5.4 MB, universal +10.1 MB (native libraries are stored
uncompressed). Build, unit tests, SHA pin and licence files unchanged.

Pending for a phone: the `ORT0`/`ORT1` p90 of the stage timing against the 3.3.0 baseline
(docs/PERF_BASELINE.md; must be no worse), and the heap peak at model load (the 12.1 MB array is gone
by construction; confirm in Android Studio's memory profiler on the canary).

## INT8 evaluation (decision note only)

`tools/eval/build_int8.py` builds a static QDQ INT8 candidate of the shipped model, calibrated on
harmless generated screens only, into the git-ignored `_tmp_int8/`; `ort_bench.py --model-b`
compares two models with the app's session options, and `accuracy_diff.py --model-b` now also
reports box agreement and the top-score drift of all 18 classes. The best candidate is 31–38 % faster
on a PC and 3.4 MB instead of 12.2 MB, but drifts up to 0.36 in score and cannot be checked for
recall without explicit images. Verdict and numbers: docs/INT8_DECISION.md. The app keeps the FP32
model; no model, SHA-256 or licence file changed.

## XNNPACK stays off, now switchable for a test build (#5, `OrtSessionOptions`)

The session options moved into `OrtSessionOptions.build(threads, xnnpack)` (unchanged otherwise), so
the app and the new on-device benchmark (androidTest `OrtEpBenchTest`) build exactly the same
sessions. XNNPACK is off in every shipped build; `./gradlew assembleRelease -Pxnnpack=true` makes an
A/B test build (`BuildConfig.XNNPACK`; the thread-count memo is kept apart for it). XNNPACK runs its
own thread pool, separate from ORT's intra-op pool, so the 2-thread rule does not carry over by
itself: its `intra_op_num_threads` is set to the same measured 1 or 2, and with SEQUENTIAL execution
only one of the two pools works at a time, so a lane still keeps at most that many threads busy.

Numbers (the PC Python wheels ship no XNNPACK EP, so the real Android library ran on the x86_64
emulator, 4 vCPU, ORT 1.23.2, the app's options, two lanes in parallel, pairs alternating, 50 ms gap):

| Run | CPU EP p50 / p90 | XNNPACK p50 / p90 | XNNPACK vs CPU |
|---|---|---|---|
| 1 (200 pairs each) | 92.7 / 182.7 ms | 139.5 / 326.3 ms | +50.6 % / +78.6 % |
| 2 (200 pairs each) | 76.1 / 152.8 ms | 114.1 / 268.1 ms | +49.9 % / +75.4 % |

Outputs agree: class scores max |diff| 1.8e-7, boxes 2.1e-4 px. The gate (ORT p90 −15 % or better,
no warmer battery) is not met, so XNNPACK stays off in 3.4.0; numbers are in GEMINI.md §3A.

Pending for a phone: the same A/B on an owner phone (arm64) with a `-Pxnnpack=true` build, reading
`ORT0`/`ORT1`, CPU and battery temperature for video, typing and scrolling. The emulator result says
nothing certain about ARM kernels, so this is the number that decides a later release.

## Cheaper tile pack, same tensor (#6, `TilePack`)

Gate: copy + scale + pack ≥ 15 % of the frame at p50. No phone was connected, so the gate was read
on the x86_64 emulator with the app's own geometry and calls (androidTest `PackBenchTest`: a
1080x2400 screen captured at a third, 360x800; a 55 % tile 360x440 stretched to 320x320; one ORT run
with the app's options), three runs of 300 frames:

| Stage (p50) | 3.3.0 | 3.4.0 |
|---|---|---|
| Frame copy (`copyPixelsFromBuffer`) | 0.20–0.23 ms | same |
| Tile scale (`Canvas.drawBitmap`) | 0.43–0.56 ms | same |
| `getPixels` | 0.27–0.35 ms | same |
| CHW pack | 5.2–9.1 ms | 0.51–0.65 ms |
| Share of copy + scale + pack + ORT run | 15.7–22.1 % | about 6 % |

The cost was the pack loop itself: three absolute `FloatBuffer.put(index, value)` calls per pixel
into the direct input buffer, 307 200 bounds-checked native stores per tile. `TilePack.pack` fills
three plane rows on the heap and writes each with one bulk `put(float[], off, len)`. Same lookup
table, same positions: the tensor is bit-identical (`TilePackTest` on four geometries and four
harmless flat/gradient screens with a sentinel in the padding; `PackBenchTest` checks it again on
the device). The scratch rows belong to each lane, so nothing is allocated per frame; the buffer's
position is set back to 0 and only moves under the lane lock. `ChangeDetector`, tile reuse and the
plate exemption read the bitmap and `contentPixels`, which are unchanged.

The frame copy and the scale are already well under 1 ms each at the capture size, so packing
straight from the ImageReader plane or sharing the tile overlap would win little; not done.

Pending for a phone: the `Pakol0`/`Pakol1` p50 against the 3.3.0 baseline (docs/PERF_BASELINE.md).
The emulator runs a debuggable APK on an x86 host; the ratio is the evidence, the phone gives the
real milliseconds.

## Fairer extreme-tone skin filter at 70 % (#9, `SkinTone.ratioSkin`)

Owner decision (2026-12-07): keep the 70 % skin minimum (`SkinTone.MIN_SKIN`) and keep dropping
clothing, but stop dropping real skin on Monk Skin Tone 1–2 and 9–10. In 3.2.0–3.3.0, `ratioSkin`
tested every sample independently with strict `r >= g >= b` and narrow chroma gates; on MST 1–2
(`r - g ≈ 9`) and MST 9–10 (`r - g ≈ 5, g - b ≈ 4`), sensor-like noise (σ = 7) flipped channel
order on ~40–55 % of pixels, dropping 66–97 % of 90 %-skin boxes. There was also a luma gap at
100..149 where neither `isDarkSkin` nor `isLightSkin` applied, and cool/magenta casts were dropped.

Now `SkinTone.ratioSkin` (`skinRule` 3, still the default) counts clearly chromatic skin
immediately (`isChromaticSkin`: YCbCr with magenta-cast Cb ≤ 140 and a bright pale MST 3–4 path)
and accumulates low-to-moderate chroma samples (chroma < 48, below olive 50 and coloured shirts)
into three luma buckets (dark < 100, mid 100..164, light ≥ 165) using stack primitives only (zero
per-frame allocation). Averaging each bucket cancels per-pixel noise without mixing a dark shirt
with light skin or a white shirt with dark skin; each bucket's mean is then tested as skin
(`isDenoisedSkin`) or achromatic gray. Remote kill switches (`skinRule` 1 strict, 2 fair, and
`minSkin` / `minSkinTorso`), the 70 % threshold, the 0.60 floor, `MASKED_CLASSES` and the model
are unchanged.

Measured (colour swatches and harmless generated screens only, no image of a person):

- `tools/eval/skin_fairness.py --rules skin32,skin --share 0.9 --min 0.70` (σ = 7, 90 %-skin boxes):
  - All light/casts dropped: 3.2.0/3.3.0 `67 / 66 / 55 / 39 / 28 / 8 / 15 / 36 / 91 / 97 %` (all
    50.2 %) → 3.4.0 `3 / 2 / 1 / 5 / 5 / 1 / 2 / 3 / 1 / 0 %` (all 2.3 %; 95–100 % kept for every
    MST 1–10).
  - Neutral light (0.85, 1.0) dropped: `100 / 85 / 40 / 2 / 0 / 0 / 0 / 0 / 100 / 100 %` →
    `0 / 0 / 2 / 0 / 0 / 0 / 0 / 0 / 0 / 0 %`.
  - Clearly non-skin boxes still masked: 0 % for all 7 colours (blue, red, orange, green, purple,
    teal, sky). Clothing with 33 % skin at the neck (black, white, gray, dark gray, muted blue,
    muted green, cool gray, olive, blue, red, green, purple): 0 % masked. Skin-coloured fabrics
    (brown, dark brown, tan, beige, pink, cream): masked as before; olive 0 %.
- `tools/eval/benign_eval.py --skin-rule 3.4` (150 harmless screens, seed 2026):
  - `transform none`: 2/150 images (1.3 %, 2 masks — unchanged from 3.3.0).
  - `transform gray`: 3/150 images (2.0 %, 4 masks — unchanged from 3.3.0).
- `tools/eval/accuracy_diff.py --old 3.3.0 --new default`:
  - Harmless screens: `BUTTOCKS_EXPOSED` 1 → 1 (0 dropped, 0 added), `FEMALE_BREAST_EXPOSED`
    1 → 1 (0 dropped, 0 added); total 2/150 → 2/150 (both weak).
  - Swatches: dropped `67 / 66 / 56 / 39 / 28 / 7 / 14 / 36 / 92 / 97 %` → `2 / 1 / 1 / 5 / 4 /
    0 / 2 / 6 / 1 / 0 %`; non-skin still masked 0 %.
- Unit tests: `Accuracy340SkinTest` (Monk swatches with σ = 7 noise, extreme-tone predicates,
  clothing with skin at the neck, noisy grayscale, kill switches).

Pending for a phone: confirm on real frames across skin tones and clothing via the Proof Room /
detection log before release.
