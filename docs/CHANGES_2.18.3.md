# SafeFrame 2.18.3 (versionCode 74) — the plate stays put on a still screen

Android only, built on 2.18.2. Relay 1.14.1 only makes the two new tuning fields settable from
`config.json` (docs/CHANGES_relay_1.14.1.md); the app works the same on 1.14.0. Plan and
measurements: the project plan "Álló képernyő: maradjon a fekete lap ott, ahová a rendszer feltette"
(2026-12-04); this file is the record.

## The bug

The screen capture records our own black plates. On the frame after a plate appeared the model saw
black where the content was, found nothing, and after the grace windows (`DebounceFilter` 1 s, then
`PLATE_EXPIRY_MS` 1 s) the plate came down. The content showed for a frame or two, the model found
it again, and the loop started over: on a still screen about **28 flashes and ~7 s of visible
content per minute** (timeline simulation of the 2.18.2 logic). A weak detection (under its
threshold + `confirmMargin`) was worse: after the plate came down, the first look could not confirm
it (the previous analysed frame was the covered one), the next frame was identical, so the cached
result hid it until the **4 s forced rescan**. `ai/PlateMemory.kt` was written for exactly this in
the family line (2.6.0) but was never wired after the 2.10.1 port (GEMINI.md §17).

Measured with the real model on harmless generated screens only (`tools/eval/benign_eval.py`'s
generator, images in memory, every detection a false positive): 0 of 67 masked boxes were found
again under their own plate, and 0 of 67 under a plate 15 % smaller than the box. The model is
deterministic on identical pixels (40/40). So the plate cannot be kept by tuning the model or its
thresholds; the hold has to be decided outside the model.

## What changed

1. **Plate memory wired** (`SafetyCascadeEngine.processFrame` → `PlateMemory.merge`). A masked box
   the model no longer sees stays masked while (a) the frame is black inside it (our plate is on
   it), (b) no scene cut happened (≥ 60 % of the change blocks changed), (c) the model confirmed it
   less than `holdMaxMs` ago (default 30 s), and (d) **new**: the ring just outside its plate still
   looks the same (24 luma samples, mean difference ≤ `ringTolerance`, default 8). (a) is nearly
   always true — our plate is black — so (d) is what releases a plate at once when a carousel swaps
   the picture or the page scrolls a little; then the ordinary detection decides again, as before.
   Too few usable ring samples (black bars, other plates) decide nothing and the hold stays, bounded
   by (b) and (c). An app change and a blank frame clear the memory; a failed inference leaves it.
2. **Our own plate appearing is not a change.** The overlay publishes its plate windows
   (`SafetyOverlayManager.plateRegions`, a new array only when a plate came, went or moved); the
   `ChangeDetector` leaves those pixels (plus one low-res pixel) out of the change score. A plate
   going away is still a change. Without plates the score is computed exactly as before.
3. **The second look comes on the next frame.** When a frame held back a weak box
   (`SKIP_UNCONFIRMED`), `PreciseSpatialDetector.pendingConfirmation` makes the cascade analyse the
   next frame instead of reusing the cached result. At most one extra inference per such box.
4. **Tuning** (`DetectionTuning`, remote `config.json`): `holdMaxMs` 0…120000 (0 = 2.18.2
   behaviour, the kill switch), `ringTolerance` 2…32. Class thresholds, size/skin/shape rules,
   `TemporalConfirm`, tiling, letterbox, threads: unchanged.

Simulated effect on a still screen (strong detection, per minute): flashes 28 → 1, visible content
7.3 s → 0.6 s, model runs 57 → 16. Weak detection: first cover 4.1 s → 0.2 s, visible content
40 s → 0.7 s. After a scene cut or a carousel swap the plate leaves in ~1.9 s (2.18.2: ~1.2 s).

## Costs and risks (honest)

- **Not tried on a real phone.** Everything above is unit tests, a timeline simulation and
  real-model runs on a PC. Phone-side latency, battery and the ring rule in real apps are unmeasured.
- If only the part under the plate changes and nothing around it (a small GIF on a still page), the
  plate stays up to `holdMaxMs` (30 s) over content that may be harmless: over-blocking, the safe
  direction.
- Video around a plate keeps changing the ring, so there the hold ends and 2.18.2 behaviour stays.
- **Going back without an APK:** `"holdMaxMs": 0` in `releases/config.json` (relay 1.14.1+) turns
  the plate memory, the plate exemption and the ring off within an hour (the app's next config
  fetch). Item 3 stays (it only ever analyses more).

## Tests

`StillScreenHoldTest` (14: ring hold/release, unreadable ring, hold time, no allocation on a clean
screen, plate lookup, change detector exemption and scene-cut share, tuning clamp and parse), plus
the existing `PlateMemoryTest`. Relay: `releases.test.ts` (serves and limits the two fields). See
the PR for what was run where.
