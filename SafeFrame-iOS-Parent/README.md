# SafeFrame Szülő (iOS parent app)

A separate, parent-only iPhone app (iOS 26+, SwiftUI, Liquid Glass) that controls the child's
**Android** SafeFrame. It speaks exactly the wire protocol the Android app's parent role speaks
(docs/PAIRING_PROTOCOL.md, docs/ARCHITECTURE.md "Message bodies"), through the same relay, so the
child's phone needs no change and cannot tell an iPhone parent from an Android one.

| | |
| --- | --- |
| Bundle id | `com.childsafety.parent` |
| Version | 1.7.0, build 10 in `project.yml` (CI may set a higher build number; own line; independent of the Android versions; released together with Android 3.0.0 / 3.1.0) |
| Child side | SafeFrame Android 2.15.0+ for new pairings (family PIN proof); already paired 2.x children keep working |
| Relay | 1.11.0+ for new pairings (it checks the family PIN); 1.10.0 is refused with a clear message. 1.14.0+ for a second child (older relays are refused for it). 1.6.x and 1.7.0 need no relay change |

## What it does

- **Pairing** (1.2.0): scan the child's QR (VisionKit, or the iPhone Camera app via the
  `safeframe://pair` link) → type the **family PIN that was set on the child's phone** (the relay
  checks it with a wrong-PIN limit, the child's phone checks it again; docs/PAIRING_PROTOCOL.md §3a)
  → four emoji on both phones → "Egyezik" on the child's phone. This iPhone then keeps the same PIN;
  later changes travel as `pin_update`. Face ID can stand in for it. There is no "create a PIN"
  step on the iPhone.
- **Several children** (1.5.0): up to 8, each in a family of its own (docs/PAIRING_PROTOCOL.md §3
  "Several children"); Beállítások → Gyerekek adds and removes them, the avatar menu in the
  navigation bar switches. An iPhone paired before 1.5.0 keeps its child as the first one.
- **Google restore** (1.5.0, optional): Beállítások → Fiók és mentés, and "Visszaállítás
  Google-fiókból" on the welcome screen. No Google SDK: PKCE with an iOS OAuth client, `openid`
  only; needs `GOOGLE_IOS_CLIENT_ID` at build time (docs/RUNBOOK.md "Enable Google sign-in").
- **Five tabs** (1.4.0, the system tab bar, each tab its own navigation stack): Ma · Hol van? ·
  Védelem · Korlátok · Beállítások. The agreement lives under Korlátok.
- **Mai összefoglaló** (1.6.0, fixes in 1.6.1): a card on Ma and its own page (`DaySummaryScreen`): today's signals by
  severity, time requests by outcome, granted and remaining minutes, the protection state.
  `SafeFrameParentKit/Model/DaySummary.swift` has the same rules as Android's `DaySummary.kt`; an
  unknown number stays empty (never 0), a day with nothing is "Nyugodt nap".
- **Signal guide** (1.7.0): tapping a signal opens `SignalGuideSheet`: what it means, 2–3 steps,
  one sentence to start the conversation. Built from the category alone
  (`SafeFrameParentKit/Model/SignalGuide.swift`, the same Hungarian text as Android's
  `SignalGuide.kt`; change both). With Android 3.0.0+ children a signal also arrives after 2 minutes
  of use without the protection the parent wants.
- **Offline row** (1.6.0): a line says when this iPhone cannot reach the relay.
- **Ma**: today's minutes vs. the limit (ring), online / battery / version, pause, bedtime and
  school status, pending time request (Mehet / +15 / Most nem / custom), SOS card with a map link,
  quick actions (+15, Szünet 15 p–until 7:00, Alvásidő), a protection alert when it is off or
  stopped, last 7 days chart (Swift Charts), signals.
- **Hol van?**: MapKit map with the child's last position and accuracy, motion (walking, cycling,
  vehicle), saved places with arrive / leave notifications (places never leave the iPhone).
