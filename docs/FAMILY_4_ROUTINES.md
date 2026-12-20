# Family Routines — 4.0 Foundations

> **Status: foundations only.** Pure, tested core logic on both platforms. NOT yet wired to any
> UI, wire message, relay change, or the limit guard. This document records what exists and what
> remains unintegrated.

## What exists

| File | Platform | Role |
| --- | --- | --- |
| `SafeFrame-Android/core/family-rules/FamilyRoutines.kt` | Kotlin/JVM | Core rules |
| `SafeFrame-Android/core/tests/FamilyRoutinesTest.kt` | Kotlin/JVM | Tests |
| `SafeFrame-iOS-Parent/SafeFrameParentKit/code/Model/FamilyRoutines.swift` | Swift | Mirror |
| `SafeFrame-iOS-Parent/SafeFrameParentKit/tests/FamilyRoutinesTests.swift` | Swift | Tests |

Both sides are pure (no Android/iOS imports) and mirror each other; keep them in step.

## Concepts

### Routine kinds

`RoutineKind`: `SCHOOL`, `SLEEP`, `HOMEWORK`, `TRAVEL`, `WEEKEND`, `CUSTOM`.
The first five are the unified profiles; `CUSTOM` is parent-named.

### Time windows (`RoutineWindow`)

A daily window in minutes after midnight. **Wraps past midnight** (sleep 21:00 → 07:00):
`contains(m)` is true for `m >= start || m < end` when wrapping. `start == end` means empty
(never active). This is deliberately separate from the limits system's `Schedule`, which carries
an `enabled` flag tied to the limit guard; a routine that exists in the list is active on its days.

### Days (`RoutineDay`)

`MON`…`SUN` with `weekdays`, `weekend`, `all` presets. `RoutineDay.of(millis)` resolves the day
from the shared calendar (DST-safe).

### One routine (`FamilyRoutine`)

`id`, `kind`, `name` (cleaned, ≤ 40 chars), `window`, `days`, `revision` (the parent's edit time).

### Per-child selection

Routines are selected **per child** (`activeForChild(selections, childId, now)`). Children are
fully independent: an absent child yields an empty list, never another child's routines. At most
`MAX_ROUTINES_PER_CHILD` (8) routines per child, enforced by `upsert`.

### Wrapping midnight across days

For a wrapping window (e.g. Friday 21:00 → 07:00), the **morning part belongs to the previous
day's instance** and is active only when that previous day is in the routine's `days`.
`activeNow` resolves this from the calendar; `isActiveAt(minute, day)` is the lower-level check.

### Explicit active/pending state — no silent adoption

`RoutineApplyState` mirrors the `ApplyState` honesty model (AGENTS.md rule 10):

| State | Meaning |
| --- | --- |
| `ACTIVE` | Child confirmed this revision or newer (or nothing was ever sent) |
| `PENDING` | Sent, child has not confirmed yet (offline, asleep, not synced) |
| `UNCONFIRMED` | Child does not report revisions (older app) |

`RoutineApplyState.of(sentRevision, appliedRevision, childReports)` computes the state.
`FamilyRoutines.mayAdoptChildValues(pendingSentRevision, childAppliedRevision, childReports)`
answers whether the parent may replace its displayed values with the child's reported ones:
**never while a pending edit exists** — the parent's intent wins until the child confirms.

### Next transition

`minutesUntilNextTransition(routine, minuteOfDay, day)` returns minutes until the next start or
end, for "starts in 10 minutes" / "ends in 10 minutes" notices. Null when no days or empty window.
It walks **yesterday plus the next 8 days**, so every weekday is visited — including today's
weekday next week (a Monday-only routine asked on Monday evening starts next Monday) — and
yesterday covers a wrapping window whose morning part is still running (sleep Friday 21:00 →
07:00 asked on Saturday 06:00 ends at 07:00 today, in 60 minutes). Only strictly future
transitions count. "Yesterday" is computed with calendar days, not a 24-hour step, so DST
transitions cannot misjudge the day (same rule as `LimitPolicy.streak`).

## What remains unintegrated

- **No wire message.** Routines do not travel between devices yet. A future `routine_update` /
  `routine_state` message would need mirroring in `FamilyMessageBuilders.kt` + SafeFrameParentKit
  `WireCodec`/`ParentReducer` and shared vectors in `docs/test-vectors/` (AGENTS.md rule 10).
- **No UI.** No screen reads `FamilyRoutines` yet. Parent routine picker, child "current routine"
  display, and per-child selection UI are all future work.
- **No limit-guard integration.** Routines do not currently block or pause anything. Wiring them
  into `LimitPolicy.decide` (e.g. homework time pausing games) is a separate, owner-reviewed change.
- **No storage.** `ChildRoutineSelection` is not persisted anywhere yet; the state lives only in
  memory / test fixtures.
- **No relay change.** Nothing server-side is needed or implied by these foundations.

## Design decisions

- **Separate `RoutineWindow` from `Schedule`.** `Schedule.enabled` means "this limit rule is
  switched on"; a routine's existence in the list already means active. Reusing `Schedule` would
  couple routines to the limits system's semantics.
- **Revision-based honesty, same as remote settings.** The active/pending model matches
  `PendingRemoteSettingsTracker.kt` so the parent UI can show applied/pending consistently across
  all remote-managed state.
- **Per-child by construction.** Selections are keyed by `childId`; there is no "family-wide
  routine" concept that could leak one child's configuration into another's (AGENTS.md rule 12:
  every child is its own family).
