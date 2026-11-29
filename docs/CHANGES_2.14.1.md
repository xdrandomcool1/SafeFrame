# SafeFrame 2.14.1: robustness fixes

Fourteen defects found by a four-way code review (detection hot path, services/lifecycle, wire
parity, wear/limits). No behaviour changes on purpose: every fix restores what the code already
intended. Relay unchanged, protocol unchanged.

## Family sync (the safety-critical channel)

- **`SyncEngine.pull`: one malformed relay row no longer wedges the family cursor.** The row
  loop parsed `cursor`/`envelope` with throwing getters outside any catch, and the cursor was
  persisted only after the loop — a single bad row meant every later pull threw at the same
  place forever: no SOS, no heartbeat, no limits, retried every round indefinitely. A bad row
  is skipped now (same policy as an undecryptable envelope), good rows still deliver, and a
  full page without a usable cursor breaks out instead of looping (`core/sync/SyncEngine.kt`,
  tests: `SyncEngineRobustnessTest`).
- **`FileSyncStore.load` drops a damaged outbox row** instead of throwing on every later
  `send`/`flush` (a truncated `outbox.json` used to silence the whole engine).
- **A 2xx with a non-JSON body is a `RelayException(…,"parse")`** in `RelayApi.call`: raw
  `JSONException` is not an `IOException`, so a proxy interstitial used to escape `flush`'s
  catch and kill the sync worker / push path.
- **`FamilySync.runSync` wraps `flush` in `runCatching`** like it already wrapped `pull`.

## Detection hot path

- **`TemporalConfirm.MAX_GAP_MS` 2500 → 4500 ms.** The 2.8.0 forced rescan on a static screen
  is 4 s; 2.5 s meant every analysed static frame wiped the temporal history, so a weak
  detection (score under threshold + margin) was never confirmed while the screen was still —
  exactly the borderline-content case the check exists for. The slowest parent scan frequency
  (LOW, 2 s) stays under the new gap.
- **`PreciseSpatialDetector.detect` is `@Synchronized` on both overloads.** Only the lab
  (Proof Room) overload was; `close()` could then free the lane bitmaps mid-frame on the live
  path and NPE a lane worker.
- **`ScreenFrameProcessor` drops the frame when the image copy fails** instead of analysing
  the pooled bitmap's previous pixels as the current screen (and advancing the throttle).

## Limits and enforcement

- **The daily limit keeps applying inside an app open longer than 5 minutes.**
  `UsageGuardService` read the foreground app from `queryEvents(now - 5 min, now)`; in one app
  older than that no new `ACTIVITY_RESUMED` event lands, the window goes empty and every check
  silently skipped — the daily limit, downtime, "Szünet" and category blocks stopped applying
  to the app already on screen until the child switched apps. The guard now remembers the last
  resolved app (cleared when the screen goes off).
- **The streak counts calendar days, not 24-hour steps** (`LimitPolicy.streak`): on the
  25-hour DST day `now - back*24h` lands on the same date twice and judges a day by the wrong
  day's limit.
- **The parent mirrors the child's heartbeat limit fields coerced** like `parseLimits`
  coerces `limits_update`: a buggy or tampered child build cannot wedge the mirror with
  absurd `limitMinutes`/`pauseUntil`/`bedtimeFrom` values.
- **The watch's bedtime chip expires after the same 16 hours** the phone's
  `LimitPolicy.isDowntime` enforces, instead of staying "Alvásidő" until the next push.

## Keyboard and DNS

- **The keyboard no longer crashes when the nudge fires without an input view** (selection
  moved with the IME hidden, hardware keyboard): `onAssessed` touched the never-created
  `nudgeText` and killed the whole IME process. The signal is still recorded; only the nudge
  UI is skipped.
- **Backspace auto-repeat stops when its key is gone** (input view rebuilt mid-hold used to
  keep deleting one character every 60 ms from whatever editor was current).
- **A failed `protect()` no longer aborts both DNS resolvers** — the loop continues to the
  second server instead of dropping the lookup.

## Lifecycle

## Examined and left as is

- `DetectionTuning.clamped` allows `smallBoxBoost`/`tinyBoxMinScore` 0: a remote 0 makes
  small/tiny boxes mask at the *bare* threshold — stricter masking, more false positives, but
  the protection never weakens (the dangerous direction is the max side, which is already
  capped). The 0 end stays a documented lever.

## Versions

App 2.14.1 (versionCode 66), Wear 2.14.1 (versionCode 1066). Relay unchanged.

## Follow-ups (found, deliberately not in this release)

- Per-lane `taskBitmap` handoff instead of shared fields (late lane worker NPE, fail-closed),
- `ModelRuntime.invalidate` zeroing the borrow counter while a Proof Room detector holds one
  (consequence-free today; nothing calls `releaseIfIdle` in production),
- capture teardown running on the main thread can block up to ~4 s behind a stuck inference.
