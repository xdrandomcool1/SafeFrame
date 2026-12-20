# SafeFrame Android (`SafeFrame-Android/`)

Flat, feature-grouped structure — no `src/main/java/com/childsafety/engine/` nesting. Everything that belongs together is in ONE folder.

## Folder Map

```text
SafeFrame-Android/
├── app/
│   ├── ai/                         <-- ALL AI & SCREEN MASKING TOGETHER
│   │   ├── model/                  <-- safeframe_vision_320.onnx (SafeFrame Vision ONNX model)
│   │   ├── detector/               <-- Runtime, detector, coordinator, tiling, skin filter, plate memory
│   │   ├── screen-capture/         <-- MediaProjection capture service, frame buffer & throttling
│   │   ├── black-overlay/          <-- Black mask plates, full-screen cover, anti-flicker filter
│   │   ├── safety-rules/           <-- Mask decision engine, content categories, remote config
│   │   └── performance/            <-- FPS/battery monitor, stage timers, metric logger, decision log
│   ├── keyboard/                   <-- ALL KEYBOARD CODE & DICTIONARIES TOGETHER
│   │   ├── dictionaries/           <-- hu.txt, en.txt
│   │   ├── emoji/                  <-- Emoji list
│   │   ├── swipe-typing/           <-- Swipe typing decoder
│   │   ├── typing-rules/           <-- Shift/caps, clipboard history, auto-spacing
│   │   ├── keys-and-layouts/       <-- Key models, hitboxes, HU/EN layouts
│   │   ├── word-suggestions/       <-- Offline autocomplete & dictionary parser
│   │   └── ui/                     <-- Keyboard canvas, colors, icons, popups, panels
│   ├── screens/                    <-- ALL APP SCREENS & VISUAL THEME TOGETHER
│   │   ├── child/                  <-- Child home, status banner, extra-time request sheets
│   │   ├── parent/                 <-- Parent home, limits, location, decision ledger, alerts, settings
│   │   ├── setup-and-pairing/      <-- First-time onboarding & QR/PIN pairing
│   │   ├── components/             <-- Shared UI buttons, PIN pad, forest hero, time ring, quick tiles, animations (entrance, sheenOnce)
│   │   └── theme/                  <-- Forest colors, fonts, icons, background images, lit card surfaces (surface / paper)
│   ├── widgets/                    <-- ALL HOME-SCREEN GLANCE WIDGETS TOGETHER
│   │   ├── WidgetStateAndFeed.kt   <-- Reactive refresh bus, SOS state machine & parent multi-child feed builder
│   │   ├── SafeFrameWidget.kt      <-- Main 2×2 / 4×1 / 4×2 overview widget (inline parent request actions) & updater
│   │   ├── ChildSosWidget.kt       <-- Child: 2-tap silent→red "Biztos?" confirm & 60 s cooldown SOS widget
│   │   ├── ChildTimeRequestWidget.kt <-- Child: +15 / +30 / +60 min time-request widget (waits until parent answers)
│   │   └── ParentAlertsWidget.kt   <-- Parent: scrollable all-requests, protection & alerts hub (handled inline)
│   ├── family-and-protection/      <-- ALL SOS, NOTIFICATIONS, SYNC, LIMITS, DNS, LOCATION & SECURITY
│   │   ├── sos/                    <-- SOS sender, 5 s multi-stream alert player, FGS, OSM map snapshot renderer
│   │   ├── notifications/          <-- Interactive notifications (sos_v3, requests, signals) & FCM push handler
│   │   ├── server-sync/            <-- Encrypted sync, keystore vault, Google backup, parent background listener
│   │   ├── family-data/            <-- Local family database, active child selector, app usage reader
│   │   ├── screen-time-limits/     <-- Screen-time guard service & limit-reached screen
│   │   ├── dns-filter/             <-- Local family DNS VPN filter
│   │   ├── location/               <-- Optional child location reporter
│   │   ├── security-and-updates/   <-- Parent PIN, uninstall block, boot/watchdog, self-updater
│   │   ├── quick-tiles/            <-- Quick Settings tiles (Pause, Bedtime, +15, SOS)
│   │   └── watch/                  <-- Wear OS Data Layer bridge
│   ├── android-resources/          <-- AndroidManifest.xml, baseline-profile/, assets/licenses/, debug-res/,
│   │                                   res/ (incl. raw/sf_sos_alert.wav & xml/ widget provider descriptors)
│   └── tests/                      <-- unit/ (ai/, family-and-sync/, keyboard/, ui/) + device-benchmarks/
│
├── core/                           <-- Shared pure-Kotlin logic (ai-grid/, crypto-and-sync/, family-rules/, native-bridge/, text-safety/, watch-contract/, tests/)
├── rust-core/                      <-- Native Rust engine (src/, tests/, examples/)
├── wear/                           <-- Wear OS watch app (code/, android-resources/)
├── gradle/                         <-- Gradle wrapper, APK key-rotation signing & Rust build scripts
└── tools/                          <-- fake_tiktok_scroll_test.html, convert_svg_to_android_vector.py
```

## Build (macOS, since 3.7.4)

```sh
cd SafeFrame-Android
export JAVA_HOME=$(ls -d ~/Library/Java/JavaVirtualMachines/jdk-17*/Contents/Home | head -1)
export ANDROID_HOME=$HOME/Library/Android/sdk SAFEFRAME_API_BASE_URL=https://safeframe-api.csg.technology
sh ./gradlew -Dorg.gradle.java.home="$JAVA_HOME" :app:testDebugUnitTest
sh ./gradlew -Dorg.gradle.java.home="$JAVA_HOME" :app:assembleRelease :app:assembleUniversal -PrequireRust=true
```

`SafeFrame-v<v>.apk` and `SafeFrame-v<v>-universal.apk` land in the repository root, signed with the
key set from `~/.safeframe/keys/` (paths and passwords in the gitignored `local.properties`; the
set changed in 3.7.4, see AGENTS.md rule 7). Details: GEMINI.md §2 "Building on the Mac".

