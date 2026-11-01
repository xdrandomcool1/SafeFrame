import Foundation
import SafeFrameKit
import SafeFrameSync
import UserNotifications

/// The APNs payload carries only `sf.env` (ciphertext). This extension decrypts it with the family
/// key from the shared Keychain and writes the alert text locally (Figma 7:121). If anything fails
/// the generic "SafeFrame · Új értesítés" stays.
final class NotificationService: UNNotificationServiceExtension {
    private var contentHandler: ((UNNotificationContent) -> Void)?
    private var best: UNMutableNotificationContent?

    override func didReceive(_ request: UNNotificationRequest, withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void) {
        self.contentHandler = contentHandler
        let content = (request.content.mutableCopy() as? UNMutableNotificationContent) ?? UNMutableNotificationContent()
        best = content

        guard let sf = request.content.userInfo["sf"] as? [String: Any],
              let envText = sf["env"] as? String,
              let family = SyncService.family,
              let env = try? JSONDecoder().decode(WireCrypto.Envelope.self, from: Data(envText.utf8)),
              env.familyId == family.familyId,
              let plain = try? WireCrypto.open(key: family.familyKey, envelope: env),
              let message = try? WireMessage.decode(plain)
        else { return contentHandler(content) }

        // Keep the shared state current for widgets and the app (idempotent).
        FamilyActions.handle(Incoming(id: env.id, sender: env.sender, message: message))
        Self.render(message, into: content)
        contentHandler(content)
    }

    override func serviceExtensionTimeWillExpire() {
        if let best { contentHandler?(best) }
    }

    static func render(_ m: WireMessage, into c: UNMutableNotificationContent) {
        let body = (try? JSONSerialization.jsonObject(with: m.body)) as? [String: Any] ?? [:]
        let state = SharedStore.loadState()
        let name = state.childName.isEmpty ? L("A gyerek") : state.childName
        c.threadIdentifier = "safeframe"

        switch m.type {
        case WireMessage.timeRequest:
            let minutes = (body["minutes"] as? NSNumber)?.intValue ?? 0
            let reason = (body["reason"] as? String).flatMap(RequestReason.init(rawValue:))?.title
            let used = SharedStore.loadUsage().usedMinutes
            c.title = LF("%@ több időt kér", name)
            var text = LF("+%d perc", minutes)
            if let reason { text += " · „\(reason)”" }
            text += ". " + LF("Ma eddig %@.", Fmt.minutes(used))
            c.body = text
            c.categoryIdentifier = "SF_REQUEST"
            c.interruptionLevel = .timeSensitive
            c.userInfo["requestId"] = body["id"]
            c.userInfo["minutes"] = minutes

        case WireMessage.signal:
            let category = (body["category"] as? String).flatMap(SignalCategory.init(rawValue:))
            let severity = (body["severity"] as? String).flatMap(Severity.init(rawValue:))
            let at = (body["atMillis"] as? NSNumber)?.int64Value ?? Date().millis
            c.title = LF("Jelzés: %@ · %@", category?.title ?? L("Jelzés"), severity?.short ?? "")
            c.body = Fmt.time(at) + " · " + L("A tartalmat nem látod, csak a témát.")
            c.categoryIdentifier = "SF_SIGNAL"
            c.interruptionLevel = severity == .high ? .timeSensitive : .active

        case WireMessage.timeAnswer:
            let approved = body["approved"] as? Bool ?? false
            let granted = (body["grantedMinutes"] as? NSNumber)?.intValue ?? 0
            c.title = "SafeFrame"
            c.body = approved ? LF("Megkaptad: +%@", Fmt.minutes(granted)) : L("A szüleid most nem adtak több időt.")

        case WireMessage.limitsUpdate:
            c.title = "SafeFrame"
            c.body = L("A szüleid módosították a korlátokat.")

        case WireMessage.agreementUpdate:
            c.title = "SafeFrame"
            c.body = L("Változott a megállapodás. Nézd meg, és fogadd el.")

        default:
            c.title = "SafeFrame"
            c.body = L("Frissült a családi állapot.")
            c.sound = nil
        }
    }
}
