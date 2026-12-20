import Foundation

// 4.0 foundations: privacy-preserving insights (weekly/monthly aggregates and trends).
// Mirrors Android core `family/PrivacyInsights.kt`; keep both and their tests in step.
// NOT yet wired to any UI, wire message or storage — foundations only;
// see docs/FAMILY_4_PRIVACY_INSIGHTS.md for what remains unintegrated.
//
// Hard privacy rules (docs/PRIVACY.md):
// - Category/reason aggregates only. Never message text, never screenshots, never precise
//   location history, never per-app usage. A bucket holds counts keyed by enum raw value only.
// - Unknown stays nil, never fabricated as zero. A category the phone did not report is absent
//   from the bucket; it is never counted as 0.
// - Retention limits are enforced on every read and write.

/// What an insight aggregate counts. Each maps to a fixed key set, never free text.
public enum InsightCategory: String, Codable, CaseIterable, Sendable {
    case signalsByCategory = "SIGNALS_BY_CATEGORY"
    case signalsBySeverity = "SIGNALS_BY_SEVERITY"
    case requestsByReason = "REQUESTS_BY_REASON"
    case requestsByOutcome = "REQUESTS_BY_OUTCOME"
    case checkInsByKind = "CHECKINS_BY_KIND"
}

/// The aggregation period.
public enum InsightPeriod: String, Codable, Sendable {
    case week = "WEEK", month = "MONTH"
}

/// Trend between the current and the previous period's total.
public enum InsightTrend: String, Codable, Sendable {
    case up = "UP", down = "DOWN", flat = "FLAT", unknown = "UNKNOWN"
}

/// One aggregate bucket for one period. `counts` maps a fixed key (enum raw value or a
/// documented literal like "approved") to a count. A key that was not reported is absent —
/// absence means unknown, never zero.
public struct InsightBucket: Codable, Hashable, Sendable {
    public var category: InsightCategory
    public var periodStart: Int64
    public var periodEnd: Int64
    public var counts: [String: Int]

    public init(category: InsightCategory, periodStart: Int64, periodEnd: Int64, counts: [String: Int]) {
        self.category = category; self.periodStart = periodStart
        self.periodEnd = periodEnd; self.counts = counts
    }

    /// Total across all known keys. Nil when nothing is known (empty counts).
    public var total: Int? { counts.isEmpty ? nil : counts.values.reduce(0, +) }

    /// Count for `key`, or nil when unknown (never 0 for an unreported key).
    public func count(_ key: String) -> Int? { counts[key] }
}

/// A trend between two adjacent periods for one category.
public struct InsightTrendResult: Hashable, Sendable {
    public var category: InsightCategory
    public var current: InsightBucket?
    public var previous: InsightBucket?
    public var trend: InsightTrend

    public init(category: InsightCategory, current: InsightBucket?, previous: InsightBucket?, trend: InsightTrend) {
        self.category = category; self.current = current
        self.previous = previous; self.trend = trend
    }
}

/// Pure rules for privacy-preserving insights, shared by both roles (mirrors Android `PrivacyInsights`).
public enum PrivacyInsights {
    /// At most this many period buckets retained per category (12 weeks or 12 months).
    public static let maxPeriodsRetained = 12
    /// Buckets older than this are dropped (~1 year).
    public static let maxBucketAgeMs: Int64 = 366 * 24 * 3_600_000
    /// Key used for a request with no reason (nil reason).
    public static let keyNoReason = "none"
    /// Outcome keys for `.requestsByOutcome`.
    public static let keyApproved = "approved"
    public static let keyDenied = "denied"
    public static let keyExpired = "expired"
    public static let keyWaiting = "waiting"

    // MARK: - Period boundaries (shared calendar, DST-safe)

    /// Start of the week (Monday 00:00 local) containing `now`.
    public static func weekStart(_ now: Int64) -> Int64 {
        var c = LimitPolicy.calendar
        c.firstWeekday = 2 // Monday
        let date = Date(millis: now)
        let comps = c.dateComponents([.yearForWeekOfYear, .weekOfYear], from: date)
        return c.date(from: comps)!.millis
    }

