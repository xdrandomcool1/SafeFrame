# SafeFrame design system: the site's forest style (v2.16)

Code: `SafeFrame-Android/app/screens/theme/` (`ForestColorAndFontTheme.kt`, `CardAndPageSurfaces.kt`,
`ForestBackgroundImages.kt`) and `app/screens/components/` (`SharedUiComponents.kt`, `ForestHeroVisuals.kt`,
`ScreenAnimationsAndMotion.kt`, `LiveProtectionPreviewCard.kt`, `NumericPinKeypad.kt`). Dark only.

The app now looks like the website (safeframe.csg.technology, `SafeFrame-Backend/web/`): a dark,
cinematic near-black forest green, off-white text, sand light, sage, a little terracotta, warm
"light moments" on sand cards, the sandstone arch, olive-branch shadows, film grain, tight heavy
Inter headlines and the giant condensed Anton wordmark. Values are taken from `web/static/site.css`.
The 2.0 "burner" look (night navy, blue curtain, Instrument Serif, white pills, coral) is gone.

## Colour

| Token (`SfPalette`) | Value | Use |
| --- | --- | --- |
| Page / Deep / Forest | `#0E1310` / `#121914` / `#18211B` | The page (site `--night`, `--night-2`, `--forest`) |
| CardTop → CardBottom | `#1F2A23` → `#151C17`, 1 dp off-white 14 % hairline | Dark cards (`Modifier.surface`) |
| Paper (sand card) | `#F7F3EA` → `#F4EFE4` → `#EDE5D5`, ink `#2E3A2F`, secondary `#4A574A`, muted `#5C6A55` | The light moment (`Modifier.paper`): the child's day ring, the time request, signals, the selected role, the recovery code, the QR |
| Ink / Ink2 / Muted | `#F1EDE3` / `#BDBAB0` / `#97968E` | Text on the forest |
| Sage / SageLight | `#6B7F5B` / `#A3B58F` | "On", success, switches |
| Sand / Sand2 / Sand3 / SandLight | `#D9C9B2` / `#E9DFCF` / `#F1EBDF` / `#E9D3AA` | Light, selected chips, the wordmark, sand grains |
| Terra | `#C96F4F` | The accent: the used-time arc, the PIN dots, section rules, badges |
| TerraButton | `#A8543A`, text `#FFFAF3` (4.9 : 1) | The one primary action per screen (site `.btn--terra`) |
| Pill | `#F1EDE3`, text `#0E1310` | Secondary filled pills, the selected tab |
| Attention / Negative | `#E2B56A` / `#E8806E` (on paper `#8A5A12` / `#A3321F`) | Status, always with a word |
| Plate | `#000000` | The protection plate (signature, unchanged) |

The page background (`Modifier.screenBackground`) is the night gradient with three soft pools of
light (sage top left, sand top right, terracotta low) and the site's grain tile at 7.5 %. The
branch shadow (`BranchShadow`, the site's `shadow.webp` tinted near-black at 42 %, mirrored) lies
over the top right.

## Type

Inter (variable, `res/font/inter.ttf`, opsz 14–32, wght 100–900) for everything: display titles
at weight 650 with −0.045 em tracking (`displaySmall` 38 sp, page titles), titles and body at
400–600; labels in upper case at 500 with 0.16 em tracking (`Sf.eyebrow`). Anton
(`res/font/anton.ttf`) only for big figures (`Sf.numeral`: the minutes left, the ring time) and the
`SAFEFRAME` wordmark. JetBrains Mono stays for codes and numeric measurements (recovery code, Decision Ledger). Inter and
Anton were converted locally from the site's own WOFF files (OFL; licences in
`assets/licenses/OFL-inter.txt`, `OFL-anton.txt`); Hungarian ő/ű are covered.

## Components

`Page` (upper-case eyebrow, word-by-word headline, lede, staggered blocks, collapsing compact bar,
predictive back on sub-pages), `SectionHeader` (terracotta rule + tracked label), `SurfaceCard` /
`InsetGroup` (forest or `paper = true` sand), `GroupRow`, `ToggleRow` + `SfSwitch` (sage track,
spring knob), `PrimaryButton` (terracotta pill with a warm shadow), `CapsuleButton` (off-white or
hairline pill), `GlassChip` (selected = sand), `InfoChip`, `TimeRing` (twelve ticks, a sweeping
terracotta arc with a lamp at its head), `QuickTile`, `StatTile`, `Avatar` (sand disc), `TabBar`
(night pill; the off-white indicator springs between tabs), `WeekBars`, `ProgressBar`, `PlateMark`.