- **Korlátok**: weekday and weekend limit, bedtime (with Friday/Saturday night switch), school time
  with paused categories, always-blocked categories → `limits_update`; age presets; the family
  agreement.
- **Védelem**: AI screen protection on/off, all apps or a picked set from the child's app list,
  scan frequency, family DNS filter → `protection_update`; `app_list_request` refreshes the list.
- **Beállítások**: child's name, notification quiet hours, PIN change (sent as `pin_update`),
  lock, connection info, unpair.
- **A gyerek telefonja** (1.3.0, Android 2.17.0): the switches that used to live in the child's
  parent mode — keyboard nudges, vibration, plate debug, detection log → `child_settings` — and a
  checklist of what only the child's phone can switch on (usage access, overlay, notifications,
  keyboard, location, uninstall protection, battery, screen capture, family DNS), from its heartbeat.
  **Korlátok → Mindig engedélyezett** picks always-allowed apps from the child's own app list
  (`allowedApps` in `limits_update`, sent only to a child that announced it can take it).
- **Applied / pending** (1.3.0): under Korlátok, AI protection and the child's phone a status line
  says whether the child's phone applied the last change, is still waiting (with when it was last
  seen), or runs an app too old to confirm or take it. Children before 2.17.0 keep working; they
  just cannot confirm. The app sends `parent_hello` (its feature list) after pairing and daily.
- **Notifications**: local notifications with "Mehet / +15 perc / Most nem" actions. A free Apple
  ID cannot use APNs, so they come while the app is open (sync every 5 s) or on a background refresh.
- **Bemutató mód (demo)**: a simulated Android child phone inside the app (`DemoChild`). It sends
  and receives the real message types through the same `ParentReducer`, follows a short script
  (time request after 20 s, a bullying signal after 50 s, a walk from school to home on the map),
  and has buttons for "Időkérés" and "SOS". No network or second phone needed.

## Design (1.4.0)

