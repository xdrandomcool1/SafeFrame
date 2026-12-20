# SOS 2.0 — Widgets & Wear OS Surfaces (branch 4.0)

Status: implemented on branch `4.0` (base `7a87503`; version line is coordinated centrally). The
integrated Kotlin checks have run; no commit, push, or physical watch/device test is implied.

## Scope & ownership

This change touches only the areas owned by the SOS 2.0 widget/wear task:

| Area | Path |
|---|---|
| Widget state mapping (new) | `SafeFrame-Android/app/widgets/Sos2WidgetState.kt` |
| Widget action callbacks (new) | `SafeFrame-Android/app/widgets/Sos2WidgetActions.kt` |
| Child SOS widget (modified) | `SafeFrame-Android/app/widgets/ChildSosWidget.kt` |
| Parent alerts widget (modified) | `SafeFrame-Android/app/widgets/ParentAlertsWidget.kt` |
| Feed builder (modified) | `SafeFrame-Android/app/widgets/WidgetStateAndFeed.kt` |
| Watch contract (modified) | `SafeFrame-Android/core/watch-contract/PhoneToWatchMessageContract.kt` |
| Watch glance rules (modified) | `SafeFrame-Android/core/watch-contract/WatchGlanceRules.kt` |
| Wear OS app screen (modified) | `SafeFrame-Android/wear/code/WatchMainScreen.kt` |
| Wear OS tile (modified) | `SafeFrame-Android/wear/code/WatchCardSurfaces.kt` |
| Wear strings (modified) | `SafeFrame-Android/wear/android-resources/res/values/strings.xml` (+ `values-en/`) |
| Widget tests (new) | `SafeFrame-Android/app/tests/unit/family-and-sync/Sos2WidgetStateTest.kt` |
| Watch contract tests (new) | `SafeFrame-Android/core/tests/Sos2WatchContractTest.kt` |
| Phone-side watch bridge (modified) | `SafeFrame-Android/app/family-and-protection/watch/WearOsPhoneBridge.kt` |
| Phone bridge tests (new) | `SafeFrame-Android/app/tests/unit/family-and-sync/WatchBridgeSosTest.kt` |

## Scope boundaries (other workstreams)

- `SafeFrame-Android/app/family-and-protection/server-sync/FamilyMessageBuilders.kt` —
  `FamilyActions.sosRespond` / `sosResolve` / `SosCreateIncident` are used as-is.
- `SafeFrame-Android/core/family-rules/SosIncidentModels.kt` — protocol models used as-is.
- `SafeFrame-Android/app/android-resources/res/values/strings_sos2_child.xml` and
  `strings_sos2_parent.xml` (HU + EN) — created by another agent; the widget composables
  reference these existing resources via `context.getString()`. Widget-compact format strings
  that don't yet exist (e.g. a dedicated `"%1$d · %2$s: %3$s"` response-summary pattern) are
  flagged below for the strings owner.
- `SafeFrame-Android/app/family-and-protection/watch/WearOsPhoneBridge.kt` — integrated with the
  locale-neutral contract and strict family-scope actions; see the bridge section below.
- Core protocol, detector, family/migration, child/parent screens, notifications, iOS, and
  docs owned by other agents.

## Implemented behavior

### Child phone — `ChildSosWidget`

- The existing 3-tap arm/confirm/cooldown send flow (`SosWidgetStateMachine`) is **unchanged**.
  Tap 1 silent pre-arm, tap 2 red "Biztos?", tap 3 sends once via `SosSender.send` + 5 s cooldown.
- When the child has an active SOS 2.0 incident (`FamilyState.sosIncidents` with
  `status == ACTIVE`), the IDLE/PRE_ARMED phase shows a status card below the SOS button:
  - Localised active-title header with a resolve button
    (`Sos2ResolveCallback` → `FamilyActions.sosResolve` — same call as the in-app UI).
  - Response summary from `sos2_child_responses_empty` or a count + alias + localised label.
  - Primary-claim state from `sos2_child_primary_pending_sub` / `sos2_child_primary_conflict_footer`
    / `sos2_primary_is` (all via `context.getString()`).
- The status card is only rendered in IDLE/PRE_ARMED — it never interferes with the
  CONFIRMING or COOLDOWN phases, so it cannot cause a duplicate SOS send.
