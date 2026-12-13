# SafeFrame Szülő (iOS parent) 1.4.0 — native rework

Version 1.4.0, `CFBundleVersion` 4 (1.3.0 shipped as build 1, below 1.2.0's build 2; build 3 was
the first 1.4.0 build, before the screenshot fixes below; 4 is above every build that was ever
installed). Bundle id, wire protocol, relay and Android side unchanged:
works with Android 2.17.0 children exactly like 1.3.0. `SafeFrameParentKit` is untouched
(`swift test`: 47/47).

This is a UI release. The owner installed 1.3.0 on an iPhone and rejected it; this release rebuilds
every screen on native iOS structure (HIG, NavigationStack, lists, sheets, system controls, Liquid
Glass) and keeps the forest identity of the site and the Android app.

## What was wrong with 1.3.0 (evidence from the 1.3.0 source and IPA)

| Problem | Evidence |
| --- | --- |
| No real navigation | No `NavigationStack`, `NavigationLink`, `TabView` or `toolbar` anywhere. Sub-pages were swapped with `if` state inside each screen: no back swipe, no navigation bar. `TabbedApp` switched tabs with a `switch`, so every tab change destroyed that tab's sub-page and scroll position. |
| Content under the Dynamic Island | The hand-made header lived inside the `ScrollView` with only a 20 pt edge fade; content scrolled under the status bar and the island. |
| Hand-made tab bar | A custom bar in a `VStack` below the content, not the system tab bar (no Liquid Glass, no minimise, no badges, no VoiceOver tab semantics). |
| No Dynamic Type | Every font was `Font.custom(..., fixedSize:)`. `.weight()` on the variable Inter file was never verified to pick a weight. |
| Broken hero geometry | The "Ma" hero put a 196 pt sand disc in an arch about 205 pt wide whose opening is about 119 pt: the disc covered both legs of the arch. |
| Android controls on iOS | Hand-rolled switch, "Material radio button" and "Material checkbox" views; custom sheets with a fake grabber, a fixed `.height(380)` and an opaque `presentationBackground` that removed the system glass. |
| Information architecture | AI protection (the product's core) was a sub-page under Korlátok; the agreement was a top-level tab. |
| Noise | A "Miért nem takart?" section of six rows that all said "nincs adat"; the README claimed Swift Charts while the chart was drawn with `Canvas`. |
| Prompt at first launch | The notification permission dialog appeared on the welcome screen, before the parent knew what the app was. |
| Build number | `CFBundleVersion` 1, lower than the 1.2.0 build (2). |

The bundle itself was fine: the 1.3.0 IPA contains `inter.ttf`, `anton.ttf`, `jetbrains_mono.ttf`,
`sf_arch.webp`, `sf_branch.webp`, `sf_grain.png`, `AppIcon.png`; `UIAppFonts`, the camera and
Face ID strings, background fetch and the `safeframe` URL scheme are in Info.plist; the PostScript
names match the code. The asset-catalog `Icons/sf.*` image sets were unused (and not compiled by
xtool); they are deleted.

## Structure (new)

- `MainTabs` (`Screens/RootView.swift`): the system `TabView` with five tabs, each its own
  `NavigationStack(path:)` kept in `AppModel`, so state survives tab changes:
  **Ma** (badge: unread signals) · **Hol van?** · **Védelem** (new tab) · **Korlátok** ·
  **Beállítások** (badge: things only the child's phone can fix). The tab bar minimises on scroll.
- `Route` enum for every sub-page (signals, agreement, allowed apps, watched apps, child's phone,
  pairing status, PIN change, notifications, connection); `AppModel.open(_:)` jumps to any of them.
- The agreement moved under **Korlátok** (a link at the end); AI protection is now a tab.
- Large titles in Inter (`SfFont.styleNavigationBars()`), subtitles via `navigationSubtitle`.

## Screens

- **Welcome** (`WelcomeScreen.swift`): the arch with the shield inside its opening (the plate
  sweeps once), the Anton wordmark, a short feature card, the two actions pinned to the bottom
  safe area ("Párosítás QR-kóddal", "Kipróbálom bemutató módban"). No permission prompt here; it is
  asked after pairing or when the demo starts.
- **Unlock** (`UnlockScreen.swift`): shield, title, `PinPad` (iOS passcode layout, glass circle
  keys in one `GlassEffectContainer`, terracotta dots, one shake on a wrong PIN), Face ID button.
- **Ma**: SOS and time request as sand cards at the top, a protection alert only when protection is
  off or stopped, the day card (ring, count-up minutes, mode line, facts in a flow layout), quick
  actions (+15, Szünet menu, Alvásidő), the child's phone alerts, signals, the week chart (Swift
  Charts, with a share link). Pull to refresh. The child menu (avatar) in the toolbar holds the
  demo actions. `ApproveRequestSheet` is a real sheet (fraction detents, system grabber and glass).
- **Hol van?**: one list: map section (avatar pin, accuracy circle, motion capsule), facts, places
  with swipe to delete and "Otthon / Iskola itt van" quick adds.
- **Védelem** (`ProtectionScreen.swift`): a sand hero with the protection preview, applied/pending
  status, on/off, scan frequency and family DNS as inline pickers, "Minden app" or a picked set
  (`WatchedAppsScreen`, searchable). The six "nincs adat" rows are gone.
- **Korlátok**: applied/pending, daily limit as a stepper with quick chips, weekend limit, bedtime
  and school time with compact time pickers (debounced, committed on leave), paused and blocked
  categories as checkmark lists, always-allowed apps, age presets in a sheet, the agreement link.
- **Beállítások**: child (name, the child's phone with an "N teendő" count), this iPhone
  (notifications, vibration, PIN change, lock), connection and pairing, wipe / exit demo with a
  confirmation dialog, version footer.
- **A gyerek telefonja**: system toggles for the four `child_settings` switches (disabled for a
  child older than 2.17.0) and the device checklist (ok / needs action / not reported).
- **Pairing**: a navigation stack titled by step; scanner card, paste-link fallback, `PinPad`,
  the four emoji pop in, success mark, clear failure state. `PairingFlow` logic unchanged.

All actions and message bodies are the 1.3.0 ones (`AppModel`: answer, quick, updateLimits,
updateProtection, updateChildSettings, helloIfDue, requestAppList, …).

## Design system on iOS

- Colours: the `SfPalette` of the site; list rows on `row` (`#1A231D`, 92 %), sand paper cards for
  the "light moments" (`sfPaper`, light colour scheme inside), one terracotta primary action.
- Buttons: `PrimaryButton` / `SecondaryButton` are Liquid Glass (`.glassProminent` / `.glass`)
  only in a bar that floats over the content (`sfButtonSurface = .bar`: the welcome actions, the
  agreement's "Elfogadom" bar) and on the lock screen's keypad. Everywhere in the content, on
  sheets and on sand cards they are bordered prominent / bordered (`.content`, the default).
  The Ma quick actions are `SfTile`s (forest fill, hairline), not glass.
- Type: Inter variable through a `UIFontDescriptor` with explicit `wght` / `opsz` axes, scaled with
  Dynamic Type via `UIFontMetrics` (capped at ×1.6 for display sizes); Anton for figures and the
  wordmark; JetBrains Mono for codes. Body text uses the system text styles in Inter.
- Glass rules followed: system components first (tab bar, navigation bar, sheets, menus, toolbars
  adopt glass by themselves); no glass inside scrolling content (the scroll edge effect blurs
  content under the navigation bar but not glass, so glass collided with the title); the PIN keys
  share one `GlassEffectContainer` whose spacing (2) is smaller than their gap.
- Layout at large text: `AdaptiveStack` lays side-by-side content out vertically at the
  accessibility sizes (demo banner buttons, day card, time request, quick actions, week figures,
  protection hero); `FlowLayout` wraps chips and wraps an item wider than the line.

## Motion (nothing loops)

Each effect plays once or follows touch/scroll; Reduce Motion or Low Power Mode
(`MotionPolicy`) shows the final state.

| Moment | What moves |
| --- | --- |
| Arch stage (welcome) | The arch rises with its glow (1.1 s); the plate sweeps over the shield once |
| Blocks | `sfReveal`: rise and fade, 70 ms apart, max 8 steps (0.8 s each) |
| Ring, minutes, week | Ring sweeps once, minutes count up (1.2 s), bars grow once |
| Scrolling | `scrollTransition` settle on the signals and week cards; the tab bar minimises |
| Values | `contentTransition(.numericText)` on figures, symbol replace/bounce (non-repeating) |
| PIN | Dots fill on a spring; wrong PIN shakes once (0.43 s keyframes) |
| Pairing done | `SuccessMark` (ring and check, 1 s) |

## Build and screenshots

- `xtool/build.sh` now takes `CFBundleVersion` from `CURRENT_PROJECT_VERSION` in `project.yml`
  (override: `SF_BUILD_NUMBER`). Unsigned IPA: `SafeFrame-Parent-iOS-v1.4.0.ipa` (repository root,
  gitignored).
- Launch arguments for simulator screenshots (`AppModel.applyLaunchRoute`): `-sfDemo YES`,
  `-sfTab <name>`, `-sfPage <route>`, `-sfSheet request`, `-sfLock YES`, `-sfScrollBottom YES`
  (`ScreenshotScroll`: after 2.5 s and 4 s every visible UIKit scroll view, Lists included, is
  scrolled to its end; it does nothing without the argument).
- `.github/workflows/ios-parent-screens.yml` + `tools/screens/ios_screens.py`: builds the app for
  the simulator on `macos-26` (no signing), waits 75 s after boot for the system's first-minute
  banners, and captures 35 screens (31 in demo mode; the welcome and pairing ones without),
  nine of them at the accessibility text size AX L, as the `ios-screens` artifact. Runs on push to `feat/ios-rework` or
  `ci/ios-screens/**`, or by hand.

## Screenshot run 1 (build 3, CI run 47138756459) and the fixes in build 4

The first simulator run (iPhone Pro, iOS 26 SDK, Xcode on `macos-26`) compiled and showed:

| Screen | Defect | Fix |
| --- | --- | --- |
| 00 Welcome | The two bottom buttons floated over the feature list with no backing; text ran through them | `safeAreaBar` (system edge effect) plus a forest fade behind the buttons |
| 01 Welcome, scrolled | The wordmark ran under the status bar and the Dynamic Island (no navigation bar, so no edge effect) | `StatusBarScrim`, a forest fade the height of the status bar |
| 13 Ma, scrolled | The collapsed "Ma" title sat on the quick-action buttons: glass in the content is not blurred by the scroll edge effect | No glass in the content: quick actions are `SfTile`s, content buttons are bordered |
| 70 / 71 Large text | The demo banner wrapped a few letters per line; the ring figure overflowed the ring; the limit chips truncated to "1…" | `AdaptiveStack` stacks at AX sizes; the ring's figure is capped at xxLarge (it has a fixed size; the card says it in words); chips wrap with `FlowLayout`; the demo banner has labelled buttons |
| 20 Hol van? | The motion pill covered the map's attribution | The pill moved to the top-left corner |
| 50 Beállítások | "1 teendő" wrapped under the two-line row | The count is the row's `.badge` |
| 60 Lock | The system tab bar stayed visible and tappable above the lock screen | The lock replaces the app view instead of covering it |
| 57 PIN change | The tab bar sat under the keypad | Tab bar hidden on that page |
| 21 / 31 / 41 / 51 / 53 "vége" | The List pages never scrolled (`defaultScrollAnchor` moves only ScrollViews) | `ScreenshotScroll` (UIKit) |
| 11 | A system "Ready for Apple Intelligence" banner covered the screen | 75 s warm-up after boot |

Also: the avatar in the Ma toolbar no longer sits on a glass capsule (`sharedBackgroundVisibility(.hidden)`).

## Verification status

- Build 3 compiled on the CI runner (Xcode, iOS 26 SDK) and ran in the simulator (run above).
- Build 4: xtool release build (iOS 27.1 SDK) with no errors and no warnings. `SafeFrameParentKit`
  is unchanged (`swift test` 47/47 on build 3).
- IPA checked: version 1.4.0 (4), `MinimumOSVersion` 26.0, fonts and images at the bundle root.
- **Build 4 is not seen rendered yet.** Its fixes are reasoned from the run-1 screenshots; the next
  screenshot run must confirm them, including the lower halves of the List pages and all screens at
  AX L, which have never been seen.