Hero pieces (`app/screens/components/ForestHeroVisuals.kt`): `ArchStage` (the site's arch with glow, floor, rising content and a
one-shot light sheen — AGSL `RuntimeShader` on Android 13+, a gradient band before),
`PhoneMock` (metal frame, bezel, island, glass reflection), `ProtectionPreview` (the site's hero
feed with the opaque plate sweeping over one picture), `SandDust` (sand grains: beam, burst,
orbit), `RevealHeadline`, `Wordmark` / `ScrollWordmark`, `SuccessMark` (ring, check, sand burst),
`rememberCountUp`, `SettlingDots` (replaces indeterminate spinners).

## Motion (2.16)

The owner asked for a lot of motion, so "no animated decoration" (2.0–2.15) is replaced by one
rule: **nothing loops**. Every animation ends within a few seconds, or follows a finger or the
scroll position. On a still screen the app's window produces no new frames.

| Moment | What moves | Length |
| --- | --- | --- |
| Screen entrance | Headline words rise out of their line box (80 ms apart); blocks rise 22 dp and fade in, 55 ms apart (`EntranceClock`, one per screen) | ≤ 3.6 s |
| Welcome / block screen | Arch rises with its glow, phone rises into it, one sheen; sand drifts through the light (5.2 s, fades out); the plate sweeps over a feed picture, the shield pops | ≤ 5.2 s |
| Tabs | Fade-through with a slight scale and slide in the tab's direction; the tab pill springs | ~0.4 s |
| Rings, bars, figures | The arc sweeps from zero, the minutes count up, week bars grow one after another | 0.9–1.4 s |
| Success (pairing, setup, approving time) | `SuccessMark`: ring draws, check writes in, sand bursts | ~2.6 s |
| Press | Buttons, keys, tiles and cards sink on a spring | touch |
| Scroll | Header moves up slower and fades; branch shadow parallax; compact bar fades in; the Settings wordmark assembles | scroll only |
| Predictive back (sub-pages) | The page shrinks and slides with the gesture | gesture only |
| Waiting | `SettlingDots` breathe for 6 s, then rest | 6 s |
| Sub-page (2.19) | `subPageTransform`: in from the side and up, the old page sinks back; back reverses | ~0.4 s |
| State change (2.19) | `statusSwapTransform` / `cardEnter` / `cardExit`: protection status, time request, offline row swap or fold in place | ~0.45 s |

Rules for new motion:

- Read animated values in `graphicsLayer {}` or draw lambdas, never in composition. Static layers
  are cached (`drawWithCache`, their own `graphicsLayer`), and nothing is allocated per frame
  (particles use preallocated float arrays).
- Ambient clocks (`rememberSettlingClock`) run only while the screen is RESUMED and stop for good.
- `rememberReduceMotion()` is true with the system "Remove animations" setting **or battery
  saver**: entrances, sand, sheen, sweeps and count-ups show their final state at once, swaps are a
  150 ms fade. Content is always fully visible.
- Use the site's easings: `EaseOutExpo` (0.16, 1, 0.3, 1), `EaseSoft` (0.2, 0.7, 0.2, 1),
  `EaseInOut` (0.65, 0, 0.35, 1).

## Premium surfaces (Android 3.7.4, iOS parent 1.7.1)

Same forest, more depth; appearance only. Everything sits in the shared layer, so no screen
needed its own change.

| Piece | Android | iOS |
| --- | --- | --- |
| Forest card | `Modifier.surface`: 10 dp shadow, `#223027` → card-bottom gradient, sage glow from the top left, gradient rim (bright on top, fading down) | `sfCard` / `SfCardFill`: the same, plus `SfTile` |
| Sand card | `Modifier.paper`: warm 14 dp shadow, white light at the top right, white → clear rim | `sfPaper`: the same, two shadows |
| Day ring | `TimeRing`: sweep gradient sand → arc colour (remembered per target), faint wide glow arc | `TimeRing`: `AngularGradient`, arc shadow, white lamp, 138 pt |
| Quick tiles | terracotta glyph on a 16 % terracotta disc, one hop per tap | terracotta disc, `symbolEffect(.bounce)` per tap; active = terracotta gradient with glow |
| Stat wells | gradient well with a top rim | `DayFigure`: gradient, rim, accent glow |
| Entrance | `entrance()` also scales 0.975 → 1 from the top edge | `sfReveal`: rise 22 pt, 0.975 → 1, blur 6 → 0, 75 ms stagger |
| Sheen | `Modifier.sheenOnce` via `SurfaceCard(sheen = true)`: parent "Ma" hero, child day card | `sfSheenOnce`: day card, protection card, wordmark |
| Navigation | unchanged | "Mai összefoglaló" and "Jelzések" zoom out of their cards (`navigationTransition(.zoom)`) |

The motion rule holds: the hop is ~0.5 s, the sheen ~1.1 s once, brushes are cached, animated values
are read in `graphicsLayer` / draw lambdas, and reduced motion / battery saver / Low Power Mode
skip hop, sheen and entrance.

## Performance and the screen protection

