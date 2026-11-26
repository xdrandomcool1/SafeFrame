# SafeFrame 2.10.1 — the two lines become one product

2.10.0 was the competition build: the proof screens on top of the newest detector. It was also the
last release that **lacked the family features**, because the repository had two divergent lines
since 2.5.0 and neither contained the other.

2.10.1 ends that. The family subsystems from the old `origin/main` line are ported onto the 2.10.0
engine — as additions, not as a merge. Nothing from 2.10.0 was removed, no threshold changed, and
the detector generation is untouched.

## Why a port and not a merge

The two lines forked from 2.5.0 and each rewrote the same core files independently. A real merge was
**33 conflicted files** across `PreciseSpatialDetector`, `ScreenFrameProcessor`, `SafetyCascadeEngine`,
`FamilyActions`, `PolicyEngine`, `FamilyModels`, `LimitPolicy`, `TodayScreen` and more, with the
decisive fact that `origin/main`'s detector is still **2.6.0-level** — it has zero occurrences of
`TemporalConfirm`, `AppRules`, `candPart`, `confirmMargin`, `ModelRuntime`, `PerfBreakdown`,
`MaskMerge` or `RegionMatcher`.

So the engine stays 2.10.0 and only the missing modules come across. That is additive, reviewable,
and it cannot silently drop a detector generation.

## What came across

### Core (`:core`, shared)

- `FamilyModels.kt`: `SignalCategory.SOS`; `Limits.school` + `Limits.schoolBlocked` (weekday-only,
  off by default); `ScreenProtection.familyDns`; `FamilyState.places` + `insidePlaces`; `Place`.
  Every new field has a default that preserves 2.10.0 behaviour exactly, so an existing install
  behaves identically until a parent switches something on.
- `FamilyExtras.kt` (new): `Geofence`, `AgePreset`, `CoverageCounter`, `LimitWarnings`,
  `WeeklySummary`. Pure Kotlin, no Android imports, unit-tested.

### SOS

- `sync/SosSender.kt` — sends at once with the freshest position the phone already has (a recent fix
  is better than a late message), then syncs.
- `FamilyActions.sos(...)` records a HIGH `SOS` signal; the parent gets its own high-priority
  notification that quiet hours cannot suppress.
- Child's screen: a confirmed SOS button (an accidental SOS is worse than none). Quick tile too.

### Family DNS filter

- `dns/DnsPacket.kt`, `dns/FamilyDnsService.kt`, `dns/DnsConsent.kt` — a DNS-only VPN, **off by
  default**, independent of the AI protection toggle, with revocable consent. Four providers, one
  plain sentence each.

### School time

- `LimitPolicy.Block.SCHOOL` — a new block reason. Weekdays only, inside the window only, and only
  for the `schoolBlocked` categories. Always-allowed still wins. It never shortens the daily limit or
  the downtime; it is an additional rule.
- `BlockActivity` shows a school-specific message, not the daily-limit one.

### Age presets

- `AgePreset` sets daily limit, bedtime, school time and the AI protection in one tap; everything
  stays editable afterwards and nothing is enforced as a minimum. The picker shows what will change
  before it changes it.

### Saved places

- `FamilyActions` add/remove place + `Geofence` evaluation; `LocationScreen` saves the current
  position as a named place and shows which place the child is inside. **Places live only on the
  parent's phone** — never sent to the child, never to the relay.

### Coverage, warnings, weekly summary, battery

- `CoverageCounter` feeds "protection ran X% of screen-on time today". Honest by construction: it
  returns nothing before a minute of screen-on time rather than a fake 0% or 100%.
- `LimitWarnings` — a calm child-facing "10 minutes left" / "5 minutes left", once per threshold per
  day.
- `WeeklySummary` — category and count only, Sunday from 18:00, once per week.
- `BatteryState` — the child's battery percent and charging state in the heartbeat, `-1` when the
  platform refuses rather than a fabricated value.

## What was NOT ported, and why

`ai/FramePolicy.kt` (capture size + letterbox crop) and `ai/PlateMemory.kt` (hold the plate, scroll
follow, scene cut) were brought into the tree but wired only where the judgement said it was safe.
Both overlap with subsystems the 2.10.0 engine already has — `FrameTiling`'s 320-px tiling and
`TemporalConfirm`'s scroll tolerance — and a wrong wiring here is a **masking-behaviour change**, not
a UI bug. See `GEMINI.md` §17 for the verdict per module.

## Tests

`FamilyExtrasTest` (ported from main and used as the acceptance spec for the school-time port),
`DnsPacketTest`, `FramePolicyTest`, `PlateMemoryTest`, `FamilyActions260Test`, plus the 175 tests
from 2.10.0.

## Deploy

Relay unchanged (1.10.0) — no wire change in this release. Publish the app release first, then the
universal APK.
