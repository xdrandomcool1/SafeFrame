# SafeFrame — Project Map

Every related piece of code, model, and resource now lives together in ONE obvious feature folder — no deep `src/main/java/com/childsafety/engine/` maze.

## Top-Level Structure

```text
SafeFrame/
├── SafeFrame-Android/
│   ├── app/
│   │   ├── ai/                     <-- ALL AI & SCREEN MASKING (model, detector, screen-capture, black-overlay, safety-rules, performance)
│   │   ├── keyboard/               <-- ALL SAFEFRAME KEYBOARD CODE & DICTIONARIES
│   │   ├── screens/                <-- ALL ANDROID UI SCREENS (child, parent, setup-and-pairing, components, theme)
│   │   ├── widgets/                <-- DEDICATED GLANCE HOME-SCREEN WIDGETS (overview, child SOS, child time request, parent alerts)
│   │   ├── family-and-protection/  <-- sos/, notifications/, server-sync/, family-data/, screen-time-limits/, dns-filter/, location/, security-and-updates/, quick-tiles/, watch/
│   │   ├── android-resources/      <-- AndroidManifest.xml, assets/, baseline-profile/, debug-res/, res/ (incl. raw/sf_sos_alert.wav & xml/ widget providers)
│   │   └── tests/                  <-- unit/ (ai, family-and-sync, keyboard, ui) + device-benchmarks/
│   ├── core/                       <-- Shared pure-Kotlin brain (ai-grid/, crypto-and-sync/, family-rules/, native-bridge/, text-safety/, watch-contract/, tests/)
│   ├── rust-core/                  <-- Native Rust engine (src/, tests/, examples/) for vision, crypto, text risk, keyboard, DNS & JNI
│   ├── wear/                       <-- Wear OS watch app (code/, android-resources/)
│   ├── gradle/                     <-- Gradle wrapper, APK key-rotation signing & Rust build scripts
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
│   ├── App/                        <-- iPhone parent app UI (Design/ = aura light, surfaces & motion, Screens/, Services/ = relay, built-in address)
│   ├── Resources/                  <-- Fonts, Images, App Icon
│   ├── SafeFrameParentKit/         <-- Shared Swift protocol kit (code/, tests/, Package.swift)
│   ├── project.yml                 <-- XcodeGen project (version, build number, relay address)
│   └── xtool/                      <-- Linux/WSL build wrapper (the Mac builds with Xcode)
│
├── docs/                           <-- Guides, changelogs/ (android, backend, ios-parent), design/, screenshots/, test-vectors/, archive/
├── tools/                          <-- Offline AI eval scripts (eval/) & UI screenshot scripts (screens/)
└── .github/                        <-- CI workflows (workflows/) & emulator smoke script (scripts/)
```
