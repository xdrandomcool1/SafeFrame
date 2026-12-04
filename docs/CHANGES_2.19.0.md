# SafeFrame 2.19.0 (versionCode 75) + SafeFrame Szülő (iOS parent) 1.6.0 (build 6)

A UI release for the parent apps: a day summary, motion on state changes, honest empty and offline
states. Detection, thresholds, model, frame rate, protection logic, privacy, logging, the wire
protocol and the relay are unchanged: no relay deploy, works with 2.18.x children and relay 1.14.x.

## Mai összefoglaló (day summary)

- Model: `core/family/DaySummary.kt` (Android) and `SafeFrameParentKit/Model/DaySummary.swift`
  (iOS), the same rules on both: today's signals by severity and the newest one, today's time
  requests by outcome (approved, declined, waiting, expired = stale or marked expired), the minutes
  granted today (granted minutes win over the asked ones), used minutes, today's limit with the
  bonus and the minutes left. Everything comes from data the phone already holds; no new message.
- Honesty: the cover count is null when the child's phone does not report it (older app), never 0;
  no daily limit is null minutes left, never 0. A day with no signal, no request and no cover is
  `quiet` and is said as "Nyugodt nap", not shown as an empty card.
- Android: `DaySummaryCard` replaces the 2.10 `DailyDigestCard` body on "Ma" (three figures that
  count up once – covers, time requests, minutes left – and one line), and opens
  `DaySummaryScreen` (protection, today's signals, requests by outcome, screen time with a bar).
- iOS: `DaySummaryCard` on "Ma" (after the quick actions) and `DaySummaryScreen`
  (`Route.daySummary`, `-sfPage daySummary`).
- Tests: `DaySummaryTest` (4, JVM) and `DaySummaryTests` (4, `swift test`) with the same cases.

## Motion (the 2.16 rule: nothing loops)

| Where | What moves | Reduced motion / battery saver |
| --- | --- | --- |
| Android "Ma" sub-pages (pairing, every signal, day summary) | `subPageTransform`: the page comes in from the side and fades up, the old one sinks back; back reverses it (≈ 0.4 s) | 150 ms cross-fade |
| Android time request card | fades in and the space opens when it arrives, closes once answered (`statusSwapTransform`) | 150 ms cross-fade, height jumps |
| Android protection status at the top of "Ma" | off / stopped / not known / running swap in place | 150 ms cross-fade |
| Android offline row | unfolds / folds (`cardEnter` / `cardExit`) | 150 ms fade |
| Day summary figures (both) | count up once (1.1–1.2 s) | final values at once |
| iOS SOS, request, protection alert, offline cards | move in from the top / scale out (existing springs) | now a 0.15 s cross-fade (before 1.6.0 they moved even with Reduce Motion) |

## Empty and error states

- "Ma" on Android: `OfflineNotice` when this phone has no validated internet (default-network
  callback, errs towards "online"): what the parent changes goes out with the next connection.
- "Ma" on iOS: `OfflineNotice` when the last sync could not reach the relay (`model.offline`), with
  the time of the last successful sync.
- Day summary page: each section has its own calm empty state (no signals today, no time requests
  today, no daily limit) instead of rows of zeros.

## iOS fixes

- `sfPageBackground` sets `scrollEdgeEffectStyle(.hard, for: .top)`: scrolled cards no longer show
  faintly through the small inline title (Ma, Védelem, Korlátok).
- "A gyerek telefonja": the status word ("Rendben", "Hiányzik", "Nincs adat") keeps its line; the
  long title wraps instead.

## CI

- `.github/workflows/android-check.yml`: `:core:test :app:testDebugUnitTest :app:compileDebugKotlin
  :wear:compileDebugKotlin` on `claude/**` pushes that touch `SafeFrame-Android/`, so a branch can
  be compiled without a local Android SDK. No signing, no APK, no secrets.
- `tools/screens/ios_screens.py`: screenshots 15 (day summary) and 79 (day summary at AX L).

## Verification status

- See the pull request for what ran. Not tested here: the Android UI on a phone or emulator
  (compiled only), the iOS UI rendered (only the screenshot workflow shows it), the scroll edge
  fix on a real iPhone, battery/temperature impact (UI only, every effect settles).

## iOS parent 1.6.1 (after the 1.6.0 simulator screenshots)

The 1.6.0 IPA shipped as build 7 (the CI run number overrides `CURRENT_PROJECT_VERSION`). The
screenshot run of 1.6.0 showed, and 1.6.1 fixes:

| Screen | Defect | Fix |
| --- | --- | --- |
| 10 Ma | The day summary's three figures sat at different heights; the minutes used Inter, the counts Anton | Top-aligned; all three are Anton numerals (minutes as a plain number, label "perc maradt mára"); the accent bar keeps its place when unused |
| 10 / 70 Ma, demo banner | The SOS chip read "SOS SOS" (the `sos` symbol is the letters) | `hand.raised.fill` |
| 53 A gyerek telefonja, vége | `LabeledContent` put "Rendben ✓" on its own line under the icon of a long row | A plain row: the title wraps, the status word stays on the right |
| 15 Mai összefoglaló | The protection section had only the cover count | "Védelem a gyerek telefonján": fut / leállt / ki van kapcsolva / még nem jelentett (never "off" for not reported) |

Android 2.19.0 is unchanged.