Native iOS structure in the forest style of the website and the Android 2.16+ app
(docs/DESIGN_SYSTEM.md "iOS parent app", docs/CHANGES_ios-parent_1.4.0.md): the system tab bar,
navigation stacks with large titles, inset lists, sheets, menus, pickers and toggles, which adopt
Liquid Glass by themselves; near-black forest page with the olive-branch shadow and grain, sand
paper cards for the light moments (time request, SOS, the child's day), one terracotta primary
action, the sandstone arch on the welcome screen. Inter (variable, weight and optical size set
through font axes, Dynamic Type via `UIFontMetrics`), Anton for figures and the wordmark,
JetBrains Mono for codes (all OFL, licences in `Resources/Fonts`). Icons are SF Symbols.

Motion is one-shot only (`App/Design/Motion.swift`; 1.6.0 adds card transitions on Ma, gated the same way): staggered reveals, the ring sweep, minute
count-up, growing week bars, the arch rising, a scroll settle, numeric and symbol transitions, one
shake on a wrong PIN, a success mark after pairing. Nothing loops. Reduce Motion or Low Power Mode
show final states. Glass buttons sit only in bars that float over the content (the welcome
actions, the agreement bar) and on the lock keypad; in the content, on sheets and on sand cards the
same buttons are bordered (`sfButtonSurface`). At the accessibility text sizes side-by-side layouts
stack (`AdaptiveStack`).

## Layout

```
SafeFrame-iOS-Parent/
├── project.yml                 XcodeGen spec (no .xcodeproj committed)
├── App/                        SwiftUI app: AppModel, services (Keychain, relay, PIN, notifications), views
├── Resources/Assets.xcassets   app icon, accent colour (SF Symbols for everything else)
├── Resources/Fonts, Images     Inter, Anton, JetBrains Mono (+ OFL texts); grain, branch, arch
├── xtool/                      alternative Linux/WSL build with xtool (unsigned IPA, see build.sh)
└── SafeFrameParentKit/         Swift package, no UI — builds and tests on Linux too
    ├── Sources/…/Crypto        WireCrypto (X25519, Ed25519, ChaCha20-Poly1305, HKDF), PIN record (PBKDF2)
    ├── Sources/…/Sync          RelayClient (signed requests, clock-offset retry), SyncEngine, ParentPairing
    ├── Sources/…/Model         family model, LimitPolicy, Geofence, WeeklySummary
    ├── Sources/…/Wire          WireCodec (Android body shapes), ParentReducer (apply incoming, make outgoing)
    ├── Sources/…/Demo          DemoChild
    └── Tests/                  docs/test-vectors/envelope.json, reducer, sync + pairing against a fake relay, demo
```

## Build

```sh
cd SafeFrame-iOS-Parent/SafeFrameParentKit && swift test     # macOS or Linux (Swift 6)
cd SafeFrame-iOS-Parent && xcodegen generate                  # then open SafeFrameParent.xcodeproj
```

On Linux/WSL with xtool and the Darwin SDK: `bash xtool/build.sh release` builds an **unsigned**
IPA (it never signs or logs in to Apple); `SF_IPA_OUT=<dir>` copies it there as
`SafeFrame-Parent-iOS-v<version>.ipa`. `CFBundleVersion` comes from `CURRENT_PROJECT_VERSION` in
`project.yml` (override with `SF_BUILD_NUMBER`).

Screenshots without a Mac: `.github/workflows/ios-parent-screens.yml` builds for the simulator on a
GitHub macOS runner (no signing) and runs `tools/screens/ios_screens.py`, which opens every screen
in demo mode through launch arguments (`-sfDemo`, `-sfTab`, `-sfPage`, `-sfSheet`, `-sfLock`,
`-sfScrollBottom`) and uploads the PNGs as the `ios-screens` artifact.

Codemagic workflow `ios-parent` runs the package tests, generates the project, archives unsigned
and uploads `SafeFrame-Szulo-v<version>.ipa`. It reads `SAFEFRAME_API_BASE_URL` from the
`safeframe_ios` group, the same value the Android build uses. A build without it asks for the
relay address on the welcome screen.

## Telepítés ingyenes Apple ID-vel

1. Töltsd le az IPA-t: a GitHub release-ből (`SafeFrame-Parent-iOS-v1.7.0.ipa`, a [v3.1.0](https://github.com/xdrandomcool1/SafeFrame/releases/tag/v3.1.0)
   kiadásnál), vagy egy GitHub Actions `iOS parent IPA` / Codemagic `ios-parent` futás artifaktjából
   (`SafeFrame-Szulo-v<verzió>.ipa`). A „Belépés Google-lel” gomb csak akkor van benne, ha a build
   megkapta a `GOOGLE_IOS_CLIENT_ID` titkot.
2. Windows/Mac gépen [Sideloadly](https://sideloadly.io) (vagy AltStore): iPhone USB-n, az IPA
   behúzása, Apple ID megadása, Start.
3. iPhone: Beállítások → Általános → VPN és eszközkezelés → a saját Apple ID-d → Megbízom.
   iOS 16+ esetén a Fejlesztői mód is kell (Beállítások → Adatvédelem és biztonság → Fejlesztői mód).
4. Az ingyenes aláírás **7 napig** érvényes: a verseny előtti napokban telepítsd újra (a párosítás
   és az adatok megmaradnak, ha ugyanazzal az Apple ID-vel írod felül).

## Demo checklist

- Bemutató módhoz semmi nem kell: Üdvözlő képernyő → „Bemutató mód”. Beállítások / a Ma fül
  „Bemutató” menüje: időkérés, SOS, újraindítás.
- Élő demóhoz: a gyerek androidos telefonján legyen nyitva a SafeFrame (10 mp-es szinkron), vagy
  legyen beállítva a Firebase a relayen (azonnali ébresztés). Az iPhone nyitott appal 5 mp-enként frissít.
- Az AI-védelem bekapcsolását a gyerek telefonján egyszer jóvá kell hagyni (képernyőrögzítés
  engedélye) – ezt az Android csak ott engedi.
