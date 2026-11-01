import Foundation
import SafeFrameKit
import WatchConnectivity

/// Phone side of the watch link. The watch never talks to the relay: it gets a small snapshot
/// through WatchConnectivity and sends actions back here.
final class WatchBridge: NSObject, WCSessionDelegate, @unchecked Sendable {
    static let shared = WatchBridge()

    func activate() {
        guard WCSession.isSupported() else { return }
        WCSession.default.delegate = self
        WCSession.default.activate()
    }

    func push(state: FamilyState, usage: UsageSnapshot) {
        guard WCSession.isSupported(), WCSession.default.activationState == .activated,
              WCSession.default.isPaired, WCSession.default.isWatchAppInstalled else { return }
        let now = Date().millis
        var context: [String: Any] = [
            "role": state.role.rawValue,
            "childName": state.childName,
            "used": usage.usedMinutes,
            "limit": state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now: now),
            "hasLimit": state.limits.dailyLimitMinutes > 0,
            "updated": now
        ]
        if let left = LimitPolicy.minutesLeft(state, usedMinutes: usage.usedMinutes, now: now) { context["left"] = left }
        if let r = state.requests.first(where: { $0.status == .pending }) {
            context["requestId"] = r.id
            context["requestMinutes"] = r.minutes
            context["requestReason"] = r.reason?.title ?? ""
        }
        if let s = state.signals.first {
            context["signalTitle"] = s.category.title
            context["signalSub"] = "\(s.severity.short.capitalized) · \(Fmt.time(s.atMillis))"
            context["signalSeverity"] = s.severity.rawValue
        }
        try? WCSession.default.updateApplicationContext(context)
    }

    // Watch → phone: {"action": "approve"|"plus15"|"deny"|"request", ...}
    func session(_: WCSession, didReceiveMessage message: [String: Any], replyHandler: @escaping ([String: Any]) -> Void) {
        Task {
            await Self.perform(message)
            await AppModel.shared.refresh()
            replyHandler(["ok": true])
        }
    }

    func session(_: WCSession, didReceiveUserInfo userInfo: [String: Any] = [:]) {
        Task {
            await Self.perform(userInfo)
            await AppModel.shared.refresh()
        }
    }

    private static func perform(_ message: [String: Any]) async {
        let id = (message["requestId"] as? NSNumber)?.int64Value
        switch message["action"] as? String {
        case "approve": if let id { await FamilyActions.answer(requestId: id, approve: true) }
        case "plus15":
            if let id { await FamilyActions.answer(requestId: id, approve: true, granted: 15) }
            else { await FamilyActions.quick(.plus15) }
        case "deny": if let id { await FamilyActions.answer(requestId: id, approve: false) }
        case "request":
            let minutes = (message["minutes"] as? NSNumber)?.intValue ?? 15
            await FamilyActions.requestMoreTime(minutes: minutes, reason: nil)
        default: break
        }
    }

    func session(_: WCSession, activationDidCompleteWith _: WCSessionActivationState, error _: Error?) {}
    func sessionDidBecomeInactive(_: WCSession) {}
    func sessionDidDeactivate(_ session: WCSession) { session.activate() }
}