    /// Start of the month (1st, 00:00 local) containing `now`.
    public static func monthStart(_ now: Int64) -> Int64 {
        let c = LimitPolicy.calendar
        let comps = c.dateComponents([.year, .month], from: Date(millis: now))
        return c.date(from: comps)!.millis
    }

    /// Start of the `period` containing `now`.
    public static func periodStart(_ now: Int64, period: InsightPeriod) -> Int64 {
        period == .week ? weekStart(now) : monthStart(now)
    }

    /// End (exclusive) of the `period` containing `now`.
    public static func periodEnd(_ now: Int64, period: InsightPeriod) -> Int64 {
        let start = periodStart(now, period: period)
        let c = LimitPolicy.calendar
        let next = period == .week
            ? c.date(byAdding: .day, value: 7, to: Date(millis: start))!
            : c.date(byAdding: .month, value: 1, to: Date(millis: start))!
        return next.millis
    }

    /// Start of the period immediately before the one containing `now`.
    public static func previousPeriodStart(_ now: Int64, period: InsightPeriod) -> Int64 {
        let start = periodStart(now, period: period)
        let c = LimitPolicy.calendar
        let prev = period == .week
            ? c.date(byAdding: .day, value: -7, to: Date(millis: start))!
            : c.date(byAdding: .month, value: -1, to: Date(millis: start))!
        return prev.millis
    }

    // MARK: - Aggregation (category/reason counts only, never content)

    /// Aggregates signals in `[periodStart, periodEnd)` by category. Only category and time
    /// are read; nothing else leaves this function.
    public static func aggregateSignalsByCategory(_ signals: [SafetySignal], periodStart: Int64, periodEnd: Int64) -> InsightBucket {
        var counts: [String: Int] = [:]
        for s in signals where s.atMillis >= periodStart && s.atMillis < periodEnd {
            counts[s.category.rawValue, default: 0] += 1
        }
        return InsightBucket(category: .signalsByCategory, periodStart: periodStart, periodEnd: periodEnd, counts: counts)
    }

    /// Aggregates signals in `[periodStart, periodEnd)` by severity.
    public static func aggregateSignalsBySeverity(_ signals: [SafetySignal], periodStart: Int64, periodEnd: Int64) -> InsightBucket {
        var counts: [String: Int] = [:]
        for s in signals where s.atMillis >= periodStart && s.atMillis < periodEnd {
            counts[s.severity.rawValue, default: 0] += 1
        }
        return InsightBucket(category: .signalsBySeverity, periodStart: periodStart, periodEnd: periodEnd, counts: counts)
    }

    /// Aggregates time requests in `[periodStart, periodEnd)` by reason. A nil reason counts
    /// under `keyNoReason`. The parent's note text and any other field never leave this function.
    public static func aggregateRequestsByReason(_ requests: [TimeRequest], periodStart: Int64, periodEnd: Int64) -> InsightBucket {
        var counts: [String: Int] = [:]
        for r in requests where r.requestedAt >= periodStart && r.requestedAt < periodEnd {
            let key = r.reason?.rawValue ?? keyNoReason
            counts[key, default: 0] += 1
        }
        return InsightBucket(category: .requestsByReason, periodStart: periodStart, periodEnd: periodEnd, counts: counts)
    }

    /// Aggregates time requests in `[periodStart, periodEnd)` by outcome at `now`.
    public static func aggregateRequestsByOutcome(_ requests: [TimeRequest], periodStart: Int64, periodEnd: Int64, now: Int64) -> InsightBucket {
        var counts: [String: Int] = [:]
        for r in requests where r.requestedAt >= periodStart && r.requestedAt < periodEnd {
            let key: String
            switch r.status {
            case .approved: key = keyApproved
            case .denied: key = keyDenied
            case .expired: key = keyExpired
            case .pending: key = r.isStale(now: now) ? keyExpired : keyWaiting
            }
            counts[key, default: 0] += 1
        }
        return InsightBucket(category: .requestsByOutcome, periodStart: periodStart, periodEnd: periodEnd, counts: counts)
    }

