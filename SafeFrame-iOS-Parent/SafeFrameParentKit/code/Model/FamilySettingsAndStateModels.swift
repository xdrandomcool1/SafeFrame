import Foundation

// The family model as the parent phone sees it. Wire names and rules follow the Android app
// (SafeFrame-Android/core `family/FamilyModels.kt`, docs/ARCHITECTURE.md): camelCase keys,
// enums as SCREAMING_SNAKE_CASE strings, times as Unix milliseconds.

public enum SignalCategory: String, Codable, CaseIterable, Sendable {
    case bullying = "BULLYING", grooming = "GROOMING", personalData = "PERSONAL_DATA", selfHarm = "SELF_HARM"
    case explicitImage = "EXPLICIT_IMAGE", limitReached = "LIMIT_REACHED"
    /// Uninstall protection was switched off on the child's phone outside SafeFrame.
    case protectionOff = "PROTECTION_OFF"
    /// The AI screen protection the parent turned on stopped running on the child's phone.
    case screenProtectionOff = "SCREEN_PROTECTION_OFF"
    /// The child pressed SOS (Android 2.10.1). Always HIGH.
    case sos = "SOS"
}

public enum Severity: String, Codable, CaseIterable, Comparable, Sendable {
    case low = "LOW", medium = "MEDIUM", high = "HIGH"
    var rank: Int { switch self { case .low: 0; case .medium: 1; case .high: 2 } }
    public static func < (a: Severity, b: Severity) -> Bool { a.rank < b.rank }
}

public struct SafetySignal: Codable, Hashable, Sendable, Identifiable {
    public var category: SignalCategory
    public var severity: Severity
    public var atMillis: Int64
    /// SOS only: where the child was, when the phone had a fresh fix.
    public var location: ChildLocation?
    public var id: String { "\(category.rawValue)-\(atMillis)" }

    public init(category: SignalCategory, severity: Severity, atMillis: Int64, location: ChildLocation? = nil) {
        self.category = category; self.severity = severity; self.atMillis = atMillis; self.location = location
    }
}

/// Minutes after midnight; may wrap past midnight (21:00 → 07:00).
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

/// Android app categories (ApplicationInfo.CATEGORY_*) a parent can block as a whole.
public enum AppCategory: String, Codable, CaseIterable, Sendable {
    case game = "GAME", social = "SOCIAL", video = "VIDEO", audio = "AUDIO", news = "NEWS"
    case image = "IMAGE", productivity = "PRODUCTIVITY", maps = "MAPS"
}

public struct Limits: Codable, Hashable, Sendable {
    public static let sameAsWeekday = -1
    public static let maxLimitMinutes = 12 * 60
    public static let defaultSchoolBlocked: Set<AppCategory> = [.game, .social, .video]

    /// 0 = no daily limit.
    public var dailyLimitMinutes = 120
    public var downtime = Schedule(startMinute: 21 * 60, endMinute: 7 * 60, enabled: true)
    /// Android package names; device-bound, so the child's phone keeps its own list.
    public var alwaysAllowed: Set<String> = []
    public var blockedCategories: Set<AppCategory> = []
    /// Saturday and Sunday; `sameAsWeekday` = the daily one, 0 = no limit.
    public var weekendLimitMinutes = Limits.sameAsWeekday
    /// false = no downtime on the nights before Saturday and Sunday.
    public var downtimeWeekends = true
    /// Weekdays only: the `schoolBlocked` categories are paused inside the window.
    public var school = Schedule(startMinute: 8 * 60, endMinute: 14 * 60, enabled: false)
    public var schoolBlocked: Set<AppCategory> = Limits.defaultSchoolBlocked

    /// Mirrors Android Limits.pausedForProtectionStop for heartbeat pause detection and tests.
    public func pausedForProtectionStop() -> Limits {
        var l = self
        l.dailyLimitMinutes = 0
        l.weekendLimitMinutes = Limits.sameAsWeekday
        l.downtime.enabled = false
        l.school.enabled = false
        return l
    }

    /// The exact four fields cleared by an approved Android protection pause.
    public var hasProtectionPauseShape: Bool {
        dailyLimitMinutes == 0 && weekendLimitMinutes == Limits.sameAsWeekday && !downtime.enabled && !school.enabled
    }

    public init() {}
}

/// How often the AI looks at the child's screen; a floor on the engine's own adaptive rate.
public enum ScanFrequency: String, Codable, CaseIterable, Sendable {
    case realtime = "REALTIME", balanced = "BALANCED", saver = "SAVER", low = "LOW"
}

