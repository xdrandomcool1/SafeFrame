import Foundation

// iOS parent 1.7.2 widgets: what the app hands to its WidgetKit extension (Home Screen and Lock Screen
// widgets, Live Activities, the Control Center control). The app writes one `WidgetSnapshot` as JSON
// into the App Group container after every change; the extension only reads it. Pure and tested
// here; the App Group file, WidgetKit and ActivityKit live in the app (Widgets/Shared, Widgets/Extension).
//
// Privacy: the snapshot holds what the parent's own screens show at a glance and nothing more. No
// family key, no device id, no relay address, no coordinates (a saved place's name or nothing), no
// signal content (category + severity + time only). The extension never decrypts or sends anything:
// every button runs an App Intent in the app's process (see Widgets/Shared/WidgetActionIntents.swift).
//
// Honesty rules as in DaySummary: a number the phone does not know stays nil, never 0.

/// The AI screen protection as the widget shows it.
public enum WidgetProtection: String, Codable, Sendable {
    /// Wanted and the child's heartbeat says it runs.
    case running
    /// Wanted, but the child's phone says it does not run.
    case stopped
    /// Wanted, the child's phone has not said yet.
    case unknown
    /// The parent switched it off (also after approving a protection pause).
    case off
}

public struct WidgetRequest: Codable, Hashable, Sendable, Identifiable {
    public var id: Int64
    public var minutes: Int
    public var kind: RequestKind
    public var reason: RequestReason?
    public var requestedAt: Int64
    public var status: RequestStatus
    /// Approved minutes (time requests only).
    public var grantedMinutes: Int?

    public var isProtectionPause: Bool { kind == .protectionPause }

    public init(id: Int64, minutes: Int, kind: RequestKind, reason: RequestReason?, requestedAt: Int64,
                status: RequestStatus, grantedMinutes: Int? = nil) {
        self.id = id; self.minutes = minutes; self.kind = kind; self.reason = reason
        self.requestedAt = requestedAt; self.status = status; self.grantedMinutes = grantedMinutes
    }

    /// Waiting for an answer at `now` (the same 2 h expiry as `TimeRequest`).
    public func isOpen(now: Int64) -> Bool { status == .pending && now - requestedAt <= TimeRequest.expiryMs }
}

public struct WidgetAlert: Codable, Hashable, Sendable {
    public var category: SignalCategory
    public var severity: Severity
    public var at: Int64

    public init(category: SignalCategory, severity: Severity, at: Int64) {
        self.category = category; self.severity = severity; self.at = at
    }
}

/// Where the child is, without coordinates: a saved place's name, or nil ("ismeretlen hely").
public struct WidgetLocation: Codable, Hashable, Sendable {
    public var placeName: String?
    public var updatedAt: Int64

    public init(placeName: String?, updatedAt: Int64) { self.placeName = placeName; self.updatedAt = updatedAt }
}

public struct WidgetSos: Codable, Hashable, Sendable {
    public var at: Int64
    /// The child's phone sent a position with the SOS (the app can open the map / directions).
    public var hasLocation: Bool

    public init(at: Int64, hasLocation: Bool) { self.at = at; self.hasLocation = hasLocation }
}

public struct WidgetChild: Codable, Hashable, Sendable, Identifiable {
    /// The family id (one family per child), or `WidgetSnapshot.demoChildId` in demo mode.
    public var id: String
    public var name: String
    /// Local midnight of the day the minutes belong to; the widget hides them on a later day.
    public var dayStart: Int64
    /// Minutes used today; nil until the child's phone reported today.
    public var usedMinutes: Int?
    /// Today's limit with the bonus; nil = no daily limit.
    public var limitMinutes: Int?
    /// Nil without a limit or without today's minutes.
    public var minutesLeft: Int?
    public var protection: WidgetProtection
    /// "Szünet" (everything but the always-allowed apps paused) until this time.
    public var pausedUntil: Int64?
    /// Downtime (bedtime) is on now.
    public var downtime: Bool
    /// Open requests plus those answered in the last `WidgetSnapshot.answeredKeepMs` (for the Live
    /// Activity's final state), oldest first.
    public var requests: [WidgetRequest]
    public var lastAlert: WidgetAlert?
    public var unreadAlerts: Int
    public var location: WidgetLocation?
    public var batteryPct: Int?
    public var charging: Bool?
    /// The child's last heartbeat (0 = never).
    public var lastSeenAt: Int64
    /// An SOS from the last `WidgetSnapshot.sosActiveMs` (the "Ma" screen's SOS card rule).
    public var sos: WidgetSos?

