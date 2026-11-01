#if canImport(ActivityKit) && os(iOS)
import ActivityKit
import Foundation

/// Child's phone: time left today. Updated locally by the app; never via push.
struct TimeLeftAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var minutesLeft: Int
        var usedMinutes: Int
        var limitMinutes: Int
        /// "21:00", or empty when downtime is off.
        var downtimeStart: String
        /// Minutes of a pending request ("+25 perc kérés: várakozik"), if any.
        var pendingMinutes: Int?
    }
    var childName: String
}

/// Parent's phone: a request is waiting. Only "Kérés vár · +N perc" style data, because
/// push-to-start payloads cannot be end-to-end encrypted (opt-in, see docs/PRIVACY.md).
struct PendingRequestAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var requestId: Int64
        var minutes: Int
        var reason: String?
        var requestedAt: Date
    }
    var childName: String
}
#endif
