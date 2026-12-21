# SOS 2.0 — child Android UI integration (branch 4.0)

Status: implemented on branch `4.0` (base `7a87503`). Protocol foundation:
`core/family-rules/SosIncidentModels.kt` (`SosRules`, `SosIncidentState`), wire/send APIs in
`app/family-and-protection/server-sync/FamilyMessageBuilders.kt` (`FamilyActions`), protocol spec
in `docs/PAIRING_PROTOCOL.md` §10. This document covers only the child-phone UI layer.

## Files

| File | Change |
| --- | --- |
| `SafeFrame-Android/app/family-and-protection/sos/ChildEmergencySosSender.kt` | edited — `SosSender.send` now calls `FamilyActions.sosCreateIncident(...)` (dual-send) |
| `SafeFrame-Android/app/screens/child/ChildHomeAndStatusScreens.kt` | edited — `Sos2ChildIncidentSection(state)` wired under the SOS row on "Ma"; KDoc updated |
| `SafeFrame-Android/app/screens/child/Sos2ChildFormat.kt` | **new** — pure, Android-free state mapping/formatting (unit-tested on the JVM) |
| `SafeFrame-Android/app/screens/child/Sos2ChildIncidentCard.kt` | **new** — the Compose status surface |
| `SafeFrame-Android/app/android-resources/res/values/strings_sos2_child.xml` | **new** — Hungarian strings (41 keys, `sos2_child_*`) |
| `SafeFrame-Android/app/android-resources/res/values-en/strings_sos2_child.xml` | **new** — English strings, same keys |
| `SafeFrame-Android/app/tests/unit/ui/Sos2ChildFormatTest.kt` | **new** — pure mapping tests |
| `SafeFrame-Android/app/tests/unit/ui/Sos2ChildStringsTest.kt` | **new** — HU/EN key parity, referenced-key and placeholder checks |

## Behavior

**Sending.** Every child SOS entry point — the "Ma" row's confirmation dialog, the Quick Settings
tile, the home-screen SOS widget — goes through `SosSender.send`, which now calls
`FamilyActions.sosCreateIncident(lastKnownLocation)`. That API is the single child send entry
point and **dual-sends**: the legacy `location` (when a fresh fix exists) + `signal` (SOS/HIGH)
go out first, exactly as the legacy `FamilyActions.sos` always did, then the new `sos_incident`.
Older parent apps see precisely what they always saw; SOS 2.0-aware parents additionally get the
shared incident. No caller outside `ChildEmergencySosSender.kt` had to change.

**Status surface** (`Sos2ChildIncidentSection`, under the SOS row on the child's "Ma" screen,
child role only). It renders nothing when there is no incident; otherwise it follows the newest
active incident, else the newest resolved one still inside `SosRules.RESOLVED_RETENTION_MS`
(24 h). It shows, all mapped by `Sos2ChildFormat` from `FamilyState.sosIncidents` — never
invented:

- active/resolved state with the send/resolve time (polite live region for status changes);
- each parent's **latest response** (SEEN / CAN_GO / CANNOT_GO / GOING), newest first — the shared
  model's own latest-per-parent rule;
