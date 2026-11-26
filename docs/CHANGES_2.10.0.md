# SafeFrame 2.10.0 — the competition build: provable protection

Deploy order: **relay first, then the app.** The app does not need the new relay, but the new
`/status` document and the download counter only exist after the relay is updated.

This release adds no new detection rule and changes no threshold. Its whole purpose is that the
protection the app already runs can be **checked on stage**, by someone who does not trust it.

## The claim, and why this release exists

SafeFrame's promise is that screen content never leaves the child's phone. That promise is true
today and completely unverifiable from the outside: the detector's decision numbers are computed
and thrown away, and the only visible artefact of the engine is a black rectangle.

A competition is judged in minutes, by people who cannot tell a real on-device detector from a
nice animation. So 2.10.0 makes the claim checkable instead of asserted:

- **Proof Room** — pick a photo, the real model runs on it, and every candidate box is drawn with
  the numbers that decided it.
- **Decision Ledger** — every decision the live detector made today, one glyph each, with its
  reason. Local only, never uploaded.
- **Integrity screen** — which model file is running, its SHA-256, and how many bytes left this
  phone today, measured.

## App 2.10.0 (versionCode 59)

### The engine change that makes the Proof Room possible

- `PreciseSpatialDetector.detect(bitmap, lab)` — a second entry point that keeps the decision trace
  instead of discarding it. Lab mode diverges from the live path in exactly three ways, each of
  them required: it never writes the detection log (a photo is not a screen and must not pollute the
  tuning statistics), it never touches the temporal-confirm history (that belongs to the live
  screen, and a photo confirming or poisoning a live box would change real masking), and it admits
  candidates below the class threshold (the point of the screen is to show the skips).
- `ModelRuntime.inferenceLock` — the input/output tensors are process-wide, so exactly one thread
  may pack, run and read them at a time. The live capture path and the Proof Room both take this
  lock around a whole tile. Uncontended it costs nothing measurable; contended, the frame waits
  instead of reading a half-written tensor. This was the blocking constraint that parked the
  Proof Room in 2.8.0.
- `ai/Explanation.kt` — `BoxExplanation` and the decision-code → token mapping. The tokens are the
  same strings the detection log sends to the relay, so a number in the Proof Room means the same
  thing in the server report.
- `ai/DetectorLab.kt` — decodes a picked image straight into memory (long side capped at 1600 px),
  analyses it, and drops it. No cache file, no upload, no pixel data in any log.
- `telemetry/DecisionLedger.kt` — an always-on, in-memory ring of live decisions. It is the
  deliberate opposite of `DetectionLog`: no enable flag, no upload path, no persistence. The
  counters die with the process.

### The screens

- **Proof Room** (`ui/parent/ProofRoomScreen.kt`): offline badge from the real
  `ConnectivityManager` state, image picker, boxes drawn over the photo (coral = masked, grey =
  skipped), a detail line per selected box (`BREAST · score 0.31 · kell 0.32 → below`), a summary
  strip, a skip histogram, and a shareable plain-text receipt.
- **Decision Ledger** (`ui/parent/LedgerScreen.kt`): today's headline figures, the wall of glyphs,
  and the "why did it say no" bars.
- **Integrity** (`ui/parent/IntegrityScreen.kt`): model fingerprint with SHA-256 verification,
  the egress meter from `TrafficStats`, the list of message types the app can send, and an honest
  known-issues list.
- All three open from **Beállítások → Bizonyíték**, behind the parent PIN.

### Parent and child experience

- `TodayScreen` now leads with protection health and a one-sentence summary of the day. The
  weekly report gained a plain-text share (`weeklyReportText`, a pure function, unit-tested).
- `DailyDigestCard` answers "what happened today" in at most three lines. It omits any line whose
  data does not exist rather than inventing a zero.
- The child's side explains itself: a "protected" pill that says what the phone actually does, a
  no-shame mask explanation, and an `AskForPassSheet` built on the existing time-request flow
  (no wire change).

### Mask geometry (engine only, not drawn)

- `ai/MaskOutline.kt` — a shape-following outline for a masked box, computed from the same skin
  predicate the detector already uses. Marching squares over a 12x12 skin grid of the box, largest
  4-connected region only, normalized to 0..1. Deterministic, allocation-bounded, no Android types.
- `ai/BoxSmoothing.kt` — per-class temporal smoothing so masks stop jittering.

**Neither is wired into the live masking path, and that is deliberate.**
`MaskPlateView` is one opaque window per plate, sized to its box, with `setWillNotDraw(true)` and a
black background — a single opaque compositor pass. Drawing a polygon needs `onDraw` with a path,
which forfeits that optimisation and changes the `FLAG_SECURE` and touch behaviour. Worse,
`BoxSmoothing` glides a mask toward its new box, so during fast movement a smoothed mask can lag
behind the body and uncover content for a frame. That is a masking-behaviour change and needs a
phone measurement before it ships — it is not an integration detail.

Both are built and unit-tested (9 + 6 tests) so the work is not lost, and `GEMINI.md` §16 records
the constraint. See "Open decision for the owner" below.

### Tests

36 new JVM tests: `ExplanationTest` (13), `MaskOutlineTest` (9), `BoxSmoothingTest` (6),
`DecisionLedgerTest` (8). No instrumentation test was added.

## Relay 1.10.0

- **Download counter** (`src/downloads.ts`) — counts the APK endpoints by channel, persisted
  atomically next to the manifest, memory-first so a download never waits on disk. The page says so
  plainly when the counter is unavailable rather than showing a fabricated number.
- **`GET /status`** (`src/status.ts`) — uptime, version, latest published version, universal/canary
  presence, download count. No secrets, no family data, no device identifiers.
- **Retention page** (`web/adatvedelem.html`) — what the relay stores and what it never stores,
  matching `docs/PRIVACY.md`.
- Tests: `test/relay-status.test.ts` (13). Relay suite 102 → 126 passing.

## What this release does NOT do

- No threshold change, no new masking rule, no battery or thermal behaviour change.
- The 2.8.0 rules (`SKIP_HUGE`, `SKIP_ASPECT`, `SKIP_FLAT`, `SKIP_EDGE`, `SKIP_CHROME`) remain
  default-OFF and unmeasured on a phone. The Proof Room shows what the engine decides with the
  settings it actually has — it does not turn anything on.
- No cloud detection, no screenshot upload, no keylogger, no message reading. The Integrity screen
  states this; the code already did.

## Open decision for the owner

Shape-following masks need the overlay to become one full-screen translucent window instead of N
opaque per-box windows, and mask smoothing needs a phone measurement (a gliding mask can lag behind
a moving body and uncover it for a frame). `MaskOutline` and `BoxSmoothing` are built and tested, but
wiring them is a separate, measured change — do not ship it without a phone test of the latency, the
touch behaviour and the uncover risk.
