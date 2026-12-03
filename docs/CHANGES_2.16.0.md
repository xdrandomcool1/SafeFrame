# SafeFrame 2.16.0: the app looks like the website (forest style, motion)

The owner asked for the phone app to look and feel like the redesigned site
(safeframe.csg.technology, `SafeFrame-Backend/web/`), with a lot of premium motion. Android only:
`versionCode` 68, `versionName` 2.16.0. Wear, iOS, the relay and the website are unchanged.

**Unchanged:** detection, thresholds, the model, frame rate, `ScreenFrameProcessor` and the
capture hot path, every service, overlay behaviour (only colours and the font of the plates
changed), protection logic, `sync/FamilyActions.kt` bodies, privacy, logging, strings and
language behaviour. No feature was added or removed; every screen and action is reachable as
before. No new third-party dependency.

## 1. Look

The 2.0 "burner" style (night navy, blue curtain, Instrument Serif, white pills, coral) is gone.
See docs/DESIGN_SYSTEM.md for the tokens.

- **Colour:** near-black forest page (`#0E1310` → `#121914`), forest cards with a hairline,
  off-white text, sand light, sage for "on", terracotta (`#C96F4F`) as the one accent; the primary
  action is a terracotta pill (`#A8543A`, text 4.9 : 1). Sand "paper" cards are the light moments:
  the child's day ring, the selected role, the time request, signals, the recovery code, the QR.
- **Type:** Inter (variable) everywhere, tight heavy headlines (650, −0.045 em); Anton only for big
  figures and the `SAFEFRAME` wordmark; JetBrains Mono kept for codes. Instrument Serif removed.
- **Imagery** from the site's own files: the sandstone arch, olive-branch shadow, sand swirl, film
  grain, the hero feed (`res/drawable-nodpi/sf_*.webp`, `sf_grain.png`).
- **Hero:** the welcome step shows the arch with the phone rising into it; on the phone the site's
  feed plays and the opaque plate sweeps over one picture (`ProtectionPreview`). The block screen
  uses the arch too.
- Spinners are replaced by `SettlingDots`; dialogs (update prompt) and sheets are custom surface
  cards; the PIN pad has hairline keys and terracotta dots.
- Keyboard: new light (sand) and dark (forest) palettes and a terracotta action key — layout,
  logic and safety path unchanged. Mask plate / full-screen block view: Inter, off-white ink,
  terracotta rule (visuals only). Widget, launcher backgrounds, `sf_accent`: the new colours.
- Pairing without the camera permission now shows a still viewfinder (decoration only) where the
  scanner would be, instead of an empty page.

## 2. Motion

One rule replaces "no animated decoration": **nothing loops**. Every animation ends within a few
seconds or follows a finger or the scroll position (`ui/components/Motion.kt`).

| Moment | What moves |
| --- | --- |
| Every screen | Headline words rise in one by one; blocks rise 22 dp and fade in, 55 ms apart (one `EntranceClock` per screen, ≤ 3.6 s) |
| Welcome / block screen | Arch rises with its glow, phone rises, one light sheen (AGSL on Android 13+, gradient before); sand drifts through the beam for 5.2 s; plate sweeps, shield pops (tap to replay) |
| Tabs | Fade-through with a slight scale and slide in the tab's direction; the tab pill springs to the new tab |
| Rings, figures, bars | The time arc sweeps in, minutes count up, week bars grow one after another, progress fills |
| Success (setup done, paired, time approved) | `SuccessMark`: ring draws, check writes in, sand bursts; a success haptic on pairing |
| Press | Buttons, keys, tiles, role cards sink on a spring; the selected role card lifts |
| Scroll | Header moves slower and fades; branch shadow parallax; compact bar fades in; the Settings wordmark assembles |
| Back on sub-pages | Predictive back: the page shrinks and slides with the gesture |
| Waiting | `SettlingDots` breathe for 6 s, then rest |

Reduced motion: `rememberReduceMotion()` is true with "Remove animations" **or battery saver**;
then entrances, sand, sheen, sweeps and count-ups show their final state at once and swaps are a
150 ms fade. Ambient clocks run only while the screen is RESUMED. Animated values are read in
`graphicsLayer` / draw lambdas; static layers are cached; particles use preallocated arrays, so
nothing is allocated per frame.

## 3. Performance and the screen protection

- With usage access the protection never analyses the app's own screens:
  `ScreenFrameProcessor.isWatched` is `foreground != ownPackage && protection.watches(foreground)`;
  the frame is acquired and closed at once. Cost per changed frame: one ImageReader callback, and
  the usage-stats poll stays throttled (`ForegroundAppTracker.POLL_MS` 1500 ms, idle 3000 ms).
- Without usage access the foreground is unknown, `watches(null)` is true (fail closed) and the
  app's own screens are analysed like any other. Motion would raise the capture rate (5 → 8 FPS
  boost), so every effect settles: after at most ~5 s the window is still, the change detector sees
  static frames, the capture drops to 2 FPS and inference is skipped.
- Not measured on a physical phone (the task forbade installing on phones). Check the
  `[METRIC] [PerfMetrics]` lines and the battery temperature on a canary.

## 4. Assets and licences

Nothing was downloaded. Inter and Anton were converted locally from the site's own WOFF files
(OFL; `assets/licenses/OFL-inter.txt`, `OFL-anton.txt`); `OFL-instrumentserif.txt` and the
Instrument Serif fonts were removed. The images are the site's own files, re-encoded. No photos of
children.

## 5. Verification

- Unit tests: `:app:testDebugUnitTest`, 192 tests, 0 failures.
- Lint: 5 errors, all pre-existing in lines this change did not touch — `MissingPermission`
  (MediaProjectionService.kt:288, SyncNotifications.kt:159), `UnsafeOptInUsageError`
  (PairingScreens.kt, `QrScanner`), `RememberReturnType` (TuningSheet.kt:171),
  `MissingTranslation` (`app_name`, "en").
- Emulator (API 33, Pixel 7 profile, Hungarian): onboarding, pairing, parent Today / Location /
  Limits / Agreement / Settings, child Today / Agreement / Transparency, the parent-unlock PIN, the
  keyboard and reduced motion. Screenshots: `docs/screenshots/2.16.0/` (gitignored, local only).
- Not seen on a device: the block screen (activity not exported), the update prompt, the mask and
  full-screen plates, the widget, the approve-time success moment.
