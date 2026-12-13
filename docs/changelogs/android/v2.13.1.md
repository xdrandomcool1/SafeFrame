# SafeFrame 2.13.1: fixes for the parallel tiles

A patch for the 2.13.0 parallel-tile path (docs/CHANGES_2.13.0.md). Thresholds, the size and skin
rules, `TemporalConfirm`, `FrameTiling`, the letterbox, the NMS, the mask rules, the detection log
and the Decision Ledger output have not changed. There is still one model
(`models/nudenet_320n.onnx`, FP32, SHA-256 pinned) and still no thermal guard. 2.13.1 changes how
the two tiles are scheduled and how the shared lanes are locked, and nothing else in the detector.

## What changed

### B1: tile-pool threads leaked (`PreciseSpatialDetector.close()`)
2.13.0 created a fixed 2-thread pool for each detector and never shut it down. Every capture
restart (`MediaProjectionService`) and every new Proof Room detector (`DetectorLab`) left two
daemon threads behind. The pool is gone. In its place, `ai/LaneWorkers.kt` runs one reusable
worker thread per lane. `close()` first waits (up to 2 s) for any lane task that is still
running, then stops the workers. It recycles the letterbox bitmaps only when nothing can still be
drawing into them. A closed detector can still be used: its next two-tile frame starts new
workers.

### B2: `ModelRuntime.invalidate()` could close a session in the middle of a run
The lane locks are now `ReentrantLock`s. Every path that creates or closes a session
(`ensureLoaded`, `invalidate`, `releaseIfIdle`, `shutdown`) takes them in one fixed order: lane 0,
then lane 1, then the `ModelRuntime` monitor, each with a bounded wait. If a lane stays busy,
`invalidate` closes nothing and returns `false`. The detector's self-heal then tries again on its
next failure. A detector only ever holds one lane lock at a time, so the fixed order cannot
deadlock (tested with two concurrent healers).

### B3: the tile join had no timeout
`LaneWorkers.runAll` waits at most `TILE_JOIN_TIMEOUT_MS` = 2 s, the same ceiling as the release
path in `ScreenFrameProcessor`. On a timeout the frame fails closed: the policy keeps the existing
masks. Later frames also fail closed at once until the stuck lane task returns, so a lane's
scratch is never used by two frames together. The self-heal never invalidates while one of its
own lane tasks is still running.

### B4: allocations on the hot path
2.13.0 allocated an `ArrayList<Future>`, a capturing lambda, a `FutureTask` and an executor queue
node on every two-tile frame. Now the per-frame parameters (offX/offY/spanX/spanY/admitLow, the
bitmap, the geometry) are fields that detect() sets before it starts the workers. The handoff
between threads is a counter and two flag arrays under one monitor (`wait`/`notifyAll`), so a
two-tile frame allocates nothing.

### B5: tests
- `ModelRuntimeTest` covers lane build, memo hit, miss, foreign key and broken memo, a refused
  model, lane 1 failing, the pinned-output fallback, invalidate under a busy lane, concurrent
  invalidates, shutdown and `releaseIfIdle`. To make this testable on the JVM, the ONNX Runtime
  calls now sit behind `SessionFactory`/`LaneSession` (`OrtSessionFactory` keeps the exact session
  options and the SHA-256 pin) and the memo behind `MemoStore`.
- `LaneMergeTest` covers the merge, which moved from the private `mergeLanes` to `ai/LaneMerge.kt`
  with the same logic: the face dedupe across the tile overlap, the portrait rule using the other
  tile's face, the 0.55 and bare-explicit exemptions, the neck band, and the replace-the-weakest
  cap.
- `LaneWorkersTest` covers parallelism, a failing lane, a timeout followed by a busy answer and
  then recovery, a late task not counting toward a newer call, `close()` waiting for a running
  task, a bounded `close()` with a stuck task, 10 start/stop cycles leaving no threads, reuse
  after close, and 200 frames on the same two threads.

### B6: logcat
`AppLogger`'s own error paths called `Log.e` directly, in release builds too. They now go through
`internalError()`, which logs only when `BuildConfig.DEBUG` is true. As a safety net,
`app/proguard-rules.pro` strips `Log.v/d/w/e/wtf` and `isLoggable` from release and universal
builds. `Log.i` stays because AppLogger prints the `[METRIC] [PerfMetrics]` lines through it.

### Found while fixing B2: the padding shared between detectors went stale
The lanes' input buffers are shared by every detector instance. The letterbox gray padding was
rewritten only when the detector's OWN geometry changed. So a Proof Room photo with a different
layout, or the warm-up pattern written during a reload, could leave its pixels in the padding of
the live frames. This bug existed since 2.8.0, when the buffers became process-wide. Each lane
now records which layout its padding was written for (`ModelRuntime.preparePadding`, called
inside the lane lock), and a reload clears that record.

### Build scripts
`file("Z:/APKs")` failed the Gradle configuration on Linux and macOS ("Cannot convert URL"),
because Gradle reads `Z:` as a URL scheme. The scripts now use `File("Z:/APKs")`. On Windows the
behaviour is the same. Elsewhere the Z: copy is skipped, so the APK copy still happens only in
`gradle/rotate-signing.gradle`, after signing.

## Not changed / still open
- The phone-side `p90` of the parallel tiles is still unmeasured. Judge the 2.13.x canary by the
  `[METRIC] [PerfMetrics]` line before and after, on the same phone (docs/RUNBOOK.md "Canary
  release").
- Battery temperature: there is no guard, so watch it by hand.

## Version

App 2.13.1 (versionCode 64), Wear 2.13.1 (versionCode 1064). Relay unchanged.
