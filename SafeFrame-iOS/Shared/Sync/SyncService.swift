import Foundation
import SafeFrameKit
import SafeFrameSync

/// Wire message bodies (plaintext inside the encrypted envelope). Android uses the same shapes;
/// see docs/ARCHITECTURE.md "Message bodies".
enum Wire {
    enum QuickAction: String { case plus15 = "PLUS_15", pauseNow = "PAUSE_NOW", pauseEnd = "PAUSE_END", bedtimeNow = "BEDTIME_NOW", bedtimeEnd = "BEDTIME_END" }

    static func timeRequest(_ r: TimeRequest) -> [String: Any] {
        var b: [String: Any] = ["id": r.id, "minutes": r.minutes, "requestedAt": r.requestedAt]
        if let reason = r.reason { b["reason"] = reason.rawValue }
        return b
    }

    static func timeAnswer(requestId: Int64, approved: Bool, granted: Int) -> [String: Any] {
        ["requestId": requestId, "approved": approved, "grantedMinutes": granted]
    }

    static func signal(_ s: SafetySignal) -> [String: Any] {
        ["category": s.category.rawValue, "severity": s.severity.rawValue, "atMillis": s.atMillis]
    }

    static func quickAction(_ a: QuickAction, at: Int64) -> [String: Any] { ["action": a.rawValue, "at": at] }

    static func encodable<T: Encodable>(_ key: String, _ value: T, revision: Int64) -> [String: Any] {
        let obj = (try? JSONSerialization.jsonObject(with: JSONEncoder().encode(value))) ?? [:]
        return [key: obj, "revision": revision]
    }

    static func location(_ l: ChildLocation) -> [String: Any] {
        ["lat": l.latitude, "lon": l.longitude, "accuracy": l.accuracy, "speed": l.speed, "at": l.atMillis]
    }

    static func heartbeat(state: FamilyState, usage: UsageSnapshot) -> [String: Any] {
        ["usedMinutes": usage.usedMinutes, "dayKey": usage.dayKey, "week": usage.week,
         "limitMinutes": state.limits.dailyLimitMinutes, "bonusMinutes": state.bonusMinutes,
         "bonusDay": state.bonusDay, "pauseUntil": state.pauseUntil, "bedtimeFrom": state.bedtimeFrom,
         "childName": state.childName]
    }
}

/// Owns the device identity, the relay client and the outbox. Used by the app, widgets/controls
/// (App Intents) and the Notification Service Extension; never by the keyboard.
final class SyncService: @unchecked Sendable {
    static let shared = SyncService()

    let identity: DeviceIdentity
    let api: RelayClient?
    let engine: SyncEngine?

    private init() {
        identity = SyncService.loadOrCreateIdentity()
        let base = (Bundle.main.object(forInfoDictionaryKey: "SFApiBaseURL") as? String).flatMap(URL.init(string:))
        if let base, base.host != nil {
            let api = RelayClient(baseURL: base, identity: identity)
            self.api = api
            engine = SyncEngine(api: api, secrets: { SyncService.family },
                                store: FileSyncStore(url: AppGroup.container.appendingPathComponent("sync_state.json")))
        } else {
            api = nil
            engine = nil
        }
    }

    static var family: FamilySecrets? { Keychain.get(FamilySecrets.self, Keychain.Account.family) }
    static var isPaired: Bool { family != nil }

    static func savePairing(_ secrets: FamilySecrets) { Keychain.put(secrets, Keychain.Account.family) }

    func register(pushToken: String?) async {
        try? await api?.register(pushToken: pushToken)
    }

    /// Queue an encrypted message and try to deliver it now; it stays in the outbox otherwise.
    /// A widget or control that cannot read the family key (e.g. a sideloaded build without the
    /// shared keychain group) leaves the plaintext body in the App Group for the app to send.
    func send(_ type: String, _ body: [String: Any]) async {
        guard let engine, SyncService.family != nil else {
            if AppGroup.defaults.bool(forKey: "paired") { Self.enqueuePending(type, body) }
            return
        }
        _ = try? await engine.send(type: type, body: body)
        _ = await engine.flush()
    }

    private static var pendingURL: URL { AppGroup.container.appendingPathComponent("pending_messages.json") }

    private static func enqueuePending(_ type: String, _ body: [String: Any]) {
        var items = (try? Data(contentsOf: pendingURL)).flatMap { try? JSONSerialization.jsonObject(with: $0) as? [[String: Any]] } ?? []
        items.append(["type": type, "body": body])
        if let data = try? JSONSerialization.data(withJSONObject: items) { try? data.write(to: pendingURL, options: .atomic) }
    }

    /// Sends what widgets/controls queued while the app was closed.
    func drainPending() async {
        guard engine != nil, SyncService.family != nil,
              let data = try? Data(contentsOf: Self.pendingURL),
              let items = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]], !items.isEmpty else { return }
        try? FileManager.default.removeItem(at: Self.pendingURL)
        for item in items {
            if let type = item["type"] as? String, let body = item["body"] as? [String: Any] { await send(type, body) }
        }
    }

    func pull(_ handle: @escaping @Sendable (Incoming) async -> Void) async {
        guard let engine else { return }
        _ = await engine.flush()
        do {
            _ = try await engine.pull(handle)
            AppGroup.defaults.set(Int64(Date().timeIntervalSince1970 * 1000), forKey: "last_sync_ok")
        } catch let e as RelayError where (e.status == 403 && e.code == "not_member") || (e.status == 401 && e.code == "unknown_device") {
            // The relay no longer has this phone in the family (erased, replaced, or a stale key
            // from an old install): forget the pairing so the app shows the pairing screen again.
            Keychain.delete(Keychain.Account.family)
            AppGroup.defaults.removeObject(forKey: "paired")
        } catch {
            // Offline or a passing error: keep the pairing and try again on the next round.
        }
    }

    /// "Minden adat törlése" / unpair: erase on the server, then locally.
    func eraseEverywhere() async {
        try? await api?.eraseDevice()
        Keychain.delete(Keychain.Account.family)
        Keychain.delete(Keychain.Account.identity)
        try? FileManager.default.removeItem(at: AppGroup.container.appendingPathComponent("sync_state.json"))
    }

    private struct StoredIdentity: Codable { let seed: Data; let agreement: Data }

    private static func loadOrCreateIdentity() -> DeviceIdentity {
        if let s = Keychain.get(StoredIdentity.self, Keychain.Account.identity),
           let signing = try? WireCrypto.SigningKey(seed: s.seed),
           let agreement = try? WireCrypto.AgreementKey(privateKey: s.agreement) {
            return DeviceIdentity(signing: signing, agreement: agreement)
        }
        let id = DeviceIdentity.generate()
        Keychain.put(StoredIdentity(seed: id.signing.seed, agreement: id.agreement.privateKey), Keychain.Account.identity)
        return id
    }
}
