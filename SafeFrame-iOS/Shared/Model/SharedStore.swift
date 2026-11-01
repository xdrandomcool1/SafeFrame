import Foundation
import Security
import SafeFrameKit
#if canImport(WidgetKit)
import WidgetKit
#endif

/// App Group container shared by the app, widgets, Live Activity, the Notification Service
/// Extension, the DeviceActivity monitor and the keyboard. Everything here is local; nothing is
/// sent anywhere from this file.
enum AppGroup {
    /// Per app: group.com.childsafety.engine (child app) or group.com.childsafety.parent (parent
    /// app), from Info.plist `SFAppGroup` so every extension uses its own app's container.
    static var id: String { resolvedId }

    /// The group named in Info.plist, unless the signing tool renamed it. Sideloading with a free
    /// Apple ID registers groups under the team, e.g. `group.com.childsafety.engine.ABCDE12345`;
    /// without this the app and the keyboard each wrote to a private folder and never met.
    /// Resolved once per process: the first candidate the system gives a container for.
    private static let resolvedId: String = {
        let base = Bundle.main.object(forInfoDictionaryKey: "SFAppGroup") as? String ?? "group.com.childsafety.engine"
        var candidates = [base]
        if let team = teamId {
            let name = base.hasPrefix("group.") ? String(base.dropFirst("group.".count)) : base
            candidates += ["\(base).\(team)", "group.\(team).\(name)", "\(team).\(base)"]
        }
        return candidates.first { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) != nil } ?? base
    }()

    /// Whether the app and its extensions really share a container (shown in Settings).
    static var isShared: Bool { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: id) != nil }

    /// The signing team, read from the access group the Keychain gives a probe item.
    static let teamId: String? = {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "com.childsafety.teamprobe",
            kSecAttrAccount as String: "probe",
            kSecReturnAttributes as String: true
        ]
        var result: CFTypeRef?
        var status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound {
            var add = query
            add[kSecValueData as String] = Data([1])
            status = SecItemAdd(add as CFDictionary, &result)
        }
        guard status == errSecSuccess, let attrs = result as? [String: Any],
              let group = attrs[kSecAttrAccessGroup as String] as? String,
              let team = group.split(separator: ".").first, team.count == 10 else { return nil }
        return String(team)
    }()
    /// "TEAMID.com.childsafety.engine.shared", injected through Info.plist (`SFKeychainGroup`).
    static var keychainGroup: String? {
        Bundle.main.object(forInfoDictionaryKey: "SFKeychainGroup") as? String
    }

    /// The shared container; without the App Group entitlement (e.g. an unsigned build) a private
    /// Application Support folder, created on first use so writes never fail silently.
    static var container: URL {
        if let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: id) { return url }
        let fallback = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: fallback, withIntermediateDirectories: true)
        return fallback
    }

    static var defaults: UserDefaults { UserDefaults(suiteName: id) ?? .standard }
}

/// Today's measured use, written by the DeviceActivity monitor (threshold events every 5 min).
struct UsageSnapshot: Codable, Equatable {
    var dayKey: Int64 = 0
    var usedMinutes = 0
    /// Last seven days, oldest first (Limits week bars, large widget).
    var week: [Int] = Array(repeating: 0, count: 7)
}

/// The single source of truth on disk. Writes are atomic and coordinated across processes.
enum SharedStore {
    private static let stateURL = AppGroup.container.appendingPathComponent("family_state.json")
    private static let usageURL = AppGroup.container.appendingPathComponent("usage.json")
    private static let coordinator = NSFileCoordinator()

    static func loadState() -> FamilyState { read(stateURL) ?? FamilyState() }

    static func saveState(_ state: FamilyState) {
        write(state, to: stateURL)
        reloadWidgets()
    }

    @discardableResult
    static func update(_ transform: (inout FamilyState) -> Void) -> FamilyState {
        var s = loadState()
        transform(&s)
        saveState(s)
        return s
    }

    static func loadUsage(now: Date = Date()) -> UsageSnapshot {
        var u: UsageSnapshot = read(usageURL) ?? UsageSnapshot()
        let today = LimitPolicy.dayKey(now.millis)
        if u.dayKey != today {
            // New day: shift the week and start from zero.
            if u.dayKey != 0 { u.week = Array((u.week + [u.usedMinutes]).suffix(7)) }
            u.dayKey = today
            u.usedMinutes = 0
        }
        return u
    }

    static func saveUsage(_ usage: UsageSnapshot) {
        write(usage, to: usageURL)
        reloadWidgets()
    }

    /// Keyboard + monitor: record a category-only signal; repeats within 10 minutes are merged.
    static func recordSignal(_ category: SignalCategory, _ severity: Severity, now: Date = Date()) {
        update { s in
            let at = now.millis
            if let i = s.signals.firstIndex(where: { $0.category == category && at - $0.atMillis < 10 * 60_000 }) {
                if severity > s.signals[i].severity { s.signals[i].severity = severity }
            } else {
                s.signals.insert(SafetySignal(category: category, severity: severity, atMillis: at), at: 0)
                s.signals = Array(s.signals.prefix(200))
            }
        }
    }

    static func reloadWidgets() {
        #if canImport(WidgetKit) && !os(watchOS)
        WidgetCenter.shared.reloadAllTimelines()
        if #available(iOS 18.0, *) { ControlCenter.shared.reloadAllControls() }
        #endif
    }

    private static func read<T: Decodable>(_ url: URL) -> T? {
        var result: T?
        var error: NSError?
        coordinator.coordinate(readingItemAt: url, options: [], error: &error) { u in
            result = (try? Data(contentsOf: u)).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
        }
        return result
    }

    private static func write<T: Encodable>(_ value: T, to url: URL) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        var error: NSError?
        coordinator.coordinate(writingItemAt: url, options: .forReplacing, error: &error) { u in
            try? data.write(to: u, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        }
    }
}
