import Foundation

/// Pure decision logic for limits; 1:1 port of SafeFrame-Android/core `family/LimitPolicy.kt`.
/// On iOS the decision drives ManagedSettings shields; Android's guard service uses the Kotlin one.
public enum LimitPolicy {

    public enum Block: Sendable, Equatable { case none, pause, downtime, dailyLimit, category }

    static var calendar: Calendar { .current }

    public static func dayKey(_ millis: Int64) -> Int64 {
        let c = calendar.dateComponents([.year], from: Date(millis: millis))
        let day = calendar.ordinality(of: .day, in: .year, for: Date(millis: millis)) ?? 0
        return Int64(c.year ?? 0) * 1000 + Int64(day)
    }

    public static func minuteOfDay(_ millis: Int64) -> Int {
        let c = calendar.dateComponents([.hour, .minute], from: Date(millis: millis))
        return (c.hour ?? 0) * 60 + (c.minute ?? 0)
    }

    public static func bonusToday(_ state: FamilyState, now: Int64) -> Int {
        state.bonusDay == dayKey(now) ? state.bonusMinutes : 0
    }

    /// Minutes left today, or nil when there is no daily limit.
    public static func minutesLeft(_ state: FamilyState, usedMinutes: Int, now: Int64) -> Int? {
        let limit = state.limits.dailyLimitMinutes
        guard limit > 0 else { return nil }
        return max(0, limit + bonusToday(state, now: now) - usedMinutes)
    }

    public static func isDowntime(_ state: FamilyState, now: Int64) -> Bool {
        let schedule = state.limits.downtime
        if schedule.contains(minuteOfDay(now)) { return true }
        // "Alvásidő" pressed early: active from the press until the scheduled end.
        if state.bedtimeFrom > 0, now >= state.bedtimeFrom, now - state.bedtimeFrom < 16 * 3_600_000 {
            let end = schedule.endMinute
            let m = minuteOfDay(now)
            let pressedAt = minuteOfDay(state.bedtimeFrom)
            return pressedAt <= end ? (pressedAt..<end).contains(m) : (m >= pressedAt || m < end)
        }
        return false
    }

    public static func decide(_ state: FamilyState, bundleId: String, category: AppCategory?, usedMinutes: Int, now: Int64) -> Block {
        if state.limits.alwaysAllowed.contains(bundleId) { return .none }
        if state.pauseUntil > now { return .pause }
        if isDowntime(state, now: now) { return .downtime }
        if let category, state.limits.blockedCategories.contains(category) { return .category }
        if let left = minutesLeft(state, usedMinutes: usedMinutes, now: now), left <= 0 { return .dailyLimit }
        return .none
    }
}
