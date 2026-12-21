import Foundation

// 1.3.0 (Android 2.17.0): the parent's phone manages everything the child's "parent mode" used to.
// Mirrors Android core `family/RemoteControl.kt`; shared vectors in docs/test-vectors/remote-control.json.
//
// All of it travels inside the existing end-to-end encrypted envelopes, so the relay sees nothing new:
// - `child_settings` (parent → child): the child phone's settings. Newest revision wins.
// - `parent_hello` (parent → family): which remote features this app understands (`Caps`).
// - heartbeat additions (child → parent): `caps`, `applied` revisions and the values the child's
//   phone really runs (`limitsNow`, `protectionNow`, `settingsNow`, `device`). Switches, numbers and
//   package names only — never content.
// Every key is optional both ways; a missing one means "not reported", never "off".

/// Settings on the child's phone that used to be switched in its parent mode.
public struct ChildSettings: Codable, Hashable, Sendable {
    public var keyboardNudges = true
    public var haptics = true
    /// Debug: the black plates show category and confidence.
    public var plateDebug = false
    /// Legacy wire field: current Android keeps diagnostic telemetry on and ignores an outgoing false.
    public var detectionLog = false
    /// The parent's edit time; the child keeps the newest one only.
    public var revision: Int64 = 0

    public init(keyboardNudges: Bool = true, haptics: Bool = true, plateDebug: Bool = false, detectionLog: Bool = false, revision: Int64 = 0) {
        self.keyboardNudges = keyboardNudges; self.haptics = haptics; self.plateDebug = plateDebug
        self.detectionLog = detectionLog; self.revision = revision
    }

    /// Same values, ignoring when they were set.
    public func sameValues(_ o: ChildSettings) -> Bool {
        keyboardNudges == o.keyboardNudges && haptics == o.haptics && plateDebug == o.plateDebug && detectionLog == o.detectionLog
    }
}

/// Feature names a peer announces; unknown names are ignored.
public enum Caps {
    public static let childSettings = "child_settings"
    public static let allowedApps = "allowed_apps"
    public static let appliedReport = "applied_report"
    /// 1.7.2 (Android 3.7.6): this parent shows check-ins / sends notes with an answer.
    public static let checkin = "checkin"
    public static let answerNote = "answerNote"
    /// 4.0: understands the SOS 2.0 shared-incident wire types (`sos_incident` … `sos_resolve`).
    public static let sos2 = "sos2"
    /// 4.0: accepts free-text SOS chat; announced by default since 4.0.5 (quick replies always work).
    public static let sos2FreeText = "sos2_free_text"
    public static let all: Set<String> = [childSettings, allowedApps, appliedReport, checkin, answerNote, sos2, sos2FreeText]

    /// A parent app that manages the moved settings: the child can drop its local fallback.
    public static func parentManagesChild(_ caps: Set<String>) -> Bool { caps.contains(childSettings) && caps.contains(allowedApps) }
}

/// Revisions the child's phone has applied, from its heartbeat.
public struct AppliedRevisions: Codable, Hashable, Sendable {
    public var limits: Int64 = 0
    public var protection: Int64 = 0
    public var settings: Int64 = 0
    public init(limits: Int64 = 0, protection: Int64 = 0, settings: Int64 = 0) {
        self.limits = limits; self.protection = protection; self.settings = settings
    }
}

/// This parent phone's last sent revisions, so "pending" can be told from "applied".
public typealias SentRevisions = AppliedRevisions

/// How the child's phone is set up: what only the person holding it can change. Nil = not reported.
public struct ChildDeviceStatus: Codable, Hashable, Sendable {
    public var overlay: Bool?
    public var notifications: Bool?
    public var keyboardEnabled: Bool?
    /// "always", "foreground" or "off".
    public var location: String?
    public var uninstallProtection: Bool?
    public var batteryUnrestricted: Bool?
    /// "running", "consent" (VPN consent missing) or "off".
    public var dns: String?
    public var detectionLogFailing: Bool?
    /// Last successful detection-log upload, rounded down to 15 minutes.
    public var detectionLogSentAt: Int64?
    public init() {}

    /// Things the parent should ask to be fixed on the child's phone (same order as Android).
    public func needsAttention(protectionWanted: Bool, dnsWanted: Bool) -> [String] {
        var out: [String] = []
        if overlay == false { out.append("overlay") }
        if notifications == false { out.append("notifications") }
        if keyboardEnabled == false { out.append("keyboard") }
        if uninstallProtection == false { out.append("uninstall") }
        if batteryUnrestricted == false && protectionWanted { out.append("battery") }
        if dnsWanted && dns == "consent" { out.append("dns") }
        return out
    }
}

/// What the parent's screen says about one remote setting.
public enum ApplyState: String, Sendable, CaseIterable {
    /// The child's phone reported this revision or a newer one.
    case applied = "APPLIED"
    /// Sent, not confirmed yet (offline, asleep, not synced).
    case pending = "PENDING"
    /// The child's app does not report revisions (older than 2.17.0).
    case unconfirmed = "UNCONFIRMED"
    /// The child's app is too old to apply this at all.
    case unsupported = "UNSUPPORTED"

    public static func of(sent: Int64, applied: Int64?, childReports: Bool, childUnderstands: Bool = true) -> ApplyState {
        if !childUnderstands { return .unsupported }
        if sent <= 0 { return .applied }
        guard childReports, let applied else { return .unconfirmed }
        return applied >= sent ? .applied : .pending
    }
}

/// The three areas a parent sets remotely and can see confirmed.
public enum RemoteArea: Sendable { case limits, protection, settings }

public extension ParentState {
    /// Heartbeats arrive but carry no report: the child's app is older than 2.17.0.
    var childIsOlder: Bool { childApplied == nil && child.versionCode != nil }

    func applyState(_ area: RemoteArea) -> ApplyState {
        let a = childApplied
        switch area {
        case .limits: return .of(sent: sent.limits, applied: a?.limits, childReports: a != nil)
        case .protection: return .of(sent: sent.protection, applied: a?.protection, childReports: a != nil)
        case .settings:
            return .of(sent: sent.settings, applied: a?.settings, childReports: a != nil,
                       childUnderstands: !childIsOlder && (a == nil || childCaps.contains(Caps.childSettings)))
        }
    }

    func sentRevision(_ area: RemoteArea) -> Int64 {
        switch area {
        case .limits: return sent.limits
        case .protection: return sent.protection
        case .settings: return sent.settings
        }
    }

    /// The child's phone takes `allowedApps` picked from its own app list.
    var childTakesAllowedApps: Bool { childCaps.contains(Caps.allowedApps) }
}
