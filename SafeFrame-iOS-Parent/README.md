# SafeFrame Szülő (iOS parent app)

A separate, parent-only iPhone app (iOS 26+, SwiftUI, Liquid Glass) that controls the child's
**Android** SafeFrame. It speaks exactly the wire protocol the Android app's parent role speaks
(docs/PAIRING_PROTOCOL.md, docs/ARCHITECTURE.md "Message bodies"), through the same relay, so the
child's phone needs no change and cannot tell an iPhone parent from an Android one.

| | |
| --- | --- |
| Bundle id | `com.childsafety.parent` |
| Version | 4.0.2, build 20 (own line; independent of the Android versions) |
| Child side | SafeFrame Android 2.15.0+ for new pairings (family PIN proof); already paired 2.x children keep working |
| Relay address | built in: `https://safeframe-api.csg.technology` (1.7.1; `project.yml`, `RelayService.builtInURL`) |
| Relay | 1.11.0+ for new pairings (it checks the family PIN); 1.10.0 is refused with a clear message. 1.14.0+ for a second child (older relays are refused for it) |

## What it does

- **Pairing** (1.2.0): scan the child's QR (VisionKit, or the iPhone Camera app via the
  `safeframe://pair` link) → type the **family PIN that was set on the child's phone** (the relay
  checks it with a wrong-PIN limit, the child's phone checks it again; docs/PAIRING_PROTOCOL.md §3a)
  → four emoji on both phones → "Egyezik" on the child's phone. This iPhone then keeps the same PIN;
  later changes travel as `pin_update`. Face ID can stand in for it. There is no "create a PIN"
  step on the iPhone.
- **Several children** (1.5.0): up to 8, each in a family of its own (docs/PAIRING_PROTOCOL.md §3
  "Several children"); Beállítások → Család adds and removes them, the avatar menu in the
  navigation bar switches. An iPhone paired before 1.5.0 keeps its child as the first one.
- **Google sign-in and restore** (sign-in mandatory for the real parent app since 4.0.5; backup /
  restore optional): Beállítások → Fiók és mentés, and "Visszaállítás Google-fiókból" on the welcome
  screen. No Google SDK: PKCE with an iOS OAuth client, `openid` only; needs `GOOGLE_IOS_CLIENT_ID`
  at build time (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Enable Google sign-in"). The child never signs in.
- **Three tabs** (4.0, the system tab bar, each tab its own navigation stack): **Ma · Térkép ·
  Beállítások**. Védelem and Korlátok moved from their own tabs into pushed pages under
  Beállítások → Szabályok; their old launch names (`-sfTab protection|ai|limits`, widget and Live
  Activity links) keep working and open the page there. (1.4.0–1.7.3 had five tabs; the 1.8.0
  SOS 2.0 branch kept them.)
- **Ma**: attention first — ONE SOS card that merges the legacy signal and the SOS 2.0 incidents
  (below): the signal's own position on a small in-card map (a tap opens the Térkép tab focused on
  those same coordinates, Útvonal as the external action) plus the active incidents' response /
  primary / chat state with an „Összes SOS esemény" link — then pending time request (Mehet /
  Most nem, details in a sheet), protection alert, offline notice. Then the child's day on one sand
  card: the protection's state in a word, battery and last report, the time LEFT in the ring as the
  one hero number (a dash when today's minutes are not known, never 0), and +15 / Szünet / Alvásidő
  at its foot. Below: what waits on the child's phone, and one card with the 3 latest signals and
  the way to the day summary (week chart, check-ins). The page is titled with the child's name.
  Pull down to sync. The demo controls are in Beállítások.
- **SOS 2.0** (4.0, wire types additive to the legacy SOS signal — docs/PAIRING_PROTOCOL.md §10,
  docs/SOS2_IOS_UI.md): shared incidents on Ma and in the full list/detail (`Route.sosIncidents`,
  opened from the SOS card or an SOS notification tap). Parents answer SEEN / CAN_GO / CANNOT_GO /
  GOING, claim the primary responder (PENDING only — only the creating child can accept, parents
  cannot hand off or take over), chat with fixed quick replies and free text behind the incident
  creator's authenticated `sos2_free_text` newest-heartbeat cap (local `sosFreeTextChildIds` plus
  positive, non-future `sosFreeTextHeartbeatAt` proof, enforced in the reducer too; family-wide caps,
  stale, timestamp-less or future grants, another child's cap and older/unknown children stay blocked),
  and share this iPhone's position
  once per incident (opt-in, foreground-only, expiring — never continuous tracking). Only the
  creating child can resolve an incident; sender roles come from the authenticated relay member
  rows and fail closed when unknown.
- **Diszpécser (DEMÓ)** (4.1.0, relay 1.20.0, docs/PAIRING_PROTOCOL.md §11/§11a): a SIMULATED
  dispatcher for the competition demo — never a real emergency service; every surface says
  "SIMULÁCIÓ – DEMÓ". Beállítások → Család → Diszpécser (DEMÓ) invites it per child by scanning the
  dashboard's QR (the pairing scanner) or opening its `safeframe://dispatcher` link (with several
  children the app asks which one), after a confirmation sheet; `POST /families/:id/dispatcher`, then
  the dashboard's `/api/dispatcher/bridge/join`, rolled back with `DELETE` when the join fails
  (`DispatcherInviteFlow`). On "Ma" the SOS card shows a dispatcher band for the matching SOS 2.0
  incident (two steps, witness line, the last message; a tap opens the conversation sheet, reply
  ≤ 280); an unmatched unresolved status gets its own card; witness positions only on the in-app SOS map; a plain local notification on a
  status change. Widgets and Live Activities show nothing of it. The invited state lives in the
  child's `ParentState` (`dispatcherLink`) and goes with it.