- the **accepted primary responder** and **every competing PENDING claim together** — a conflict
  stays visible with an explicit footer; no claim silently overwrites another. On the child's
  **own active incident** (`Sos2IncidentView.canAcceptClaims`: active && `createdBy` == this
  phone's authenticated device id, read off the main thread once) each pending claim offers an
  explicit **approve button** labelled with the claimant's cleaned alias — never a raw device id —
  behind a confirmation dialog that explains the choice makes that parent the primary responder,
  withdraws the other pending claims, and is visible to the whole family. Acceptance goes only
  through `FamilyActions.sosAcceptPrimary(view.incidentId, claim.claimId)`, which fail-closes on
  CHILD role, own authenticated incident, active state and PENDING status (parent `supersedesId`
  takeover is rejected protocol-side); a `false` return sends nothing, changes nothing locally,
  and is shown as an honest failure note — never fabricated as success. A successful accept
  applies `SosRules.acceptClaim` locally at once (target ACCEPTED, other pending WITHDRAWN) and
  flushes immediately like every other send on this surface. Resolved incidents stay read-only;
- the **latest unexpired parent location share per parent** with timestamp and accuracy
  ("±12 m"), **no history**; a share that expires while the child watches disappears (a 30 s clock
  that advances only while the screen is RESUMED and only while a live share is shown); when all
  shares expired the surface says so instead of lingering; a **resolved incident shows no
  location at all** (resolve stops location);
- the **incident-scoped chat** plus the child's quick replies. The child's composer offers the two
  wire names that read naturally from the child's mouth (`OK_SEEN`, `CALLING_YOU`); all five
  protocol quick replies are *displayed* when a parent sends one. Free text follows the child's
  own `Caps.ALL` plus incident ownership (`Sos2ChildFormat.freeTextAllowed` mirrors
  `FamilyActions.sosChat`'s send/receive check): Android 4.0.6 announces `sos2_free_text` by default,
  while an older child build without the cap stays blocked. A parent uses only the incident creator's
  authenticated id in `sosFreeTextChildIds` with positive `sosFreeTextHeartbeatAt` proof, never
  family-wide `childCaps` or another child's cap. Raw zero/stale/equal/future reports cannot resurrect
  a grant, and a persisted future proof is denied at the gate.
  The draft is keyed by incident id and capped at `SosRules.MAX_FREE_TEXT_CHARS` (280);
- **resolve** only through `FamilyActions.sosResolve(incidentId)` after a confirmation dialog that
  states location sharing and chat stop for everyone. Resolution stops location/chat acceptance
  protocol-side; the surface then shows the resolved state read-only.

**Honesty rules.** A parent without a cleaned alias is shown as "Szülő (név nélkül)" / "Parent (no
name)" — a name is never fabricated from a device id. Location shares carry no alias of their own
(protocol), so a share's display name is derived only from that parent's real alias on the same
incident's responses/claims/chat, else the honest unknown fallback. When the phone is not paired
(`FamilySync.isPaired == false`) the surface says responses may still arrive later. Insane
accuracy figures (NaN/negative/infinite) are omitted, never guessed.

**Privacy.** The surface is in-app only: it posts no notification and no lockscreen content, so
message content never appears outside the unlocked app. It requests no location permission on the
child (parent location shares are display-only, parent → child).

**Design system.** Built only from the shared forest/premium components (`SectionHeader`,
`InsetGroup`, `GroupRow`, `RowDivider`, `CapsuleButton`, `SfIcons`, `Sf`/`SfPalette` tokens), so
the premium surfaces, entrance motion and the "Remove animations"/battery-saver fallbacks apply
unchanged. No new animation was added and nothing loops; the only clock is RESUMED-gated.
Accessibility: polite live regions on status/offline rows, merged semantics with content
descriptions on response/claim/location/chat rows and every button, 48 dp minimum touch targets.

**Family scoping.** The surface reads the same `FamilyState` the whole child screen receives from
`FamilyStore.state` — on the child phone that is this phone's own family (the sync layer applies
incoming messages inside `HouseholdScope`). No extra scoping is needed on the child role; no
parent-location permission is involved.

## APIs used

- `FamilyActions.sosCreateIncident(location, now)` — the single child send entry point (dual-send).
- `FamilyActions.sosChat(incidentId, kind, text, alias)` — quick reply / gated free text.
- `FamilyActions.sosResolve(incidentId, now)` — the only resolve path.
- `FamilyActions.sosAcceptPrimary(incidentId, claimId, now)` — the only claim-acceptance path
  (fail-closed: CHILD role, own authenticated incident, active, PENDING claim); wire
  `sos_primary_accept`.
- `FamilySync.identity.deviceId` — this phone's authenticated device id, read once off the main
  thread to gate the accept buttons (`canAcceptClaims`).
- `FamilyStore.state.value.sosIncidents` (`FamilyState.sosIncidents`) — `SosIncidentState` list.
- `FamilySync.isPaired`, `FamilySync.flushOnly()`, `FamilySync.syncNow()` — offline honesty and
  immediate push after a send (same pattern as the legacy SOS send).
- Shared model: `SosRules` (retention, free-text cap, capability name via `Caps.SOS2_FREE_TEXT`),
  `SosIncidentState.latestResponses()`, `SosLocationShare.isExpired`, `SosQuickReply.fromWire`.

## Known limitations (honest, by design)

- `FamilyActions.sosChat`/`sosResolve` apply the authenticated local echo immediately and enqueue
  the wire send; the tapped quick-reply button also shows a self-clearing "Elküldve"/"Sent" moment.
  No UI-only message is fabricated: the reducer/send API owns the echo and deduplication.
- No physical-device verification was done. The coordinator runs the JVM tests and records the
  final counts in `docs/changelogs/android/v4.0.6.md`; a device canary is still required.

## Tests

- `Sos2ChildFormatTest` (JVM, pure): focus rules (active wins, retention window, no-incident),
  role-aware free-text gate (own `Caps.ALL` on the child; the authenticated incident creator's
  per-child cap on a parent, with family/parent caps and other children rejected), accuracy rounding and
  omission, honest blank aliases, latest-unexpired-per-parent location shares with no history and
  none after resolve, latest-per-parent responses, competing claims coexisting, accepted claim
  singled out while pending ones stay visible, claim acceptance gated to the own active incident
  (own device id matches `createdBy`; other/unknown device id and resolved incidents fail closed)
  with the row carrying the claim id (never a device id), resolve disabling chat/resolve,
  expired-share honesty flag, chat row mapping, location alias learned only from real events,
  child quick-reply wire-name validity.
- `Sos2ChildStringsTest`: HU/EN identical key sets, no blanks, every `R.string.sos2_child_*`
  referenced in the child SOS sources exists in both languages, no dead keys, placeholder counts
  match across languages, all five protocol quick-reply labels present, the seven claim-acceptance
  strings present in both languages.

Central verification on the integrated branch subsequently ran `:app:testDebugUnitTest` successfully;
the child format/string tests are included in that run. The earlier string checks were additionally
simulated with a local XML/regex script and passed (48 keys, both languages, no missing/dead keys,
placeholder parity). No physical-device UI test has been performed.