/// Family DNS filter providers the child's app knows (`dns/DnsPacket.kt`); "" = off.
public enum FamilyDns: String, CaseIterable, Sendable {
    case off = "", cleanbrowsing, adguard, cloudflare
}

/// The parent's AI screen protection settings, applied on the child's phone.
public struct ScreenProtection: Codable, Hashable, Sendable {
    public var enabled = false
    public var allApps = true
    public var watchedApps: Set<String> = []
    public var frequency: ScanFrequency = .realtime
    public var familyDns = ""
    /// The parent's edit time; the child keeps the newest one only.
    public var revision: Int64 = 0
    public init() {}
}

/// One app on the child's phone, as the picker shows it. Name only, never usage.
public struct ChildApp: Codable, Hashable, Sendable, Identifiable {
    public var packageName: String
    public var label: String
    public var id: String { packageName }
    public init(packageName: String, label: String) { self.packageName = packageName; self.label = label }
}

public struct Agreement: Codable, Hashable, Sendable {
    public static let maxRules = 20
    public static let maxRuleChars = 140

    public var rules: [String] = []
    public var parentConfirmedAt: Int64?
    public var childConfirmedAt: Int64?

    public init(rules: [String] = [], parentConfirmedAt: Int64? = nil, childConfirmedAt: Int64? = nil) {
        self.rules = rules; self.parentConfirmedAt = parentConfirmedAt; self.childConfirmedAt = childConfirmedAt
    }

    public var isConfirmedByBoth: Bool { parentConfirmedAt != nil && childConfirmedAt != nil }

    /// Blank rules dropped, each at most `maxRuleChars`, at most `maxRules` (Android 2.7.0 rule).
    public func sanitized() -> Agreement {
        var a = self
        a.rules = rules
            .map { $0.split(whereSeparator: \.isWhitespace).joined(separator: " ") }
            .map { String($0.prefix(Agreement.maxRuleChars)) }
            .filter { !$0.isEmpty }
        a.rules = Array(a.rules.prefix(Agreement.maxRules))
        return a
    }
}

/// A child's name as every screen shows it: trimmed, single spaces, at most 30 characters.
public func cleanChildName(_ raw: String) -> String {
    let noControl = String(String.UnicodeScalarView(raw.unicodeScalars.filter { !CharacterSet.controlCharacters.contains($0) }))
    return String(noControl.split(whereSeparator: \.isWhitespace).joined(separator: " ").prefix(30))
}

public enum RequestStatus: String, Codable, Sendable { case pending = "PENDING", approved = "APPROVED", denied = "DENIED", expired = "EXPIRED" }

/// Distinguishes an extra screen-time request ("Több időt kérek") from a protection break request ("Szünetet kérek").
public enum RequestKind: String, Codable, Hashable, Sendable {
    case moreTime = "MORE_TIME", protectionPause = "PROTECTION_PAUSE"
}

/// Child-chosen reason from a fixed list, never free text.
public enum RequestReason: String, Codable, CaseIterable, Sendable {
    case homework = "HOMEWORK", finishGame = "FINISH_GAME", talking = "TALKING", musicSport = "MUSIC_SPORT"
    case reading = "READING", family = "FAMILY"
    /// Android 3.7.6: the "Film +45" template of the child's widget.
    case movie = "MOVIE"
}

public struct TimeRequest: Codable, Hashable, Sendable, Identifiable {
    public static let minMinutes = 5, maxMinutes = 120, stepMinutes = 5
    public static let expiryMs: Int64 = 2 * 3_600_000

    public var id: Int64
    public var minutes: Int
    public var requestedAt: Int64
    public var status: RequestStatus = .pending
    public var reason: RequestReason?
    public var grantedMinutes: Int?
    public var kind: RequestKind = .moreTime
    /// 1.7.2: this parent's note with the answer (`AnswerNote`).
    public var parentNote: String?

    public var isProtectionPause: Bool { kind == .protectionPause }

    public init(id: Int64, minutes: Int, requestedAt: Int64, status: RequestStatus = .pending, reason: RequestReason? = nil, grantedMinutes: Int? = nil, kind: RequestKind = .moreTime, parentNote: String? = nil) {
        self.id = id; self.minutes = minutes; self.requestedAt = requestedAt; self.status = status
        self.reason = reason; self.grantedMinutes = grantedMinutes; self.kind = kind; self.parentNote = parentNote
    }