    public init(id: String, name: String, dayStart: Int64, usedMinutes: Int?, limitMinutes: Int?, minutesLeft: Int?,
                protection: WidgetProtection, pausedUntil: Int64?, downtime: Bool, requests: [WidgetRequest],
                lastAlert: WidgetAlert?, unreadAlerts: Int, location: WidgetLocation?, batteryPct: Int?, charging: Bool?,
                lastSeenAt: Int64, sos: WidgetSos?) {
        self.id = id; self.name = name; self.dayStart = dayStart; self.usedMinutes = usedMinutes
        self.limitMinutes = limitMinutes; self.minutesLeft = minutesLeft; self.protection = protection
        self.pausedUntil = pausedUntil; self.downtime = downtime; self.requests = requests; self.lastAlert = lastAlert
        self.unreadAlerts = unreadAlerts; self.location = location; self.batteryPct = batteryPct; self.charging = charging
        self.lastSeenAt = lastSeenAt; self.sos = sos
    }

    /// Requests still waiting at `now`, oldest first.
    public func openRequests(now: Int64) -> [WidgetRequest] { requests.filter { $0.isOpen(now: now) } }

    /// The minutes belong to the day `now` is in (after midnight yesterday's figures are not shown).
    public func isSameDay(now: Int64) -> Bool { DaySummary.startOfDay(now) == dayStart }

    /// Minutes left as of `now`; nil when not known (no limit, no report today, a new day).
    public func minutesLeft(now: Int64) -> Int? { isSameDay(now: now) ? minutesLeft : nil }
    public func usedMinutes(now: Int64) -> Int? { isSameDay(now: now) ? usedMinutes : nil }
    public func limitMinutes(now: Int64) -> Int? { isSameDay(now: now) ? limitMinutes : nil }

    /// 0…1 of today's limit left, for the ring and the Lock Screen gauge; nil when not known.
    public func fractionLeft(now: Int64) -> Double? {
        guard let left = minutesLeft(now: now), let limit = limitMinutes(now: now), limit > 0 else { return nil }
        return min(max(Double(left) / Double(limit), 0), 1)
    }

    public func activeSos(now: Int64) -> WidgetSos? {
        guard let sos, now - sos.at >= 0, now - sos.at < WidgetSnapshot.sosActiveMs else { return nil }
        return sos
    }
}

public struct WidgetSnapshot: Codable, Hashable, Sendable {
    public static let currentVersion = 1
    public static let demoChildId = "demo"
    /// The SOS stays "active" this long (TodayScreen shows its SOS card for an hour).
    public static let sosActiveMs: Int64 = 3_600_000
    /// Answered requests stay in the snapshot this long, so a Live Activity can end on "Jóváhagyva".
    public static let answeredKeepMs: Int64 = 10 * 60_000

    public var version: Int
    public var generatedAt: Int64
    /// False before pairing: the widget asks to open the app.
    public var paired: Bool
    public var demo: Bool
    /// Household order (the first child first), at most `Household.maxChildren`.
    public var children: [WidgetChild]

    public init(version: Int = WidgetSnapshot.currentVersion, generatedAt: Int64, paired: Bool, demo: Bool, children: [WidgetChild]) {
        self.version = version; self.generatedAt = generatedAt; self.paired = paired; self.demo = demo; self.children = children
    }

    public static func empty(now: Int64) -> WidgetSnapshot { WidgetSnapshot(generatedAt: now, paired: false, demo: false, children: []) }

    public func child(_ id: String?) -> WidgetChild? {
        guard let id else { return children.first }
        return children.first { $0.id == id }
    }

    /// The same content, ignoring when it was made: the app rewrites the file (and reloads the
    /// widgets) only when this changed.
    public func sameContent(as other: WidgetSnapshot) -> Bool {
        var a = self, b = other
        a.generatedAt = 0; b.generatedAt = 0
        return a == b
    }

    public func encoded() throws -> Data {
        let e = JSONEncoder()
        e.outputFormatting = [.sortedKeys]
        return try e.encode(self)
    }

    /// Nil for a damaged file or one written by a newer app (the widget then asks to open the app).
    public static func decode(_ data: Data) -> WidgetSnapshot? {
        guard let s = try? JSONDecoder().decode(WidgetSnapshot.self, from: data), s.version <= currentVersion else { return nil }
        return s
    }
}

public enum WidgetSnapshotBuilder {
    /// One child as the app holds it: its family id, the name the app shows, its state.
    public struct Input: Sendable {
        public var id: String
        public var name: String
        public var state: ParentState
        public init(id: String, name: String, state: ParentState) { self.id = id; self.name = name; self.state = state }
    }

    public static func build(_ children: [Input], paired: Bool, demo: Bool, now: Int64) -> WidgetSnapshot {
        WidgetSnapshot(generatedAt: now, paired: paired || demo, demo: demo,
                       children: children.prefix(Household.maxChildren).map { child($0, now: now) })
    }

