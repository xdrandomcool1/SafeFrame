# SafeFrame 1.0 – Architecture

> Promise: **Content never leaves the child's phone. Only end-to-end encrypted signals and
> requests travel between family devices.**

## Repository layout

```
SafeFrame/
├── SafeFrame-Android/      :app (phone), :wear (Wear OS 3+), :core (shared Kotlin: models, crypto, classifier, sync, watch contract)
├── SafeFrame-iOS/          XcodeGen project.yml; app, extensions, watchOS app, SafeFrameKit (Swift package)
├── SafeFrame-Backend/      blind relay (TypeScript, Fastify, PostgreSQL)
├── codemagic.yaml          ios-simulator, ios-testflight, android, backend
└── docs/                   ARCHITECTURE, PRIVACY, DESIGN_SYSTEM, PAIRING_PROTOCOL, RUNBOOK, STORE_LISTING
    └── test-vectors/       text-risk.json, envelope.json (shared by Kotlin, Swift and TS tests)
```

## Components

| Component | Runs on | Knows plaintext? | Responsibility |
| --- | --- | --- | --- |
| Child app | child phone | yes (own data only) | Enforces limits locally, runs the keyboard classifier and optional screen protection, emits `signal` and `time_request` envelopes, applies `limits_update` / `time_answer` / `quick_action`. |
| Parent app | parent phone | yes (family data) | Shows Ma / Korlátok / Megállapodás, answers requests, edits limits, sends quick actions. |
| Watch apps | watch | yes, via phone | Mirror of the paired phone over WatchConnectivity / Wear Data Layer. Never talk to the backend. |
| Widgets, Live Activities, tiles | phone | yes (local) | Read the App Group / DataStore snapshot written by the app. |
| Notification Service Extension (iOS) | phone | yes, after decrypting | Decrypts the push blob with the family key and renders the alert locally (only with APNs credentials; the sideloaded builds poll instead). |
| Sync rounds (both platforms) | phone | yes | Without push: every 5 s (parent) / 10 s (child) while the app is open, once a minute on the child's Android phone while the screen is on (limit guard), and a background round (WorkManager 15 min / iOS background refresh). Android adds FCM wake-ups when the build has a Firebase project (sync/Push.kt). |
| Relay backend | server | **no** | Device registry, pairing sessions, encrypted mailbox (7-day TTL), push trigger. |

## Shared domain model (Kotlin ⇄ Swift, same JSON)

All wire JSON uses `camelCase` keys, enums as `SCREAMING_SNAKE_CASE` strings, times as Unix
milliseconds (`Long` / `Int64`).

| Type | Fields |
| --- | --- |
| `Family` | `id`, `members: [Device]` |
| `Device` | `id`, `role: PARENT \| CHILD`, `displayName` (encrypted, never sent to the server in clear) |
| `Limits` | `dailyLimitMinutes`, `downtime: Schedule`, `alwaysAllowed: [String]`, `blockedCategories: [AppCategory]` |
| `Schedule` | `startMinute`, `endMinute`, `enabled` |
| `Agreement` | `rules: [String]`, `parentConfirmedAt?`, `childConfirmedAt?` |
| `TimeRequest` | `id`, `minutes` (5–120, step 5), `requestedAt`, `reason?: RequestReason`, `status: PENDING \| APPROVED \| DENIED`, `grantedMinutes?` |
| `SafetySignal` | `category: SignalCategory`, `severity: LOW \| MEDIUM \| HIGH`, `atMillis` |
| `RequestReason` | `HOMEWORK`, `FINISH_GAME`, `TALKING`, `MUSIC_SPORT` |
| `SignalCategory` | `BULLYING`, `GROOMING`, `PERSONAL_DATA`, `SELF_HARM`, `EXPLICIT_IMAGE`, `LIMIT_REACHED` |

`LimitPolicy`, `TextNormalizer`, `RiskLexicon` and `TextRiskClassifier` are ported 1:1 to Swift.
Both suites load `docs/test-vectors/text-risk.json`.

## Message flow

```
child phone                         relay                         parent phone / watch
───────────                         ─────                         ────────────────────
TimeRequest ─encrypt(familyKey)─▶ POST /families/:id/messages
                                    store envelope (TTL 7 d)
                                    push: data-only / mutable-content blob ─▶ NSE / FCM service
                                                                              decrypt → "Bence +25 percet kér"
                                                                              [Mehet] [+15] [Most nem]
                                  ◀─ POST time_answer envelope ──────────────── action handler
pull GET …/messages?since=cursor ◀─ push
apply grant (idempotent by request id)
```

Parent changes (`limits_update`, `agreement_update`, `quick_action`) follow the same path in the
other direction and are **enforced on the child's phone** by `UsageGuardService` (Android) or
ManagedSettings / DeviceActivity (iOS).

### Plaintext message (inside the envelope)

```json
{ "type": "time_request", "body": { … }, "sentAt": 1761900000000 }
```

Types: `time_request`, `time_answer`, `signal`, `limits_update`, `agreement_update`,
`quick_action` (`PLUS_15`, `PAUSE_NOW`, `BEDTIME_NOW`), `heartbeat`, `location`.

### Delivery rules

