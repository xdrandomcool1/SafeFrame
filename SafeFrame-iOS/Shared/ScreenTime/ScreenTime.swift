#if os(iOS)
import DeviceActivity
import FamilyControls
import Foundation
import ManagedSettings
import SafeFrameKit

/// What the parent picked with FamilyActivityPicker. Tokens are opaque and stay on the device.
struct ScreenTimeSelections: Codable {
    /// "Mindig engedélyezett": never shielded (phone, school apps…).
    var alwaysAllowed = FamilyActivitySelection()
    /// "Letiltott kategóriák": shielded all day.
    var blocked = FamilyActivitySelection()
    /// What counts towards the daily limit (normally every category).
    var tracked = FamilyActivitySelection()

    private static var url: URL { AppGroup.container.appendingPathComponent("screen_time_selection.json") }

    static func load() -> ScreenTimeSelections {
        (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode(ScreenTimeSelections.self, from: $0) } ?? .init()
    }

    func save() { try? JSONEncoder().encode(self).write(to: Self.url, options: .atomic) }
}

/// Why the shield is up; ShieldConfiguration reads it to pick the text.
enum ShieldReason: String { case none, pause, downtime, dailyLimit, category }

enum ShieldPolicy {
    static let store = ManagedSettingsStore(named: ManagedSettingsStore.Name("safeframe"))

    /// Applies the LimitPolicy decision for "everything except always-allowed" plus the
    /// all-day category blocks. Called by the app and the DeviceActivity monitor.
    @discardableResult
    static func apply(state: FamilyState, usage: UsageSnapshot, now: Date = Date()) -> ShieldReason {
        guard state.role == .child else { return .none }
        let sel = ScreenTimeSelections.load()
        let t = now.millis
        let reason: ShieldReason
        if state.pauseUntil > t { reason = .pause }
        else if LimitPolicy.isDowntime(state, now: t) { reason = .downtime }
        else if let left = LimitPolicy.minutesLeft(state, usedMinutes: usage.usedMinutes, now: t), left <= 0 { reason = .dailyLimit }
        else { reason = .none }

        if reason != .none {
            store.shield.applicationCategories = .all(except: sel.alwaysAllowed.applicationTokens)
            store.shield.webDomainCategories = .all(except: sel.alwaysAllowed.webDomainTokens)
            store.shield.applications = nil
        } else {
            let cats = sel.blocked.categoryTokens
            store.shield.applicationCategories = cats.isEmpty ? nil : .specific(cats, except: sel.alwaysAllowed.applicationTokens)
            store.shield.webDomainCategories = cats.isEmpty ? nil : .specific(cats, except: sel.alwaysAllowed.webDomainTokens)
            store.shield.applications = sel.blocked.applicationTokens.isEmpty ? nil : sel.blocked.applicationTokens
        }
        let shown: ShieldReason = reason != .none ? reason : (sel.blocked.categoryTokens.isEmpty ? .none : .category)
        AppGroup.defaults.set(shown.rawValue, forKey: "shield_reason")
        return shown
    }

    static func clear() { store.clearAllSettings() }
}

enum ActivitySchedules {
    static let daily = DeviceActivityName("safeframe.daily")
    static let downtime = DeviceActivityName("safeframe.downtime")

    /// Thresholds every 5 minutes up to 4 h, then every 15 minutes up to 12 h: the monitor
    /// writes the reached value as today's used minutes.
    static var thresholds: [Int] { Array(stride(from: 5, through: 240, by: 5)) + Array(stride(from: 255, through: 720, by: 15)) }

    static func eventName(_ minutes: Int) -> DeviceActivityEvent.Name { .init("used.\(minutes)") }

    static func minutes(of event: DeviceActivityEvent.Name) -> Int? {
        event.rawValue.hasPrefix("used.") ? Int(event.rawValue.dropFirst(5)) : nil
    }

    /// (Re)starts the daily usage monitor and the downtime window.
    static func start(limits: Limits) {
        let center = DeviceActivityCenter()
        center.stopMonitoring([daily, downtime])
        let sel = ScreenTimeSelections.load()
        var events: [DeviceActivityEvent.Name: DeviceActivityEvent] = [:]
        for m in thresholds {
            events[eventName(m)] = DeviceActivityEvent(
                applications: sel.tracked.applicationTokens,
                categories: sel.tracked.categoryTokens,
                webDomains: sel.tracked.webDomainTokens,
                threshold: DateComponents(minute: m))
        }
        let day = DeviceActivitySchedule(intervalStart: DateComponents(hour: 0, minute: 0),
                                         intervalEnd: DateComponents(hour: 23, minute: 59), repeats: true)
        try? center.startMonitoring(daily, during: day, events: events)

        if limits.downtime.enabled {
            let d = limits.downtime
            let window = DeviceActivitySchedule(
                intervalStart: DateComponents(hour: d.startMinute / 60, minute: d.startMinute % 60),
                intervalEnd: DateComponents(hour: d.endMinute / 60, minute: d.endMinute % 60),
                repeats: true)
            try? center.startMonitoring(downtime, during: window)
        }
    }

    static func stop() { DeviceActivityCenter().stopMonitoring() }
}

/// FamilyControls authorization. The distribution entitlement needs Apple's approval; until
/// then requests fail and the app shows "jóváhagyás folyamatban" instead of crashing.
enum ScreenTimeAuth {
    enum Status { case approved, notDetermined, denied, entitlementPending }

    @MainActor
    static var status: Status {
        switch AuthorizationCenter.shared.authorizationStatus {
        case .approved: .approved
        case .denied: .denied
        default: .notDetermined
        }
    }

    @MainActor
    static func request() async -> Status {
        do {
            // A Family Sharing child account first; a self-managed device otherwise.
            do { try await AuthorizationCenter.shared.requestAuthorization(for: .child) }
            catch { try await AuthorizationCenter.shared.requestAuthorization(for: .individual) }
            return status
        } catch FamilyControlsError.restricted, FamilyControlsError.unavailable {
            return .entitlementPending
        } catch {
            return status == .approved ? .approved : .entitlementPending
        }
    }
}
#endif