    enum CodingKeys: String, CodingKey {
        case id, minutes, requestedAt, status, reason, grantedMinutes, kind, parentNote
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(Int64.self, forKey: .id)
        minutes = try c.decode(Int.self, forKey: .minutes)
        requestedAt = try c.decode(Int64.self, forKey: .requestedAt)
        status = ((try? c.decodeIfPresent(RequestStatus.self, forKey: .status)) ?? nil) ?? .pending
        reason = (try? c.decodeIfPresent(RequestReason.self, forKey: .reason)) ?? nil
        grantedMinutes = (try? c.decodeIfPresent(Int.self, forKey: .grantedMinutes)) ?? nil
        kind = ((try? c.decodeIfPresent(RequestKind.self, forKey: .kind)) ?? nil) ?? .moreTime
        parentNote = (try? c.decodeIfPresent(String.self, forKey: .parentNote)) ?? nil
    }

    public func isStale(now: Int64) -> Bool { status == .pending && now - requestedAt > TimeRequest.expiryMs }
    public func isOpen(now: Int64) -> Bool { status == .pending && !isStale(now: now) }
}

/// The child's position, shared end-to-end encrypted with the parent phones. Never a history.
public struct ChildLocation: Codable, Hashable, Sendable {
    public enum Motion: String, Sendable { case still, walking, cycling, vehicle, unknown }

    public var latitude: Double
    public var longitude: Double
    /// Metres, 68 % confidence radius.
    public var accuracy: Double
    /// m/s; negative = unknown.
    public var speed: Double
    public var atMillis: Int64

    public init(latitude: Double, longitude: Double, accuracy: Double, speed: Double, atMillis: Int64) {
        self.latitude = latitude; self.longitude = longitude; self.accuracy = accuracy; self.speed = speed; self.atMillis = atMillis
    }

    public var kmh: Int? { speed < 0 ? nil : Int((speed * 3.6).rounded()) }

    /// Same bands as Android `ChildLocation.motion`.
    public var motion: Motion {
        guard let k = kmh else { return .unknown }
        switch k {
        case ..<2: return .still
        case ..<8: return .walking
        case ..<25: return .cycling
        default: return .vehicle
        }
    }

    public var isValid: Bool { (-90...90).contains(latitude) && (-180...180).contains(longitude) && accuracy >= 0 }
}

/// The child's phone as its heartbeat shows it. Numbers only. Nil: not reported (older app).
public struct ChildStatus: Codable, Hashable, Sendable {
    public static let staleMs: Int64 = 2 * 3_600_000
    public static let lowBatteryPct = 15

    public var lastSeenAt: Int64 = 0
    public var batteryPct: Int?
    public var charging: Bool?
    public var versionCode: Int?
    public var versionName: String?
    /// Minutes per day, oldest first, the last entry is today.
    public var week: [Int] = []
    public var coveredToday: Int?
    public init() {}

    public func isStale(now: Int64) -> Bool { lastSeenAt > 0 && now - lastSeenAt > ChildStatus.staleMs }
    public var batteryLow: Bool { (batteryPct ?? 100) <= ChildStatus.lowBatteryPct && charging != true }
}

/// Which signals ring. HIGH always does; `quietHours` keeps the rest silent 22:00–07:00.
public struct NotifyPrefs: Codable, Hashable, Sendable {
    public static let quiet = Schedule(startMinute: 22 * 60, endMinute: 7 * 60, enabled: true)
    public var quietHours = false
    public var onlyHigh = false
    public init() {}

    public func rings(_ severity: Severity, minuteOfDay: Int) -> Bool {
        if severity == .high { return true }
        if onlyHigh { return false }
        return !(quietHours && NotifyPrefs.quiet.contains(minuteOfDay))
    }
}

/// A saved place on the parent's phone (home, school). Never sent anywhere.
public struct Place: Codable, Hashable, Sendable, Identifiable {
    public var id: String
    public var name: String
    public var latitude: Double
    public var longitude: Double
    public var radiusM: Double = Geofence.defaultRadiusM

    public init(id: String, name: String, latitude: Double, longitude: Double, radiusM: Double = Geofence.defaultRadiusM) {
        self.id = id; self.name = name; self.latitude = latitude; self.longitude = longitude; self.radiusM = radiusM
    }
}