The protection never analyses the app's own screens when usage access is granted
(`ScreenFrameProcessor.isWatched`: `foreground != ownPackage`); the frame is acquired and closed
at once. Without usage access the foreground is unknown and the protection fails closed, so the
app's own screens are analysed like any other. That is why every effect settles: after at most a
few seconds the window is still, the change detector sees static frames and the capture drops to
its still rate. See GEMINI.md §23.

Images (`SfImages`) are decoded once at half resolution off the main thread and held as soft
references (≈ 3.2 MB in all).

## The aura in the iPhone app (iOS parent 4.2.1, owner's request 2026-12-22)

The iPhone app wears the website's look; the Android app does not yet. Where this section and the
older iOS notes below disagree (sand day card, arch, olive branch, bordered buttons), this one wins.

- **The light means something.** `sfAura(_:)` (`App/Design/AuraLight.swift`) puts the site's light
  around one card. One light per page. On "Ma" it stands behind the most urgent thing: an SOS, then
  the first request, then a protection that is off or stopped, otherwise the child's day.
  | `AuraMood` | Says |
  | --- | --- |
  | `ember` | the protection runs |
  | `dusk` | pause, bedtime, school time, time is up |
  | `ash` | protection off or silent, no fresh data |
  | `blaze` | an active SOS |
  | `dawn` | the family: a request, the welcome pages |
  | `sage` | calm: the lock, a closed SOS |
- **Nothing loops, and scrolling draws nothing.** The light comes up in 1.5 s, sends one wave when a
  quick action went out, and then no frame is drawn; scrolling moves the finished picture. 4.2.1 redrew
  it with the scroll position, which stuttered on a real iPhone. Reduce Motion / Low Power Mode: still.
- **Flat while moving (4.2.2):** card fills, paper and the dial are one texture each (`drawingGroup`),
  shadows belong to the fill, no blur in the page's entrance. Never read the Keychain, make a
  formatter or write a file while a page is drawn (`RelayService.families` and `Fmt` keep copies).
- **How it is drawn:** `AuraMetalView` (CAMetalLayer, one pixel per point) with the shader of
  `web/static/aura.js`, compiled on the phone at first use. Do not turn it into a `.metal` file: that
  needs Xcode's separate Metal toolchain on every build machine and does not build with xtool. No
  GPU: three blurred layers.
- **Surfaces:** `NightBackground` (`#0B0F0D`, a far light in the top corners, grain; `quiet` for lists
  and sheets), `sfCard` (dark glass, warm rim, radius 32), `sfPaper` only for what waits for an
  answer (request, SOS) or is typed or set on it, `sfRim` for glass pieces.
- **Lists clip to their row**, so a card in a `List` cannot carry the light outside; on "Védelem" it
  stands around the drawn phone inside the card.
- **Type:** Inter 600, tight (-0.045 to -0.06 em) for titles and section headers, Anton only for
  the wordmark, figures and PIN keys, SF for everything a list or control shows.
- **Pieces:** `TimeRing` is the site's dial (120 ticks, ember arc), `AuraDisc` the eclipse that
  replaced the arch, `SfCapsuleStyle` the site's two buttons, `Chip` its segment, `StepDots` its
  progress bars. Widgets use the same palette and dial (`SfWidgetPalette`), without motion.

## iOS parent app (SafeFrame Szülő 1.4.0; premium surfaces 1.7.1, see above)

Code: `SafeFrame-iOS-Parent/App/Design/` (`ForestColorAndFontTheme.swift`, `CardAndPageSurfaces.swift`,
`SharedUiComponents.swift`, `AnimationsAndMotion.swift`). The same palette and textures as above, on native iOS structure: the identity is
in colour, type, the sand cards and the arch, the behaviour is the system's.

- **Structure:** system tab bar, `NavigationStack` with Inter large titles, inset grouped lists on
  the forest (`sfPageBackground`, rows on `SfPalette.row` = `#1A231D` 92 % via `sfRows()`), sheets
  with system detents, menus, pickers, steppers, toggles, `confirmationDialog`,
  `ContentUnavailableView`, `.searchable`, `.refreshable`.
- **Surfaces:** `sfCard` (forest card, same corner radius 26 as the lists), `sfPaper` (sand, light
  colour scheme inside, warm shadow) for the light moments: the child's day, a time request, SOS,
  the protection hero.
- **Liquid Glass:** system chrome adopts it on its own. Custom glass only on the functional layer:
  buttons in a bar pinned over the content (`safeAreaBar`, environment `sfButtonSurface = .bar`:
  `PrimaryButton` `.glassProminent` in terracotta, `SecondaryButton` `.glass`) and the lock
  screen's PIN keys (one `GlassEffectContainer`, spacing 2, smaller than their gap). In scrolling
  content, sheets and `sfPaper` (`.content`, the default) the same buttons are bordered and the
  quick actions are `SfTile`s: the scroll edge effect blurs content under the navigation bar but
  not glass, and glass must not sit on glass.
