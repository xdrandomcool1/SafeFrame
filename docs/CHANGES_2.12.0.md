# SafeFrame 2.12.0 — demo optimisation: no thermal guard, no dead telemetry

The owner asked for a build tuned for a live demonstration: the best measurable
performance, and everything that costs more than it shows removed. App 2.12.0
(versionCode 62), Wear 2.12.0 (versionCode 1062). No detection rule, threshold,
size/skin rule, `TemporalConfirm`, `FrameTiling` or letterbox changed.

## Thermal guard removed (owner decision)

`ThermalGuard` (2.5.0) dropped to one tile over 38 °C battery or a p90 over
170 ms and went back to two under 35 °C / 130 ms. **2.12.0 deletes it.**

- Both tiles always run; only the remote config `tiles` cap (1 or 2) can lower
  the count (`DetectionTuning.clamped()` unchanged).
- The 8 FPS motion boost no longer requires the battery to be ≤ 35 °C;
  `PerformanceMonitor.boostAllowed()` still gates it on battery saver / low
  battery (the 2.7.0 rule, unchanged).
- `PreciseSpatialDetector` no longer calls `addLatency`/`update` per frame —
  the 30-sample sort the guard ran on every analysed frame is gone.
- `PerformanceMonitor.setTiles(used, allowed)` takes no p90 any more; the
  display p90 is computed once per second from `PerformanceMonitor`'s own
  latency ring (raw total frame latency — the guard's two-tile equivalence is
  gone with the guard). It is -1 until 10 samples, as before.
- The child banner's `DegradedHeat` state is gone (nothing degrades on heat any
  more); `DegradedSlow` stays, at p90 ≥ 170 ms. The `PerfMetrics` line's
  one-tile suffix reads "1 csempe" instead of "hővédelem" (nothing parses the
  suffix). `Termál:` still shows Android's thermal status — display only.
- Tests: `ThermalGuardTest` deleted; the thermal-status test block and the
  `recommendedFps` temperature argument removed from `Release270Test`.

**Risk:** the phone now runs both tiles and full boost regardless of heat.
2.11.0 was never canaried on a real phone either (FP32 instead of INT8). Watch
the battery temperature by hand on the demo phone; the metrics screens and the
`[METRIC] [PerfMetrics]` line still show it.

## Dead telemetry and dead code removed

- `metrics/PerfBreakdown.kt` deleted: it recorded capture/pack/infer/post stage
  timings on every analysed frame but had no UI consumer — only the
  `[METRIC] [Breakdown]` log line used it. The stage timers in
  `ScreenFrameProcessor` and `PreciseSpatialDetector` are removed with it.
- `ai/FramePolicy.kt` and `FramePolicyTest` deleted: `CaptureSize`,
  `ContentCrop`, `SkinGate`, `ScanPolicy`, `EngineChoice` and `TileCache` had
  no production caller since the 2.8.0 rework (superseded by `FrameTiling`,
  the change detector and `DetectionTuning`).

## Small hot-path savings

- `SafetyCascadeEngine.processFrame` builds the classification map only when a
  detection exists (most analysed frames end with none: no `associate`
  allocation on clean frames).
- The thermal guard's per-frame p90 sort disappeared with the guard itself.

## Kept deliberately

`PerformanceMonitor` + the `[METRIC] [PerfMetrics]` line, `DecisionLedger`
(the Decision Ledger screen), the detection log (off by default), Proof Room
and Integrity: these feed the demo screens, and their cost is negligible.
The overlay's per-mask list/set allocations stay: they only run when a mask
exists, and reusing them across frames would trade a microsecond for a race.

## Version

App 2.12.0 (versionCode 62), Wear 2.12.0 (versionCode 1062). Relay unchanged —
no relay deploy is needed for this version.
