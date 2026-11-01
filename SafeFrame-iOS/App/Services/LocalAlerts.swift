import BackgroundTasks
import Foundation
import SafeFrameKit
import UserNotifications

/// Notifications without push: after every pull (foreground polling or a background refresh) the
/// app compares the state before and after and posts local notifications with the same text and
/// actions the Notification Service Extension would show. Works with a free Apple ID (no APNs).
enum LocalAlerts {
    static func notify(before: FamilyState, after: FamilyState, usage: UsageSnapshot) {
        let center = UNUserNotificationCenter.current()
        let name = after.childName.isEmpty ? L("A gyerek") : after.childName

        if after.role == .parent {
            let known = Set(before.requests.map(\.id))
            for r in after.requests where r.status == .pending && !known.contains(r.id) {
                let c = UNMutableNotificationContent()
                c.title = LF("%@ több időt kér", name)
                var text = LF("+%d perc", r.minutes)
                if let reason = r.reason { text += " · „\(reason.title)”" }
                text += ". " + LF("Ma eddig %@.", Fmt.minutes(usage.usedMinutes))
                c.body = text
                c.categoryIdentifier = Notifications.requestCategory
                c.interruptionLevel = .timeSensitive
                c.sound = .default
                c.userInfo = ["requestId": NSNumber(value: r.id), "minutes": r.minutes]
                center.add(UNNotificationRequest(identifier: "req-\(r.id)", content: c, trigger: nil))
            }
            let knownSignals = Set(before.signals.map { "\($0.category.rawValue)-\($0.atMillis)" })
            for s in after.signals where !knownSignals.contains("\(s.category.rawValue)-\(s.atMillis)") {
                let c = UNMutableNotificationContent()
                c.title = LF("Jelzés: %@ · %@", s.category.title, s.severity.short)
                c.body = Fmt.time(s.atMillis) + " · " + L("A tartalmat nem látod, csak a témát.")
                c.categoryIdentifier = Notifications.signalCategory
                c.interruptionLevel = s.severity == .high ? .timeSensitive : .active
                c.sound = .default
                center.add(UNNotificationRequest(identifier: "sig-\(s.atMillis)", content: c, trigger: nil))
            }
        } else {
            let pendingBefore = Set(before.requests.filter { $0.status == .pending }.map(\.id))
            for r in after.requests where pendingBefore.contains(r.id) && r.status != .pending {
                let c = UNMutableNotificationContent()
                c.title = "SafeFrame"
                c.body = r.status == .approved ? LF("Megkaptad: +%@", Fmt.minutes(r.grantedMinutes ?? r.minutes))
                    : L("A szüleid most nem adtak több időt.")
                c.sound = .default
                center.add(UNNotificationRequest(identifier: "ans-\(r.id)", content: c, trigger: nil))
            }
            if before.limits != after.limits && before.onboarded {
                let c = UNMutableNotificationContent()
                c.title = "SafeFrame"
                c.body = L("A szüleid módosították a korlátokat.")
                center.add(UNNotificationRequest(identifier: "limits-\(Date().millis)", content: c, trigger: nil))
            }
        }
    }
}

/// Background App Refresh: iOS wakes the app every so often (at its own discretion, typically
/// 15 minutes to a few hours) to pull new messages.
enum BackgroundRefresh {
    static let identifier = "com.childsafety.refresh"

    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: nil) { task in
            guard let task = task as? BGAppRefreshTask else { return task.setTaskCompleted(success: false) }
            schedule()
            let work = Task {
                await AppModel.shared.refresh()
                task.setTaskCompleted(success: true)
            }
            task.expirationHandler = { work.cancel() }
        }
    }

    static func schedule() {
        let request = BGAppRefreshTaskRequest(identifier: identifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }
}
