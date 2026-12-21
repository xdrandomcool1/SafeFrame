# SOS 2.0 — iOS Parent App UI Integration (4.0)

Branch `4.0`, app layer only (`SafeFrame-iOS-Parent/App/**`, `project.yml` location usage
description, `xtool/Info.plist.in`). The wire protocol, models and reducer live in
SafeFrameParentKit (`SosIncidentModels.swift`, `IncomingMessageStateUpdater.swift`) and are
**not** modified here. Protocol reference: docs/PAIRING_PROTOCOL.md §10, shared vectors
docs/test-vectors/sos2.json.

## What was added

### Files created

| File | Purpose |
|---|---|
| `App/Services/SosLocationSharing.swift` | `CLLocationManager` wrapper: opt-in, foreground-only, one-shot fix per share |
| `App/Services/SosAlertDedupe.swift` | Pure exact-timestamp SOS alert dedupe with pre-batch and batch-local state; repeat presses always alert |
| `App/Screens/SosIncidentsScreen.swift` | Incident list (`SosIncidentsScreen`), detail (`SosIncidentDetailScreen`), all SOS UI components and `SosLabels` |
| `Tests/Sos2UiTests.swift` | App-level tests: labels, notification dedup, optimistic state, free-text cap |

### Files modified

| File | Change |
|---|---|
| `App/ParentAppState.swift` | `AppModel`: `openSosIncidentId`, `sosLocationSharing`, `sosParentAlias`, `myDeviceId`, `sosRespond`, `sosClaimPrimary`, `sosSendChat`, `sosShareLocation`, `sosStopLocationSharing`, `sosIncidentDidResolve`, `openSosIncident`; resolve effect stops sharing + clears notifications; SOS notification dedupe captures the pre-batch state |
| `App/Screens/MainTabNavigationScreen.swift` | `Route.sosIncidents` (Today tab); `openSosIncidentId` → opens SOS list |
| `App/Screens/TodayScreen.swift` | `SosIncidentsCard` + `SosIncidentSummaryLine`: active SOS 2.0 incidents on "Ma" |
| `App/Services/LocalNotificationsHelper.swift` | SOS 2.0 effects → notifications; legacy signal + `sos_incident` exact-timestamp dedup with pre-batch/batch-local baselines; no chat content in notifications; `clearSosIncident` |
| `App/SafeFrameParentApp.swift` | Notification tap with `sosIncidentId` → `model.openSosIncident` |
| `project.yml` | `NSLocationWhenInUseUsageDescription` (Hungarian, opt-in only, foreground-only) |
| `xtool/Info.plist.in` | Same location usage description for the xtool build |

## Behavior

### Incident list (`Route.sosIncidents`, Today tab)
- All active incidents first (newest on top), then recently resolved (kept for
  `SosRules.resolvedRetentionMs` = 24 h).
- Each row: status badge (AKTÍV), time, my latest response, other parents' count, primary
  responder, competing-claims count, chat message count.
- Swipe action: quick "Úton vagyok" (GOING) response.
- Tap → detail sheet.

### Incident detail (sheet from the list)
- **Status header** on sand paper: active/resolved, created/resolved time.
- **My response**: 2×2 grid of SEEN / CAN_GO / CANNOT_GO / GOING buttons; current choice
  highlighted; optimistic local update via `SosRules.applyResponse`.
- **Responses**: latest response per parent, newest first; "Te" for this iPhone, alias or
  "Másik szülő" for others.
