# SOS 2.0 — Parent Android UI, Notifications & Opt-in Location Sharing (branch 4.0)

Status: implemented on branch `4.0`, rebased onto `9f218e5` (`v3.7.13`, Android versionCode 106).
The 4.0 line uses Android `4.0.0` / versionCode `107` and Wear `4.0.0` / `1107`. Hardened per
independent privacy/integration review (findings A–E). The integrated Kotlin/Swift checks and the
iOS simulator app build have run; physical-device and APK installation testing remain separate
release gates.

## What this adds

The child's phone dual-sends an SOS: the legacy `signal` (SOS/HIGH, optional location) goes out
first so older parent apps announce it exactly as before, then the new `sos_incident` for
SOS 2.0-aware parents (see `core/family-rules/SosIncidentModels.kt`, docs/PAIRING_PROTOCOL.md §10).
This change is the **parent Android** side: incident list/detail UI, notifications with inline
response actions, and strictly opt-in parent→child location sharing.

## Review fixes applied (second pass)

| Finding | Fix |
|---|---|
| **HIGH: cross-family dedupe suppression** | All `Sos2ParentDedupe` SharedPreferences keys are now prefixed with the family id (`familyKey@base`). One child's SOS can never suppress another child's alarm. Pure key rules in `Sos2DedupeRules.scopedKey`/`belongsToFamily`. |
| **MEDIUM: no cleanup callers** | `MainActivity.wipeAllData()` and `FamilySyncManager.eraseEverywhere()` stop/clear location, dedupe and notification-slot state. `forgetFamily()` clears the removed family's dedupe, location and slot state; see `docs/SOS2_PARENT_COORDINATOR_PATCH.md` (applied). |
| **A/P1: no runtime permission launcher** | `Sos2IncidentScreens.kt` now has `rememberLauncherForActivityResult(RequestMultiplePermissions)` at the opt-in tap. Rationale shown before, denial state after. `start()` called from grant callback and from ON_RESUME when opted-in + granted. "Sharing active" only shown when permission is actually held. Background location never requested. |
| **B/P2: notification ID collision** | SOS2 IDs use a dedicated band `8600 + slot` (256 slots per family). **Collision-safe slot allocator** (`Sos2NotificationSlotAllocator`): each incident gets a unique, stable, persisted slot — a raw 8-bit hash has ~52% collision probability at 20 incidents (birthday paradox). Slots are reconciled against active incidents and freed on resolve. Pure allocation logic in `Sos2NotificationIdRules.allocateSlot`/`freeSlot`/`reconcile` with regression tests. |
| **C: legacy capabilities lost on reorder** | When the incident arrives first and the legacy signal is deduped, the legacy interactive notification (map / Útvonal / Leállítás) is **still posted** — only the 5-second alarm is suppressed, never the notification. Both arrival orders preserve all capabilities. |
| **D: wrong-family send** | `Sos2ActionWorker` now fails closed: unknown family id → no-op; missing family id with multiple families → no-op; missing family id with exactly one family → sends there (safe single-child case). |
| **D2: wrong-family location state** | `syncWithIncidents` and `onFix` now resolve the share's **own** family state via `FamilyStore.stateOf(slot)` instead of `FamilyStore.state` (selected family). A non-selected family's active share is never stopped or sent under the selected family. Send is dispatched inside `HouseholdScope` for the share's family. |
| **E: listener leak on role mismatch** | `onFix` now calls `stopAll()` (unregisters the listener) on role mismatch instead of merely returning. |
| **Protocol: claim-only primary** | Parents can only create PENDING primary claims via `FamilyActions.sosClaimPrimary(incidentId)`. The child explicitly approves the primary responder via the child-gated `sos_primary_accept` wire message — parents can never hand off, take over, or accept a claim. Competing PENDING claims stay visible in the UI; no parent accept button exists. |

## Files

### New files (owned by this change)

