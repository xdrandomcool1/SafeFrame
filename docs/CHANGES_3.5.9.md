# 3.5.9 — three-square scheduler on by default, scroll mode, stacked precise plates

versionCode 87 (Wear unchanged, 1082). Relay unchanged: the live relay 1.18.0 already serves the
`scheduler` field, so `"scheduler": 0` in config.json is the kill switch back to the whole-screen
tile path without a new APK.

This release brings `main` back onto the 3.2.0–3.5.0 line (`develop`): the 3.1.1 reverts on
`main` are undone by the merge, so 3.5.9 contains everything from 3.2.0, 3.3.0, 3.4.0 and 3.5.0
(docs/CHANGES_3.2.0.md … docs/CHANGES_3.5.0.md) plus the changes below.

## Detection

- **Grid scheduler on by default** (`DetectionTuning.scheduler` = `SCHEDULER_GRID`). The live
  screen is analysed as 3 big overlapping squares plus 8 small high-resolution squares
  (`GridRegions.BIG_COUNT` = 3, `SMALL_COUNT` = 8) driven by `GridScheduler.nextPair`. The old
  2 x 4 cell grid is gone. The Proof Room still analyses a photo whole.
- **Scroll / motion mode** (`SafetyCascadeEngine`, `ChangeDetector.lastFrameBroadScroll`,
  `lastStrongBlockMask`): while the screen scrolls broadly only the 3 big squares follow up, and
  the policy lays out at most 6 larger merged shields (`PolicyEngine.SCROLL_MAX_REGIONS`, merge gap
  `SCROLL_MERGE_GAP_SHARE` 0.065, extra padding `scrollPadX/Y`, +16 px). Locally moving zones are
  tracked as a 64-bit 8 x 8 block mask (`movingBlockMask`). 320 ms after the last motion
  (`SCROLL_HOLD_MS`) the mode refines back into precise small boxes and the small squares are
  swept again (`modeRefined`).
- **Scene cut** (`sceneCut`, `SCENE_CUT_STRONG_SHARE` 0.35): on a fast swipe or page switch the
  old plates drop at once and the grace latch is not carried into the new scene.
- **Size rule loosened**: small box below 0.2 % of the screen (was 1 %) needs +0.10 (was +0.20);
  tiny box below 0.05 % (was 0.3 %) needs at least 0.65 (was 0.80). Smaller detections are masked
  more readily.
- **Skin halo** bands (top, bottom, sides) are carried per candidate (`CandidateSet.haloTop/
  haloBottom/haloSide`) for covered-swimwear vs clothing gating.

## Plates

- Up to 28 stacked plates per frame (`MaskMerge.MAX_REGIONS`, was 3); tighter merge gap
  (`MERGE_GAP_SHARE` 0.012, was 0.03); duplicate removal only at IoU > 0.65 or overlap > 0.80.
- Tighter proportional margins (`PolicyEngine.padding`); the strict profile's nudity /
  explicit `paddingPx` is 8 (was 60).
- Full-screen dense cover counts the real union of plates (`unionCoverage`, 16 x 32 grid), so
  stacked plates no longer double-count.
- `DebounceFilter` pairs detections to plates globally (closest pair first); persistence 400 ms
  (was 1000 ms), match distance 86 px (was 300). `MASK_GRACE_MS` 450 ms (was 1000 ms).
- When a plate lifts, the next frame is analysed at once (`onPlateRemoved`).

## Capture and frame rate

- The capture surface uses the real display size including system bars (`getRealSize`).
- Frame rates 4 / 10 / 15 FPS (still / default / motion boost; was 2 / 5 / 8). No motion boost in
  battery saver or on low battery without charging. Expect higher battery use than 3.5.0.
- Still-screen follow-ups finish the remaining squares and weak-box confirmations on the last
  captured image (`ScreenFrameProcessor.onFollowUpReady`), cancelled by any newer frame.

## Not measured here

No phone was connected: real ARM latency, battery draw, temperature and live FPS were not
measured. Watch `[PerfMetrics]` and the battery temperature on the first phones. If the scheduler
misbehaves, set `"scheduler": 0` on the relay.
