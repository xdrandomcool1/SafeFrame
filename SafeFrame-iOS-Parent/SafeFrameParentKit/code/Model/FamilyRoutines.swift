import Foundation

// 4.0 foundations: unified family routines (school, sleep, homework, travel, weekend, custom).
// Mirrors Android core `family/FamilyRoutines.kt`; keep both and their tests in step.
// NOT yet wired to any UI, wire message or the limit guard — foundations only;
// see docs/FAMILY_4_ROUTINES.md for what remains unintegrated.
//
// Design rules:
// - A routine is a named time window on selected days of the week. The window may wrap past
//   midnight (sleep 21:00 → 07:00), like `Schedule` but without the limits system's `enabled`
//   flag: a routine that exists in the list is active on its days.
// - Each child selects routines independently; one child's routine never leaks into another's.
// - The parent's edit is explicit: PENDING until the child confirms the revision. The parent
//   never silently adopts the child's reported values over a pending edit.

/// What a routine is for. The first five are the unified profiles; `custom` is parent-named.
public enum RoutineKind: String, Codable, CaseIterable, Sendable {
    case school = "SCHOOL", sleep = "SLEEP", homework = "HOMEWORK"
    case travel = "TRAVEL", weekend = "WEEKEND", custom = "CUSTOM"
}

/// Days of the week a routine applies to.
public enum RoutineDay: String, Codable, CaseIterable, Sendable {
    case mon = "MON", tue = "TUE", wed = "WED", thu = "THU", fri = "FRI", sat = "SAT", sun = "SUN"

    public static let weekdays: Set<RoutineDay> = [.mon, .tue, .wed, .thu, .fri]
    public static let weekend: Set<RoutineDay> = [.sat, .sun]
    public static let all: Set<RoutineDay> = Set(allCases)

    private static let ordered: [RoutineDay] = [.mon, .tue, .wed, .thu, .fri, .sat, .sun]

    /// The next day in the week (MON → TUE → … → SUN → MON).
    public var next: RoutineDay {
        RoutineDay.ordered[(RoutineDay.ordered.firstIndex(of: self)! + 1) % 7]
    }

    /// The previous day in the week (MON → SUN, TUE → MON, …).
    public var previous: RoutineDay {
        RoutineDay.ordered[(RoutineDay.ordered.firstIndex(of: self)! + 6) % 7]
    }

    /// The `RoutineDay` of `millis` in the shared calendar.
    public static func of(_ millis: Int64) -> RoutineDay {
        switch LimitPolicy.calendar.component(.weekday, from: Date(millis: millis)) {
        case 2: return .mon; case 3: return .tue; case 4: return .wed
        case 5: return .thu; case 6: return .fri; case 7: return .sat
        default: return .sun
        }
    }
}

/// A daily time window in minutes after midnight. May wrap past midnight (21:00 → 07:00).
/// `startMinute == endMinute` means empty (never active), like `Schedule`.
public struct RoutineWindow: Codable, Hashable, Sendable {
    public static let minutesPerDay = 24 * 60

    public var startMinute: Int
    public var endMinute: Int

    public init(startMinute: Int, endMinute: Int) {
        precondition((0..<RoutineWindow.minutesPerDay).contains(startMinute), "startMinute out of range")
        precondition((0..<RoutineWindow.minutesPerDay).contains(endMinute), "endMinute out of range")
        self.startMinute = startMinute
        self.endMinute = endMinute
    }

    public func contains(_ minuteOfDay: Int) -> Bool {
        guard startMinute != endMinute else { return false }
        return startMinute < endMinute
            ? (startMinute..<endMinute).contains(minuteOfDay)
            : minuteOfDay >= startMinute || minuteOfDay < endMinute
    }

    /// True when the window crosses midnight (the end is on the next calendar day).
    public var wrapsMidnight: Bool { startMinute > endMinute }
}

/// One named routine. `revision` is the parent's edit time; the child keeps the newest only.
public struct FamilyRoutine: Codable, Hashable, Sendable, Identifiable {
    public var id: String
    public var kind: RoutineKind
    public var name: String
    public var window: RoutineWindow
    public var days: Set<RoutineDay>
    public var revision: Int64

    public init(id: String, kind: RoutineKind, name: String, window: RoutineWindow,
                days: Set<RoutineDay>, revision: Int64 = 0) {
        self.id = id; self.kind = kind; self.name = name
        self.window = window; self.days = days; self.revision = revision
    }