/// Everything the parent phone keeps about the family. Persisted as one JSON file.
public struct ParentState: Codable, Hashable, Sendable {
    public var childName = ""
    public var limits = Limits()
    public var agreement = Agreement()
    public var signals: [SafetySignal] = []
    public var requests: [TimeRequest] = []
    /// Extra minutes granted for `bonusDay`.
    public var bonusMinutes = 0
    public var bonusDay: Int64 = 0
    /// "Szünet": everything but always-allowed apps is paused until this time.
    public var pauseUntil: Int64 = 0
    /// "Alvásidő most": downtime started early at this time.
    public var bedtimeFrom: Int64 = 0
    public var protection = ScreenProtection()
    /// Local only, mirrored from Android's pause snapshot presence; never travels on the wire.
    /// Keeps desired limits intact while the child reports the pause's deliberately zeroed values.
    public var protectionPauseActive = false
    public var childApps: [ChildApp] = []
    /// From the heartbeat: whether the AI protection runs on the child's phone.
    public var childProtectionRunning: Bool?
    /// From the heartbeat: whether the child's phone can tell which app is in front.
    public var childUsageAccess: Bool?
    public var location: ChildLocation?
    /// Signals newer than this are "new" (unread dot).
    public var signalsSeenAt: Int64 = 0
    public var child = ChildStatus()
    /// Today's minutes from the last heartbeat, and the child's day key they belong to.
    public var usedMinutes = 0
    public var usedDayKey: Int64 = 0
    public var notify = NotifyPrefs()
    public var places: [Place] = []
    public var insidePlaces: Set<String> = []
    /// Last successful sync round (millis), for the "frissítve" line.
    public var lastSyncAt: Int64 = 0

    // 1.3.0 (Android 2.17.0): remote control of the child's phone (RemoteControl.swift).
    /// The child phone's settings as this phone last set or the child last reported them.
    public var childSettings = ChildSettings()
    /// This phone's last sent revision per area; 0 = never sent from here.
    public var sent = SentRevisions()
    /// What the child's phone reported as applied; nil = it does not report (older than 2.17.0).
    public var childApplied: AppliedRevisions?
    /// Features the child's app announced in its heartbeat.
    public var childCaps: Set<String> = []
    /// Authenticated child device ids whose LATEST heartbeat announced `sos2_free_text`.
    /// A capless/absent-caps heartbeat removes only that sender. Free text is authorized per
    /// incident creator, never by another child's cap in a legacy shared family. Local derived
    /// state only; no wire body changes.
    public var sosFreeTextChildIds: Set<String> = []
    /// Newest processed heartbeat timestamp per authenticated child, for stale-report rejection.
    public var sosFreeTextHeartbeatAt: [String: Int64] = [:]
    public var childDevice = ChildDeviceStatus()
    /// When this phone last told the family what it manages (`parent_hello`).
    public var helloSentAt: Int64 = 0
    /// iOS parent 1.5.0: children in this family at the last sync (-1 = not known yet). Two or more
    /// means a family paired before 1.5.0 that shares limits and the key between siblings.
    public var familyChildren = -1
    /// 1.7.2 (Android 3.7.6): the child's last check-ins, newest first (`CheckIns.maxKept`).
    public var checkIns: [CheckIn] = []
    /// 4.0 (SOS 2.0): shared SOS incidents, newest first. Resolved ones are pruned after
    /// `SosRules.resolvedRetentionMs`.
    public var sosIncidents: [SosIncidentState] = []
    /// 4.1.0 dispatcher demo: dispatcher ↔ family chat messages, oldest first.
    public var dispatcherChat: [DispatcherChatMessage] = []
    /// 4.1.0 dispatcher demo: the latest dispatcher status per incident id.
    public var dispatcherStatuses: [String: DispatcherStatusUpdate] = [:]
    /// 4.1.0 dispatcher demo: witness report alerts, newest first.
    public var witnessReports: [WitnessReportAlert] = []
    /// 4.1.0 dispatcher demo (§11a): the dispatcher this iPhone invited into this family, if any.
    /// Local only; erased with the family's state (local wipe, child removal).
    public var dispatcherLink: DispatcherLink?
    /// §11b: the child's quiet dispatcher requests, newest first.
    public var dispatcherRequests: [DispatcherRequest] = []

    public init() {}

    /// iOS parent 1.5.0: the state a newly added child starts from. Only this iPhone's own settings
    /// come along (notifications, saved places); everything about the child starts empty.
    public static func forNewChild(from parent: ParentState) -> ParentState {
        var s = ParentState()
        s.notify = parent.notify
        s.places = parent.places
        return s
    }

