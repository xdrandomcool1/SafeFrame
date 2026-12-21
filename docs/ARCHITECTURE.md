# SafeFrame 1.0 – Architecture

> Promise: **Content never leaves the child's phone. Only end-to-end encrypted signals and
> requests travel between family devices.**

## Repository layout

```
SafeFrame/
├── SafeFrame-Android/      :app (phone), :wear (Wear OS 3+), :core (shared Kotlin: models, crypto, classifier, sync, watch contract)
├── SafeFrame-Backend/      blind relay (TypeScript, Fastify, PostgreSQL)
├── SafeFrame-iOS-Parent/   SafeFrame Szülő: parent-only iPhone app (SwiftUI) + SafeFrameParentKit (Swift package)
├── codemagic.yaml          android, ios-parent, backend
└── docs/                   ARCHITECTURE, PRIVACY, DESIGN_SYSTEM, PAIRING_PROTOCOL, RUNBOOK, STORE_LISTING
    └── test-vectors/       text-risk.json, envelope.json (shared by the Kotlin, Swift and TS tests)
```

## Components

| Component | Runs on | Knows plaintext? | Responsibility |
| --- | --- | --- | --- |
| Child app | child phone | yes (own data only) | Enforces limits locally, runs the keyboard classifier and the AI screen protection (NudeNet on-device, black plates over other apps), emits `signal`, `time_request`, `heartbeat` and `app_list` envelopes, applies `limits_update` / `time_answer` / `quick_action` / `protection_update`. |
| Parent app | parent phone (Android parent role, or the iPhone app SafeFrame-iOS-Parent) | yes (family data) | Shows Ma / Hol van? / Korlátok / Megállapodás, answers requests, edits limits, chooses which of the child's apps the AI screen protection watches and how often, sends quick actions. |
| Watch app | watch | yes, via phone | Mirror of the paired phone over the Wear Data Layer. Never talks to the backend. |
| Widgets, tiles | phone | yes (local) | Read the local family state written by the app. The parent's 4×2 location widget also loads OpenStreetMap tiles. |
| Sync rounds | phone | yes | Without push: every 5 s (parent) / 10 s (child) while the app is open, once a minute on the child's Android phone while the screen is on (limit guard), and a background round (WorkManager 15 min). Android adds FCM wake-ups when the build has a Firebase project (app/family-and-protection/server-sync/PushNotificationHandler.kt). |
| Relay backend | server | **no** | Device registry, pairing sessions, encrypted mailbox (7-day TTL), push trigger. |

## Shared domain model (`:core`, wire JSON)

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
| `SignalCategory` | `BULLYING`, `GROOMING`, `PERSONAL_DATA`, `SELF_HARM`, `EXPLICIT_IMAGE`, `LIMIT_REACHED`, `PROTECTION_OFF`, `SCREEN_PROTECTION_OFF` |
| `ScreenProtection` | `enabled`, `allApps`, `apps: [String]` (package names), `frequency: REALTIME \| BALANCED \| SAVER \| LOW`, `revision` |
| `ChildApp` | `p` (package name), `l` (app name) |

`TextRiskClassifier` tests load `docs/test-vectors/text-risk.json`.

## Message flow

```
child phone                         relay                         parent phone / watch
───────────                         ─────                         ────────────────────
TimeRequest ─encrypt(familyKey)─▶ POST /families/:id/messages
                                    store envelope (TTL 7 d)
                                    push: data-only blob ──────────────▶ FCM service
                                                                              decrypt → "Bence +25 percet kér"
                                                                              [Mehet] [+15] [Most nem]
                                  ◀─ POST time_answer envelope ──────────────── action handler
pull GET …/messages?since=cursor ◀─ push
apply grant (idempotent by request id)
```

Parent changes (`limits_update`, `agreement_update`, `quick_action`) follow the same path in the
other direction and are **enforced on the child's phone** by `UsageGuardService`; `protection_update` by
`ScreenFrameProcessor` (which apps, how often) and `ProtectionController` (on/off).

