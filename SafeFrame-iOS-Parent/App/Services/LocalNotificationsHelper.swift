import Foundation
import SafeFrameParentKit
import UserNotifications

/// Local notifications for what a sync round brought in. A free Apple ID cannot use APNs, so
/// these are posted by the app itself while it is open or during a background refresh.
/// Time requests carry "Mehet / +15 perc / Most nem" buttons that answer without opening the app.
enum Notifier {
    static let requestCategory = "SF_TIME_REQUEST"
    static let pauseRequestCategory = "SF_PAUSE_REQUEST"
    static let approveAction = "SF_APPROVE"
    static let approve15Action = "SF_APPROVE_15"
    static let denyAction = "SF_DENY"
    static let requestIdKey = "requestId"
    /// 1.5.0: which child's family a notification is about (only with several children).
    static let familyKey = "familyId"

    static func registerCategories() {
        let approve = UNNotificationAction(identifier: approveAction, title: "Mehet", options: [.authenticationRequired],
                                           icon: UNNotificationActionIcon(systemImageName: "checkmark"))
        let approve15 = UNNotificationAction(identifier: approve15Action, title: "+15 perc", options: [.authenticationRequired],
                                             icon: UNNotificationActionIcon(systemImageName: "plus"))
        let approvePause = UNNotificationAction(identifier: approveAction, title: "Kikapcsolom", options: [.authenticationRequired],
                                                icon: UNNotificationActionIcon(systemImageName: "checkmark"))
        let deny = UNNotificationAction(identifier: denyAction, title: "Most nem", options: [.authenticationRequired, .destructive],
                                        icon: UNNotificationActionIcon(systemImageName: "xmark"))
        let timeCategory = UNNotificationCategory(identifier: requestCategory, actions: [approve, approve15, deny], intentIdentifiers: [])
        let pauseCategory = UNNotificationCategory(identifier: pauseRequestCategory, actions: [approvePause, deny], intentIdentifiers: [])
        UNUserNotificationCenter.current().setNotificationCategories([timeCategory, pauseCategory])
    }

    static func requestPermission() async {
        _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])
    }

    /// `name`: the child's name as the app shows it. `familyId`: set when this iPhone has several
    /// children, so a tap opens that child and the answer buttons answer in that child's family.
    static func post(for effects: [ParentEffect], state: ParentState, name: String, familyId: String?, now: Int64) {
        func post(id: String, title: String, body: String, category: String?, info: [String: Any], level: UNNotificationInterruptionLevel, at: Int64? = nil) {
            var info = info
            if let familyId { info[familyKey] = familyId }
            Notifier.post(id: familyId.map { "\($0)-\(id)" } ?? id, title: title, body: body, category: category, info: info,
                          level: level, thread: familyId.map { "safeframe-\($0)" } ?? "safeframe",
                          after: at.map { max(0, Double($0 - now) / 1000) } ?? 0)
        }
        for e in effects {
            switch e {
            case .newRequest(let r):
                if r.isProtectionPause {
                    post(id: "request-\(r.id)", title: "\(name) szünetet kér",
                         body: "Ha jóváhagyod a szünetet, kikapcsolódik a védelem.",
                         category: pauseRequestCategory,
                         info: [requestIdKey: NSNumber(value: r.id)], level: .timeSensitive)
                } else {
                    var body = "\(r.minutes) percet kér"
                    if let reason = r.reason { body += " · \(Labels.reason(reason))" }
                    post(id: "request-\(r.id)", title: "\(name) több időt kér", body: body, category: requestCategory,
                         info: [requestIdKey: NSNumber(value: r.id)], level: .timeSensitive)
                }
            case .newSignal(let s):
                guard state.notify.rings(s.severity, minuteOfDay: LimitPolicy.minuteOfDay(now)) else { continue }
                let title = s.category == .sos ? "SOS – \(name) segítséget kér" : Labels.signal(s.category)
                let body = s.category == .sos ? "Nyisd meg a SafeFrame-et a helyzetért." : "\(name) telefonján · \(Labels.severity(s.severity))"
                post(id: "signal-\(s.id)", title: title, body: body, category: nil, info: [:],
                     level: s.severity == .high ? .timeSensitive : .active)
            case .newCheckIn(let c):
                // Quiet hours: iOS itself holds the notification until they end (07:00), no wake-up needed.
                guard let at = state.notify.checkInNotifyAt(now: now) else { continue }
                post(id: "checkin-\(c.id)", title: "\(name): " + [Labels.checkIn(c.kind), c.place].compactMap { $0 }.joined(separator: " · "),
                     body: "\(Fmt.signalTime(c.atMillis)) · jelentkezés", category: nil, info: [:], level: .active, at: at)
            case .placesChanged(let entered, let left):
                for p in entered { post(id: "place-in-\(p.id)-\(now)", title: "\(name) megérkezett", body: p.name, category: nil, info: [:], level: .active) }
                for p in left { post(id: "place-out-\(p.id)-\(now)", title: "\(name) elindult", body: "Elhagyta: \(p.name)", category: nil, info: [:], level: .active) }
            case .childBatteryLow(let pct):
                post(id: "battery-\(now)", title: "\(name) telefonja lemerülőben", body: "\(pct) % és nem töltődik", category: nil, info: [:], level: .active)
            case .locationUpdated, .pinUpdate, .appListUpdated:
                break
            }
        }
    }

    private static func post(id: String, title: String, body: String, category: String?, info: [String: Any],
                             level: UNNotificationInterruptionLevel, thread: String, after: TimeInterval = 0) {
        let c = UNMutableNotificationContent()
        c.title = title
        c.body = body
        c.sound = .default
        c.interruptionLevel = level
        c.threadIdentifier = thread
        if let category { c.categoryIdentifier = category }
        c.userInfo = info
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: id, content: c,
                                                                     trigger: after > 0 ? UNTimeIntervalNotificationTrigger(timeInterval: after, repeats: false) : nil))
    }

    static func clearRequest(_ id: Int64) {
        let ids = ["request-\(id)"] + RelayService.families.map { "\($0.familyId)-request-\(id)" }
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids)
    }
}
