# 3.2.1 — faster detection on the 3.2.0 rules, no 0.60 floor

`versionCode` 83 (Wear `1083`, `versionName` `"3.2.1"`). Built on the 3.2.0 commit `946ef24` (the
`develop` line before the 3.3.0 merge), not on `main` (3.1.1, 82) or `develop` (3.5.0, 81); 83 is
above both, so every phone updates without an uninstall.

Two kinds of change: the owner's decision to drop the 3.2.0 score floor, and everything from 3.3.0 /
3.4.0 (plus one new item) that makes detection faster without changing what is masked. No wire,
relay or iOS change; deploy order does not matter.

**Nothing here was measured on a phone** (the owner has none at the moment). Every number below is
from a PC (Ryzen, Windows, CPU EP), the JVM, or the x86_64 emulator figures 3.4.0 already recorded.
They show direction, not phone milliseconds. Check `[PerfMetrics]` (now with per-stage timing) and
the battery temperature on a canary before a full release (docs/PERF_BASELINE.md).

## 1. No 0.60 floor (owner's decision)

`MaskRules.MIN_MASK_SCORE` and `floorThreshold` are gone from `MaskRules.decide` and
`PreciseSpatialDetector.finish()`. The per-class thresholds decide again: explicit 0.30, exposed
breast/buttocks 0.32, male chest 0.50, belly 0.55; the size rule adds its +0.20 / 0.80 minimum on top
of those (a small box needs 0.52–0.75 again, not 0.80). Unchanged from 3.2.0: the 70 % skin-coloured
share (`SkinTone.ratioSkin`), `MASKED_CLASSES` (covered classes are not looked at), the size, shape,
huge, flat, edge and chrome rules, bare genitalia/anus ≥ 0.80 always masked, "2 of the last 3".

`LaneMerge.PORTRAIT_MAX_SCORE` (0.55) was dead code under the floor (the 3.2.0 audit: no candidate
could be under 0.60). Without the floor it works again exactly as until 3.1.0: a weak box over a face,
or a weak male chest / belly in the neck band under a face, is a portrait, not nudity.

Cost, measured on 150 generated harmless screens (`benign_eval.py`, single frames, no temporal
check): images with a false mask 2 → 9 (1.3 % → 6.0 %), all in the `skin_tone_shapes` (2 → 7) and
`torso_in_shirt` (0 → 2) types; masks by class: breast 1 → 1, buttocks 1 → 9. Scrolled sequences with
the temporal check (`confirm_sim.py`, 150 × 8 frames): false plates on 17 → 65 of 1 200
frames (1.4 % → 5.4 %), sequences with a plate 3 → 11 of 150 (window 1 and 2 alike; the rules set to
3.2.0 / 3.2.1 by hand, the script's own defaults are older). The other side (more true
masks between 0.30 and 0.60) cannot be measured here: no explicit image is used.
`benign_eval.py --skin-rule 3.2.1` is the new default; `--skin-rule 3.2` reproduces 3.2.0.

## 2. Speed items taken over from 3.3.0 / 3.4.0

Taken from the `agents/3.1-*` backports (the same code, already rebased away from 3.3.0's capture
changes) and from 3.3.0 `717cc06`, merged onto the 3.2.0 rules:

