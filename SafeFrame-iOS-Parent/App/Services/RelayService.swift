import Foundation
import SafeFrameParentKit

/// Owns this iPhone's device identity, the relay client, the family secrets and the outbox.
/// Everything that reaches the network goes through here, already end-to-end encrypted.
final class RelayService: @unchecked Sendable {
    static let shared = RelayService()

    let identity: DeviceIdentity
    private let lock = NSLock()
    private var _api: RelayClient?
    private var _engine: SyncEngine?
    private var configuredURL: URL?

    private init() {
        identity = RelayService.loadOrCreateIdentity()
        rebuild()
    }

    // MARK: Relay address

    /// From the build (Info.plist `SFApiBaseURL`, set from SAFEFRAME_API_BASE_URL in Codemagic),
    /// or typed in on the welcome screen when the build has none.
    static var buildURL: URL? {
        (Bundle.main.object(forInfoDictionaryKey: "SFApiBaseURL") as? String)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .flatMap(URL.init(string:))
            .flatMap { $0.host != nil ? $0 : nil }
    }

    static var customURL: URL? {
        get { UserDefaults.standard.string(forKey: "relay_url").flatMap(URL.init(string:)) }
        set { UserDefaults.standard.set(newValue?.absoluteString, forKey: "relay_url") }
    }

    var baseURL: URL? { lock.withLock { configuredURL } }
    var isConfigured: Bool { baseURL != nil }

    func setCustomURL(_ text: String) -> Bool {
        var t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if !t.isEmpty, !t.hasPrefix("http") { t = "https://" + t }
        guard let url = URL(string: t), url.host != nil, url.scheme == "https" || url.scheme == "http" else { return false }
        RelayService.customURL = url
        rebuild()
        return true
    }

    private func rebuild() {
        lock.withLock {
            configuredURL = RelayService.customURL ?? RelayService.buildURL
            guard let url = configuredURL else { _api = nil; _engine = nil; return }
            let api = RelayClient(baseURL: url, identity: identity)
            _api = api
            _engine = SyncEngine(api: api, secrets: { RelayService.family }, store: FileSyncStore(url: RelayService.syncURL))
        }
    }

    var api: RelayClient? { lock.withLock { _api } }
    var engine: SyncEngine? { lock.withLock { _engine } }

    // MARK: Family

    static var family: FamilySecrets? { Keychain.get(FamilySecrets.self, .family) }
    var isPaired: Bool { RelayService.family != nil }

    func savePairing(_ secrets: FamilySecrets) { Keychain.put(secrets, .family) }

    func register() async throws {
        guard let api else { throw RelayError(status: 0, code: "no_relay") }
        try await api.register()
    }

    /// Queue an encrypted message and try to deliver it now; it stays in the outbox otherwise.
    func send(_ out: Outgoing) async {
        guard let engine else { return }
        _ = try? await engine.send(type: out.type, body: out.body)
        _ = await engine.flush()
    }

    enum PullResult { case ok, offline, unpaired }

    func pull(_ handle: @escaping @Sendable (Incoming) async -> Void) async -> PullResult {
        guard let engine else { return .offline }
        _ = await engine.flush()
        do {
            _ = try await engine.pull(handle)
            return .ok
        } catch let e as RelayError where e.meansUnpaired {
            return .unpaired
        } catch {
            return .offline
        }
    }

    var queued: Int { get async { await engine?.queued ?? 0 } }

    /// Unpair: erase this device on the relay (it leaves the family there), then locally.
    func eraseEverywhere() async {
        try? await api?.eraseDevice()
        forgetLocally()
    }

    func forgetLocally() {
        Keychain.delete(.family)
        try? FileManager.default.removeItem(at: RelayService.syncURL)
    }

    // MARK: Files

    static var supportDir: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true,
                                                 attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        return dir
    }

    static var syncURL: URL { supportDir.appendingPathComponent("sync_state.json") }

    private struct StoredIdentity: Codable { let seed: Data; let agreement: Data }

    private static func loadOrCreateIdentity() -> DeviceIdentity {
        if let s = Keychain.get(StoredIdentity.self, .identity),
           let signing = try? WireCrypto.SigningKey(seed: s.seed),
           let agreement = try? WireCrypto.AgreementKey(privateKey: s.agreement) {
            return DeviceIdentity(signing: signing, agreement: agreement)
        }
        let id = DeviceIdentity.generate()
        Keychain.put(StoredIdentity(seed: id.signing.seed, agreement: id.agreement.privateKey), .identity)
        return id
    }
}