    /// Aggregates check-ins in `[periodStart, periodEnd)` by kind. Place names are never read.
    public static func aggregateCheckInsByKind(_ checkIns: [CheckIn], periodStart: Int64, periodEnd: Int64) -> InsightBucket {
        var counts: [String: Int] = [:]
        for c in checkIns where c.atMillis >= periodStart && c.atMillis < periodEnd {
            counts[c.kind.rawValue, default: 0] += 1
        }
        return InsightBucket(category: .checkInsByKind, periodStart: periodStart, periodEnd: periodEnd, counts: counts)
    }

    // MARK: - Trends

    /// Trend between `current` and `previous` totals. `.unknown` when either bucket is nil or
    /// has no known counts: an unknown past is never treated as zero.
    public static func trend(category: InsightCategory, current: InsightBucket?, previous: InsightBucket?) -> InsightTrendResult {
        InsightTrendResult(category: category, current: current, previous: previous,
                           trend: trendOf(current, previous))
    }

    /// The raw trend enum between two buckets.
    public static func trendOf(_ current: InsightBucket?, _ previous: InsightBucket?) -> InsightTrend {
        guard let cur = current?.total, let prev = previous?.total else { return .unknown }
        if cur > prev { return .up }
        if cur < prev { return .down }
        return .flat
    }

    // MARK: - Retention

    /// Drops buckets older than `maxBucketAgeMs` relative to `now`, then keeps at most
    /// `maxPeriodsRetained` newest per category. Called on every read and write.
    public static func enforceRetention(_ buckets: [InsightBucket], now: Int64) -> [InsightBucket] {
        let fresh = buckets.filter { now - $0.periodStart <= maxBucketAgeMs }
        var byCategory: [InsightCategory: [InsightBucket]] = [:]
        for b in fresh { byCategory[b.category, default: []].append(b) }
        return byCategory.values
            .flatMap { $0.sorted { $0.periodStart > $1.periodStart }.prefix(maxPeriodsRetained) }
            .sorted { $0.periodStart < $1.periodStart }
    }

    /// Builds the insight set for `period` at `now` from the raw family data. Categories with
    /// no data at all yield nil buckets and `.unknown` trend — never a fabricated zero.
    public static func buildInsights(
        signals: [SafetySignal],
        requests: [TimeRequest],
        checkIns: [CheckIn],
        now: Int64,
        period: InsightPeriod
    ) -> [InsightTrendResult] {
        let curStart = periodStart(now, period: period)
        let curEnd = periodEnd(now, period: period)
        let prevStart = previousPeriodStart(now, period: period)
        let prevEnd = curStart

        func pair(_ build: (Int64, Int64) -> InsightBucket, _ category: InsightCategory) -> InsightTrendResult {
            let cur = build(curStart, curEnd)
            let prev = build(prevStart, prevEnd)
            // A bucket with zero known counts is "no data", not "zero".
            let curOrNil = cur.counts.isEmpty ? nil : cur
            let prevOrNil = prev.counts.isEmpty ? nil : prev
            return trend(category: category, current: curOrNil, previous: prevOrNil)
        }

        return [
            pair({ aggregateSignalsByCategory(signals, periodStart: $0, periodEnd: $1) }, .signalsByCategory),
            pair({ aggregateSignalsBySeverity(signals, periodStart: $0, periodEnd: $1) }, .signalsBySeverity),
            pair({ aggregateRequestsByReason(requests, periodStart: $0, periodEnd: $1) }, .requestsByReason),
            pair({ aggregateRequestsByOutcome(requests, periodStart: $0, periodEnd: $1, now: now) }, .requestsByOutcome),
            pair({ aggregateCheckInsByKind(checkIns, periodStart: $0, periodEnd: $1) }, .checkInsByKind)
        ]
    }
}
