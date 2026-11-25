# SafeFrame 2.8.0 — change list

Branch: `feature/2.8.0` (from `feature/2.7.0`). App **2.8.0 (versionCode 57)**, Wear **2.8.0**, relay **1.8.0**.
Class thresholds unchanged (GEMINI.md §4). Nothing here changes what is masked without the owner's
phone test; every new rule is either behaviour-preserving by default or clearly listed below.

## Why this release

2.7.0 closed the false-positive story from the detection log. 2.8.0 is about the *cost* of running
it: the model was rebuilt on every service start, the capture path copied 2.6 MB per frame to feed a
model that sees 320×320, and the overlay could open up to 60 windows for one frame. It also adds the
first honest feedback loop (the child can say "this was wrong") and makes the parent able to see
whether the protection actually works.

## Detector and model runtime

- **`ModelRuntime`** (new, `ai/ModelRuntime.kt`): the ONNX environment and session live for the
  whole process, so stopping and starting the protection no longer re-reads the model and re-runs
  graph optimisation. `PreciseSpatialDetector.close()` releases its own state only.
- **Remembered model choice**: the winning asset (INT8/FP32), its thread count and a key of
  `Build.MODEL` + `versionCode` + model SHA-256 are stored in `sf_model_runtime`. The next start
  loads only that model and skips the warm-up race (previously 8 extra inferences per cold start).
- **ORT tuning**: `session.intra_op.allow_spinning=0` (the biggest hidden battery cost: ORT worker
  threads spin between the 200 ms frames), sequential execution mode, NNAPI and XNNPACK behind
  explicit constants (both default off until measured on a phone).
- **Memory-mapped model load** via `AssetFileDescriptor` (models are stored uncompressed).
- **Zero-copy tensors**: the tile is packed straight into the input buffer and the output is read
  from the pinned `FloatBuffer` by absolute index — two full-array copies per tile removed.
- **Face de-duplication** across overlapping tiles (IoU > 0.5), so the portrait rule is not fed the
  same face twice.

## Capture pipeline

- **1/3 capture scale** instead of 1/2, dimensions rounded down to a multiple of 8. One constant
  flips it back if the phone test disagrees.
- **Two change thresholds**: the sensitive one still resets the static counter; a higher one decides
  "reuse the cached detections", so a video player can finally short-circuit.
- **Forced rescan 2 s → 4 s.**
- **Wake lock only while the screen is on**, acquired/released from the existing screen receiver.
- **Foreground poll 500 ms → 1500 ms**, and skipped when nothing changed on screen.
- **Cached `ScreenProtection` snapshot** per frame instead of re-evaluating `watches()`.
- **Release without polling** (latch instead of a 10 ms sleep loop).
- **Boot preload** on the existing startup thread when the protection is wanted.
- **Honest ongoing notification**: frequency, tiles and battery temperature, updated at most every
  30 s.

## Metrics

- **`PerfBreakdown`** (new): capture / pack / infer / post per frame, p50 and p90 per stage, one
  `[METRIC] [Breakdown]` line every 10 s. This is the measurement the rest of the optimisation work
  depends on.
- `PerformanceMonitor`: primitive latency ring (no boxing), `framesAnalysedTotal` /
  `framesMaskedTotal`, METRIC line every 10 s instead of 2.5 s, cached thermal p90 (1 Hz).
- Battery temperature: last known value kept for up to 60 s, sticky broadcast read cached for 5 s.
- **`FalseMask`** (new): daily counter of "this was wrong" reports, numbers only, 7 days kept.

## Detection quality (all opt-in, defaults preserve 2.7.0 behaviour)

- Skin rule gains a saturation requirement (flat beige surfaces — walls, wood, sand — stop counting
  as skin); a 16–23 band is "undecided" so the existing fail-closed path is unchanged.
- Centre-weighted skin sampling (`ratioWeighted`), uniformity test (flat colour = clothing),
  per-class maximum area, per-class aspect plausibility, edge-density filter for small boxes
  (text/icons), and a screen-band filter (status bar / nav bar / tab bar).
- New `MaskRules` decision constants for each, appended (existing numeric values untouched, because
  the detection log stores them as bytes).

## Overlay

- **`MaskMerge`**: adjacent regions are unioned and capped at 3 plates per frame (was up to 60
  windows).
- **`RegionMatcher`**: the duplicated IoU/distance matching in `DebounceFilter` and
  `SafetyOverlayManager` is now one implementation; the distance threshold scales with the screen.
- 8 px position grid, snap instead of EMA-smooth on large scroll moves.
- **Long press on a plate** shows what was hidden (category + score, numbers only) with
  "Rendben" / "Ez téves"; the second feeds `FalseMask`. No image, no text.
- Plates covering more than 40 % of the screen draw a 2 dp coral line so the child can tell it is
  SafeFrame.

## Child phone

- "Why we ask" screen before Android's capture dialog.
- A slim banner when the protection is degraded (heat guard, capture ended).
- One-tap "+15 perc" request and a "Szünetet kérek" request.
- Onboarding step is persisted; accessibility labels added.

## Parent phone

- **Protection health card** from the heartbeat (model, tiles, temperature, latency, degraded state).
- Tuning sheet (lenient / normal / strict, "do not mask without skin") — persisted locally until the
  wire carries per-child tuning.
- Weekly report card from `ChildStatus.week`, quiet hours, relay transparency page, log sharing.

## Relay 1.8.0

- Conditional GET hardening on `/app/android/config` and `/latest`.
- Percentage rollout in `latest.json` (`rollout.percent`, deterministic device hash; canary lists
  keep priority; unsigned requests always get stable).
- Detection log: gzip after 2 days, retention from the environment, summary reads both.
- `GET /debug/detections/summary?format=json`, `/health/deep`, a separate detection-upload rate
  limit, `scripts/verify-deploy.sh`.

## Build

- `versionCode` 57, `versionName` 2.8.0 (Wear `1057` / 2.8.0).
- Release APK is arm-only (x86_64 stays in debug): ~30 MB smaller, faster self-update.
- Kotlin incremental compilation and the Gradle configuration/build cache are back on.

## Not done (deliberately)

- No class-threshold change (needs the owner's phone test, GEMINI.md §4).
- No static-INT8/QDQ re-quantisation or `.ort` conversion: both need a conversion pipeline and an
  on-device measurement first; the measurement now exists (`PerfBreakdown`).
- No per-child tuning over the wire: the E2E `protection_update` message would need a new field and
  both phones updated; the UI is ready and persists locally.