| File | Purpose |
|---|---|
| `app/family-and-protection/sos/Sos2ParentDedupe.kt` | Family-scoped dedupe of legacy SOS `signal` vs `sos_incident`. Pure rules: `Sos2DedupeRules` (decision + key scoping), `Sos2NotificationIdRules` (ID bands). |
| `app/family-and-protection/sos/Sos2ParentLocationSharing.kt` | Family-scoped parent→child location sharing. Own-family state resolution, background executor for encrypt+send, listener cleanup on role mismatch. Pure rules in `Sos2LocationShareRules`. |
| `app/family-and-protection/sos/Sos2ActionReceiver.kt` | `BroadcastReceiver` + `Sos2ActionWorker` for inline actions. Fail-closed on wrong/ambiguous family. Pure mapping in `Sos2ActionRules`. |
| `app/screens/parent/Sos2IncidentScreens.kt` | Incident list + detail UI with runtime permission launcher, denial state, on-resume sharing start. |
| `app/android-resources/res/values/strings_sos2_parent.xml` | Hungarian strings (default). |
| `app/android-resources/res/values-en/strings_sos2_parent.xml` | English strings. |
| `app/tests/unit/family-and-sync/Sos2ParentRulesTest.kt` | Unit tests: dedupe, reorder symmetry, family key isolation, notification ID bands, action mapping, location rules. |
| `docs/SOS2_PARENT_UI.md` | This document. |
| `docs/SOS2_PARENT_COORDINATOR_PATCH.md` | Record of the applied `FamilySyncManager.kt` cleanup and lifecycle hardening. |

### Modified files (owned by this change)

| File | Change |
|---|---|
| `app/family-and-protection/notifications/ParentAlertNotifications.kt` | Family-scoped dedupe call sites (pass `familyId`). Legacy path always posts interactive notification; only alarm is deduped. SOS2 notification IDs use the collision-safe 8600+ slot allocator; resolve cancels the persisted ID before freeing it. |
| `app/family-and-protection/server-sync/BackgroundSyncRunner.kt` | Calls `Sos2ParentLocationSharing.syncWithIncidents(app)` after every sync round. |
| `app/family-and-protection/server-sync/FamilySyncManager.kt` | Per-family unpair and full-wipe cleanup for dedupe, location sharing and notification slots. |
| `app/screens/MainNavigationRoot.kt` | New `AppDestination.SOS_INCIDENT` / `SOS_INCIDENT_LIST`; `PendingNavigation.Target` carries `incidentId`. |
| `app/screens/MainActivity.kt` | `takeDestination` reads `EXTRA_SOS_INCIDENT_ID`. `wipeAllData()` calls SOS2 cleanup (`stopAll`/`clearAll`/`clear`/slot `clearAll`). |
| `app/screens/parent/ParentTodayHomeScreen.kt` | New `TodaySub.SOS_INCIDENTS` / `SOS_INCIDENT` pages; `Sos2ActiveIncidentCard` on Today home. |
| `app/android-resources/AndroidManifest.xml` | Registers `.sync.Sos2ActionReceiver` (not exported). |

## Exact behavior

### Alerting & dedupe (family-scoped)

- All dedupe state is scoped by family id. Two children's SOS events never interact.
- **Either half arrives first**: the first half fires the alarm and posts its notification; the
  second half (exact same event timestamp, same family) does NOT re-fire the alarm but **still posts its own
  notification** — the legacy interactive map/directions/stop notification AND the incident
  notification with SEEN/CAN_GO/GOING actions are both available regardless of arrival order.
- **Fail safe toward alerting**: non-positive timestamps, clock skew beyond the window, or a stale
  earlier alert all result in "alert".

### Permission flow (review finding A/P1)