### Plaintext message (inside the envelope)

```json
{ "type": "time_request", "body": { … }, "sentAt": 1761900000000 }
```

Types: `time_request`, `time_answer`, `signal`, `limits_update`, `agreement_update`,
`quick_action` (`PLUS_15`, `PAUSE_NOW`, `BEDTIME_NOW`), `heartbeat`, `location`, `pin_update`,
`protection_update`, `app_list`, `app_list_request`, `checkin` (3.7.6).

### Delivery rules

- Every envelope has a client-generated UUIDv4 `id`. The server rejects duplicates (idempotent
  POST); receivers keep a seen-set, so a retried `time_answer` never grants twice.
- Each device persists an **outbox**; sends retry with exponential backoff (1 s → 5 min, jitter).
- Receivers fetch with a per-device cursor (`since`) and `ack` it; the server drops an envelope
  once every recipient has acked it, or after 7 days.
- Ordering: by server cursor; `limits_update` / `agreement_update` / `protection_update` carry a
  `revision` and the highest revision wins (last-writer-wins per family).

### Message bodies

| Type | Body (JSON) |
| --- | --- |
| `time_request` | `{"id": ms, "minutes": 5–120, "reason"?: "HOMEWORK", "requestedAt": ms}` |
| `time_answer` | `{"requestId": ms, "approved": bool, "grantedMinutes": int, "note"?: string}` (`note` from 3.7.6, at most 80 characters, also in `pause_answer`) |
| `checkin` | `{"id": ms, "kind": "ARRIVED" \| "DEPARTED", "atMillis": ms, "place"?: string}` – child → parent, at most one per minute (PAIRING_PROTOCOL.md §9) |
| `signal` | `{"category": "BULLYING", "severity": "HIGH", "atMillis": ms}` |
| `limits_update` | `{"limits": Limits, "revision": ms}` |
| `agreement_update` | `{"agreement": Agreement, "revision": ms}` |
| `quick_action` | `{"action": "PLUS_15" \| "PAUSE_NOW" \| "PAUSE_END" \| "BEDTIME_NOW" \| "BEDTIME_END", "at": ms}` |
| `heartbeat` | `{"usedMinutes", "dayKey", "week": [7], "limitMinutes", "bonusMinutes", "bonusDay", "pauseUntil", "bedtimeFrom", "childName", "screenProtection": bool}` |
| `protection_update` | `{"protection": {"enabled", "allApps", "apps": [package], "frequency", "revision": ms}}` – parent → child; an older `revision` is ignored |
| `app_list` | `{"apps": [{"p": package, "l": name}], "at": ms}` – child → parent, at most 400 launcher apps, sent when the list changed (checked every 10 min) or on request |
| `app_list_request` | `{"at": ms}` – parent → child |
| `location` | `{"lat", "lon", "accuracy", "speed", "at"}` – metres, m/s (negative = unknown), millis; child → parent, newest wins |
| `pin_update` | `{"salt", "hash", "iter", "at"}` – the parent PIN's PBKDF2-HMAC-SHA256 record (base64url, 32-byte hash), never the PIN; both directions, newest `at` wins; sent after setting/changing the PIN and by both phones right after pairing. Since 2.15.0 the PIN is set on the child's phone and proven by the parent at pairing (PAIRING_PROTOCOL.md §3a), so both records are the same PIN; the parent's (newer) one wins |
| `sos_incident` | `{"id": uuid, "createdAt": ms}` – 4.0, child → family: a new shared SOS incident (PAIRING_PROTOCOL.md §10) |
| `sos_response` | `{"id": uuid, "incidentId": uuid, "response": "SEEN"\|"CAN_GO"\|"CANNOT_GO"\|"GOING", "atMillis": ms, "alias"?: string}` – 4.0, parent → family |
| `sos_primary` | `{"id": uuid, "incidentId": uuid, "claimedAt": ms, "alias"?: string}` – 4.0, parent → family: **claim-only**; competing claims coexist, any `supersedesId` rejected |
| `sos_primary_accept` | `{"incidentId": uuid, "claimId": string, "acceptedAt": ms}` – 4.0, child → family: the only way to resolve competing claims; requires `incident.createdBy == sender`, active incident, PENDING claim |
| `sos_location` | `{"id": uuid, "incidentId": uuid, "lat", "lon", "accuracy", "at": ms, "expiresAt": ms}` – 4.0, parent → child, active incident only, opt-in, expiring (≤ 1 h), no history |
| `sos_chat` | `{"id": uuid, "incidentId": uuid, "kind": "QUICK_REPLY"\|"FREE_TEXT", "text": string, "atMillis": ms, "alias"?: string}` – 4.0, both directions; free text only behind the incident creator's authenticated latest-heartbeat `sos2_free_text` cap (announced by default in Android 4.0.6 / iOS 4.0.5; parents evaluate a local per-child set), max 280 chars |
| `sos_resolve` | `{"incidentId": uuid, "resolvedAt": ms}` – 4.0, child → family: stops location/chat acceptance; resolved incidents pruned after 24 h |