- **Large text:** `AdaptiveStack` is side by side at normal sizes and stacked at the accessibility
  sizes; `FlowLayout` wraps chips. A figure inside a fixed-size graphic (the day ring) is capped
  at xxLarge with `dynamicTypeSize(...)`, and its meaning is in the text next to it.
- **Type:** Inter variable via `UIFontDescriptor` axes (`wght`, `opsz`), scaled with Dynamic Type
  through `UIFontMetrics` (`sfDisplay`, `sfNumeral`; display sizes capped at ×1.6). Anton for
  figures and the wordmark, JetBrains Mono for codes. No `fixedSize` fonts.
- **Hero:** `ArchStage` sizes its content to the arch opening (56 % of the arch width), so nothing
  covers the legs; glow and floor are a background and never widen the layout.
- **Motion:** the rule above. `sfReveal` (rise and fade, 70 ms steps, once), `CountUpText`,
  `TimeRing` sweep, `WeekChart` bars, `sfScrollSettle` (`scrollTransition`), `sfShake` (wrong PIN),
  `SuccessMark`, numeric and non-repeating symbol transitions. `MotionPolicy`: Reduce Motion or Low
  Power Mode show final states.

## 4.2: fewer things per screen (Android 4.2.0, iOS parent 4.2.0, relay pages 1.21.0)

Rules that apply on both platforms:

- **Sand marks what matters now.** At most the hero and whatever needs attention are sand; never
  empty states or closed items.
- **One primary (terracotta) action per screen or action bar.** Secondary buttons use the ink
  colour. A destructive way out is quiet text and never sits beside the primary button.
- **One headline, at most one sentence** on a first-run step; details open on demand.
- **Unknown is a dash or "nincs adat"**, never 0.

| Piece | Android | iOS |
| --- | --- | --- |
| First-run step | `SetupPage`, `SetupProgress` (the only frame for these steps) | `StepPage`, `StepHeadline`, `StepDots`, `sfActionBar` |
| Folded detail | `ExpandRow` | menus, sheets |
| Plain facts | `FactRow`, `FactDivider` | list rows |
| Chat | `ChatThread`, `ChatComposer`, `SfTextField` (no Material outlined fields); the last 4 messages stay open | `ChatBubble`, `ChatComposer`; glass field pinned in the bottom bar, never inside a card |
| Scanner | | `ScannerWindow` |

iOS also: switches are sage; the top scroll edge effect appears only after scrolling; Térkép is a
full-screen map with one Liquid Glass panel; `SfTile` (quick actions and SOS answers) works on
glass and on paper; dispatcher progress is sage, not red.

Website and dispatcher demo: the landing page hero is a viewfinder over code-drawn harmless
pictures (never photos of people or explicit material). On the dispatcher map the SOS is the only
large marker; institutions are small dots and only the nearest of each kind to the open case gets an
icon and a straight-line distance.

## The website's aura (relay 1.23.1, owner's request 2026-12-22)

The iPhone app follows it since 4.2.1 ("The aura in the iPhone app"); the Android app does not yet. The protection is a light
around the phone: one fixed WebGL canvas (`web/static/aura.js`, no library) behind the page.
Each dark section names a box (phone, film, card, wordmark) and a palette in `auraPath()` in
`site.js`; the light goes out on one and comes up on the next with the scroll. Sage = looking,
blaze = covering, ash = forgetting, dawn = the family and the wordmark. Light sections (`.kit`, `.never`) are rounded
sand / paper panels that slide over it. Headlines are Inter 600 (`.say`), Anton only for the
wordmark and figures.

- **Nothing loops** still holds: the light drifts while the page scrolls, the pointer moves or a
  pulse runs, then stops drawing. Reduced motion: still light, no pinned scenes. No WebGL or no
  scripts: a CSS gradient.
- Text on the light needs its own dark ground (pill, glass card) when it sits close to a box.
- `/demo` uses the same light through `demo-aura.js`; `demo.js` only tells it the state.
- `csg-technology-web/` (csg.technology, CT 131) uses a copy of the same `aura.js`; change both, then
  run `npm run stamp:web` here and `sh stamp.sh` there.

### The app's screens on the website

The phones on `/demo` and on the home page show the app's real 4.2.0 screens, redrawn in HTML at
412 dp and shrunk with `zoom`: `web/static/app-screens.css` (surfaces, rows, ring, tabs, sheets,
keyboard), `app-ring.js` (TimeRing) and the render functions in `demo.js`. The parent's phone in the
demo switches between the Android and the iPhone app. **When a screen of the app changes, change it
there too.** To compare, render the app's own Compose code to PNG without an emulator:
`tools/render-app-screens/`.