    /// Whether this routine covers `minuteOfDay` on `day`.
    public func isActiveAt(_ minuteOfDay: Int, day: RoutineDay) -> Bool {
        days.contains(day) && window.contains(minuteOfDay)
    }

    /// Same values, ignoring the revision (for change detection).
    public func sameValues(as o: FamilyRoutine) -> Bool {
        id == o.id && kind == o.kind && name == o.name && window == o.window && days == o.days
    }
}

/// How the parent's screen shows one child's routine assignment. Mirrors `ApplyState`:
/// the parent never shows a pending edit as applied, and never adopts the child's reported
/// values over its own pending edit.
public enum RoutineApplyState: String, Codable, Sendable {
    /// The child's phone reported this revision or a newer one.
    case active = "ACTIVE"
    /// Sent, the child's phone has not confirmed it yet.
    case pending = "PENDING"
    /// The child's app does not report revisions: sent, cannot be confirmed.
    case unconfirmed = "UNCONFIRMED"

    /// `sentRevision`: this phone's last edit (0 = never sent). `appliedRevision`: what the
    /// child reported, nil when it does not report (`childReports` false).
    public static func of(sentRevision: Int64, appliedRevision: Int64?, childReports: Bool) -> RoutineApplyState {
        if sentRevision <= 0 { return .active }
        if !childReports || appliedRevision == nil { return .unconfirmed }
        return appliedRevision! >= sentRevision ? .active : .pending
    }
}

/// One child's selection of a routine, with its explicit apply state. `childId` scopes the
/// selection to one child; routines are never shared implicitly between children.
public struct ChildRoutineSelection: Codable, Hashable, Sendable {
    public var childId: String
    public var routine: FamilyRoutine
    public var state: RoutineApplyState
    public var sentRevision: Int64
    public var appliedRevision: Int64?

    public init(childId: String, routine: FamilyRoutine, state: RoutineApplyState,
                sentRevision: Int64 = 0, appliedRevision: Int64? = nil) {
        self.childId = childId; self.routine = routine; self.state = state
        self.sentRevision = sentRevision; self.appliedRevision = appliedRevision
    }
}

/// Pure rules for family routines, shared by both roles (mirrors Android `FamilyRoutines`).
public enum FamilyRoutines {
    public static let maxNameChars = 40
    public static let maxRoutinesPerChild = 8
    public static let maxIdChars = 64

    /// Control characters and line breaks become spaces, runs collapse, trimmed, cut to
    /// `maxNameChars`. Blank → nil (never stored or shown).
    public static func cleanName(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let noControl = String(String.UnicodeScalarView(raw.unicodeScalars.map {
            CharacterSet.controlCharacters.contains($0) ? " " : $0
        }))
        let collapsed = noControl.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !collapsed.isEmpty else { return nil }
        let cut = String(collapsed.prefix(maxNameChars)).trimmingCharacters(in: .whitespaces)
        return cut.isEmpty ? nil : cut
    }

    /// A cleaned routine id: non-blank, at most `maxIdChars`, no control characters.
    public static func cleanId(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let flat = String(String.UnicodeScalarView(raw.unicodeScalars.filter {
            !CharacterSet.controlCharacters.contains($0)
        })).trimmingCharacters(in: .whitespaces)
        guard !flat.isEmpty, flat.count <= maxIdChars else { return nil }
        return flat
    }

    /// Validates a routine: id and name clean, at least one day, window not empty.
    /// Returns the cleaned routine or nil when invalid.
    public static func validate(_ routine: FamilyRoutine) -> FamilyRoutine? {
        guard let id = cleanId(routine.id), let name = cleanName(routine.name),
              !routine.days.isEmpty, routine.window.startMinute != routine.window.endMinute
        else { return nil }
        var r = routine
        r.id = id; r.name = name
        return r
    }

    /// All routines active at `minuteOfDay` on `day`, in list order.
    public static func activeAt(_ routines: [FamilyRoutine], minuteOfDay: Int, day: RoutineDay) -> [FamilyRoutine] {
        routines.filter { $0.isActiveAt(minuteOfDay, day: day) }
    }

