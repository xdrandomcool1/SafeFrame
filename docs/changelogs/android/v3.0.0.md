# SafeFrame 3.0.0 (versionCode 76) + SafeFrame Szülő (iOS parent) 1.7.0 (build 10)

The code side of the OTIO research plan (the "SafeFrame kutatás: ellenőrzés és kiegészítés"
document, chapter 6): honest reporting when the protection is not running, calmer choices for the
child on a nudge and on a cover, and a "what now" card for the parent on every signal.
Detection, thresholds, size rule, skin filter, the model, the 320x320 letterbox, the thread count,
frame rate, logging, the wire protocol and the relay are unchanged: no relay deploy, works with
2.18.x / 2.19.x children and parents and relay 1.14.x / 1.15.x.

Why a major version: the child sees new choices on the keyboard and on every cover, and the parent
gets signals in a case that was silent before (phone in use after an unlock without protection).

## Unprotected use reaches the parent (Android 15 QPR1+ lock stop)

- Android 15 QPR1+ ends the screen capture when the phone locks, and only the person holding the
  phone can allow a new one. `MediaProjectionService` already reported a stop while the phone was in
  use (SCREEN_PROTECTION_OFF, HIGH) and stayed silent on a stop with the screen off, so a child who
  never allowed the capture again after an unlock went unreported (only "not running" in the
  heartbeat).
- New `core/family/UnprotectedUse.kt` (`UnprotectedUseWatch`, pure, `UnprotectedUseTest` 7 cases):
  the limit guard (`UsageGuardService`, 4 s ticks while the screen is on) feeds it; after **2
  minutes of screen-on use** without the protection the parent wants, one SCREEN_PROTECTION_OFF
  (MEDIUM) per episode, a fresh "allow screen capture" reminder for the child and an immediate
  sync. An episode ends when the protection runs again. A signal the capture service recorded for
  the same stop counts, so the parent is never told twice. Covers reboots and OEM kills too.
- Needs usage access (the guard only runs with it). Not measured on a phone: how long the phone is
  unprotected after an unlock on Android 14 vs 16 is still a phone measurement.

## Keyboard nudge: "Átírom" / "Mégis elküldöm" (+ Kék Vonal)

- The single "OK" became two choices. "Átírom" closes the nudge without acknowledging the text,
  so Enter on the same text shows it again (the gate now follows the acknowledgement, not the
  nudge's visibility). "Mégis elküldöm" acknowledges and, in a field the keyboard sends from
  (IME action SEND), sends; elsewhere the app's own send button works as before.
- Self-harm nudge: a "Kék Vonal hívása: 116-111" line that opens the dialer with the number filled
  in (ACTION_DIAL, no CALL_PHONE permission, nothing is dialled by itself).
- Unchanged: classification off the main thread, signals with category + severity only, nothing in
  password fields, no network.

## Covers: "Bezárom" / "Szólok valakinek"

- Long press on a plate: plates big enough for it get a second row, "Bezárom" (home screen) and
  "Szólok valakinek" (SafeFrame's "Ma" with SOS and Kék Vonal). Small plates keep the 2.8.0
  bubble. The plate still swallows every touch.
- Full-screen cover: a second, outlined button "Szólok valakinek" and one tappable line "Ha valami
  bánt: Kék Vonal, 116-111, ingyenes" (dialer). Static, nothing moves.

## Parent: what a signal means and what to do

- Android: tapping a signal row (Ma, Jelzések, Mai összefoglaló) opens `SignalGuideDialog`
  (`ui/parent/SignalGuide.kt`): what it means, 2–3 steps, one sentence to start the conversation,
  and that SafeFrame never sends the message or the picture. Text in `strings_v300.xml` (hu, en).
- iOS: `SignalLine` opens `SignalGuideSheet`; the text is `SafeFrameParentKit/Model/SignalGuide.swift`,
  the same Hungarian sentences as Android.
- Built from the category alone: no wire change. Tests: `SignalGuideTest` (JVM, reads
  `SignalGuide.kt` and both string files: every category, 2–3 steps, no placeholders, same keys in
  both languages) and `SignalGuideTests` (`swift test`).

## Not done here (owner decisions, see the PR)

Three frames instead of two for weak boxes, tiling changes, INT8 / XNNPACK, the covered classes
masking, the per-app rule wording, the model licence (AGPL-3.0) and a signal when the child
switches keyboards were left as they are.

## Not tested here

No phone and no Android SDK in the cloud session: the app module is compiled and unit-tested by
`android-check.yml`, the iOS kit by `ios-parent-ipa.yml` (`swift test`). The UI (nudge buttons,
plate bubble, full-screen cover, guide dialog / sheet) was not seen on a device. Wear is unchanged
(stays 2.15.0 / 1067).