    public static func child(_ input: Input, now: Int64) -> WidgetChild {
        let s = input.state
        let reported = s.child.lastSeenAt > 0 && s.usedDayKey == LimitPolicy.dayKey(now)
        let used: Int? = reported ? max(s.usedMinutes, 0) : nil
        let limit = LimitPolicy.limitToday(s, now: now)
        let limitOrNil: Int? = limit > 0 ? limit : nil
        let left: Int? = limitOrNil.flatMap { l in used.map { max(l - $0, 0) } }

        let requests = s.requests
            // Open ones, and the recently answered or expired ones (a request carries no answer
            // time, so "recent" is counted from the request): kept for the Live Activity's last word.
            .filter { r in r.isOpen(now: now) || (now - r.requestedAt >= 0 && now - r.requestedAt <= TimeRequest.expiryMs + WidgetSnapshot.answeredKeepMs) }
            .sorted { $0.requestedAt < $1.requestedAt }
            .map { r in
                WidgetRequest(id: r.id, minutes: r.minutes, kind: r.kind, reason: r.reason, requestedAt: r.requestedAt,
                              status: r.isStale(now: now) ? .expired : r.status,
                              grantedMinutes: r.isProtectionPause ? nil : r.grantedMinutes)
            }

        let newest = s.signals.filter { $0.atMillis <= now }.max { $0.atMillis < $1.atMillis }
        let legacySos = s.signals
            .filter {
                $0.category == .sos &&
                now - $0.atMillis >= 0 &&
                now - $0.atMillis < WidgetSnapshot.sosActiveMs &&
                !SosRules.signalClosed(atMillis: $0.atMillis, incidents: s.sosIncidents)
            }
            .max { $0.atMillis < $1.atMillis }
        let activeIncident = s.sosIncidents
            .filter {
                $0.incident.isActive &&
                now - $0.incident.createdAt >= 0 &&
                now - $0.incident.createdAt < WidgetSnapshot.sosActiveMs
            }
            .max { $0.incident.createdAt < $1.incident.createdAt }
        let widgetSos: WidgetSos? = {
            switch (legacySos, activeIncident) {
            case let (sig?, inc?):
                return WidgetSos(at: max(sig.atMillis, inc.incident.createdAt),
                                 hasLocation: sig.location?.isValid == true || s.location?.isValid == true)
            case let (sig?, nil):
                return WidgetSos(at: sig.atMillis,
                                 hasLocation: sig.location?.isValid == true || s.location?.isValid == true)
            case let (nil, inc?):
                return WidgetSos(at: inc.incident.createdAt,
                                 hasLocation: s.location?.isValid == true)
            case (nil, nil):
                return nil
            }
        }()

        let location = s.location.map { l in
            WidgetLocation(placeName: s.places.first { s.insidePlaces.contains($0.id) }?.name, updatedAt: l.atMillis)
        }

        return WidgetChild(
            id: input.id,
            name: input.name,
            dayStart: DaySummary.startOfDay(now),
            usedMinutes: used,
            limitMinutes: limitOrNil,
            minutesLeft: left,
            protection: protection(s),
            pausedUntil: LimitPolicy.isPaused(s, now: now) ? s.pauseUntil : nil,
            downtime: LimitPolicy.isDowntime(s, now: now),
            requests: requests,
            lastAlert: newest.map { WidgetAlert(category: $0.category, severity: $0.severity, at: $0.atMillis) },
            unreadAlerts: s.unreadSignals(),
            location: location,
            batteryPct: s.child.batteryPct,
            charging: s.child.charging,
            lastSeenAt: s.child.lastSeenAt,
            sos: widgetSos
        )
    }

    /// TodayScreen's `protectionStatus`.
    public static func protection(_ s: ParentState) -> WidgetProtection {
        guard s.protection.enabled else { return .off }
        switch s.childProtectionRunning {
        case true?: return .running
        case false?: return .stopped
        case nil: return .unknown
        }
    }
}

// MARK: Live Activities

/// What should be on the Lock Screen / Dynamic Island now. The app compares it with the running
/// activities: starts the missing ones (only possible while it is in the foreground, no push),
/// updates the changed ones and ends the rest.
public enum LiveActivityWant: Hashable, Sendable {
    /// The oldest open request of a child (one at a time per child, as the "Ma" screen shows them).
    case request(childId: String, childName: String, request: WidgetRequest)
    case sos(childId: String, childName: String, sos: WidgetSos, placeName: String?, batteryPct: Int?, charging: Bool?)

    /// Stable per activity: `req-<child>-<request id>`, `sos-<child>-<at>`.
    public var key: String {
        switch self {
        case .request(let c, _, let r): "req-\(c)-\(r.id)"
        case .sos(let c, _, let s, _, _, _): "sos-\(c)-\(s.at)"
        }
    }
}

