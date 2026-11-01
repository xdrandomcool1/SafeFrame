import Foundation

// Shared domain model (docs/ARCHITECTURE.md). Mirrors SafeFrame-Android/core
// `family/FamilyModels.kt` with the same JSON: camelCase keys, enums as upper-case strings,
// times as Unix milliseconds.

public enum DeviceRole: String, Codable, Sendable { case parent = "PARENT", child = "CHILD" }

/// What a parent can ever see: a category, a time and a severity. Never content.
public enum SignalCategory: String, Codable, Sendable, CaseIterable {
    case bullying = "BULLYING", grooming = "GROOMING", personalData = "PERSONAL_DATA"
    case selfHarm = "SELF_HARM", explicitImage = "EXPLICIT_IMAGE", limitReached = "LIMIT_REACHED"
    /// Android child phone: uninstall protection was switched off outside SafeFrame.
    case protectionOff = "PROTECTION_OFF"

    public init(_ risk: RiskCategory) {
        switch risk {
        case .bullying: self = .bullying
        case .grooming: self = .grooming
        case .personalData: self = .personalData
        case .selfHarm: self = .selfHarm
        }
    }
}

public enum Severity: String, Codable, Sendable, Comparable {
    case low = "LOW", medium = "MEDIUM", high = "HIGH"

    public init(_ level: RiskLevel) {
        switch level {
        case .high: self = .high
        case .medium: self = .medium
        default: self = .low
        }
    }

    private var rank: Int { self == .low ? 0 : self == .medium ? 1 : 2 }
    public static func < (a: Severity, b: Severity) -> Bool { a.rank < b.rank }
}

public struct SafetySignal: Codable, Hashable, Sendable {
    public var category: SignalCategory
    public var severity: Severity
    public var atMillis: Int64
    public init(category: SignalCategory, severity: Severity, atMillis: Int64) {
        self.category = category; self.severity = severity; self.atMillis = atMillis
    }
}

/// Minutes after midnight; a schedule may wrap past midnight (21:00 → 07:00).
public struct Schedule: Codable, Hashable, Sendable {
    public var startMinute: Int
    public var endMinute: Int
    public var enabled: Bool
    public init(startMinute: Int, endMinute: Int, enabled: Bool) {
        self.startMinute = startMinute; self.endMinute = endMinute; self.enabled = enabled
    }

    public func contains(_ minuteOfDay: Int) -> Bool {
        guard enabled, startMinute != endMinute else { return false }
        return startMinute < endMinute
            ? (startMinute..<endMinute).contains(minuteOfDay)
            : minuteOfDay >= startMinute || minuteOfDay < endMinute
    }
}

/// App categories a parent can block as a whole (Android: ApplicationInfo.CATEGORY_*;
/// iOS uses FamilyActivityPicker selections instead and keeps these for the wire format).
public enum AppCategory: String, Codable, Sendable, CaseIterable {
    case game = "GAME", social = "SOCIAL", video = "VIDEO", audio = "AUDIO"
    case news = "NEWS", image = "IMAGE", productivity = "PRODUCTIVITY", maps = "MAPS"
}

public struct Limits: Codable, Hashable, Sendable {
    /// 0 = no daily limit.
    public var dailyLimitMinutes: Int
    public var downtime: Schedule
    public var alwaysAllowed: Set<String>
    public var blockedCategories: Set<AppCategory>

    public init(
        dailyLimitMinutes: Int = 120,
        downtime: Schedule = Schedule(startMinute: 21 * 60, endMinute: 7 * 60, enabled: true),
        alwaysAllowed: Set<String> = [],
        blockedCategories: Set<AppCategory> = []
    ) {
        self.dailyLimitMinutes = dailyLimitMinutes; self.downtime = downtime
        self.alwaysAllowed = alwaysAllowed; self.blockedCategories = blockedCategories
    }
}