- **Térkép**: the map fills the page; one glass panel floats over its foot with the saved place (or
  that the child is outside them), motion + speed, freshness (an honest stale warning), accuracy, the
  primary Útvonal action and Helyek (a sheet: saved places with arrive / leave notifications; places
  never leave the iPhone). Refresh and re-centre are in the navigation bar.
  Opened from the SOS card, it shows the SOS signal's own position, labelled with its own
  freshness — never the current position silently in its place.
- **Beállítások → Szabályok** (4.0): Korlátok (weekday and weekend limit, bedtime with
  Friday/Saturday night switch, school time with paused categories, age presets → `limits_update`),
  Védelem (AI screen protection on/off, all apps or a picked set from the child's app list, scan
  frequency, family DNS filter → `protection_update`; `app_list_request` refreshes the list;
  Korlátok → Mindig engedélyezett picks always-allowed apps), then Család (the child's name, A
  gyerek telefonja, the children on this iPhone), Ez az iPhone (notifications, quiet hours, PIN
  change, lock), Kapcsolat és fiók, and the rare/dangerous actions last.
- **A gyerek telefonja** (1.3.0, Android 2.17.0): the switches that used to live in the child's
  parent mode — keyboard nudges, vibration, plate debug, detection log → `child_settings` — and a
  checklist of what only the child's phone can switch on (usage access, overlay, notifications,
  keyboard, location, uninstall protection, battery, screen capture, family DNS), from its heartbeat.
  **Szabályok → Mindig engedélyezett** picks always-allowed apps from the child's own app list
  (`allowedApps` in `limits_update`, sent only to a child that announced it can take it).
- **Applied / pending** (1.3.0): under Korlátok, AI protection and the child's phone a status line
  says whether the child's phone applied the last change, is still waiting (with when it was last
  seen), or runs an app too old to confirm or take it. Children before 2.17.0 keep working; they
  just cannot confirm. The app sends `parent_hello` (its feature list) after pairing and daily.
