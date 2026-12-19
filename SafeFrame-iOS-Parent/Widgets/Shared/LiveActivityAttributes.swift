import ActivityKit
import Foundation
import SafeFrameParentKit

// Live Activity types, compiled into the app (which starts, updates and ends them) and the widget
// extension (which draws them). Both sides must agree on the names and the Codable shape.
//
// The limit, honestly: without push (a free Apple ID cannot use APNs) iOS only lets the app START a
// Live Activity while it is in the foreground. Updates and ends work from the background too (a
// background refresh, a button's App Intent), so a request opened while the app was closed gets
// its Live Activity the next time the parent opens the app, and its notification until then.

/// "<Név> +30 percet kér" / "<Név> szünetet kér" with Jóváhagyom / Elutasítom.
struct RequestActivityAttributes: ActivityAttributes {
    enum Phase: String, Codable, Hashable {
        case waiting, approved, denied, expired, closed
    }

    struct ContentState: Codable, Hashable {
        var phase: Phase
        /// Approved minutes (time requests).
        var grantedMinutes: Int?
    }

    var childId: String
    var childName: String
    var requestId: Int64
    var minutes: Int
    var isProtectionPause: Bool
    /// The child's reason as the app labels it ("Házi feladat"), nil without one.
    var reason: String?
    var requestedAt: Date

    var key: String { "req-\(childId)-\(requestId)" }

    var title: String { isProtectionPause ? "\(childName) szünetet kér" : "\(childName) +\(minutes) percet kér" }
    /// Android rule 24: the pause warning is always shown with a pause request.
    static let pauseWarning = "A szünetnél kikapcsolódik a védelem."
}

/// SOS from a child: name, time since, "Térkép" / "Útvonal".
struct SosActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        /// A saved place's name, nil when the child is not in one (coordinates stay in the app).
        var placeName: String?
        var batteryPct: Int?
        var charging: Bool?
        var hasLocation: Bool
    }

    var childId: String
    var childName: String
    var startedAt: Date

    var key: String { "sos-\(childId)-\(startedAt.millis)" }
}

extension RequestActivityAttributes.ContentState {
    init(_ status: RequestStatus?, granted: Int?) {
        switch status {
        case .pending?: self.init(phase: .waiting, grantedMinutes: nil)
        case .approved?: self.init(phase: .approved, grantedMinutes: granted)
        case .denied?: self.init(phase: .denied, grantedMinutes: nil)
        case .expired?: self.init(phase: .expired, grantedMinutes: nil)
        case nil: self.init(phase: .closed, grantedMinutes: nil)
        }
    }
}