- **Primary claim** (4.0 hardened, claim-only): accepted primary shown (marked as approved by
  the child's phone); competing PENDING claims always visible. Parents create PENDING claims
  only — they **cannot** accept, hand off, or take over. Only the child's `sos_primary_accept`
  marks a claim ACCEPTED. Honest Hungarian label: "A gyerek telefonja hagyja jóvá az elsődleges
  segítőt". When another parent is the accepted primary, the UI offers "Én is jelentkezem"
  (a new PENDING claim for the child to consider), never a takeover.
- **Location sharing** (ACTIVE only):
  - Explicit opt-in button "Egyszeri helyzet megosztása"; permission requested only at that moment.
  - Honest label: "Egyszeri helyzet · csak előtérben" (one-shot fix, foreground only, no background location).
  - One-shot fix sent via `ParentReducer.sosShareLocation`; TTL 30 min (max
    `SosLocationShare.maxTtlMs` = 1 h); latest-only per parent, no history. Does not refresh itself.
  - "Frissítem" re-sends a new one-shot fix; "Leállítom" opts out; resolve stops sharing automatically.
  - Only this iPhone's own parent→child share is shown. Other parents' precise fixes are never
    rendered on the parent surface; the child receives those shares.
- **Chat**: message bubbles (mine right/terra, others left/forest); quick-reply chips
  (ON_MY_WAY, CALLING_YOU, STAY_CALM, HELP_COMING, OK_SEEN); free text field only for an active
  incident whose creator is in `sosFreeTextChildIds` with positive, non-future `sosFreeTextHeartbeatAt` proof.
  iOS parent 4.0.5 announces the cap by default, but family-wide `childCaps`, another child's cap,
  a timestamp-less/future grant, or an older/unknown child never authorizes it. Raw zero/stale/equal/
  future reports cannot resurrect a grant. Drafts are keyed by incident id.
- **Resolved**: read-only summary (responses, primary, message count); no input controls.

### Notifications (`Notifier`)
- `sosIncidentOpened` → time-sensitive "SOS – {name} segítséget kér" (no location, no chat).
- `sosResponseReceived` / `sosPrimaryClaimReceived` / `sosChatReceived` → active-level
  notifications; **chat body never includes message text** (lock-screen privacy).
- `sosIncidentResolved` → active-level "SOS lezárva"; clears all delivered notifications
  for that incident.
- **Dedup**: a legacy SOS `signal` and a `sos_incident` for the same child produce only one alert
  when their event timestamps are exactly equal (the dual-send shares `now`). The notifier uses the
  pre-batch state plus alerts already posted in the current batch, so either arrival order works and
  the two halves cannot suppress each other. Different timestamps are genuine repeat presses and
  always alert; legacy SOS notifications are otherwise preserved unchanged.
- Notification tap with `sosIncidentId` → opens the SOS list and presents the incident detail.

### Outgoing actions (all through `ParentReducer`)
- `sosRespond` → `sos_response` (optimistic local apply + send).
- `sosClaimPrimary` → `sos_primary` (PENDING claim only; no `supersedesId` — parents cannot
  hand off or take over, 4.0 hardening). Reducer Outgoing obtained first; local optimistic
  PENDING claim applied only when the outgoing is non-nil and the incident is active.
- `sosSendChat` → `sos_chat` (quick reply always; free text cleaned, cap-gated).
- `sosShareLocation` → `sos_location` (one fix, expiring, latest-only).

### Incoming effects (through the existing sync loop)
- `ParentReducer.handle` produces `.sosIncidentOpened` / `.sosResponseReceived` /
  `.sosPrimaryClaimReceived` / `.sosChatReceived` / `.sosIncidentResolved`.
- `AppModel.apply` routes them to `Notifier.post` and stops location sharing on resolve.

## Privacy & safety rules implemented

- Location permission requested **only at opt-in**, never at launch; when-in-use only.
- Location sharing: ACTIVE incidents only, expiring, latest-only, no history, stopped on
  resolve/opt-out; foreground-only limitation labelled in the UI. Parent screens show only their
  own share, never another parent's precise coordinates.
- Free text chat disabled unless the active incident creator's authenticated newest heartbeat announced
  `sos2_free_text` with positive high-water proof; new child builds announce it by default, while
  older/unknown children, other children's caps and timestamp-less grants remain blocked. Raw
  nonpositive timestamps never become `now`; future-dated reports never grant or advance high-water,
  and persisted future proofs are denied. Stale reports cannot resurrect a grant, equal timestamps
  revoke fail-closed, and absent/capless newer heartbeats remove only that sender.
- No chat content, no location coordinates in any notification body.
- Competing primary claims never silently overwritten — only the child's explicit
  `sos_primary_accept` resolves the conflict (4.0 hardening: parents cannot hand off/take over).
- ETA is never shown as a promise; only relative times ("3 perce") from actual timestamps.

## Accessibility

- All text uses system fonts / `sfDisplay` (Dynamic Type aware); `AdaptiveStack` and
  `LazyVGrid` reflow at accessibility sizes.
- VoiceOver: rows are `.accessibilityElement(children: .combine)` with full Hungarian labels;
  buttons carry `.accessibilityLabel` / `.accessibilityHint`; selection state via
  `.accessibilityAddTraits(.isSelected)`.
- Reduce Motion / Low Power Mode: `SfEase.arrive` replaced by a 150 ms cross-fade; symbol
  effects are `.nonRepeating`.

## Tests actually run

- `SafeFrameParentKit`: **234/234 Swift tests passed** on the final review-fix tree.
- `SosAlertDedupe.swift`: a standalone Swift harness passed **21/21 checks**, covering both dual-send
  arrival orders, pre-batch and batch-local dedupe, and genuine repeat presses.
- Full app + widget extension: `xcodegen generate` followed by an unsigned **iOS Simulator Debug
  build succeeded** with Xcode 27.3, with zero warning/error diagnostics on the final review-fix tree.
  Log: `/tmp/safeframe-final3-ios-build.log`.
- Changed app files also passed `swiftc -parse` syntax verification.

`Tests/Sos2UiTests.swift` contains `Sos2LabelTests`, `Sos2NotificationDedupTests`,
`Sos2OptimisticStateTests`, `Sos2FreeTextCapTests`, `Sos2IncidentRowModelTests`,
`Sos2FreeTextCapabilityGateTests`, `Sos2LocationAuthorizationTests`, and the claim-hardening tests.
**These app UI tests were not executed:** `project.yml` defines only `application` and
`app-extension` targets, so the file has no unit-test target. Adding one remains a separate
coordinator/owner decision; the successful app build is not a substitute for running them.

## Review fixes (follow-up)

1. **`SosLocationSharing.locationManagerDidChangeAuthorization`** was empty — a pending one-shot
   share was never resumed when the user granted permission. Fixed: the delegate now forwards
   authorization changes; `handleAuthorizationChange` requests the fix on
   `.authorizedWhenInUse`/`.authorizedAlways` when a share is pending, and fails cleanly
   (clears pending state, sets a Hungarian error) on `.denied`/`.restricted`.
2. **Late-fix guard**: `handleLocation` now checks `sharingIncidentId != nil` before delivering
   a fix, so a fix arriving after opt-out (`stopSharing`) or incident resolve
   (`incidentResolved`) is discarded.
3. **Free-text capability gate**: `AppModel.sosSendChat` and `ParentReducer.sosChat` require an active
   incident, the creator's authenticated device in `sosFreeTextChildIds`, and positive
   `sosFreeTextHeartbeatAt` proof before sending `.freeText`. Send/receive use raw heartbeat timestamps:
   stale/equal/zero/future reports cannot resurrect a grant, and future proofs are denied. Family-wide
   `childCaps` is not authority. Quick
   replies are never blocked; child senders are limited to their own incident.
4. **UI honesty**: location sharing labels now say "Egyszeri helyzet · csak előtérben"
   (one-shot fix, foreground only), "nem frissül magától" (does not refresh itself), and the
   share button reads "Egyszeri helyzet megosztása". The implementation is one-shot per tap;
   continuous background sharing was NOT implemented (no background location entitlement,
   battery/privacy risk).
5. **Primary claim hardening (4.0 protocol change)**: `ParentReducer.sosClaimPrimary` now
   returns `Outgoing?` and returns nil for any non-nil `supersedesId` — parent handoff/takeover
   is no longer allowed. Only the child's `sos_primary_accept` marks a claim ACCEPTED. Changes:
   - `AppModel.sosClaimPrimary` is claim-only: no `supersedesId` parameter; fails closed for
     unknown/inactive incidents (toast, nothing sent); obtains the reducer Outgoing first and
     applies the optimistic local PENDING claim only when the outgoing is non-nil.
   - `SosPrimaryClaimSection`: removed all handoff/takeover UI ("Én viszem", "Átadom neki",
     "Átveszem tőle"), the confirmation dialog, and all `supersedesId` call sites. Added honest
     label "A gyerek telefonja hagyja jóvá az elsődleges segítőt". When another parent is the
     accepted primary, offers "Én is jelentkezem" (a new PENDING claim), never a takeover.

6. **Parent-location privacy**: removed the other-parents' location list and Maps link from the
   iOS parent detail. The protocol direction is parent→child only; the parent sees its own
   optimistic share, while the child receives parent fixes.

7. **SOS alert dedupe (critical review fix)**: `ParentAppState.apply` now captures the pre-batch
   state and `Notifier.post` also tracks alerts posted earlier in the same batch. Previously the
   post-batch baselines could make both dual-send halves skip their notifications. Dedupe is exact
   timestamp equality on both platforms, not a 90/120-second window, so repeat SOS presses alert.

## Blockers / notes

- **No app test target exists** in `project.yml`; `Tests/Sos2UiTests.swift` still needs test-target
  wiring (coordinator/owner decision). The file was not executed; the executed evidence is the
  ParentKit suite, the 21-check dedupe harness, syntax checks, and the successful simulator app build.
- Demo mode (`DemoChild`) does not yet simulate SOS 2.0 incidents; the UI works with optimistic
  local state but the demo child ignores `sos_*` outgoing messages (ParentKit file, not owned).
- Parent display alias (`sosParentAlias`) is a simple UserDefaults string; no Settings UI was
  added for it (kept minimal per scope).
- Location sharing is **one-shot per tap** by design (not continuous). Continuous background
  sharing was considered and rejected: the app has no background location entitlement
  (`UIBackgroundModes` is `fetch` only), and continuous sharing would be a battery/privacy risk
  without a clear requirement.
