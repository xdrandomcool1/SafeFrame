# TASK: Finish SafeFrame 1.0, production ready: iOS + Android + watch + backend, pixel-matched to Figma

You are an AI coding agent in `C:\Users\3arne\Desktop\OTIO\SafeFrame` (Windows, no Mac; iOS builds via **Codemagic**).
Read `AGENTS.md`, `GEMINI.md`, `docs/CLEANUP.md`, `docs/design/FIGMA.md` and `docs/design/figma-scripts/README.md` first. Their build, APK-copy, signing, versioning and screen-protection performance rules stay binding unless this prompt changes them.

**Goal:** ship SafeFrame 1.0.0 on iOS (+ watchOS) and Android (+ Wear OS) with a real backend and phone-to-phone pairing. The UI copies the Figma file exactly. The product promise becomes: **"Content never leaves the child's phone. Only end-to-end encrypted signals and requests travel between family devices."**

Work in the order below. Commit in logical steps on branch `rebuild-v2` (or a new branch `v1-production` cut from it). Never commit secrets.

---

## 0. Where the project is now (verify before you start)

- Branch `rebuild-v2`; backup tag `pre-rebuild-backup`; full zip backup in `_backup/` (gitignored, never delete it, nor `keystore/`, nor `.git`).
- **Android** (`SafeFrame-Android/`, Kotlin + Compose, applicationId `com.childsafety.engine`, **v0.9.1 / versionCode 34**). It already has:
  - onboarding, PIN vault (Android Keystore + PBKDF2, lockout, recovery code), role (parent/child);
  - parent tabs Ma / Korlátok / Megállapodás / Beállítások, child tabs Ma / Megállapodás / Mit lát?;
  - limits enforced by `UsageGuardService` (UsageStatsManager) + `BlockActivity`;
  - digital agreement, custom-minute requests (`RequestTimeSheet`, 5–120 min, reasons from a fixed list), parent `ApproveRequestSheet` with an adjustable amount;
  - SafeFrame keyboard (`InputMethodService`) with the HU+EN `TextRiskClassifier` (lexicon + normalizer, unit-tested);
  - optional MediaProjection + NudeNet screen protection (unchanged engine);
  - **no INTERNET permission**; all state in `FamilyStore` (local JSON in SharedPreferences);
  - **still the old calm white/green theme**: it must be replaced by the Figma Liquid Glass design.
  - Tests: `TextRiskClassifierTest`, `LimitPolicyTest`, `TimeRequestTest`, plus the engine tests (33 tests in total, all green).
- **iOS: not started.** There is no `SafeFrame-iOS/` folder and no `codemagic.yaml` yet.
- **Backend: does not exist.**
- **Docs missing:** `docs/DESIGN_SYSTEM.md`, `docs/PRIVACY.md`, `docs/ARCHITECTURE.md`; README/AGENTS/GEMINI still describe parts of the old layout.

Run `.\gradlew assembleDebug testDebugUnitTest` inside `SafeFrame-Android/` once to confirm this baseline before changing anything.

---

## 1. Copy the design from Figma, exactly

