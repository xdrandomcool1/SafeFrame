import Foundation
import os
import SafeFrameParentKit

/// Owns this iPhone's device identity, the relay client, the family secrets and the outbox.
/// Everything that reaches the network goes through here, already end-to-end encrypted.
///
/// 1.5.0, several children: one family per child (docs/PAIRING_PROTOCOL.md §3). The first child's
/// family keeps the 1.4.0 storage (Keychain `sf.family`, `sync_state.json`), every other one has its
/// own (`sf.families.extra`, `sync_state@<familyId>.json`), so an existing pairing needs no migration.
final class RelayService: @unchecked Sendable {
    static let shared = RelayService()

    let identity: DeviceIdentity
    private let lock = NSLock()
    private var _api: RelayClient?
    private var engines: [String: SyncEngine] = [:]
    private var configuredURL: URL?

    private init() {
        identity = RelayService.loadOrCreateIdentity()
        rebuild()
    }

    // MARK: Relay address

    /// The SafeFrame relay, built into the app (the same address the Android app uses), so a build
    /// never asks for it, even when CI leaves SAFEFRAME_API_BASE_URL empty.
    static let builtInURL = URL(string: "https://safeframe-api.csg.technology")!

    /// From the build (Info.plist `SFApiBaseURL`, from SAFEFRAME_API_BASE_URL), else the built-in one.
    static var buildURL: URL? {
        (Bundle.main.object(forInfoDictionaryKey: "SFApiBaseURL") as? String)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .flatMap(URL.init(string:))
            .flatMap { $0.host != nil ? $0 : nil }
            ?? builtInURL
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
            engines = [:]
            guard let url = configuredURL else { _api = nil; return }
            _api = RelayClient(baseURL: url, identity: identity)
        }
    }

    var api: RelayClient? { lock.withLock { _api } }

    /// The sync engine of one child's family. Its outbox file follows the family's storage slot, so
    /// engines are dropped whenever the slots change (a child removed).
    func engine(_ familyId: String) -> SyncEngine? {
        lock.withLock {
            if let e = engines[familyId] { return e }
            guard let api = _api, RelayService.secrets(for: familyId) != nil else { return nil }
            let url = RelayService.syncURL(slot: RelayService.household.slot(of: familyId))
            let e = SyncEngine(api: api, secrets: { RelayService.secrets(for: familyId) }, store: FileSyncStore(url: url))
            engines[familyId] = e
            return e
        }
    }

    private func dropEngines() { lock.withLock { engines = [:] } }

    // MARK: Families (one per child)

    /// The first child's family (1.4.0's only one).
    static var family: FamilySecrets? { storedFamilies().first }
    static var extraFamilies: [FamilySecrets] { storedFamilies().extra }

    private struct StoredFamilies { var first: FamilySecrets?; var extra: [FamilySecrets] }

    /// The families as last read from the Keychain. 4.2.2: every Keychain read is a call to another
    /// process, and "Ma" and Beállítások asked for the families each time they were drawn. Only this
    /// class writes them, always through `putFamilies`, which drops the copy.
    private static let familyCache = OSAllocatedUnfairLock<StoredFamilies?>(uncheckedState: nil)

    private static func storedFamilies() -> StoredFamilies {
        familyCache.withLockUnchecked { cached in
            if let cached { return cached }
            let first = Keychain.read(.family), extra = Keychain.read(.familiesExtra)
            let families = StoredFamilies(first: first.data.flatMap { try? JSONDecoder().decode(FamilySecrets.self, from: $0) },
                                          extra: extra.data.flatMap { try? JSONDecoder().decode([FamilySecrets].self, from: $0) } ?? [])
            if first.definitive && extra.definitive { cached = families }
            return families
        }
    }

    private static func putFamilies(_ write: () -> Void) {
        write()
        familyCache.withLockUnchecked { $0 = nil }
    }
    /// Every child's family, in the order they were added.
    static var families: [FamilySecrets] { (family.map { [$0] } ?? []) + extraFamilies }
    static func secrets(for familyId: String) -> FamilySecrets? { families.first { $0.familyId == familyId } }

    static var selectedFamilyId: String? {
        get { UserDefaults.standard.string(forKey: "selected_family") }
        set { UserDefaults.standard.set(newValue, forKey: "selected_family") }
    }

    static var household: Household { Household(familyIds: families.map(\.familyId), selected: selectedFamilyId) }

    var isPaired: Bool { RelayService.family != nil }

    /// Adds a child's family (the first one takes the 1.4.0 place) and selects it.
    func addFamily(_ secrets: FamilySecrets) {
        if let first = RelayService.family, first.familyId != secrets.familyId {
            var extra = RelayService.extraFamilies.filter { $0.familyId != secrets.familyId }
            extra.append(secrets)
            RelayService.putFamilies { Keychain.put(extra, .familiesExtra) }
        } else {
            RelayService.putFamilies { Keychain.put(secrets, .family) }
        }
        RelayService.selectedFamilyId = secrets.familyId
        dropEngines()
    }

    /// Forgets one child's family on this iPhone (the relay side is the caller's). When it was the
    /// first family the next one takes its storage: its key and its outbox file move.
    func forgetFamily(_ familyId: String) {
        let h = RelayService.household
        guard h.familyIds.contains(familyId) else { return }
        try? FileManager.default.removeItem(at: RelayService.syncURL(slot: h.slot(of: familyId)))
        if familyId == h.primary {
            if let next = h.promoted(by: familyId), let secrets = RelayService.secrets(for: next) {
                let from = RelayService.syncURL(slot: h.slot(of: next))
                try? FileManager.default.moveItem(at: from, to: RelayService.syncURL(slot: Household.primarySlot))
                RelayService.putFamilies { Keychain.put(secrets, .family) }
                RelayService.putFamilies { Keychain.put(RelayService.extraFamilies.filter { $0.familyId != next }, .familiesExtra) }
            } else {
                RelayService.putFamilies { Keychain.delete(.family) }
            }
        } else {
            RelayService.putFamilies { Keychain.put(RelayService.extraFamilies.filter { $0.familyId != familyId }, .familiesExtra) }
        }
        if RelayService.selectedFamilyId == familyId { RelayService.selectedFamilyId = nil }
        dropEngines()
    }

    func register() async throws {
        guard let api else { throw RelayError(status: 0, code: "no_relay") }
        try await api.register()
    }

    /// Queue an encrypted message to one child's family and try to deliver it now; it stays in the
    /// outbox otherwise.
    func send(_ out: Outgoing, to familyId: String) async {
        guard let engine = engine(familyId) else { return }
        _ = try? await engine.send(type: out.type, body: out.body)
        _ = await engine.flush()
    }

    enum PullResult { case ok, offline, unpaired }

    func pull(_ familyId: String, _ handle: @escaping @Sendable (Incoming) async -> Void) async -> PullResult {
        guard let engine = engine(familyId) else { return .offline }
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

    /// Children in that family at the last pull (-1 before the first).
    func childMembers(_ familyId: String) async -> Int { await engine(familyId)?.childMembers ?? -1 }

    /// Everything still waiting in the outboxes of all children.
    var queued: Int {
        get async {
            var n = 0
            for f in RelayService.families { n += await engine(f.familyId)?.queued ?? 0 }
            return n
        }
    }

    /// Unpair: erase this device on the relay (it leaves every family there), then locally.
    func eraseEverywhere() async {
        try? await api?.eraseDevice()
        forgetLocally()
    }

    func forgetLocally() {
        RelayService.putFamilies { Keychain.delete(.family) }
        RelayService.putFamilies { Keychain.delete(.familiesExtra) }
        Keychain.delete(.backupKey)
        RelayService.selectedFamilyId = nil
        RelayService.removeFiles(prefix: "sync_state")
        dropEngines()
    }

    // MARK: Files

    static var supportDir: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true,
                                                 attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        return dir
    }

    /// `sync_state.json` for the first child (as in 1.4.0), `sync_state@<familyId>.json` for the others.
    static func syncURL(slot: String) -> URL {
        supportDir.appendingPathComponent(slot.isEmpty ? "sync_state.json" : "sync_state@\(Household.safeName(slot)).json")
    }

    /// Removes `<prefix>.json` and every `<prefix>@….json` in Application Support.
    static func removeFiles(prefix: String) {
        let fm = FileManager.default
        let names = (try? fm.contentsOfDirectory(atPath: supportDir.path)) ?? []
        for n in names where n == "\(prefix).json" || (n.hasPrefix("\(prefix)@") && n.hasSuffix(".json")) {
            try? fm.removeItem(at: supportDir.appendingPathComponent(n))
        }
    }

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