- Every envelope has a client-generated UUIDv4 `id`. The server rejects duplicates (idempotent
  POST); receivers keep a seen-set, so a retried `time_answer` never grants twice.
- Each device persists an **outbox**; sends retry with exponential backoff (1 s → 5 min, jitter).
- Receivers fetch with a per-device cursor (`since`) and `ack` it; the server drops an envelope
  once every recipient has acked it, or after 7 days.
- Ordering: by server cursor; `limits_update` / `agreement_update` carry a `revision` and the
  highest revision wins (last-writer-wins per family).

### Message bodies

| Type | Body (JSON) |
| --- | --- |
| `time_request` | `{"id": ms, "minutes": 5–120, "reason"?: "HOMEWORK", "requestedAt": ms}` |
| `time_answer` | `{"requestId": ms, "approved": bool, "grantedMinutes": int}` |
| `signal` | `{"category": "BULLYING", "severity": "HIGH", "atMillis": ms}` |
| `limits_update` | `{"limits": Limits, "revision": ms}` |
| `agreement_update` | `{"agreement": Agreement, "revision": ms}` |
| `quick_action` | `{"action": "PLUS_15" \| "PAUSE_NOW" \| "PAUSE_END" \| "BEDTIME_NOW" \| "BEDTIME_END", "at": ms}` |
| `heartbeat` | `{"usedMinutes", "dayKey", "week": [7], "limitMinutes", "bonusMinutes", "bonusDay", "pauseUntil", "bedtimeFrom", "childName"}` |
| `location` | `{"lat", "lon", "accuracy", "speed", "at"}` – metres, m/s (negative = unknown), millis; child → parent, newest wins |
| `pin_update` | `{"salt", "hash", "iter", "at"}` – the parent PIN's PBKDF2-HMAC-SHA256 record (base64url, 32-byte hash), never the PIN; both directions, newest `at` wins; sent after setting/changing the PIN and by the child right after pairing (restamped, so the child's PIN becomes the family's) |

Receivers apply them idempotently: a request id is added once, an answer only changes a
`PENDING` request (so a retried `time_answer` never grants twice), signals are deduplicated by
category + time. Parent-only types are ignored on a child phone and vice versa.

## iOS targets

| Target | Sources | Links |
| --- | --- | --- |
| SafeFrame (app) | `App/`, `Shared/` | SafeFrameKit, SafeFrameSync |
| SafeFrameKeyboard | `Keyboard/`, `Shared/Design`, `Shared/Model` | SafeFrameKit only (no network code) |
| SafeFrameActivityMonitor | `ActivityMonitor/`, `Shared/Model`, `Shared/ScreenTime` | SafeFrameKit |
| SafeFrameShieldConfiguration / ShieldAction | `Shield/`, `ShieldAction/` | – |
| SafeFrameNotificationService | `NotificationService/`, `Shared/Model`, `Security`, `Sync` | SafeFrameKit, SafeFrameSync |
| SafeFrameWidgets (widgets, Live Activities, Controls) | `Widgets/`, `Shared/…` | SafeFrameKit, SafeFrameSync |
| SafeFrameWatch / SafeFrameWatchWidgets | `Watch/`, `WatchWidgets/` | SafeFrameKit (data via WatchConnectivity) |

## Crypto summary

Details in [PAIRING_PROTOCOL.md](PAIRING_PROTOCOL.md).

- Device identity: X25519 (agreement) + Ed25519 (request signing), created on first launch, kept
  in Keychain / Android Keystore-wrapped storage.
- Family key: 32 random bytes, distributed during pairing, wrapped under the pairing key.
- Envelope: ChaCha20-Poly1305 (IETF, 12-byte random nonce) with AAD binding family, sender, id
  and timestamp.
- API auth: Ed25519 signature over method, path, timestamp, nonce and body hash. No accounts.

## Platform specifics

- **Android** – Kotlin + Compose (Material 3 Expressive, Liquid Glass tokens), `minSdk 29`.
  INTERNET is used only by the `:core` sync client. Screen-protection engine unchanged
  (see AGENTS.md / GEMINI.md §3). Parent phone: "Hol van?" tab (opens the position in the
  phone's maps app; no map SDK), Quick Settings tiles (Szünet / Alvásidő / +15) and a Glance
  widget (2×2, 4×1, 4×2). Child phone: location via `LocationManager` PendingIntent updates,
  time left in the limit guard's ongoing notification (the Live Activity counterpart).
- **Wear OS** (`:wear`, same applicationId and key as the phone) – child: time ring and a
  rotary-crown minute picker; parent: Ma, the pending request with Mehet / +15 / Most nem, quick
  actions; a tile and a complication (SHORT_TEXT, RANGED_VALUE). State comes from the phone as one
  Data Layer item (`/safeframe/state`, `core/watch/WatchContract.kt`), actions go back as messages
  (`/safeframe/action`). No INTERNET permission.
- **iOS** – Swift 6, SwiftUI, iOS 17+ (iOS 26 SDK, native Liquid Glass with material fallback),
  FamilyControls / ManagedSettings / DeviceActivity. Keyboard extension makes **no network
  calls**. Built on Codemagic.
- **Backend** – Node 22, Fastify, Zod, PostgreSQL 16, Docker Compose, Prometheus `/metrics`.