    enum CodingKeys: String, CodingKey {
        case childName, limits, agreement, signals, requests, bonusMinutes, bonusDay, pauseUntil, bedtimeFrom
        case protection, protectionPauseActive, childApps, childProtectionRunning, childUsageAccess, location, signalsSeenAt, child
        case usedMinutes, usedDayKey, notify, places, insidePlaces, lastSyncAt
        case childSettings, sent, childApplied, childCaps, sosFreeTextChildIds, sosFreeTextHeartbeatAt, childDevice, helloSentAt, familyChildren, checkIns
        case sosIncidents, dispatcherChat, dispatcherStatuses, witnessReports, dispatcherLink, dispatcherRequests
    }

    /// Tolerant: a state file from an older version (or one missing any key) keeps the defaults
    /// for what it lacks instead of failing — a failed decode would lose the whole family.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        func v<T: Decodable>(_ k: CodingKeys, _ d: T) -> T { ((try? c.decodeIfPresent(T.self, forKey: k)) ?? nil) ?? d }
        childName = v(.childName, "")
        limits = v(.limits, Limits())
        agreement = v(.agreement, Agreement())
        signals = v(.signals, [])
        requests = v(.requests, [])
        bonusMinutes = v(.bonusMinutes, 0)
        bonusDay = v(.bonusDay, 0)
        pauseUntil = v(.pauseUntil, 0)
        bedtimeFrom = v(.bedtimeFrom, 0)
        protection = v(.protection, ScreenProtection())
        protectionPauseActive = v(.protectionPauseActive, false)
        childApps = v(.childApps, [])
        childProtectionRunning = (try? c.decodeIfPresent(Bool.self, forKey: .childProtectionRunning)) ?? nil
        childUsageAccess = (try? c.decodeIfPresent(Bool.self, forKey: .childUsageAccess)) ?? nil
        location = (try? c.decodeIfPresent(ChildLocation.self, forKey: .location)) ?? nil
        signalsSeenAt = v(.signalsSeenAt, 0)
        child = v(.child, ChildStatus())
        usedMinutes = v(.usedMinutes, 0)
        usedDayKey = v(.usedDayKey, 0)
        notify = v(.notify, NotifyPrefs())
        places = v(.places, [])
        insidePlaces = v(.insidePlaces, [])
        lastSyncAt = v(.lastSyncAt, 0)
        childSettings = v(.childSettings, ChildSettings())
        sent = v(.sent, SentRevisions())
        childApplied = (try? c.decodeIfPresent(AppliedRevisions.self, forKey: .childApplied)) ?? nil
        childCaps = v(.childCaps, [])
        sosFreeTextChildIds = v(.sosFreeTextChildIds, [])
        sosFreeTextHeartbeatAt = v(.sosFreeTextHeartbeatAt, [:])
        childDevice = v(.childDevice, ChildDeviceStatus())
        helloSentAt = v(.helloSentAt, 0)
        familyChildren = v(.familyChildren, -1)
        checkIns = v(.checkIns, [])
        sosIncidents = (v(.sosIncidents, []) as [SosIncidentState]).map(SosRules.withoutClosedChat)
        dispatcherChat = v(.dispatcherChat, [])
        dispatcherStatuses = v(.dispatcherStatuses, [:])
        witnessReports = v(.witnessReports, [])
        dispatcherLink = (try? c.decodeIfPresent(DispatcherLink.self, forKey: .dispatcherLink)) ?? nil
        dispatcherRequests = v(.dispatcherRequests, [])
    }

    public var pendingRequest: TimeRequest? { requests.first { $0.status == .pending } }
    public func openRequest(now: Int64) -> TimeRequest? { requests.first { $0.isOpen(now: now) } }
    public func openRequests(now: Int64) -> [TimeRequest] { requests.filter { $0.isOpen(now: now) } }
    public func unreadSignals() -> Int { signals.filter { $0.atMillis > signalsSeenAt }.count }

    /// Today's minutes, 0 once the day the heartbeat belonged to is over.
    public func usedToday(now: Int64) -> Int { usedDayKey == LimitPolicy.dayKey(now) ? usedMinutes : 0 }
}

public extension Date {
    var millis: Int64 { Int64((timeIntervalSince1970 * 1000).rounded()) }
    init(millis: Int64) { self.init(timeIntervalSince1970: TimeInterval(millis) / 1000) }
}
