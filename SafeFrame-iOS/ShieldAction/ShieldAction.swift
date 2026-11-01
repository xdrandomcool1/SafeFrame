import ManagedSettings
import UserNotifications

/// "Több időt kérek" on the shield: a shield cannot open the app, so it posts a local
/// notification that opens the request sheet (safeframe://request).
final class ShieldActionHandler: ShieldActionDelegate {
    override func handle(action: ShieldAction, for _: ApplicationToken, completionHandler: @escaping (ShieldActionResponse) -> Void) {
        respond(action, completionHandler)
    }

    override func handle(action: ShieldAction, for _: WebDomainToken, completionHandler: @escaping (ShieldActionResponse) -> Void) {
        respond(action, completionHandler)
    }

    override func handle(action: ShieldAction, for _: ActivityCategoryToken, completionHandler: @escaping (ShieldActionResponse) -> Void) {
        respond(action, completionHandler)
    }

    private func respond(_ action: ShieldAction, _ done: @escaping (ShieldActionResponse) -> Void) {
        guard action == .primaryButtonPressed else { return done(.close) }
        UserDefaults(suiteName: "group.com.childsafety.engine")?.set(true, forKey: "open_request_sheet")
        let content = UNMutableNotificationContent()
        content.title = NSLocalizedString("Több időt kérek", comment: "")
        content.body = NSLocalizedString("Koppints ide, és válaszd ki, mennyi időt kérsz.", comment: "")
        content.userInfo = ["url": "safeframe://request"]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "shield-request", content: content, trigger: nil)) { _ in
            done(.defer)
        }
    }
}
