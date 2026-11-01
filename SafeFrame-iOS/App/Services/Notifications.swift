import Foundation
import SafeFrameKit
import UserNotifications

/// Notification categories with lock-screen / watch actions. The visible text is written by the
/// Notification Service Extension after decrypting the push; the server only ever sends
/// ciphertext.
enum Notifications {
    static let requestCategory = "SF_REQUEST"
    static let signalCategory = "SF_SIGNAL"

    enum Action: String { case approve = "SF_APPROVE", plus15 = "SF_PLUS15", deny = "SF_DENY" }

    static var categories: Set<UNNotificationCategory> {
        let approve = UNNotificationAction(identifier: Action.approve.rawValue, title: L("Mehet"),
                                           options: [.authenticationRequired], icon: .init(systemImageName: "checkmark"))
        let plus15 = UNNotificationAction(identifier: Action.plus15.rawValue, title: L("+15"),
                                          options: [.authenticationRequired], icon: .init(systemImageName: "plus"))
        let deny = UNNotificationAction(identifier: Action.deny.rawValue, title: L("Most nem"), options: [])
        return [
            UNNotificationCategory(identifier: requestCategory, actions: [approve, plus15, deny], intentIdentifiers: [],
                                   options: [.hiddenPreviewsShowTitle]),
            UNNotificationCategory(identifier: signalCategory, actions: [], intentIdentifiers: [], options: [])
        ]
    }

    static func requestPermission() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
    }

    /// The request id travels in `userInfo["requestId"]`, set by the NSE (or the local fallback).
    static func handle(_ response: UNNotificationResponse) async {
        let info = response.notification.request.content.userInfo
        if (info["url"] as? String) == "safeframe://request" {
            AppGroup.defaults.set(true, forKey: "open_request_sheet")
            return
        }
        guard let id = (info["requestId"] as? NSNumber)?.int64Value else { return }
        let minutes = (info["minutes"] as? NSNumber)?.intValue
        switch Action(rawValue: response.actionIdentifier) {
        case .approve: await FamilyActions.answer(requestId: id, approve: true, granted: minutes)
        case .plus15: await FamilyActions.answer(requestId: id, approve: true, granted: 15)
        case .deny: await FamilyActions.answer(requestId: id, approve: false)
        case nil: break // tapped: the app opens on "Ma" with the request card
        }
    }

    /// Child's phone, when the parent view is local only (no paired parent phone yet).
    static func localRequestNotice(childName: String, request: TimeRequest) {
        let c = UNMutableNotificationContent()
        c.title = LF("%@ több időt kér", childName)
        c.body = LF("+%d perc", request.minutes) + (request.reason.map { " · „\($0.title)”" } ?? "")
        c.categoryIdentifier = requestCategory
        c.userInfo = ["requestId": NSNumber(value: request.id), "minutes": request.minutes]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "req-\(request.id)", content: c, trigger: nil))
    }
}
