# 3.5.0 — grid scheduler with hot-zone tracking (shipped OFF, `"scheduler": 0`)

versionCode 81 (Wear unchanged). Relay 1.18.0 (docs/CHANGES_relay_1.18.0.md) serves the new
switch. Owner's request: analyse the live screen as a 2 x 4 grid, one region per analysis slot,
and come back more often where something was found. Owner's decision (2026-12-08): the grid
scheduler ships **default OFF** (`scheduler: 0`); every phone keeps the 3.4.0 whole-screen tile
path until the scheduler is switched on for canary phones from the relay.

Unchanged: per-class thresholds, the 0.60 floor, the 70 % skin minimum, the masked class set, the
size and shape rules, the single model `safeframe_vision_320.onnx` (same file and SHA-256), 320x320
input, `setIntraOpNumThreads(2)`, no thermal guard, the lane lock order, frame rates, the 8 s
fail-closed cover, `PlateMemory`, the Proof Room (a photo is always analysed whole). No wire,
pairing or iOS change. With `scheduler: 0` the detector takes exactly the 3.4.0 code path.

Not measurable here (no phone was connected): real ARM p90 per slot, battery draw, temperature,
live FPS. Measure on a canary with `"scheduler": 1` and compare `[PerfMetrics]` with 3.4.0
(docs/PERF_BASELINE.md) before switching it on more widely.

## The rule set (`GridScheduler`, core; `GridRegionState.kt`, app)

Regions: 8 cells (2 columns x 4 rows, `c1r1` .. `c2r4`) and 3 big tiles (full-width bands of two
rows: `big1-2`, `big2-3`, `big3-4`). Each region is scaled to the model's 320x320 input and runs on
lane 0 with the same 2 s bounded join as a one-tile frame (fail closed on a timeout); lane 1 stays
idle on this path. A landscape screen turns the grid, so a cell stays roughly square.

- **Search mode** (start, and after every reset): the fixed order c1r1..c1r4, c2r1..c2r4, big 1-2,
  big 2-3, big 3-4, repeated (11 slots a sweep).
- **Tracking mode**, entered by a cell result >= 0.60: that cell is hot (any number of cells can be
  hot). Every 2nd slot is a hot slot (the hot cells take turns); the others work through background
  rounds in which each direct neighbour of a hot cell runs once every 2 rounds and every other
  region, big tiles included, once every 4 rounds. A hot cell with 10 results under 0.60 in a row
  cools down. A big-tile hit during tracking does not change the mode.
- **Big-tile mode**, entered by a big-tile result >= 0.60 in search mode: the big tiles run in turn,
  starting after the one that hit; every 4th slot is a cell slot (the cells in turn), so each big
  tile runs every 4 slots and each cell at least every 32.
- **Back to search** at c1r1 after 60 s without any result >= 0.60 anywhere.
- **The score that counts** is the region's best candidate the mask rules would mask (class
  threshold with the 0.60 floor, size rule, shape, skin filter), weak ones still waiting for their
  confirmation included; a raw model score that the filters drop does not make a region hot.
- **Boxes per region** (`RegionBoard`): a region keeps its boxes until it is analysed again; a new
  look at an area replaces every box lying entirely inside it. The plate memory and the overlay take
  the board as before.
- **Temporal check per region** (`RegionTemporal`): a weak box is confirmed only by an earlier run
  of the same region, within the scheduler's revisit bound for that region times the slot interval
  (never less than the 3.4.0 4.5 s).
- **Full sweep after a change** (`GridSweep`): after a strong screen change every region is analysed
  once before a still screen may reuse the cached result (the 4 s rescan); a flat frame counts as
  looked at everywhere.
- `[PerfMetrics]` ends with `Rács: keres|követ|nagy, forró N, kör Nms` on the grid path and
  `Rács: ki` on the tile path.

## The remote switch and how to revert

`"scheduler"` in the relay's `config.json` (docs/RUNBOOK.md "Remote config"):

- `0` or no field (default): the 3.4.0 tile path.
- `1`: the grid scheduler, for canary phones.
- Anything else is refused by the relay; the app clamps any other value to 0.

Deploy relay 1.18.0 first: relay 1.17.2 refuses a `config.json` that contains the field
(`no_config`, phones keep their last config). To revert, set `"scheduler": 0` or remove the field;
the next config fetch switches the phone back, no APK needed. A switch either way starts the new
path from a clean state (boxes, hot cells, histories). Apps before 3.5.0 ignore the field.

## Measured (simulation, PC and emulator; harmless scenes and synthetic score maps only)

Tools: a Python port of the scheduler (checked against the Kotlin tests; the QA run's scratch
script, not in the repository),
`benign_eval.py --grid` (150 harmless screens, seed 2026), `skin_fairness.py`. Numbers after the
ticket E fixes; the 3.4.0 two-tile path analyses the whole screen every slot, so a new region is
seen in 1 slot (0.2 s at 5 FPS, 0.5 s at 2 FPS).

