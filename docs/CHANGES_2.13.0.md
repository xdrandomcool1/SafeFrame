# SafeFrame 2.13.0 — the two tiles run in parallel

Until 2.12.0 the two tiles of a frame ran one after another on one session
(`ModelRuntime.inferenceLock` around pack + run + collect): a tall frame cost
two sequential inference runs (~35-50 ms each on a phone), and at the 8 FPS
motion boost the 125 ms frame interval left the analysis lane busy most of the
time, so scrolling frames could be dropped as busy. The owner asked for
parallel tiles ("gyorsabban felismerhetne, akár görgetésnél").

Measured on a desktop CPU (ORT 1.31, 320x320, phone-like thread settings —
2 intra-op threads, spinning off): two tiles sequential 31.5 ms, two sessions
in parallel 17.2 ms, batch-2 on one session 30.4 ms (no win), and with all
cores per session the parallel pair was WORSE than sequential (thread
oversubscription). So 2.13.0 builds TWO sessions, one per tile, each with the
memoized thread count.

## What changed

### `ai/ModelRuntime.kt`
- `ModelRuntime` holds `lanes`: 2 `Lane` objects. Each lane owns its session,
  its pinned input/output tensors and their direct buffers, and its own lock
  (`ModelRuntime.laneLock(i)`), which guards pack + run + collect for exactly
  one tile.
- `ModelRuntime.run()` is now `runLane(index)`; `resetPadding()` takes the lane
  index; the memoized thread count applies to every lane. Both lanes are built
  and warmed at load time; `invalidate`/`shutdown` drop both. On a memo miss
  the winning measurement session is adopted as lane 0 as-is, so still only one
  extra session is built.
- The single `inferenceLock` is gone: two detector instances (live capture and
  a Proof Room photo) serialize per lane, so they can never interleave on one
  lane's buffers.

### `ai/PreciseSpatialDetector.kt`
- Each tile lane (`TileLane`) owns its letterbox bitmap, packed pixels and
  candidate/face scratch. For a two-tile frame `detect()` submits one task per
  tile to a 2-thread pool; each task does reset-padding (when the geometry
  changed) + pack + run + collect entirely inside its lane lock. Single-tile
  frames run inline, no pool hop.
- `collectLane` writes the lane scratch; the portrait false-alarm check moved
  into `mergeLanes`, which runs on the analysis thread after both tasks joined:
  it needs the faces of BOTH tiles (a portrait's face and the sensitive box can
  sit in different tiles). Faces merge in tile order with the same dedupe; the
  merged candidates go through the same replace-the-weakest cap at
  MAX_CANDIDATES, so `finish`, the NMS, the mask rules, the detection log and
  the Decision Ledger are unchanged.
- The letterbox geometry is prepared once per frame (both tiles share their
  dimensions); each lane resets its own padding inside its lock on a change.

### Kept exactly the same
Thresholds, size/skin rules, `TemporalConfirm`, `FrameTiling` geometry and tile
rects, the letterbox, MAX_CANDIDATES/MAX_FACES semantics, the detection log and
Decision Ledger output, the fail-closed path and the self-heal — which now
waits for both lane tasks before it may close the sessions (a session is never
closed mid-run).

## Cost and risk

- RAM: one more optimized session (~tens of MB) and one more scratch set
  (~80 KB). Threads: 2 sessions x memoized threads run at the same instant
  during a two-tile frame — higher peak power for a shorter time, the same
  total work per frame. **There is no thermal guard since 2.12.0**, so watch
  the battery temperature on the phone (PerfMetrics line, Metrics screen).
- Per-frame allocations: one lambda + FutureTask per submitted tile task (a
  few hundred bytes, at most 8 Hz, only on frames that reach the model).
  Static screens never reach this path.
- The phone-side win is NOT yet measured: the PC numbers say the structure
  scales, but big.LITTLE scheduling may put the second session on small cores.
  The `p90` in the `[METRIC] [PerfMetrics]` line before/after on the same
  phone is the verdict (canary first, docs/RUNBOOK.md "Canary release").

## Version

App 2.13.0 (versionCode 63), Wear 2.13.0 (versionCode 1063). Relay unchanged.
