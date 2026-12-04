# 3.1.0 — fairer skin filter, "2 of the last 3" confirmation (relay 1.16.0)

versionCode 77 (Wear unchanged). Owner's brief (2026-12-04): improve detection accuracy and cut
false alarms while keeping the most protection; the owner left the detector decisions to the
assistant ("csinálja azt, ami a legjobb"). Both changes only ever *add* masks compared to 3.0.0,
and each has a remote kill switch that restores the exact 3.0.0 decisions:
`{"skinRule": 1, "confirmWindow": 1}` in `config.json` (relay 1.16.0+).

Unchanged: class thresholds, the size/shape/huge/flat/edge/chrome rules, `confirmMargin`, the
single model (`safeframe_vision_320.onnx`, FP32, SHA-256 pinned, licence files), 320x320
letterbox, two tiles, `setIntraOpNumThreads(2)`, no thermal guard, lane lock order, plate memory.
No wire change, no iOS change.

## 1. Fair skin share (`SkinTone.ratioFair`, default; `skinRule`)

**Problem found.** The skin filter drops a box the model flagged when it holds too little skin
colour. Its skin test is a fixed YCbCr box plus the 2.8.0 chroma gate, so it does not recognise
the lightest and the darkest skin tones: on synthetic Monk Skin Tone swatches (two thirds of a box,
10 backgrounds, 6 light levels, 4 colour casts, noise) **29 % of correct boxes were dropped, about
half for MST 1–2 and 9–10**; in plain neutral light MST 9 was dropped 68 % and MST 1 70 %
(`tools/eval/skin_fairness.py`). A dropped box is a missed mask, and it hit some children's
screens far more than others.

**Change.** Only colour that is *clearly not skin* counts against a box: the share is now
"samples that are not confidently non-skin" (skin, dark skin, gray and undecided samples all
count; saturated non-skin colours such as a blue or red shirt, sky, grass do not). A new dark-skin
test (`SkinTone.isDarkSkin`: warm channel order, chroma relative to brightness, hue 4–52°, luma
12–99) also recognises skin in shade. Black-and-white boxes still answer -1 (colour decides
nothing, the mask stays).

**Measured (here, synthetic only).**
- Wrongly dropped correct boxes: 29.2 % → 2.7 % (all lights and casts), 0 % in neutral light for
  every Monk tone. What is left: MST 1–2 under strong cool or magenta light.
- Clearly non-skin boxes (blue/red/green/orange/purple/teal shirt, sky) are still dropped 100 %.
- False masks on harmless generated screens (`benign_eval.py`, 150 screens each look: plain, gray,
  sepia, warm, cool, inverted, rotated 90°, dim): identical to 3.0.0 except +1 mask on the
  inverted set (1 of 1 200). The PR gate stays 10.7 % (limit 13 %). 600 plain screens: 0 extra.

## 2. "2 of the last 3" (`TemporalConfirm` window 2, default; `confirmWindow`)

**Problem found.** A weak detection (under threshold + 0.15) needed a box of the same body part
on the *previous* analysed frame. A borderline image whose score dips under the threshold on
every other frame (hit, miss, hit, miss) was never masked.

**Change.** Either of the two previous analysed frames (each within the 4.5 s gap) may confirm.
Strong detections and bare genitalia/anus ≥ 0.80 are still masked at once; a detection seen on
consecutive frames is masked exactly as early as before. A third set of fixed arrays rotates in
`end()`: no per-frame allocation.

**Latency (Monte Carlo, `tools/eval/confirm_sim.py`, 5 FPS, 700 ms plate persistence).** For a weak
true detection seen on a frame with probability p: p = 1.0 first plate 200 ms both;
p = 0.7 median 400 ms both, p90 1 000 → 800 ms, covered time 83 → 91 %; p = 0.5 median 600 →
400 ms, covered 57 → 72 %; p = 0.3 median 1 800 → 1 200 ms, covered 26 → 39 %. At 8 FPS the
steps are 125 ms; at the parent's slowest scan frequency (one frame per 2 s) each frame step is 2 s.

**False plates.** 150 harmless screens scrolled over 8 frames (0–45 px per frame, sensor noise):
plates on 61 of 1 200 frames instead of 60, the same 9 sequences (IoU match only; the app also
matches scrolled boxes, in both rules).

## Looked at and not changed (with reasons)

- **Covered classes (fürdőruha, fehérnemű).** Kept masking (0.35/0.38). Dropping them would remove
  protection from lingerie and see-through content; the trade-off cannot be measured without
  explicit or near-explicit images, which we do not collect, download or generate.
- **Two overlapping tiles for small images.** Already in place since 2.4.0 (parallel since 2.13.0).
  A third whole-frame or finer tiling pass costs one more inference per frame and its benefit on
  small explicit thumbnails cannot be measured without positive images.
- **INT8 / XNNPACK.** INT8 may only return as one static QDQ model with per-class score agreement
  against FP32; that agreement needs positive (explicit) calibration images, so it cannot be
  verified here — skipped. XNNPACK changes speed, not scores; the switch stays off until a phone
  measurement (PC numbers do not prove phone p90 or temperature).
- **Rotation, dark mode, black-and-white.** Measured on the false-mask side only (above): rotated,
  inverted, gray and sepia harmless screens do not mask more than plain ones. Whether the model
  still *finds* rotated or inverted explicit content cannot be measured without such images.
  Android's colour inversion, grayscale and Night Light are display transforms; whether the
  MediaProjection capture includes them is not verified on a phone.

## Not measured here

Phone p90, battery temperature and real-screen behaviour: the new skin share reads the same 144
samples per box as before (no new allocation; a few integer compares more per sample), the
temporal check scans at most 64 more boxes per weak detection. Emulator or PC results do not prove
phone performance. Check `[METRIC] [PerfMetrics]` on a canary, and the detection log `k` field,
which from 3.1.0 is the fair share (debug label "bőr" too).

Tests: `Accuracy310Test` (Monk swatches, dark-skin test, clothing still dropped, -1 kept, 2-of-3,
gap and reset, defaults and kill switches); relay `releases.test.ts` (1.16.0 fields and limits).