Time until a newly appearing region is first analysed (p50 / p90 / worst, slots and ms at 5 FPS):

| Scene | 3.5.0 grid (`scheduler: 1`) | 3.4.0 |
| --- | --- | --- |
| Search, visible to a cell or a big tile | 3 / 7 / 8 slots | 1 slot |
| Search, visible only to a cell or only to a big tile | 6 / 10 / 11 slots (1000 / 1800 / 2000 ms; 2.2 s when scrolling) | 1 slot (200 ms) |
| Static cut, cell-only box (any starting slot) | 700 / 1500 / 1700 ms (before the fix: worst 32.4 s) | 1 slot |
| 1 hot cell: the hot cell again | 1 / 2 / 2 slots (worst 400 ms) | 1 slot |
| 1 hot cell: another cell, cell-only | 10 / 22 / 26 slots (worst 5.2 s) | 1 slot |
| 3 hot cells: the hot cells again | 3 / 6 / 6 slots (worst 1.2 s) | 1 slot |
| 3 hot cells: another cell, cell-only | 7 / 13 / 24 slots (worst 4.8 s) | 1 slot |
| Big-tile mode: a big tile | 2 / 4 / 4 slots (worst 800 ms) | 1 slot |
| Big-tile mode: a cell-only box | 16 / 29 / 32 slots (worst 6.4 s; before the fix: unbounded) | 1 slot |

**Worst-case unmasked window** (a new box nobody has analysed yet): search **2.2 s** at 5 FPS
(5.5 s at 2 FPS); tracking **5.6 s** (28 slots, all cells hot; 14.0 s at 2 FPS); big-tile mode,
cell-only box **6.4 s** (16.0 s at 2 FPS, 17.5 s around the 60 s fallback). 3.4.0: 0.2 s at 5 FPS.
The detection delay in search mode is the cost of this release: up to 11x the 3.4.0 delay.

Model runs per second (8 FPS when scrolling, 5 FPS in brackets): scrolling 6.25 [5.00] vs 12.50
[10.00] for 3.4.0 (**−50 %**); a video in the top third 6.25 [5.00] vs 6.50 [5.25] (−4 %, 3.4.0's
tile reuse already skips the still half); a still screen 0.57 vs 0.53 (the sweep after a change).

Time per run (one 320x320 run on lane 0 instead of two parallel tiles):

- PC (Ryzen 5 5500, quiet machine, ABBA order, ORT on the PC, n = 200 a side, output bit-identical):
  p50 / p90 13.34 / 14.78 ms vs 14.95 / 17.02 ms for two lanes (−10.8 % / −13.1 %); half the
  CPU per slot.
- Emulator (x86_64, 4 vCPU, API 33, ORT 1.23.2, A1 B1 B2 A2): grid mean p50 / p90 44.65 / 78.52 ms
  vs 79.54 / 149.27 ms for 3.4.0. The two 3.4.0 runs differ by 2x (host 57–72 % busy), so read it
  as "one tile is cheaper", not as a phone number.

Harmless screens and skin swatches:

- `scheduler: 0`: 2/150 screens with a false mask (1.3 %), skin swatch misses 2.3 %: exactly 3.4.0.
- `scheduler: 1`: 3/150 screens with a false mask in some slot (2.0 %, one of them a strong
  immediate box in one cell that the whole-screen tiles do not produce), 3/150 false switches out of
  search mode (4/150 before the post-filter score), skin swatch misses 2.3 % (unchanged).

## Known open before `scheduler: 1` goes beyond canaries

- **Weak boxes when the frame rate drops** (measured in the re-test): the confirm window is the
  revisit bound times the last slot interval. When scrolling stops and the rate falls from 8 or
  5 FPS to 2 FPS, the window computed at the fast pace is too short for the slow revisit: a weak box
  in a big tile during tracking failed to confirm in 218/255 cases (8 → 5 → 2 FPS), a weak cell box
  in big-tile mode in 8/8. Strong boxes (and bare genitalia/anus >= 0.80) mask at once and are not
  affected. Fix: a floor on the slot interval.
- **"2 of the last 3" in the grid**: the run before last is checked against the same one-revisit
  window, so on slow revisits it acts as "2 of 2".
- The extra strong false mask on one harmless screen (above).

## Tests

`:app:testDebugUnitTest :core:test` green. New: `GridSchedulerTest` (core: order, modes, hot
cells, cool-down, big-tile cell slots, revisit bounds, no allocation) and `GridRegionStateTest`
(app: geometry, board, per-region confirm window, hot score, sweep, the switch and its clamp, the
Proof Room on the tile path). Relay: `test/releases.test.ts`
(both values served, five refused).
