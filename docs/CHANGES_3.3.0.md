# 3.3.0 — plates on the real display, tile reuse, the analysis never stops silently

versionCode 79 (Wear unchanged, 2.15.0 / 1067). Owner's request (2026-12-07): ship the faster and
more accurate detection of PR #27, left-align the name on onboarding, and make sure the model never
stops in the background.

Unchanged (owner decisions): the per-class threshold table, the 0.60 floor, the size rule, the 70 %
skin filter, the masked class set, the single model (`safeframe_vision_320.onnx`, same file and
SHA-256, licence files), 320x320 input, `setIntraOpNumThreads(2)`, no thermal guard, the lane lock
order. No wire, relay or iOS change. The website reads the version from the relay.

## 1. Plates on the real display (`CaptureMapping`)

The capture surface keeps its start-time portrait size while the system mirrors the whole real
display into it aspect-fit, so the frame is not the screen. Boxes are now mapped back to the real
display (AOSP 14 mirroring formula) before the plates are laid out. Offline (`tools/eval/geometry_eval.py`):
plate centre error in portrait 23–79 px → 0 px on four phone profiles; small boxes in the top 15 %
fully covered 0–12.5 % → 100 %; landscape plate coverage 0 % → 100 %.

## 2. A turned screen is analysed on its own band

In landscape only the band the screen occupies in the portrait capture is tiled. Synthetic face
test: found 70 % → 100 %, median score 0.37 → 0.72.

## 3. Tile reuse (`TileReuse`, `ChangeDetector.changedSince`)

When one tile's pixels have not changed since its lane last ran the model, that lane keeps its
candidates and only the other tile runs. Never both lanes, never a one-tile frame, never a result
older than 4 s, never while a weak box waits for its second look, never for a Proof Room photo; any
failure or reset clears the cache. Model runs (`tools/eval/tile_reuse_sim.py`): video in the top
third −48 %, typing −40 %, very slow scroll −22 %; normal scroll and still screens 0 %. The
`[PerfMetrics]` line ends with `Csempe-újra: N%`. Kill switch: `"tiles": 1` in the remote config.

## 4. Pinned input dimensions in the ONNX session

`setSymbolicDimensionValue` for batch/height/width (the file declares them free): the optimized
graph has 175 nodes instead of 258, outputs bit-identical. On a PC within noise; read the phone's
gain from the `[PerfMetrics]` latency.

## 5. A single tile never runs without a time limit (`LaneWorkers.runOne`)

A one-tile frame, and since tile reuse every frame where only one tile moved, ran inline on the
analysis thread with no time limit: one native run that never returned stopped the analysis for
good, with the notification still up. It now runs on its lane's worker with the same 2 s bounded
join as two tiles; a timeout fails closed and the next frames fail closed until the lane is free.

## 6. Prolonged failure covers the screen (`PolicyEngine.FAIL_CLOSED_BLOCK_MS`)

Before, a failing analysis held the last decision forever, so a screen with nothing masked at that
moment stayed open while the engine was blind (model gone and not reloading, a stuck run, repeated
ONNX errors). After 8 s without a single analysed frame the whole screen is covered ("A védelem
újraindul, egy pillanat") until a frame is analysed again; the normal block grace then lifts it.
This cover is not counted as covered content and never reported to the parent as an explicit image.

## 7. Nothing thrown on the capture path kills the process

The owner reported that the protection stopped by itself in the background while the phone was in
use. A crash of the process ends the screen capture, and only the child can allow it again. The
frame lane caught only `Exception`, so an `Error` (an `OutOfMemoryError` on a phone short of memory)
went uncaught and killed the process; so did anything thrown on the capture thread, on the model
loader thread and in the overlay's main-thread update. Now:
- `ScreenFrameProcessor.onImageAvailable` catches everything; a frame that failed between
  `beginProcessing` and the lane hand-off is released and `isProcessing` cleared (before, it could
  stay set and drop every later frame);
- the frame lane catches `Throwable` and counts the frame as a failed analysis (`failFrame`), so the
  fail-closed cover of §6 still comes;
- the model loader thread and `SafetyOverlayManager`'s posted update catch everything.

## 8. Asked again at once after a kill

When the system kills the process anyway (low memory, an OEM battery manager), the sticky
`UsageGuardService` is restarted with a null intent; it now shows the "allow screen capture"
reminder at once instead of after the 2-minute unprotected-use check or the 15-minute watchdog.
The capture itself cannot restart without the child (Android's single-use consent).

## 9. Onboarding name field

The name is typed left-aligned (`TextAlign.Start`), so the cursor starts at the left edge.

## Not measurable here

Phone p90 latency, battery temperature and drain: compare `[PerfMetrics]` (`Latency`, `p90`, `CPU`,
`Akku`, `Csempe-újra`) on 3.2.0 and 3.3.0 for video-on-top, typing and scrolling. The capture stop
on lock (Android 15 QPR1+) and OEM process kills are outside the app's control; 3.0.0's
`UnprotectedUseWatch` and the reminder still report them.