    /// All routines active at `now`, resolving day and minute from the shared calendar.
    /// For a wrapping window the morning part belongs to the previous day's instance only
    /// when that previous day is in the routine's `days`.
    public static func activeNow(_ routines: [FamilyRoutine], now: Int64) -> [FamilyRoutine] {
        let date = Date(millis: now)
        let comps = LimitPolicy.calendar.dateComponents([.hour, .minute], from: date)
        let minute = (comps.hour ?? 0) * 60 + (comps.minute ?? 0)
        let today = RoutineDay.of(now)
        // Calendar days, not a 24-hour step: on the 25-hour DST day now - 24h can land on the
        // same calendar date (same rule as Android `LimitPolicy.streak`).
        let yesterday = RoutineDay.of(LimitPolicy.calendar.date(byAdding: .day, value: -1, to: date)!.millis)
        return routines.filter { r in
            if r.window.wrapsMidnight && minute < r.window.endMinute {
                // Morning part of a wrapping window: belongs to yesterday's instance.
                r.days.contains(yesterday) && r.window.contains(minute)
            } else {
                r.days.contains(today) && r.window.contains(minute)
            }
        }
    }

    /// Minutes until the next start or end of `routine` from `minuteOfDay` on `day`, or nil
    /// when the routine has no days or an empty window. Used for "starts in 10 minutes" and
    /// "ends in 10 minutes" notices.
    ///
    /// Walks yesterday plus the next 8 days so that every weekday is visited, including today's
    /// weekday next week (a Monday-only routine asked on Monday evening starts next Monday).
    /// Yesterday matters for a wrapping window whose morning part is still running (sleep
    /// Friday 21:00 → 07:00 asked on Saturday 06:00 ends at 07:00 today, in 60 minutes).
    /// Only strictly future transitions count (candidate > 0).
    public static func minutesUntilNextTransition(_ routine: FamilyRoutine, minuteOfDay: Int, day: RoutineDay) -> Int? {
        guard !routine.days.isEmpty, routine.window.startMinute != routine.window.endMinute else { return nil }
        let w = routine.window
        var best: Int?
        func consider(_ candidate: Int) {
            guard candidate > 0 else { return }
            if best == nil || candidate < best! { best = candidate }
        }
        var d = day.previous
        for dayOffset in -1...7 {
            if routine.days.contains(d) {
                // Start of the instance beginning on this day.
                consider(dayOffset * RoutineWindow.minutesPerDay + w.startMinute - minuteOfDay)
                // End: next morning for a wrapping window, same day otherwise.
                let endAbs = w.wrapsMidnight
                    ? (dayOffset + 1) * RoutineWindow.minutesPerDay + w.endMinute
                    : dayOffset * RoutineWindow.minutesPerDay + w.endMinute
                consider(endAbs - minuteOfDay)
            }
            d = d.next
        }
        return best
    }

    /// Per-child selection: the routines active for `childId` at `now`. An absent child yields
    /// an empty list, never another child's routines.
    public static func activeForChild(_ selections: [String: [FamilyRoutine]], childId: String, now: Int64) -> [FamilyRoutine] {
        activeNow(selections[childId] ?? [], now: now)
    }

    /// Whether the parent may replace its displayed routine values with the child's reported
    /// ones. Never true while this parent has a pending edit: the parent's intent wins until
    /// the child confirms.
    public static func mayAdoptChildValues(pendingSentRevision: Int64, childAppliedRevision: Int64?, childReports: Bool) -> Bool {
        guard childReports, let applied = childAppliedRevision else { return false }
        if pendingSentRevision <= 0 { return true }
        return applied >= pendingSentRevision
    }

    /// Adds or replaces a routine in a child's list (matched by id), enforcing
    /// `maxRoutinesPerChild`. Returns nil when the routine is invalid or the list is full and
    /// the id is new.
    public static func upsert(_ existing: [FamilyRoutine], _ routine: FamilyRoutine) -> [FamilyRoutine]? {
        guard let clean = validate(routine) else { return nil }
        if let idx = existing.firstIndex(where: { $0.id == clean.id }) {
            var copy = existing
            copy[idx] = clean
            return copy
        }
        guard existing.count < maxRoutinesPerChild else { return nil }
        return existing + [clean]
    }

    /// Removes the routine with `id` from a child's list. No-op when absent.
    public static func remove(_ existing: [FamilyRoutine], id: String) -> [FamilyRoutine] {
        existing.filter { $0.id != id }
    }
}
