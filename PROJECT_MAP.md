# SafeFrame — Project Map

Every related piece of code, model, and resource now lives together in ONE obvious feature folder — no deep `src/main/java/com/childsafety/engine/` maze.

## Top-Level Structure

```text
SafeFrame/
├── SafeFrame-Android/
│   ├── app/
│   │   ├── ai/                     <-- ALL AI & SCREEN MASKING IN ONE PLACE (model + detector + capture + black overlay + rules + logs)
│   │   ├── keyboard/               <-- ALL SAFEFRAME KEYBOARD CODE & DICTIONARIES IN ONE PLACE
│   │   ├── screens/                <-- ALL ANDROID UI SCREENS (child, parent, setup-and-pairing, components, theme)
│   │   ├── family-and-protection/  <-- ALL SYNC, SCREEN-TIME LIMITS, DNS FILTER, LOCATION, SECURITY, UPDATES, WATCH & WIDGET
│   │   ├── android-resources/      <-- AndroidManifest.xml, strings, icons, fonts, licenses
│   │   └── tests/                  <-- unit/ (ai, family-and-sync, keyboard, ui) + device-benchmarks/
│   ├── core/                       <-- Shared pure-Kotlin brain (ai-grid/, crypto-and-sync/, family-rules/, text-safety/, watch-contract/, tests/)
│   ├── wear/                       <-- Wear OS watch app (code/, android-resources/)
│   ├── gradle/                     <-- Gradle wrapper & APK key-rotation signing script
│   └── tools/                      <-- fake_tiktok_scroll_test.html, convert_svg_to_android_vector.py
│
├── SafeFrame-Backend/
│   ├── src/
│   │   ├── start-server.ts         <-- Server entry point
│   │   ├── server-config.ts        <-- Environment config
│   │   ├── api/                    <-- HTTP routes, signature crypto, Google sign-in, health status
│   │   ├── database/               <-- PostgreSQL & in-memory stores, tables, migrations
│   │   ├── releases/               <-- App self-updates, admin APK publishing, APK reader, downloads, remote config
│   │   ├── telemetry/              <-- Anonymous numeric detection log storage & dashboard API
│   │   └── notifications/          <-- Push notifications & daily digest
│   ├── web/                        <-- Public website, interactive demo, admin upload page & telemetry dashboard
│   ├── drizzle/                    <-- SQL database migrations
│   ├── scripts/                    <-- Server setup, deploy & test-vector scripts
│   └── test/                       <-- Backend Vitest tests
│
├── SafeFrame-iOS-Parent/
│   ├── App/                        <-- iPhone parent app UI (Design/, Screens/, Services/)
│   ├── Resources/                  <-- Fonts, Images, App Icon
│   ├── SafeFrameParentKit/         <-- Shared Swift protocol kit (code/, tests/, Package.swift)
│   └── xtool/                      <-- Linux/WSL build wrapper
│
├── docs/                           <-- Guides, changelogs/ (android, backend, ios-parent), design/, screenshots/, test-vectors/, archive/
└── tools/                          <-- Offline AI eval scripts (eval/) & UI screenshot scripts (screens/)
```
