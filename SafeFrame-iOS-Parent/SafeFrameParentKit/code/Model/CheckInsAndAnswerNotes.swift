import Foundation

// 1.7.2 (Android 3.7.6): the parent's short note on an answer, and the child's one-tap check-ins.
// Mirrors Android core `family/CheckInsAndAnswerNotes.kt`; docs/PAIRING_PROTOCOL.md §9, shared
// vectors in docs/test-vectors/remote-control.json ("answerNote", "checkin").

private func flatten(_ raw: String, max: Int) -> String? {
    let noControl = String(String.UnicodeScalarView(raw.unicodeScalars.map { CharacterSet.controlCharacters.contains($0) ? " " : $0 }))
    let one = noControl.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    let cut = String(one.prefix(max)).trimmingCharacters(in: .whitespaces)
    return cut.isEmpty ? nil : cut
}

/// The optional `note` of `time_answer` / `pause_answer`. An older child app ignores the key.
public enum AnswerNote {
    /// At most this many characters (grapheme clusters, so an emoji is never cut in half).
    public static let maxChars = 80

    /// One line, single spaces, trimmed, at most `maxChars`; blank → nil (never sent or shown).
    public static func clean(_ raw: String?) -> String? { raw.flatMap { flatten($0, max: maxChars) } }
}

public enum CheckInKind: String, Codable, CaseIterable, Sendable {
    case arrived = "ARRIVED", departed = "DEPARTED"
}

/// "Megérkeztem" / "Elindultam" from the child's widget. Kind and time only; the place is filled in
/// on this phone from its own saved places, because the child's phone does not know them.
public struct CheckIn: Codable, Hashable, Sendable, Identifiable {
    public var id: Int64
    public var kind: CheckInKind
    public var atMillis: Int64
    public var place: String?

    public init(id: Int64, kind: CheckInKind, atMillis: Int64, place: String? = nil) {
        self.id = id; self.kind = kind; self.atMillis = atMillis; self.place = place
    }
}

public enum CheckIns {
    public static let maxKept = 20
    public static let maxPlaceChars = 40
    /// A check-in stamped further ahead than this (a wrong clock) is stored at the receive time.
    public static let futureToleranceMs: Int64 = 5 * 60_000

    /// A decoded body, or nil when it cannot be used (no id or time, or a kind this app does not know).
    public static func fromWire(_ b: JSONBody, now: Int64) -> CheckIn? {
        guard let id = b.int64("id"), id > 0, let at = b.int64("atMillis"), at > 0,
              let kind = b.string("kind").flatMap(CheckInKind.init(rawValue:)) else { return nil }
        return CheckIn(id: id, kind: kind, atMillis: at > now + futureToleranceMs ? now : at,
                       place: b.string("place").flatMap { flatten($0, max: maxPlaceChars) })
    }

    /// Newest first, at most `maxKept`; nil when the id is already there (a retried envelope).
    public static func record(_ existing: [CheckIn], _ c: CheckIn) -> [CheckIn]? {
        guard !existing.contains(where: { $0.id == c.id }) else { return nil }
        return Array((existing + [c]).sorted { $0.atMillis > $1.atMillis }.prefix(maxKept))
    }

    /// The child's own name wins; otherwise the first saved place the child is currently seen inside.
    public static func resolvePlace(_ c: CheckIn, places: [Place], inside: Set<String>) -> String? {
        c.place ?? places.first { inside.contains($0.id) }?.name
    }

    public static func recent(_ all: [CheckIn], now: Int64, windowMs: Int64) -> [CheckIn] {
        all.filter { (0...windowMs).contains(now - $0.atMillis) }.sorted { $0.atMillis > $1.atMillis }
    }
}

public extension NotifyPrefs {
    /// When a check-in arriving now may be shown: `now` outside quiet hours, their end (07:00) inside
    /// them, nil when only high-risk signals are wanted. The check-in is in the list at once either way.
    func checkInNotifyAt(now: Int64, calendar: Calendar = .current) -> Int64? {
        if onlyHigh { return nil }
        let date = Date(millis: now)
        let minute = calendar.component(.hour, from: date) * 60 + calendar.component(.minute, from: date)
        guard quietHours, NotifyPrefs.quiet.contains(minute) else { return now }
        let end = NotifyPrefs.quiet.endMinute
        return calendar.nextDate(after: date, matching: DateComponents(hour: end / 60, minute: end % 60, second: 0),
                                 matchingPolicy: .nextTime)?.millis ?? now
    }
}
