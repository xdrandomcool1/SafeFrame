import Foundation

/// The limit rules the parent's screens show, the same as the child's guard enforces them
/// (Android `family/LimitPolicy.kt`). The child's phone decides; the parent only displays.
public enum LimitPolicy {
    nonisolated(unsafe) public static var calendar = Calendar.current

    /// year * 1000 + day of year, in local time (Android `dayKey`).
    public static func dayKey(_ millis: Int64) -> Int64 {
        let date = Date(millis: millis)
        let year = calendar.component(.year, from: date)
        let day = calendar.ordinality(of: .day, in: .year, for: date) ?? 0
        return Int64(year) * 1000 + Int64(day)
    }

    public static func minuteOfDay(_ millis: Int64) -> Int {
        let c = calendar.dateComponents([.hour, .minute], from: Date(millis: millis))
        return (c.hour ?? 0) * 60 + (c.minute ?? 0)
    }

    /// 1 = Sunday … 7 = Saturday (Gregorian weekday).
    static func weekday(_ millis: Int64) -> Int { calendar.component(.weekday, from: Date(millis: millis)) }

    public static func isWeekend(_ millis: Int64) -> Bool { [1, 7].contains(weekday(millis)) }

    /// Friday or Saturday: the evening before a weekend day.
    static func isWeekendEve(_ millis: Int64) -> Bool { [6, 7].contains(weekday(millis)) }

    /// The day's limit (0 = none): the weekend one on Saturday and Sunday when it is set.
    public static func dailyLimitFor(_ limits: Limits, now: Int64) -> Int {
        let weekend = limits.weekendLimitMinutes
        if weekend != Limits.sameAsWeekday && isWeekend(now) { return min(max(weekend, 0), Limits.maxLimitMinutes) }
        return limits.dailyLimitMinutes
    }

    public static func bonusToday(_ s: ParentState, now: Int64) -> Int { s.bonusDay == dayKey(now) ? s.bonusMinutes : 0 }

    /// Today's limit including granted extra minutes; 0 when there is no limit.
    public static func limitToday(_ s: ParentState, now: Int64) -> Int {
        let limit = dailyLimitFor(s.limits, now: now)
        return limit <= 0 ? 0 : limit + bonusToday(s, now: now)
    }

    /// Minutes left today, or nil without a daily limit.
    public static func minutesLeft(_ s: ParentState, now: Int64) -> Int? {
        let limit = limitToday(s, now: now)
        guard limit > 0 else { return nil }
        return max(limit - s.usedToday(now: now), 0)
    }

    static func scheduleCovers(_ limits: Limits, now: Int64) -> Bool {
        let schedule = limits.downtime
        let m = minuteOfDay(now)
        guard schedule.contains(m) else { return false }
        if limits.downtimeWeekends { return true }
        let startedYesterday = schedule.startMinute > schedule.endMinute && m < schedule.endMinute
        return !isWeekendEve(startedYesterday ? now - 24 * 3_600_000 : now)
    }

    public static func isDowntime(_ s: ParentState, now: Int64) -> Bool {
        if scheduleCovers(s.limits, now: now) { return true }
        if s.bedtimeFrom > 0, now >= s.bedtimeFrom, now - s.bedtimeFrom < 16 * 3_600_000 {
            let end = s.limits.downtime.endMinute
            let m = minuteOfDay(now), pressed = minuteOfDay(s.bedtimeFrom)
            return pressed <= end ? (pressed..<end).contains(m) : (m >= pressed || m < end)
        }
        return false
    }

    /// Weekday inside the enabled school window.
    public static func isSchoolTime(_ limits: Limits, now: Int64) -> Bool {
        !isWeekend(now) && limits.school.contains(minuteOfDay(now))
    }

    public static func isPaused(_ s: ParentState, now: Int64) -> Bool { s.pauseUntil > now }
}

