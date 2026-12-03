# SafeFrame 2.16.1: crash hotfix for 2.16.0 (hardening)

2.16.0 (versionCode 68) crash-looped on the owner's POCO X8 Pro (Xiaomi HyperOS, MediaTek) with
"SafeFrame keeps stopping". No stack trace from the phone was available. 2.16.1 (versionCode 69)
fixes the one crash found in the 2.16.0 code and puts a safe fallback on every other
device-dependent path that 2.16.0 added. Android only; Wear, iOS, the relay and the website are
unchanged. Detection, thresholds, the model, services, overlay behaviour, sync bodies, privacy and
logging are unchanged.

**Not reproduced.** The crash did not happen on the emulator (API 33 x86_64, the only system image
installed): fresh install, upgrade from 2.15.0 with an onboarded child state, the minified build
through every screen of both roles, 13 screen densities. There is no API 35/36 image and no ARM
device to test on. So this release removes every crash we could find or imagine in the 2.16.0 code;
it does not prove which one hit the phone. Ask for `filesDir/crash_log.txt` (Settings, Diagnostics)
if it happens again.

## 1. Found: the welcome preview's photo crop could throw (fixed)

`ProtectionPreview` crops the site's feed photo like CSS `object-fit: cover`:
`sw = rect.width / (rect.width / iw)`, then `coerceIn(0f, iw - sw)`. With float rounding `sw` can
come out one step *larger* than the image (`iw - sw = -1.5e-5`), and Kotlin's `coerceIn` then
throws `IllegalArgumentException: Cannot coerce value to an empty range` while drawing. Whether it
happens depends on the tile size, which follows the phone's screen width and density: in a sweep of
tile sizes about 13 % hit it (`CoverCropTest` reproduces it with the 2.16.0 expression). It draws
on the **welcome step** (every launch until onboarding is done) and on the parent's **AI protection**
page. Not hit on the emulator's sizes. Fix: the crop is clamped to the image and empty sizes draw
nothing (`coverSourceLength`, `coverOffset`).

## 2. Hardened (no failure seen, safe fallback added)

- **Fonts never crash the UI.** Compose 1.6.6 throws `IllegalStateException("Unable to load font")`
  from every `Text` when a `Blocking` font fails to load (checked in the library bytecode). Inter,
  Anton and JetBrains Mono now use `FontLoadingStrategy.OptionalLocal`: a font that fails falls back
  to the system font. Where the fonts load, nothing changes.
- **AGSL sheen** (welcome step and block screen, Android 13+): errors while drawing switch it to the
  gradient for good. A crash-loop breaker covers native GPU-driver failures that cannot be caught:
  a flag is written before the first AGSL sweep and confirmed after it finishes; if the process died
  in between, every later sweep uses the gradient (`SheenGuard`, prefs `sf_ui_guard`).
- **Full-screen block overlay:** `Typeface.create` and `Paint.fontVariationSettings` are guarded; on
  any failure it draws with the system font.
- **Battery-saver watch** (`rememberReduceMotion`): 2.16.0 registered and unregistered a broadcast
  receiver for every button, tile and key on screen (a binder call each, on the main thread). Now
  one receiver on the application context, registered once.

## 3. Also

- **The last crash is now readable on the phone.** The app always wrote it to
  `filesDir/crash_log.txt`, but nothing showed it. Settings → Ellenőrzés → "copy report" now adds
  its first 40 lines (stack trace only, no family content).
- Welcome step: the top edge of the points card no longer shows as a hard sliver above the
  "Get started" button. `edgeFade` has a fully hidden `bottomClear` zone (30 dp) under a 76 dp
  fade, and the page ends with room after the card, so it is fully visible when scrolled.

## 4. Verification

- Unit tests: `:app:testDebugUnitTest` 195 tests, 0 failures (new: `CoverCropTest`, which also
  shows the 2.16.0 expression throwing).
- Lint: the same 5 pre-existing errors as 2.16.0 (`MissingPermission` ×2, `UnsafeOptInUsageError`
  in `QrScanner`, `RememberReturnType` in TuningSheet.kt, `MissingTranslation` for `app_name`);
  none in code this release touched.
- Emulator, API 33 x86_64 (the only system image installed; no API 35/36, no ARM):
  - published 2.16.0 universal: upgrade from 2.15.0 with an onboarded child (usage access,
    overlay, notifications, location, SafeFrame keyboard active), `MY_PACKAGE_REPLACED`, app,
    keyboard: no crash; fresh install at 13 densities (360–500 dpi, 1220×2712): no crash.
  - a temporary R8-minified debuggable build (release rules, demo mode; removed again) through
    every tab and sub-page of both roles (≈80 taps), the block screen for all five reasons and the
    AI protection page: no crash.
  - signed 2.16.1 universal: upgrade from 2.16.0 with an onboarded child state
    (`MY_PACKAGE_REPLACED` → `UsageGuardService` started, pairing screen, keyboard in another app)
    and a fresh install (welcome step): crash buffer empty.
- Not verified: Android 15/16, HyperOS, a MediaTek/Mali GPU, the capture with the mask and
  full-screen overlays, the widget, the self-update from 2.16.0 to 2.16.1 through the relay (the
  relay hands out the arm-only APK, which the x86_64 emulator refuses).