- **Notifications**: local notifications with "Mehet / +15 perc / Most nem" actions. A free Apple
  ID cannot use APNs, so they come while the app is open (sync every 5 s) or on a background refresh.
- **Widgets** (1.7.2): Home and Lock Screen widgets, a "+15 perc" control, Live Activities for a
  request and an SOS (they start only while the app is open: no push). They need the App Group
  `group.com.childsafety.parent`; without it the app works as before and the widgets ask to open it.
- **Answer notes and check-ins** (1.7.2, Android 3.7.6): a short note with a decline; the child's
  "Megérkeztem" / "Elindultam" on Ma and as a notification (held until 7:00 in quiet hours).
- **Bemutató mód (demo)**: a simulated Android child phone inside the app (`DemoChild`). It sends
  and receives the real message types through the same `ParentReducer`, follows a short script
  (time request after 20 s, a bullying signal after 50 s, a walk from school to home on the map),
  and has buttons for "Időkérés" and "SOS". No network or second phone needed.

## Design (1.4.0, the website's aura since 4.2.1)

Native iOS structure in the website's look (docs/DESIGN_SYSTEM.md "The aura in the iPhone app",
docs/changelogs/ios-parent/v4.2.1.md): the system tab bar,
navigation stacks with large titles, inset lists, sheets, menus, pickers and toggles, which adopt
Liquid Glass by themselves; near-black page with grain, dark glass cards with a warm rim, one light
per page around what matters now, paper cards for what waits for an answer (time request, SOS), one
terracotta primary action, the eclipse on the welcome screens. Inter (variable, weight and optical size set
through font axes, Dynamic Type via `UIFontMetrics`), Anton for figures and the wordmark,
JetBrains Mono for codes (all OFL, licences in `Resources/Fonts`). Icons are SF Symbols.

Motion is one-shot only (`App/Design/AnimationsAndMotion.swift`): staggered reveals, the light coming up,
the dial's sweep, minute count-up, growing week bars, a scroll settle, numeric and symbol transitions, one
shake on a wrong PIN, a success mark after pairing. Since 1.7.1 (docs/changelogs/ios-parent/v1.7.1.md)
reveals also come into focus, one band of light crosses the wordmark once (`sfSheenOnce`), quick-action glyphs bounce on tap, and "Mai összefoglaló" / "Jelzések" open with the
system zoom transition from their cards. Nothing loops. Reduce Motion or Low Power Mode
show final states. Glass buttons sit only in bars that float over the content (the welcome
actions, the agreement bar) and on the lock keypad; in the content, on sheets and on paper cards
secondary buttons use the site's own dark glass (`sfButtonSurface`, `SfCapsuleStyle`). At the accessibility text sizes side-by-side layouts
stack (`AdaptiveStack`).

## Layout

```
SafeFrame-iOS-Parent/
├── project.yml                 XcodeGen spec (no .xcodeproj committed)
├── App/                        SwiftUI app: AppModel, services (Keychain, relay, PIN, notifications), views
├── Resources/Assets.xcassets   app icon, accent colour (SF Symbols for everything else)
├── Resources/Fonts, Images     Inter, Anton, JetBrains Mono (+ OFL texts); film grain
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

On the Mac (Xcode 26+, XcodeGen in `~/.local/xcodegen/bin`):

```sh
cd SafeFrame-iOS-Parent && xcodegen generate
# your own iPhone (free Apple ID team, Wi-Fi or USB; max 3 apps, signature valid 7 days)
xcodebuild -project SafeFrameParent.xcodeproj -scheme SafeFrameParent -configuration Release \
  -destination 'id=<iPhone UDID>' -allowProvisioningUpdates \
  DEVELOPMENT_TEAM=FSWN7FX62N CODE_SIGN_STYLE=Automatic CODE_SIGN_ENTITLEMENTS= build
  # empty entitlements: the free team refuses the App Group (the widgets then say "Nyisd meg az appot")