/// Arrive / leave notices for the parent's saved places, worked out on this phone from the
/// position the child already shares (Android `Geofence`). Leaving needs a margin so a fix
/// wobbling on the edge does not notify in and out.
public enum Geofence {
    public static let defaultRadiusM = 150.0
    public static let exitMarginM = 40.0
    public static let maxAccuracyM = 150.0
    static let earthM = 6_371_000.0

    public struct Result: Equatable, Sendable {
        public let entered: [Place]
        public let left: [Place]
        public let inside: Set<String>
    }

    public static func distanceM(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let p1 = lat1 * .pi / 180, p2 = lat2 * .pi / 180
        let dp = p2 - p1, dl = (lon2 - lon1) * .pi / 180
        let a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * earthM * asin(min(max(a, 0), 1).squareRoot())
    }

    public static func update(_ places: [Place], insideBefore: Set<String>, _ l: ChildLocation) -> Result {
        guard l.isValid, l.accuracy <= maxAccuracyM else {
            let ids = Set(places.map(\.id))
            return Result(entered: [], left: [], inside: insideBefore.intersection(ids))
        }
        var entered: [Place] = [], left: [Place] = [], inside: Set<String> = []
        for p in places {
            let d = distanceM(p.latitude, p.longitude, l.latitude, l.longitude)
            let was = insideBefore.contains(p.id)
            let now = was ? d <= p.radiusM + max(exitMarginM, l.accuracy) : d <= p.radiusM
            if now { inside.insert(p.id) }
            if now && !was { entered.append(p) }
            if !now && was { left.append(p) }
        }
        return Result(entered: entered, left: left, inside: inside)
    }
}

/// The parent's weekly summary: minutes from the heartbeat, signals already on this phone.
public struct WeeklySummary: Equatable, Sendable {
    public let totalMinutes: Int
    public let days: Int
    public let averageMinutes: Int
    public let signals: [SignalCategory: Int]
    public let coveredImages: Int

    public static func of(week: [Int], signals: [SafetySignal], now: Int64) -> WeeklySummary {
        let weekMs: Int64 = 7 * 24 * 3_600_000
        let recent = signals.filter { (0..<weekMs).contains(now - $0.atMillis) }
        var counts: [SignalCategory: Int] = [:]
        for s in recent { counts[s.category, default: 0] += 1 }
        let covered = counts.removeValue(forKey: .explicitImage) ?? 0
        let total = week.reduce(0, +)
        return WeeklySummary(totalMinutes: total, days: week.count, averageMinutes: week.isEmpty ? 0 : total / week.count,
                             signals: counts, coveredImages: covered)
    }
}

/// Starting points by age (Android `AgePreset`, 2.6.0): one tap sets the daily limit, bedtime,
/// blocked categories, school time and the AI protection. Everything stays editable afterwards.
public enum AgePreset: CaseIterable, Sendable {
    case age6to9, age10to12, age13to15, age16plus

    public var dailyMinutes: Int {
        switch self { case .age6to9: 60; case .age10to12: 90; case .age13to15: 120; case .age16plus: 180 }
    }
    public var bedtimeStart: Int {
        switch self { case .age6to9: 19 * 60 + 30; case .age10to12: 20 * 60 + 30; case .age13to15: 21 * 60 + 30; case .age16plus: 22 * 60 + 30 }
    }
    public var bedtimeEnd: Int {
        switch self { case .age6to9, .age10to12: 7 * 60; case .age13to15, .age16plus: 6 * 60 + 30 }
    }
    public var blocked: Set<AppCategory> { self == .age6to9 ? [.social] : [] }
    public var frequency: ScanFrequency { self == .age16plus ? .balanced : .realtime }

    public func apply(to l: Limits) -> Limits {
        var l = l
        l.dailyLimitMinutes = dailyMinutes
        l.downtime = Schedule(startMinute: bedtimeStart, endMinute: bedtimeEnd, enabled: true)
        l.blockedCategories = blocked
        l.school.enabled = true
        return l
    }

    public func apply(to p: ScreenProtection) -> ScreenProtection {
        var p = p
        p.enabled = true
        p.allApps = true
        p.frequency = frequency
        return p
    }
}
