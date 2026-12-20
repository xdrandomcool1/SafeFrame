# Privacy Insights — 4.0 Foundations

> **Status: foundations only.** Pure, tested core logic on both platforms. NOT yet wired to any
> UI, wire message, relay change, or storage. This document records what exists, the hard privacy
> rules, and what remains unintegrated.

## What exists

| File | Platform | Role |
| --- | --- | --- |
| `SafeFrame-Android/core/family-rules/PrivacyInsights.kt` | Kotlin/JVM | Core rules |
| `SafeFrame-Android/core/tests/PrivacyInsightsTest.kt` | Kotlin/JVM | Tests |
| `SafeFrame-iOS-Parent/SafeFrameParentKit/code/Model/PrivacyInsights.swift` | Swift | Mirror |
| `SafeFrame-iOS-Parent/SafeFrameParentKit/tests/PrivacyInsightsTests.swift` | Swift | Tests |

Both sides are pure (no Android/iOS imports) and mirror each other; keep them in step.

## Hard privacy rules

These are enforced by construction in the API, not by convention:

1. **Category/reason aggregates only.** An `InsightBucket` holds `Map<String, Int>` keyed by enum
   names (`"BULLYING"`, `"HIGH"`, `"HOMEWORK"`, `"approved"`…). There is no field that could hold
   message text, screenshot data, precise location history, or per-app usage. The aggregation
   functions read only the enum field and timestamp from each source item; every other field
   (parent notes, place names, locations) is structurally excluded.

2. **Unknown stays null, never fabricated as zero.** A category with no events is *absent* from
   `counts`, not present with value 0. `InsightBucket.total` is `null` when `counts` is empty.
   `buildInsights` yields `null` buckets and `UNKNOWN` trend when there is no data — it never
   reports "0 signals, flat trend" for a phone that simply has not synced.

3. **Retention limits.** `enforceRetention` drops buckets older than `MAX_BUCKET_AGE_MS`
   (~1 year) and caps at `MAX_PERIODS_RETAINED` (12) per category. Called on every read and
   write so old aggregates never accumulate.

4. **No precise location history.** Check-in aggregation reads only `kind` and `atMillis`;
   the `place` field is never read. Signal aggregation never touches `location`.

## Concepts

### Insight categories

| Category | Source | Keys |
| --- | --- | --- |
| `SIGNALS_BY_CATEGORY` | `SafetySignal` | `SignalCategory` names |
| `SIGNALS_BY_SEVERITY` | `SafetySignal` | `Severity` names |
| `REQUESTS_BY_REASON` | `TimeRequest` | `RequestReason` names, `"none"` for null |
| `REQUESTS_BY_OUTCOME` | `TimeRequest` | `approved` / `denied` / `expired` / `waiting` |
| `CHECKINS_BY_KIND` | `CheckIn` | `CheckInKind` names |

### Periods

`InsightPeriod.WEEK` (Monday 00:00 local → next Monday) and `InsightPeriod.MONTH` (1st 00:00
local → 1st of next month). Boundaries are DST-safe via `Calendar`.

### Trends

`InsightTrend`: `UP`, `DOWN`, `FLAT`, `UNKNOWN`. The trend compares the current period's total
against the previous period's. **UNKNOWN when either side has no data** — an unknown past is
never treated as zero, so "up from nothing" is not fabricated.

### Bucket

`InsightBucket(category, periodStart, periodEnd, counts)`. `total` is null when empty.
`count(key)` returns null for absent keys.

## API summary

```
// Period boundaries
weekStart(now) / monthStart(now) / periodStart(now, period) / periodEnd(now, period)
previousPeriodStart(now, period)

// Aggregation (each returns an InsightBucket)
aggregateSignalsByCategory(signals, periodStart, periodEnd)
aggregateSignalsBySeverity(signals, periodStart, periodEnd)
aggregateRequestsByReason(requests, periodStart, periodEnd)
aggregateRequestsByOutcome(requests, periodStart, periodEnd, now)
aggregateCheckInsByKind(checkIns, periodStart, periodEnd)

// Trends
trendOf(current, previous) -> InsightTrend
trend(category, current, previous) -> InsightTrendResult

// Retention
enforceRetention(buckets, now) -> List<InsightBucket>

// All-in-one
buildInsights(signals, requests, checkIns, now, period) -> List<InsightTrendResult>
```

## What remains unintegrated

- **No wire message.** Insights are computed locally from data the phone already holds. No new
  message type is proposed or needed for the foundations. If insights ever travel (e.g. a parent
  phone sharing an aggregate), that would be a new wire body requiring the full mirror + vectors
  process (AGENTS.md rule 10).
- **No UI.** No screen renders `InsightBucket` or `InsightTrendResult` yet.
- **No storage.** Buckets are not persisted; `enforceRetention` is provided for when persistence
  lands, but nothing calls it in production code yet.
- **No heartbeat change.** The existing `ChildStatus.week` (minutes per day) is not consumed by
  these foundations; a future integration may combine it with signal aggregates.
- **No relay change.** Nothing server-side is needed or implied.

## Relationship to existing summaries

- `DaySummary` (2.19.0) is a **single-day** view; `PrivacyInsights` adds **weekly/monthly**
  aggregates and **trends** across periods.
- `WeeklySummary` (2.6.0, in `SosPlacesAndSchoolModels.kt`) combines heartbeat minutes with
  signal counts for a once-a-week notification. `PrivacyInsights` is more granular (per-category
  buckets, per-period trends, retention-managed history) and does not read heartbeat minutes.
- Both existing summaries remain unchanged; these foundations do not alter their behavior.