- No precise parent location and no chat text are shown on the widget.
- **All user-facing strings come from existing HU/EN resources** — no hardcoded literals.

### Parent phone — `ParentAlertsWidget`

- The scrollable feed now includes **SOS 2.0 incident cards** (inserted after the legacy SOS
  alarm stop banner, before open requests). Each card shows:
  - Child name (when multi-child) + "SOS · " + localised active/resolved label + time.
  - Latest response per parent (up to 3): "<alias>: <localised label>" via
    `Sos2WidgetStrings.forSummary()`.
  - Primary-claim line from `sos2_child_primary_pending_sub` / `sos2_primary_competing_title`
    / `sos2_primary_is` (all via `context.getString()`).
  - For active incidents: four inline response buttons localised via
    `Sos2WidgetStrings.forButton()` (`sos2_action_seen` / `sos2_action_can_go` /
    `sos2_action_going` / `sos2_action_cannot_go`) — via `Sos2RespondCallback` →
    `FamilyActions.sosRespond`, scoped to the incident's `familyId` through
    `ParentAlertsWidget.runInChildScope`.
- Responding from the widget never sends a new SOS and never triggers the legacy 5-second
  alarm — it is a response to an incident the child already opened.
- The legacy `SosActiveBanner` (5-second alarm stop button) is preserved unchanged.
- **All user-facing strings come from existing HU/EN resources** — no hardcoded literals.

### Feed builder — `WidgetStateAndFeed.kt`

- `ParentWidgetFeed` gained `sosIncidents: List<Sos2WidgetIncidentItem>` and
  `totalActiveSosIncidents`. `isEmpty` now accounts for SOS incidents.
- `ParentWidgetFeedBuilder.build` populates `sosIncidents` via
  `Sos2WidgetStateMapper.parentView(children, defaultChildName)`.

### Pure state mapping — `Sos2WidgetState.kt`

- `Sos2WidgetStateMapper.childView(state, now, defaultChildName)` — child role only; returns
  own incidents sorted active-first then newest, capped at `MAX_INCIDENTS_SHOWN` (5).
- `Sos2WidgetStateMapper.parentView(children, defaultChildName)` — parent role only; aggregates
  across all children with `familyId` scope preserved for inline actions.
- `Sos2WidgetIncidentItem` carries only display-safe data: no location, no chat text, no raw
  device ids (aliases only).
- `Sos2WidgetStrings` maps `SosResponse` enum values to string-resource IDs (`forSummary` =
  third-person, `forButton` = first-person). **Zero user-facing strings** in this file — every
  label is localised through the existing HU/EN SOS2 resources at the UI layer.

### Wear OS — contract (`core/watch-contract/`)

- `WatchSnapshot` gained optional SOS fields — **all locale-neutral** (enum names, counts,
  aliases only; no pre-localised strings cross the Data Layer):
  `sosActiveCount`, `sosIncidentId`, `sosChildName`, `sosCreatedAt`, `sosResponseCount`,
  `sosLatestResponseAlias`, `sosLatestResponseName` (SEEN/CAN_GO/CANNOT_GO/GOING),
  `sosClaimStateName` (NONE/PENDING_ONE/COMPETING/ACCEPTED), `sosPrimaryAlias`,
  `sosCompetingCount`. `hasActiveSos` requires both count > 0 and a non-null incident id.
- `WatchAction.SosRespond(incidentId, response)` — new watch→phone action (wire type
  `"sos_respond"`). The response is the locale-neutral enum name. The phone-side
  `WatchBridge.handle` routes this to `FamilyActions.sosRespond` with a parent-role check.
- `WatchGlance.Kind.SOS_ACTIVE` — new glance kind. When the snapshot is from today and
  `hasActiveSos` is true, SOS_ACTIVE takes priority over TIME_REQUEST / PAUSE_REQUEST / LEFT /
  USED. Yesterday's SOS fields are ignored (same `sameDay` rule as protection/rest).
- SOS glance carries no minute number (`hasNumber == false`) — it is a status, not a count.

### Phone-side watch bridge — `WearOsPhoneBridge.kt`

- `sosSnapshotFields()` now emits only the locale-neutral contract fields: counts, enum names and
  display aliases. It emits no pre-localised Hungarian summary and no raw device id, location or
  chat text. The watch builds its own HU/EN display strings from those fields.