Receivers apply them idempotently: a request id is added once, an answer only changes a
`PENDING` request (so a retried `time_answer` never grants twice), signals are deduplicated by
category + time. Parent-only types are ignored on a child phone and vice versa.


## Crypto summary

Details in [PAIRING_PROTOCOL.md](PAIRING_PROTOCOL.md).

- Device identity: X25519 (agreement) + Ed25519 (request signing), created on first launch, kept
  in Android Keystore-wrapped storage.
- Family key: 32 random bytes, distributed during pairing, wrapped under the pairing key.
- Envelope: ChaCha20-Poly1305 (IETF, 12-byte random nonce) with AAD binding family, sender, id
  and timestamp.
- API auth: Ed25519 signature over method, path, timestamp, nonce and body hash. No accounts.

## Platform specifics

- **Android** – Kotlin + Compose (Material 3 Expressive, Liquid Glass tokens), `minSdk 29`.
  INTERNET is used only by the `:core` sync client. AI screen protection: MediaProjection +
  SafeFrame Vision (NudeNet 320n based, FP32) + opaque black `MaskPlateView` plates in
  `TYPE_APPLICATION_OVERLAY` windows (GEMINI.md §3). The parent's `protection_update` chooses
  the watched apps (foreground app from UsageStatsManager, `app/ai/screen-capture/TrackCurrentOpenApp.kt`;
  unknown app = watched, fail closed) and a scan-frequency floor on the adaptive 2/5/8 FPS policy
  (`ScanFrequency`: REALTIME 0 ms, BALANCED 500 ms, SAVER 1 s, LOW 2 s). Android only lets the
  child's phone grant screen capture, so a parent's "on" posts a reminder that opens the system
  dialog (`app/ai/screen-capture/StartStopProtectionController.kt`); a capture the system ends while the phone is in use
  sends a `SCREEN_PROTECTION_OFF` signal. Parent phone: "Hol van?" tab (OpenStreetMap map in the app,
  "open in maps" hands the point to the maps app), Quick Settings tiles (Szünet / Alvásidő / +15) and a Glance
  widget (2×2, 4×1, 4×2). Child phone: location via `LocationManager` PendingIntent updates,
  time left in the limit guard's ongoing notification (the Live Activity counterpart).
- **Wear OS** (`:wear`, same applicationId and key as the phone) – child: time ring and a
  rotary-crown minute picker; parent: Ma, the pending request with Mehet / +15 / Most nem, quick
  actions; a tile and a complication (SHORT_TEXT, RANGED_VALUE). State comes from the phone as one
  Data Layer item (`/safeframe/state`, `core/watch-contract/PhoneToWatchMessageContract.kt`), actions go back as messages
  (`/safeframe/action`). No INTERNET permission.
- **Backend** – Node 22, Fastify, Zod, PostgreSQL 16, Docker Compose, Prometheus `/metrics`.