public struct Agreement: Codable, Hashable, Sendable {
    public var rules: [String]
    public var parentConfirmedAt: Int64?
    public var childConfirmedAt: Int64?
    public init(rules: [String], parentConfirmedAt: Int64? = nil, childConfirmedAt: Int64? = nil) {
        self.rules = rules; self.parentConfirmedAt = parentConfirmedAt; self.childConfirmedAt = childConfirmedAt
    }
    public var isConfirmedByBoth: Bool { parentConfirmedAt != nil && childConfirmedAt != nil }
}

public enum RequestStatus: String, Codable, Sendable { case pending = "PENDING", approved = "APPROVED", denied = "DENIED" }

/// Optional, child-chosen reason. A fixed list, never free text, so nothing personal is stored.
public enum RequestReason: String, Codable, Sendable, CaseIterable {
    case homework = "HOMEWORK", finishGame = "FINISH_GAME", talking = "TALKING", musicSport = "MUSIC_SPORT"
}

public struct TimeRequest: Codable, Hashable, Sendable, Identifiable {
    public static let minMinutes = 5
    public static let maxMinutes = 120
    public static let stepMinutes = 5

    public var id: Int64
    /// What the child asked for (5–120).
    public var minutes: Int
    public var requestedAt: Int64
    public var status: RequestStatus
    public var reason: RequestReason?
    /// What the parent actually granted; may differ from `minutes`.
    public var grantedMinutes: Int?

    public init(id: Int64, minutes: Int, requestedAt: Int64, status: RequestStatus = .pending,
                reason: RequestReason? = nil, grantedMinutes: Int? = nil) {
        self.id = id
        self.minutes = min(max(minutes, Self.minMinutes), Self.maxMinutes)
        self.requestedAt = requestedAt; self.status = status; self.reason = reason; self.grantedMinutes = grantedMinutes
    }
}

public struct FamilyState: Codable, Hashable, Sendable {
    public var onboarded = false
    public var role: DeviceRole = .child
    public var childName = ""
    public var limits = Limits()
    public var agreement = Agreement(rules: [])
    public var signals: [SafetySignal] = []
    public var requests: [TimeRequest] = []
    /// Extra minutes granted for `bonusDay` ("+15 perc", approved requests).
    public var bonusMinutes = 0
    public var bonusDay: Int64 = 0
    /// "Szünet most": everything but always-allowed apps is paused until this time.
    public var pauseUntil: Int64 = 0
    /// "Alvásidő" pressed early: downtime starts now and lasts until the schedule ends.
    public var bedtimeFrom: Int64 = 0
    public var keyboardNudges = true
    /// Parent phone: the child's last shared position (child phone: what it last sent).
    public var location: ChildLocation?

    public init() {}
}

/// One position from the child's phone. Shared only after the child allowed location access,
/// end-to-end encrypted like every other message.
public struct ChildLocation: Codable, Hashable, Sendable {
    public var latitude: Double
    public var longitude: Double
    /// Horizontal accuracy in metres.
    public var accuracy: Double
    /// Metres per second; negative when the phone could not tell.
    public var speed: Double
    public var atMillis: Int64

    public init(latitude: Double, longitude: Double, accuracy: Double, speed: Double, atMillis: Int64) {
        self.latitude = latitude; self.longitude = longitude; self.accuracy = accuracy; self.speed = speed; self.atMillis = atMillis
    }

    public var kmh: Int? { speed < 0 ? nil : Int((speed * 3.6).rounded()) }

    public enum Motion: Sendable { case still, walking, cycling, vehicle, unknown }

    public var motion: Motion {
        guard let kmh else { return .unknown }
        switch kmh {
        case ..<2: return .still
        case ..<8: return .walking
        case ..<25: return .cycling
        default: return .vehicle
        }
    }
}

public extension Date {
    var millis: Int64 { Int64((timeIntervalSince1970 * 1000).rounded()) }
    init(millis: Int64) { self.init(timeIntervalSince1970: TimeInterval(millis) / 1000) }
}