- `handleSosRespond()` keeps the parent-role gate and resolves the incident's unique family slot
  before sending. Unknown, ambiguous or missing-family incidents are strict no-ops; a response is
  never sent into whichever family happens to be selected.

### Wear OS — rendering (`wear/`)

- **Parent watch app** (`WatchMainScreen.kt`): when `s.hasActiveSos`, a red `SosIncidentBanner`
  appears at the top of the `ScalingLazyColumn` with the child name, response summary, claim
  summary (red when competing), and four inline response chips (SEEN / CAN_GO / GOING /
  CANNOT_GO) that send `WatchAction.SosRespond`. All display strings are built on the watch
  from the locale-neutral contract fields via `stringResource()` helpers
  (`sosResponseSummary()`, `sosClaimSummary()`, `sosHasCompetingClaims()`).
- **Child watch app**: when `s.hasActiveSos`, a red status card appears above the time ring
  showing the localised "SOS active" title, the response summary, and the claim summary.
  No resolve button on the watch (the child resolves from the phone widget or app).
- **Tile** (`WatchCardSurfaces.kt`): `SOS_ACTIVE` glance shows "SOS" as the big figure in red,
  the child name / localised "SOS active" as caption, the response summary as status (built
  from locale-neutral fields via `context.getString()`), and a competing-claims warning line.
  The tile button opens the watch app (where the response chips live) — it never sends a
  response directly from the tile.
- **Strings**: `wear/android-resources/res/values/strings.xml` (HU) and `values-en/strings.xml`
  (EN) carry the full SOS2 string set with format args (`sos_response_summary`,
  `sos_claim_accepted`, `sos_claim_competing`, etc.). HU/EN key parity is verified by
  `Sos2WatchStringsParityTest`.

## Privacy guarantees

- No precise parent location on any widget, tile, or watch surface. `SosLocationShare` data is
  never mapped into widget items or watch snapshots by this change.
- No chat text (quick-reply or free-text) on any widget, tile, or watch surface.
- Unknown/stale data is labelled, never fabricated: no responses = "Még nincs válasz"; a
  resolved incident shows "lezárva"; yesterday's SOS data is ignored on the watch.

## Duplicate-send / duplicate-alarm safety

- The child widget's send path (`ChildSosTapCallback` → `SosSender.send`) is untouched. The new
  incident status card has no send button — only a resolve button.
- Parent response buttons call `FamilyActions.sosRespond`, which only sends a `sos_response`
  wire message. It does not call `SosSender.send`, does not record a new SOS signal, and does
  not trigger `SosAlertPlayer`.
- The legacy SOS alarm banner and `ParentStopSosCallback` are unchanged.

## Tests

| Test file | Location | Covers |
|---|---|---|
| `Sos2WidgetStateTest.kt` | `app/tests/unit/family-and-sync/` | Child/parent view mapping, role gating, response/claim summaries, family scoping, active-vs-resolved ordering, max-cap, no location/chat leak |
| `Sos2WatchContractTest.kt` | `core/tests/` | Locale-neutral SOS field round-trip, backward compat (absent fields), `hasActiveSos` logic, no pre-localised strings in contract, SOS_ACTIVE glance priority, yesterday exclusion, SosRespond action round-trip |
| `Sos2WatchStringsParityTest.kt` | `core/tests/` | HU/EN key parity for wear SOS2 strings, format-arg count matching, required keys present |
| `WatchBridgeSosTest.kt` | `app/tests/unit/family-and-sync/` | Locale-neutral `sosSnapshotFields` mapping, strict family-scope no-ops, response validation, and location/chat/device-id leak prevention |

**Central verification:** the integrated `:core:test` and `:app:testDebugUnitTest` tasks ran
successfully and include all three widget/watch test classes above. No physical watch or phone
instrumentation test has been performed.

## Remaining follow-ups

1. **Widget-compact format strings** are cosmetic, not a localization blocker: the app widgets
   use the existing HU/EN SOS2 resources for user-facing words. A dedicated format resource could
   replace the remaining response-line/title concatenation later.
2. **iOS parent / SafeFrameParentKit** has its own SOS 2.0 wire, reducer, incident UI and location
   changes; this document only covers the Android widget/Wear surfaces. The shared protocol vectors
   and Swift tests are verified centrally.
3. **Device verification remains:** real-phone SOS delivery, inline notification actions, location
   permission/lifecycle behavior and Wear OS rendering still require an on-device canary.
