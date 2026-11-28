# SafeFrame 2.14.0: feedback motion

Three short, one-shot animations that answer a tap or a state change. The idea comes from the
buttons on amicro.dev; the code is native Compose, with no new dependency.

Built on 2.13.1 (the parallel-tile fix), so it carries that patch too.

## What changed

- `QuickTile`: the icon morphs when it changes (pause and play, moon and sun).
- `PinPad`: a rejected PIN shakes the dots and the message once. The new `errorCount` parameter
  makes a second identical wrong PIN shake again.
- `CopyButton` (new): after a copy it shows a check and the "copied" text for 1.5 s and announces
  it through a live region. It replaces the Toast on the fingerprint and diagnostics copy buttons.
- `rememberReduceMotion` moved to `ui/components/Motion.kt`. With "Remove animations" on, the
  swaps are a 150 ms fade and the PIN does not shake.
- `docs/DESIGN_SYSTEM.md` has a "Feedback motion" section.

## Unchanged

Detection, thresholds, frame rate, relay protocol.

## Versions

App 2.14.0 (versionCode 65), Wear 2.14.0 (versionCode 1065). Relay unchanged.
