import SwiftUI
import WatchConnectivity
import WidgetKit

/// Figma 9:3–9:57. Data comes from the paired iPhone over WatchConnectivity; the watch never
/// talks to the relay.
@main
struct SafeFrameWatchApp: App {
    @StateObject private var model = WatchModel()

    var body: some Scene {
        WindowGroup {
            WatchRoot().environmentObject(model)
        }
    }
}

/// The snapshot the phone sends (WatchBridge.push), also stored for the complications.
struct WatchSnapshot: Codable, Equatable {
    var role = "CHILD"
    var childName = ""
    var used = 0
    var limit = 0
    var left: Int?
    var requestId: Int64?
    var requestMinutes: Int?
    var requestReason: String?
    var signalTitle: String?
    var signalSub: String?
    var signalSeverity: String?

    init() {}

    init(_ c: [String: Any]) {
        role = c["role"] as? String ?? "CHILD"
        childName = c["childName"] as? String ?? ""
        used = c["used"] as? Int ?? 0
        limit = c["limit"] as? Int ?? 0
        left = c["left"] as? Int
        requestId = (c["requestId"] as? NSNumber)?.int64Value
        requestMinutes = c["requestMinutes"] as? Int
        requestReason = c["requestReason"] as? String
        signalTitle = c["signalTitle"] as? String
        signalSub = c["signalSub"] as? String
        signalSeverity = c["signalSeverity"] as? String
    }

    var isParent: Bool { role == "PARENT" }
    var progress: Double { limit > 0 ? min(1, Double(used) / Double(limit)) : 0 }

    static let fileName = "watch_snapshot.json"
    static var url: URL {
        (FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: (Bundle.main.object(forInfoDictionaryKey: "SFAppGroup") as? String) ?? "group.com.childsafety.parent")
            ?? FileManager.default.temporaryDirectory).appendingPathComponent(fileName)
    }

    static func load() -> WatchSnapshot {
        (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode(WatchSnapshot.self, from: $0) } ?? WatchSnapshot()
    }

    func save() {
        try? JSONEncoder().encode(self).write(to: Self.url, options: .atomic)
        WidgetCenter.shared.reloadAllTimelines()
    }
}

@MainActor
final class WatchModel: NSObject, ObservableObject, WCSessionDelegate {
    @Published var snapshot = WatchSnapshot.load()

    override init() {
        super.init()
        if WCSession.isSupported() {
            WCSession.default.delegate = self
            WCSession.default.activate()
        }
    }

    func send(_ message: [String: Any]) {
        let session = WCSession.default
        if session.isReachable {
            session.sendMessage(message, replyHandler: nil)
        } else {
            session.transferUserInfo(message) // delivered when the phone wakes
        }
    }

    func approve() { if let id = snapshot.requestId { send(["action": "approve", "requestId": id]) } }
    func plus15() { send(snapshot.requestId.map { ["action": "plus15", "requestId": $0] } ?? ["action": "plus15"]) }
    func request(_ minutes: Int) { send(["action": "request", "minutes": minutes]) }

    nonisolated func session(_: WCSession, didReceiveApplicationContext context: [String: Any]) {
        let snap = WatchSnapshot(context)
        Task { @MainActor in
            self.snapshot = snap
            snap.save()
        }
    }

    nonisolated func session(_ session: WCSession, activationDidCompleteWith _: WCSessionActivationState, error _: Error?) {
        let context = session.receivedApplicationContext
        guard !context.isEmpty else { return }
        let snap = WatchSnapshot(context)
        Task { @MainActor in self.snapshot = snap }
    }
}