- **Row-bulk tile pack** (`TilePack`, 3.4.0 #6): three plane rows per pixel row, one bulk `put` each,
  tensor bit-identical (`TilePackTest`). Emulator (3.4.0): 5.2–9.1 ms → 0.51–0.65 ms per tile.
- **ONNX Runtime 1.23.2, model memory-mapped** (3.4.0 #4): `createSession(ByteBuffer)` on the mapped,
  uncompressed APK entry; SHA-256 pin on the mapped bytes. PC, two lanes in parallel, 2 × 150 pairs
  alternating runtimes: pair wall p50 17.78 → 15.22 ms (−14.4 %), p90 22.93 → 23.04 ms (+0.5 %, noise);
  outputs bit-identical on noise and on a screen-like input. APK cost (3.4.0): +5.4 MB release.
- **Pinned input dims** (3.3.0): batch/height/width fixed to 1/320/320 in the session. PC: optimized
  graph 264 → 175 nodes, pair p50 −2.4 % (inside PC noise), outputs bit-identical.
- **Trailing frame** (`FrameThrottle`, 3.4.0 #3): the last frame the FPS throttle drops is analysed
  once the interval has passed, so the final state of a burst of changes is never left unanalysed.
  This is a correctness fix that also removes the wait for the 4 s forced rescan.
- **Tile reuse** (`TileReuse`, `ChangeDetector.changedSince`, 3.3.0): on a two-tile frame where one
  tile's pixels did not move since its lane last ran, that lane keeps its candidates and only the
  other tile runs. Never both, never on a one-tile frame, never while a weak box waits for its second
  look, never older than 4 s, never in the Proof Room; any failure or reset drops the caches. Simulated
  (`tile_reuse_sim.py`): model runs −48 % with a video in the top third, −41 % typing, −24 % very slow
  scroll, 0 % normal scroll, still screen and a video in the middle. `"tiles": 1` in the remote config
  turns it off (one tile never reuses). `[PerfMetrics]` gains `Csempe-újra: N%`.
- **Bounded single-tile runs** (`LaneWorkers.runOne`, 3.3.0): a one-tile frame or a reused frame runs
  on its lane's worker with the same 2 s join as two tiles; inline it had no time limit. With it the
  3.3.0 fail-closed cover after 8 s of failed analysis and the `Throwable`-proof capture path (the
  3.2.0 audit counted these as protection fixes that belong with the faster paths).
- **Per-stage timing** (`StageTimes`, 3.4.0 #2): `[PerfMetrics]` ends with `Szakasz p50/p90 ms: Másol,
  Pakol0/1, ORT0/1, Utó, Overlay, UI`. It changes no behaviour; it is what the first phone
  measurement needs (docs/PERF_BASELINE.md, `tools/eval/accuracy_diff.py`).

## 3. New: score rows read in bulk (`OutputScan`)

`collectLane` read 2 face scores and 7 class scores per anchor with absolute `FloatBuffer.get(index)`
on the direct output buffer: 18 900 loads per tile, each class row visited 2 100 times. `OutputScan`
copies each needed row once with a bulk `get` into lane-owned arrays and reduces it there. Same face
score, best class and score bit for bit, including ties, zeros, negatives and NaN (`OutputScanTest`);
no allocation per frame. PC JVM: 17.7 µs → 10.6 µs per tile, i.e. nothing next to a model run; on ART,
where per-element direct-buffer access is costlier (the same pattern made the old pack 10× slower on
the emulator), the gain is expected to be larger but is not measured.

## 4. Capture side (MediaProjection)

Written in a separate session on `feat/3.2.1-capture` (four commits) and merged here; the 3.4.0
trailing frame, the 3.3.0 fail-closed cover texts and `StageTimes` were kept on top of it.

- **Compositor rate hint** (`CaptureSurfaceController`, `Surface.setFrameRate`, API 30+): the capture
  surface asks for 12 Hz at the default `ScanFrequency` (4 / 2 / 1 Hz for the parent's slower
  settings), above the 8 FPS analysis ceiling, so SurfaceFlinger does not composite the mirror at
  90–120 Hz for frames that are dropped anyway. Keyed to the parent's setting, not to the 2 FPS still
  mode, so motion after a still screen is not held back by the hint.
- **No surface while nothing is watched** (`setSurface(null)`): outside the parent's watched apps the
  VirtualDisplay is detached, only when usage access reports the app in front (otherwise it stays
  attached, fail closed). The foreground app is polled meanwhile; a watched app, lost usage access or
  any error re-attaches at once, and a watchdog nudges the surface once when no frame arrives within 200 ms of an attach.
- **`onCapturedContentResize`** (API 34+): a rotated or resized captured surface gets a new
  `ImageReader` of the new size, `ScreenFrameProcessor.updateDimensions` resizes the bitmap pool, and
  the next frame starts from a clean slate (same as an app change); a frame held from the old reader is
  dropped.
- **Fewer copies:** the capture width is rounded up to a multiple of 64 px (256-byte RGBA rows) with
  the height following the screen's aspect, so typical gralloc buffers arrive without row padding and
  the per-frame unpack copy disappears (`FrameCopy`; padded rows still work, through one reused
  buffer). The scale is unchanged (a third of the screen); a 1080 x 2400 screen now captures 384 x 853
  instead of 360 x 800, a few more pixels for the model, not fewer.
- **Zero-allocation analysis lane** (`FrameAnalysisLane`): one reusable thread instead of a coroutine
  launch per frame, bounded quiesce on release, `Throwable` isolation, 2 pooled bitmaps instead of 3.
  It reports when it is idle again, which wakes the held trailing frame.

Measured: unit tests only (`CaptureSurfaceControllerTest`, `FrameCopyTest`, `FrameAnalysisLaneTest`,
`CaptureMergeTest`); no PC number is meaningful for SurfaceFlinger or gralloc. **OEM behaviour is
unverified**: whether a vendor honours `setFrameRate` on a virtual display's surface, whether its
gralloc really gives padding-free rows at 64 px, and how `setSurface(null)` / re-attach and
`onCapturedContentResize` behave on Samsung, Xiaomi and other skins must be checked on phones.
`[PerfMetrics]` `Másol` (copy) and battery power are the numbers to watch.

## Left out, and why

- **Skin-density prefilter** (research report §3.2): not lossless under the current rules. Bare
  genitalia/anus ≥ 0.80 is masked whatever the colour, and a mostly gray box keeps its mask, so a
  tile with no skin-coloured window can still produce a mask; skipping its model run could lose it.
  Only the model knows the score, so no colour test can prove a run useless.
- **Change-driven region runs** beyond tile reuse (running the model on a smaller crop of the changed
  area): a crop changes the scale the model sees, so it gives different scores, not the same masks
  faster. Not provably safe without phone and real-content measurement.
- **Thread measurement on the two-lane pattern** (audit item 3): changes the chosen thread count per
  phone; can only be judged on a phone.
- **3.3.0 plates on the real display** (`CaptureMapping`) and the turned-screen band, **3.4.0 skin
  noise fix**, **XNNPACK switch**, **INT8**, **3.5.0 grid scheduler**, **LiteRT / model swap**: not
  speed items, or not measurable without a phone (task scope).

## Tests

`./gradlew testDebugUnitTest :core:test` green; new or ported: `Accuracy320Test` (per-class
thresholds, no floor), `OutputScanTest`, `TilePackTest`, `TileReuseTest`, `FrameThrottleTest`,
`StageTimesTest`, `LaneWorkersTest`, `PolicyEngineTest`, `ModelRuntimeTest`, and for the capture side
`CaptureSurfaceControllerTest`, `FrameCopyTest`, `FrameAnalysisLaneTest`, `CaptureMergeTest`. `:app:assembleDebug`
builds `SafeFrame-v3.2.1-debug.apk`.