public extension WidgetSnapshot {
    /// At most one request activity per child and `maxRequestActivities` in all (iOS limits how
    /// many a phone shows anyway); every active SOS.
    static let maxRequestActivities = 3

    func liveActivityWants(now: Int64) -> [LiveActivityWant] {
        guard paired else { return [] }
        var wants: [LiveActivityWant] = []
        for c in children {
            if let s = c.activeSos(now: now) {
                wants.append(.sos(childId: c.id, childName: c.name, sos: s, placeName: c.location?.placeName,
                                  batteryPct: c.batteryPct, charging: c.charging))
            }
        }
        let requests = children.compactMap { c in c.openRequests(now: now).first.map { (c, $0) } }
            .sorted { $0.1.requestedAt < $1.1.requestedAt }
            .prefix(Self.maxRequestActivities)
        for (c, r) in requests { wants.append(.request(childId: c.id, childName: c.name, request: r)) }
        return wants
    }

    /// How a request activity ends: its status in the snapshot (answered, expired), or nil when
    /// the request is gone altogether.
    func finalStatus(childId: String, requestId: Int64) -> RequestStatus? {
        child(childId)?.requests.first { $0.id == requestId }?.status
    }
}

// MARK: Deep links

/// `safeframe://` links the widgets and Live Activities open. `safeframe://pair?…` stays the
/// pairing link (`PairingInvite`); this parser ignores it.
public enum WidgetDeepLink: Equatable, Sendable {
    /// The "Ma" tab of a child, optionally with one request's sheet.
    case today(child: String?, request: Int64?)
    /// The "Hol van?" tab.
    case location(child: String?)
    /// Apple Maps directions to the child's last position (the app holds the coordinates).
    case directions(child: String?)

    public static let scheme = "safeframe"

    public static func parse(_ url: URL) -> WidgetDeepLink? {
        guard url.scheme?.lowercased() == scheme, let c = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        let host = (c.host ?? "").lowercased()
        func q(_ name: String) -> String? {
            c.queryItems?.first { $0.name == name }?.value.flatMap { $0.isEmpty ? nil : $0 }
        }
        let child = q("child")
        switch host {
        case "today": return .today(child: child, request: q("request").flatMap { Int64($0) })
        case "location": return .location(child: child)
        case "directions": return .directions(child: child)
        default: return nil
        }
    }

    public var url: URL {
        var c = URLComponents()
        c.scheme = Self.scheme
        var items: [URLQueryItem] = []
        switch self {
        case .today(let child, let request):
            c.host = "today"
            if let child { items.append(URLQueryItem(name: "child", value: child)) }
            if let request { items.append(URLQueryItem(name: "request", value: String(request))) }
        case .location(let child):
            c.host = "location"
            if let child { items.append(URLQueryItem(name: "child", value: child)) }
        case .directions(let child):
            c.host = "directions"
            if let child { items.append(URLQueryItem(name: "child", value: child)) }
        }
        c.queryItems = items.isEmpty ? nil : items
        return c.url ?? URL(string: "\(Self.scheme)://today")!
    }
}

// MARK: Actions from widgets

/// What a widget, Live Activity or control button asks the app to do. The app runs it with the same
/// code the "Ma" screen uses (`AppModel.answer`, `AppModel.quick`). Codable, so an action that the
/// system happened to run in the extension can wait in the App Group until the app runs it.
public enum WidgetAction: Codable, Hashable, Sendable {
    /// `minutes`: an override of the requested minutes (nil = as asked). `note`: reserved for the
    /// optional answer note (wire agent's `note` field); not sent yet.
    case answer(childId: String, requestId: Int64, approve: Bool, minutes: Int?, note: String?)
    /// "+15 perc" (the only extra-time step the quick action has); nil child = the first one.
    case plus15(childId: String?)
}

/// An action queued by the extension, with when it was asked.
public struct PendingWidgetAction: Codable, Hashable, Sendable {
    /// An action older than this is dropped instead of run late (the parent may have decided otherwise).
    public static let maxAgeMs: Int64 = 10 * 60_000

    public var action: WidgetAction
    public var at: Int64

    public init(action: WidgetAction, at: Int64) { self.action = action; self.at = at }

    /// The ones still worth running at `now`, oldest first, each once.
    public static func runnable(_ items: [PendingWidgetAction], now: Int64) -> [WidgetAction] {
        var seen = Set<WidgetAction>()
        return items.sorted { $0.at < $1.at }
            .filter { now - $0.at >= 0 && now - $0.at <= maxAgeMs }
            .compactMap { seen.insert($0.action).inserted ? $0.action : nil }
    }
}