xcrun devicectl device install app --device <iPhone UDID> <DerivedData>/Build/Products/Release-iphoneos/SafeFrameParent.app
# unsigned release IPA
xcodebuild archive -project SafeFrameParent.xcodeproj -scheme SafeFrameParent -configuration Release \
  -destination 'generic/platform=iOS' -archivePath build/SafeFrameParent.xcarchive \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY=""
mkdir -p Payload && cp -R build/SafeFrameParent.xcarchive/Products/Applications/SafeFrameParent.app Payload/
codesign -f -s - Payload/SafeFrameParent.app && zip -qry SafeFrame-Szulo-v<version>.ipa Payload
```

`xcrun devicectl list devices` shows the UDID. In the simulator, `-sfDemo YES -sfTab today` opens
demo mode straight away.

Screenshots without a Mac: `.github/workflows/ios-parent-screens.yml` builds for the simulator on a
GitHub macOS runner (no signing) and runs `tools/screens/capture_ios_screenshots.py`, which opens every screen
in demo mode through launch arguments (`-sfDemo`, `-sfTab` — today, location, settings; the old
protection/ai/limits names open their page under Beállítások —, `-sfPage`, `-sfSheet`, `-sfSos`,
`-sfLock`, `-sfScrollBottom`) and uploads the PNGs as the `ios-screens` artifact.
Debug builds also take `-sfStage <name>` (`App/Services/DebugStage.swift`): one screen the demo
cannot reach (the Google gate, pairing steps, parent onboarding, a busy SOS, the dispatcher), on the
simulated child's state; add `-parent_profile_name Anna` for a name. Not compiled into Release.
`tools/screens/check_ios_screen_routes.py` statically validates every `-sfTab`/`-sfPage` name
against the app's Route/AppTab declarations — run it after changing routes or the script.

Codemagic workflow `ios-parent` runs the package tests, generates the project, archives unsigned
and uploads `SafeFrame-Szulo-v<version>.ipa`. It reads `SAFEFRAME_API_BASE_URL` from the
`safeframe_ios` group, the same value the Android build uses. A build without it uses the built-in
relay (1.7.1+); it no longer asks for an address.

## Telepítés ingyenes Apple ID-vel

1. Töltsd le a legfrissebb `SafeFrame-Szulo-v<verzió>.ipa` fájlt a
   [GitHub Releases](https://github.com/xdrandomcool1/SafeFrame/releases) oldalról (vagy Codemagic →
   `ios-parent` build). Macen Xcode-dal közvetlenül is telepíthető, lásd fent a „Build” részt.
2. Windows/Mac gépen [Sideloadly](https://sideloadly.io) (vagy AltStore): iPhone USB-n, az IPA
   behúzása, Apple ID megadása, Start.
3. iPhone: Beállítások → Általános → VPN és eszközkezelés → a saját Apple ID-d → Megbízom.
   iOS 16+ esetén a Fejlesztői mód is kell (Beállítások → Adatvédelem és biztonság → Fejlesztői mód).
4. Az ingyenes aláírás **7 napig** érvényes: a verseny előtti napokban telepítsd újra (a párosítás
   és az adatok megmaradnak, ha ugyanazzal az Apple ID-vel írod felül).

## Demo checklist

- Bemutató módhoz semmi nem kell: Üdvözlő képernyő → „Bemutató mód”. Beállítások „Bemutató mód”
  szakasza (4.0 óta csak ott): időkérés, SOS, újraindítás, kilépés.
- Élő demóhoz: a gyerek androidos telefonján legyen nyitva a SafeFrame (10 mp-es szinkron), vagy
  legyen beállítva a Firebase a relayen (azonnali ébresztés). Az iPhone nyitott appal 5 mp-enként frissít.
- Az AI-védelem bekapcsolását a gyerek telefonján egyszer jóvá kell hagyni (képernyőrögzítés
  engedélye) – ezt az Android csak ott engedi.