Figma file key **`13qMxHWUseUf1L3CsTNOgC`** (https://www.figma.com/design/13qMxHWUseUf1L3CsTNOgC). Use the Figma MCP tools (`get_design_context`, `get_screenshot`, `get_variable_defs`, `get_metadata`).

**The Figma MCP Starter plan has a small call limit.**
- Plan your calls. Fetch each frame **once**.
- Save the output to `docs/design/figma-export/<node-id>-<name>.{json,png}`. Afterwards work only from those files.
- If the limit is hit, stop the Figma calls, keep coding from the exported files, and list what is left.

Frames to export (node ids):

| Area | Node ids |
| --- | --- |
| Design system board | `4:2` |
| iOS parent Ma / child Ma | `6:2`, `6:123` |
| iOS request flow: child custom-minute sheet → sent → parent lock-screen notification → parent approve sheet | `7:2`, `7:85`, `7:121`, `7:170` |
| iOS Limits, keyboard nudge, pairing, Live Activity (lock screen), Dynamic Island board | `8:2`, `8:125`, `8:219`, `8:478`, `8:516` |
| Apple Watch: parent notification, parent Ma, child time left, child Digital Crown picker, complications + Smart Stack | `9:3`, `9:22`, `9:40`, `9:57`, `9:92` |
| iOS widgets: home-screen composition, widget gallery (small/medium/large, tinted, lock-screen accessories, Controls, StandBy) | `12:3`, `12:68` |
| Android parent Ma, child Ma, custom-minute bottom sheet, heads-up notification | `10:15`, `10:116`, `10:172`, `10:241` |
| Android widgets home screen (Glance 2×2, 4×2, 4×1) | `13:3` |

The ids may have shifted. If one is missing, use `get_metadata` on pages `2:4` (iOS) and `2:5` (Android) and match by frame name.

**Design rules taken from Figma (they override the older "calm, no gradients" rules in `docs/archive/legacy/PROMPT_SAFEFRAME_REBUILD.md`):**
- **Palette:**
  - Midnight `#070914` (background);
  - Aurora Blue `#4A7DFF` (primary);
  - Violet `#9B5CFF`;
  - Mint `#2EE6B8` (ok / time);
  - Sunset `#FF8A5C` (attention);
  - Rose `#FF4D6D` (serious);
  - glass: white at 12–22 % with a 28–30 px background blur and a gradient hairline stroke.
- **Shapes:** primary actions use the Blue→Violet gradient. Time rings use the Mint→Blue gradient. The background has blurred aurora blobs. Sheet radius is 44, card 32, list group 24–28; buttons, chips and tab bar are capsules. Corners are continuous (squircle).
- **Fonts:** Figma renders **Inter as a stand-in**. Ship the **system fonts**: SF Pro with Dynamic Type on Apple platforms, Google Sans / Roboto with the M3 type scale on Android. Keep the sizes and weights from Figma.
- **Icons:** SF Symbols on Apple, Material Symbols Rounded on Android, matched to the Figma glyphs.
- **Glass on iOS 26:** use native Liquid Glass: `TabView`, toolbars, `.glassEffect()`, `GlassEffectContainer`, `.buttonStyle(.glass/.glassProminent)`. On iOS 17–25, fall back to `.regularMaterial`. With Reduce Transparency, use a 92 % opaque surface. With Increase Contrast, add a 2 pt stroke. Glass is for controls and floating surfaces; lists stay on solid surfaces. Use the installed `liquid-glass:liquid-glass` and `liquid-glass:liquid-glass-motion` skills.
- **Android:** Material 3 Expressive (floating toolbar, filter chips, large shapes), frosted surfaces via `RenderEffect` blur on Android 12+ with a solid fallback, no dynamic colour.
- **Copy:** Hungarian first, English second, exactly as in Figma and the existing `strings.xml`. iOS uses a String Catalog.
- **Verification:** after building each screen, compare your screenshot side by side with the exported Figma PNG, and fix spacing, radius, colour and type until they match. Put the before/after pairs in `docs/screenshots/`.

**Designs that are still missing in Figma** (Android row 2, Android Live Updates / status chip / Quick Settings / hub mode, all Wear OS screens) are listed in `docs/design/figma-scripts/README.md`. If Figma calls are available, draw them first in the same style. If not, build them in code as direct counterparts of the iOS frames and note it.

---

## 2. Architecture (write `docs/ARCHITECTURE.md` first)

```
SafeFrame/
├── SafeFrame-Android/      app (phone), :wear (Wear OS), :core (shared Kotlin: models, crypto, classifier, sync)
├── SafeFrame-iOS/          XcodeGen project.yml; app, extensions, watchOS app, SafeFrameKit (Swift package)
├── SafeFrame-Backend/      relay server (TypeScript)
├── codemagic.yaml          ios-simulator, ios-testflight, android, backend
└── docs/                   ARCHITECTURE, PRIVACY, DESIGN_SYSTEM, PAIRING_PROTOCOL, RUNBOOK, STORE_LISTING
```

Shared domain model, mirrored in Kotlin and Swift with the same JSON wire format:
- `Family`, `Device(role)`, `Limits`, `Schedule`, `Agreement`;
- `TimeRequest(minutes 5–120, reason?, status, grantedMinutes?)`;
- `SafetySignal(category, severity, time)`;
- `RequestReason`, `SignalCategory`.

Port `LimitPolicy`, `TextNormalizer`, `RiskLexicon` and `TextRiskClassifier` to Swift 1:1. Run the **same test vectors** on both platforms: put them in `docs/test-vectors/text-risk.json` and load them in both test suites.

---

## 3. Backend: an end-to-end encrypted relay (`SafeFrame-Backend/`)

**What the server is and is not:**
- It is a **blind mailbox + push trigger**. It never sees content, minutes, names or categories in plaintext.
- It stores only:
  - device ids, public keys, push tokens, family membership;
  - encrypted envelopes with a 7-day TTL;
  - pairing sessions with a 10-minute TTL.

**Stack:**
- TypeScript, Node 22 LTS, Fastify, PostgreSQL 16, Drizzle (or Prisma) migrations, Zod validation.
- Docker Compose; self-hostable on the owner's Proxmox behind a Cloudflare Tunnel.
- Domain via `SAFEFRAME_API_BASE_URL`; no hard-coded host.

**Identity:**
- Each device generates **X25519** (agreement) and **Ed25519** (signing) keys on first launch, stored in the Keychain / Android Keystore-wrapped storage.
- API calls are authenticated with Ed25519-signed requests (timestamp + nonce + body hash). There are no passwords and no accounts.

**Pairing** (write `docs/PAIRING_PROTOCOL.md`):
1. The child's phone creates a pairing session (`POST /pairing`). It shows a QR code: `safeframe://pair?sid=…&k=<child X25519 pub>&c=<6-digit code>`, plus the 6 digits for manual entry. Single use, 10-minute expiry.
2. The parent scans it (AVFoundation / CameraX + ML Kit barcode) and posts its public keys.
3. Both sides derive a shared family key with X25519 + HKDF-SHA256. Both show a **4-emoji safety code**, and the parent confirms that it matches on the child's phone. This blocks man-in-the-middle attacks.
4. The child's phone requires the **parent PIN** to finish pairing.
5. Several parents (both mum and dad) and several children are supported. Unpairing revokes the keys server-side and wipes them locally.

**Messages:**
- Encryption: ChaCha20-Poly1305 (IETF, 12-byte nonce). It is available in CryptoKit, Google Tink / libsodium and Node `crypto`.
- Types: `time_request`, `time_answer`, `signal`, `limits_update`, `agreement_update`, `quick_action` (+15 / Szünet / Alvásidő), `heartbeat`.
- Delivery:
  - Ordering and dedup use message ids. Retries use exponential backoff.
  - The outbox is persisted on the device, so it works offline.
  - **Parent changes (limits, quick actions) sync to the child's phone and are enforced there.**
- Endpoints:
  - `/devices` (register, rotate push token);
  - `/pairing` (create, claim, confirm);
  - `/families/:id/messages` (post, fetch since cursor, ack);
  - `/devices/:id` DELETE (GDPR erasure);
  - `/health`.

**Push (no plaintext in push payloads):**
- iOS: APNs token auth (`.p8`), `mutable-content: 1` with an encrypted blob. A **Notification Service Extension** decrypts it with the family key from the App Group/Keychain and rewrites the alert: "Bence +25 percet kér", "Zaklatás · 21:40 · magas".
- Android: FCM HTTP v1 **data-only** messages. The app decrypts them and posts the notification itself.
- **Notification actions work from the lock screen and the watch:**
  - "Mehet", "+15", "Most nem";
  - a `UNNotificationCategory` with an App Intent / background handler on iOS;
  - a `BroadcastReceiver` → WorkManager on Android.
  - The action sends an encrypted `time_answer`.

**Live Activities:**
- The child's time-left activity is updated **locally** on the child's phone; no push.
- The parent's "pending request" activity contains only "Kérés vár · +N perc".
- Starting it via ActivityKit push-to-start is **opt-in**, because Live Activity payloads cannot be end-to-end encrypted. Document this in PRIVACY.md.

**Ops:**
- Rate limits per device and IP; request size caps.
- Structured logs **without** payloads or tokens.
- `/metrics` (Prometheus); Postgres backups; migrations in CI.
- `docs/RUNBOOK.md`: deploy, rotate APNs/FCM keys, restore a backup.
- Secrets only via env / Codemagic / Docker secrets.

**Tests:**
- Unit tests (crypto envelope, pairing state machine, TTL purge).
- Integration tests against Postgres in Docker.
- A contract test that the Kotlin, Swift and TS encoders produce byte-identical envelopes for shared fixtures.

---

## 4. Android: finish and restyle (`SafeFrame-Android/`)

- Replace `ui/theme` and all screens with the Figma design. Keep the structure (`AppRoot`, `AppActions`, the screens) but rebuild the visuals 1:1. Keep `@Preview`s for every screen: light is not needed, dark aurora is the brand; add font scale 1.3 and RTL-safe previews.
- Add modules:
  - `:core` with models, crypto, the sync client (Ktor client or OkHttp; **INTERNET permission returns, used only by the sync client**), outbox and classifier;
  - `:wear` (Wear OS 4+).
- Pairing UI (QR + 6-digit code + emoji confirmation), multi-parent, unpairing.
- Real parent-device experience: the "Ma" tab, signals, requests, limits and quick actions now operate on the **paired child's** data. Keep the local "Szülői mód" on the child's phone as a fallback.
- Notifications: "Kérések", "Jelzések" and "Rendszer" channels; heads-up with actions; Wear bridging.
- **Live Updates** (Android 16 `Notification.ProgressStyle` / promoted ongoing notification) for the child's time left. The status-bar chip is the Dynamic Island counterpart.
- **Quick Settings tiles** (`TileService`): Szünet most, Alvásidő, +15 (parent device → sends a `quick_action`).
- **Glance widgets** 2×2, 4×2, 4×1 exactly as in Figma, with `actionRunCallback` buttons.
- **Wear OS app:**
  - parent: Ma, request notification with actions, a **Tile** and **complications**;
  - child: time ring, minute picker driven by the rotary crown/bezel, "Több időt kérek".
  - Data comes through the phone (Data Layer), not directly from the backend.
- The keyboard gets the Figma nudge styling. The classifier is unchanged (keep the tests green).
- The screen-protection engine stays unchanged: INT8 first with measured FP32 fallback, 320×320, 2 threads, FPS policy, fail-closed, METRIC-only logs.
- Play policy: justify `PACKAGE_USAGE_STATS`, `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE_SPECIAL_USE`, MediaProjection and the IME in-app and in `docs/STORE_LISTING.md`. Fill in the Data safety form text. Target the current Play target SDK.
- Release: R8 on, signed AAB + APK with the existing keystore (passwords from `local.properties` / env). Copy the APK to the repo root and to `Z:\APKs` (when it exists) per AGENTS.md.

---

## 5. iOS + watchOS (`SafeFrame-iOS/`, Swift 6, SwiftUI, iOS 17+ deployment, iOS 26 SDK)

`project.yml` (XcodeGen) targets:

| Target | Purpose |
| --- | --- |
| `SafeFrame` | App: parent and child roles, onboarding, pairing (camera QR), PIN in Keychain (PBKDF2 + lockout + recovery code) |
| `SafeFrameKit` | Swift package: models, crypto (CryptoKit), sync client, outbox, classifier, `LimitPolicy` |
| `SafeFrameKeyboard` | Keyboard extension: classifier on a background queue with debounce, Figma nudge UI, never blocks typing, stays inside the memory limit |
| `SafeFrameActivityMonitor` | DeviceActivity monitor (limits, downtime) |
| `SafeFrameShieldConfiguration` + `SafeFrameShieldAction` | Shield UI "Mára ennyi volt" + "Több időt kérek" |
| `SafeFrameNotificationService` | Decrypts pushes |
| `SafeFrameWidgets` | WidgetKit (small/medium/large, interactive App Intents, lock-screen accessories, tinted/clear rendering), **ActivityKit Live Activity + Dynamic Island**, **Control Center controls** (iOS 18 `ControlWidget`) |
| `SafeFrameWatch` | watchOS app: parent Ma, actionable request notification, child time ring, **Digital Crown** minute picker; WatchConnectivity |
| `SafeFrameWatchWidgets` | Complications + Smart Stack |

- App Group `group.com.childsafety.engine`; shared Keychain access group for the family key.
- **The keyboard extension writes signals to the App Group, so it needs "Full Access".** Explain this honestly in onboarding: it is used only for the local container and **the extension makes no network calls**. Enforce that in code review and with a unit test that the extension target does not link the network client.
- FamilyControls: request `.individual` / `.child` authorization; use `FamilyActivityPicker`, ManagedSettings shields and DeviceActivity schedules. The **distribution entitlement needs Apple approval**: the app must build and run without it and show "jóváhagyás folyamatban" where relevant.
- Screen protection does not exist on iOS: show the honest explanation screen.
- Accessibility: Dynamic Type up to AX5, VoiceOver labels, Reduce Motion (no morphing), Reduce Transparency and Increase Contrast fallbacks.
- `#Preview`s for every screen, in Hungarian and English.
- No local Mac: write against documented APIs only, keep the code warning-free, and rely on CI.

---

## 6. CI/CD (`codemagic.yaml`)

| Workflow | What it does |
| --- | --- |
| `ios-simulator` | XcodeGen → build + unit tests on the simulator, **no signing**. Must pass first; it is the iOS acceptance check. |
| `ios-testflight` | Signed build with an App Store Connect API key from a Codemagic environment group → TestFlight. Includes all extensions and the watch app. |
| `android` | `assembleRelease bundleRelease testReleaseUnitTest` + the `:wear` module; keystore + passwords from env; artefacts uploaded. |
| `backend` | Lint, test (Postgres service), build the Docker image, push to a registry from env; migrations dry-run. |

---

## 7. Production readiness checklist (all must be true before you call it done)

- [ ] Every Figma frame is implemented, with a side-by-side screenshot in `docs/screenshots/`. Deviations are listed with a reason.
- [ ] Pairing works end to end between a real Android phone and the emulator (and on iOS via TestFlight when available). A request goes child → parent push → action on lock screen/watch → child bonus applied in under 5 s on a good network.
- [ ] Offline: requests and parent changes queue and deliver later. No duplicate grants (idempotent message ids).
- [ ] Security:
  - pairing codes are single use and expire;
  - signed requests are verified;
  - replay protection is in place;
  - keys never leave secure storage;
  - unpairing and "Minden adat törlése" erase locally **and** on the server.
- [ ] Privacy:
  - no message text, keystrokes, screenshots or location ever leave the device;
  - the server stores only ciphertext and metadata;
  - `docs/PRIVACY.md` and the in-app privacy screen describe exactly this;
  - the App Store privacy labels and Play Data safety form match it.
- [ ] Tests green:
  - Kotlin unit (classifier vectors, limits, requests, crypto, sync);
  - Swift unit (same vectors);
  - backend unit + integration + cross-language envelope contract.
  - The UI smoke test (Android instrumented: onboarding → pairing mock → request → approve) passes.
- [ ] Performance:
  - the hot path rules from AGENTS.md are unchanged;
  - the guard polling stays battery-friendly;
  - widgets and Live Activities respect their update budgets.
- [ ] Localization complete in HU + EN; no hard-coded strings.
- [ ] Versioning:
  - Android `versionName 1.0.0`, `versionCode` > 34;
  - iOS `MARKETING_VERSION 1.0.0`, build number from CI;
  - backend `1.0.0`.
  - AGENTS.md, GEMINI.md and README.md (Hungarian) are updated for the new layout, the backend, the design system and the release process.
- [ ] `docs/DESIGN_SYSTEM.md` written from the Figma tokens (use the `design:design-system` skill). `design:accessibility-review` and `design:ux-copy` were run on the main screens, and their findings are fixed.

---

## 8. Final report

Report:
- what was built per platform;
- the Figma frames covered and any deviations;
- the backend deploy steps and required secrets (names only);
- the test results with counts;
- screenshots;
- exactly what is still unverified: the iOS build until Codemagic runs, the FamilyControls distribution entitlement, App Store / Play review, and real APNs/FCM credentials.

## Do NOT

- Send any child content (text, keystrokes, images, screen frames, location) off the device, or add analytics, ads or third-party trackers.
- Put plaintext in push payloads (except the documented opt-in Live Activity text).
- Commit secrets (APNs `.p8`, FCM service account, App Store Connect key, keystore passwords, database URLs).
- Delete `keystore/`, `_backup/` or `.git`, or rewrite published history.
- Drift from the Figma design without writing down why.
