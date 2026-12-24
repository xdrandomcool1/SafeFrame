import Foundation

/// 1.6.0: the parent's "Mai összefoglaló" – what today brought, from data this phone already holds
/// (signals, time requests, the heartbeat's cover count and minutes, the limit). No new message.
/// Mirrors Android `core/family/DaySummary.kt`; keep both and their tests in step.
///
/// Honesty rules: a number the phone does not know stays nil (an older child app sends no cover
/// count), never zero; "no limit" is nil minutes left, not 0.
public struct DaySummary: Hashable, Sendable {
    /// Times the protection covered something today; nil = not reported.
    public var covered: Int?
    public var signals: Int
    public var high: Int
    public var medium: Int
    public var low: Int
    /// Newest signal of today, or nil.
    public var latestSignal: SafetySignal?
    /// Time requests asked today (any outcome).
    public var requests: Int
    public var approved: Int
    public var denied: Int
    /// Still waiting for an answer (not stale).
    public var waiting: Int
    /// Not answered in time (stale or marked expired).
    public var expired: Int
    /// Minutes granted through today's approved requests.
    public var grantedMinutes: Int
    public var usedMinutes: Int
    /// Today's limit with the bonus, 0 = no limit.
    public var limitMinutes: Int
    /// Nil without a daily limit.
    public var minutesLeft: Int?

    /// Nothing was signalled, asked or covered: a calm day, said as such rather than an empty card.
    public var quiet: Bool { signals == 0 && requests == 0 && (covered ?? 0) == 0 }

    /// Local midnight of the day `now` is in (the calendar `LimitPolicy` uses).
    public static func startOfDay(_ now: Int64) -> Int64 {
        LimitPolicy.calendar.startOfDay(for: Date(millis: now)).millis
    }

    public static func of(_ s: ParentState, now: Int64) -> DaySummary {
        let midnight = startOfDay(now)
        var high = 0, medium = 0, low = 0
        var latest: SafetySignal?
        for signal in s.signals where signal.atMillis >= midnight && signal.atMillis <= now {
            switch signal.severity {
            case .high: high += 1
            case .medium: medium += 1
            case .low: low += 1
            }
            if latest == nil || signal.atMillis > latest!.atMillis { latest = signal }
        }
        var requests = 0, approved = 0, denied = 0, waiting = 0, expired = 0, granted = 0
        for r in s.requests where r.requestedAt >= midnight && r.requestedAt <= now {
            requests += 1
            if r.status == .approved {
                approved += 1
                if !r.isProtectionPause { granted += max(r.grantedMinutes ?? r.minutes, 0) }
            } else if r.status == .denied {
                denied += 1
            } else if r.isOpen(now: now) {
                waiting += 1
            } else {
                expired += 1
            }
        }
        let coveredStale = (s.usedDayKey != 0 && s.usedDayKey != LimitPolicy.dayKey(now))
            || (s.child.lastSeenAt > 0 && s.child.lastSeenAt < midnight)
        return DaySummary(
            covered: coveredStale ? nil : s.child.coveredToday.map { max($0, 0) },
            signals: high + medium + low, high: high, medium: medium, low: low,
            latestSignal: latest,
            requests: requests, approved: approved, denied: denied, waiting: waiting, expired: expired,
            grantedMinutes: granted,
            usedMinutes: s.usedToday(now: now),
            limitMinutes: LimitPolicy.limitToday(s, now: now),
            minutesLeft: LimitPolicy.minutesLeft(s, now: now)
        )
    }
}