1. Parent taps "Helyzet megosztása bekapcsolása" (opt-in).
2. Opt-in is recorded. If foreground permission already granted → sharing starts immediately.
3. If not granted → system permission dialog shown via `rememberLauncherForActivityResult`.
4. Grant callback → `start()` called. Denial → honest denial message shown.
5. ON_RESUME → if opted-in + granted + not sharing + incident still active → `start()` called.
6. "Sharing active" indicator only shown when `sharing && hasPermission` — never when no fix can flow.
7. Background location is **never** requested. If not held, the UI labels "foreground only" honestly.

### Location sharing family isolation (review finding D2)

- `syncWithIncidents` and `onFix` resolve state via `FamilyStore.stateOf(household.slotOf(familyKey))`
  — the share's **own** family, not the currently selected one. The detail UI passes an explicit
  family id to opt-in/start/stop and re-checks that family on resume.
- If the family was unpaired or cannot be verified → fail closed and stop the listener; unpair also
  clears that family's state.
- The encrypt+send runs inside `HouseholdScope.run(Scope(familyKey, slot))` so the envelope lands
  in the correct family. Opt-out, stop and queued-send paths re-check the active session.
- Role mismatch → `stopAll()` (listener unregistered, not just ignored).
- The parent surface shows only its own parent→child share. Other parents' precise fixes are not
  rendered on Android or iOS parent screens; the child receives the shared fixes.

### Inline action worker (review finding D)

- Family extra present + known → sends inside that family's `HouseholdScope`.
- Family extra present + unknown (unpaired since notification) → **no-op** (fail closed).
- Family extra missing + exactly one family → sends there (safe single-child case).
- Family extra missing + multiple families → **no-op** (ambiguous, fail closed).

## Permission / manifest changes

- **No new permissions.** `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`,
  `ACCESS_BACKGROUND_LOCATION` were already declared and are reused.
- **New manifest entry**: `.sync.Sos2ActionReceiver` (`android:exported="false"`).

## Tests

`Sos2ParentRulesTest` ran in the centralized post-rebase Gradle verification. The full run was
**BUILD SUCCESSFUL**: core **275 tests, 0 failures/errors, 3 skipped** and app **645 tests, 0
failures/errors/skips**. Covered here:

- **Dedupe**: same-timestamp, within-window, outside-window, stale-alert, non-positive timestamps.
- **Reorder symmetry**: incident-first and legacy-first both dedupe on the exact shared timestamp;
  distinct timestamps (including repeat presses within seconds) never dedupe.
- **Family key isolation**: different families produce different keys; `belongsToFamily` correctly
  identifies scope; `clearFamily` filter only removes the target family's keys.
- **Notification ID bands**: SOS2 band (8600–8855) does not overlap any existing ID (4210, 7001,
  7002, 7101, 7103, 7199, 7376) for any family slot 0–7; does not overlap other families' bands;
  specific regression: 7376 (checkin) not in SOS2 range.
- **Slot allocator collision safety**: 20 concurrent incidents all get unique slots (raw hash has
  ~52% collision probability here); same incident keeps its slot across reconcile; reconcile frees
  resolved incidents' slots; freed slots are reused (lowest-first); band-full returns null;
  notificationIdForSlot stays within the band.
- **Action mapping**: all four responses round-trip; unknown/null → null.
- **Location rules**: permission matrix, TTL cap, expiresAt cap, all four mayShare gates.

## Tests NOT run / release gates

- **No physical-device testing** of: foreground/background location sharing reliability, notification
  inline actions on real OEM launchers/lock screens, alarm dedupe timing under real network conditions,
  permission dialog flow on real devices, or Wear OS action rendering.
- The host-side unit tests do not prove real-phone SOS delivery, battery use, thermals, or location
  accuracy. These require an owner-approved canary before any release claim.

## Coordinator integration status

The former coordinator-only cleanup is **applied** in `FamilySyncManager.kt`: `forgetFamily()`
clears dedupe/location/notification slots for the removed family, and `eraseEverywhere()` stops and
clears all three state stores. See `docs/SOS2_PARENT_COORDINATOR_PATCH.md` for the exact calls and
the additional resolve/location lifecycle hardening.
