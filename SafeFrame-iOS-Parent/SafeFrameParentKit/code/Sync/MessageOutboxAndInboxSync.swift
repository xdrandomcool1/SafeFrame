import Foundation

/// Plaintext inside an envelope: `{"type":…,"body":…,"sentAt":…}` (docs/ARCHITECTURE.md).
public struct WireMessage: Sendable {
    public static let timeRequest = "time_request", timeAnswer = "time_answer", signal = "signal"
    /// Protection pause request ("Szünetet kérek" — turns AI screen protection off, distinct from time requests).
    public static let pauseRequest = "pause_request", pauseAnswer = "pause_answer"
    public static let limitsUpdate = "limits_update", agreementUpdate = "agreement_update"
    public static let quickAction = "quick_action", heartbeat = "heartbeat", location = "location"
    public static let pinUpdate = "pin_update", protectionUpdate = "protection_update"
    public static let appList = "app_list", appListRequest = "app_list_request"
    /// 1.3.0 (Android 2.17.0): parent → child settings, and which remote features this app understands.
    public static let childSettings = "child_settings", parentHello = "parent_hello"
    /// 1.7.2 (Android 3.7.6), child → parent: "Megérkeztem" / "Elindultam".
    public static let checkin = "checkin"
    /// 4.0, child → family: a new shared SOS incident (SosIncidentModels.swift).
    public static let sosIncident = "sos_incident"
    /// 4.0, parent → family: SEEN / CAN_GO / CANNOT_GO / GOING on an incident.
    public static let sosResponse = "sos_response"
    /// 4.0, parent → family: claim / explicit handoff of the primary responder role.
    public static let sosPrimary = "sos_primary"
    /// 4.0, child → family: accept a pending primary claim (the only way to resolve competing claims).
    public static let sosPrimaryAccept = "sos_primary_accept"
    /// 4.0, parent → child: one position for an active incident, opt-in, expiring.
    public static let sosLocation = "sos_location"
    /// 4.0, both directions: incident-scoped chat (quick replies; free text capability-gated).
    public static let sosChat = "sos_chat"
    /// 4.0, child → family: the incident is over; stops location/chat acceptance.
    public static let sosResolve = "sos_resolve"
    /// 4.1.0 dispatcher demo, both directions: dispatcher ↔ family chat on an incident.
    public static let dispatcherChat = "dispatcher_chat"
    /// 4.1.0 dispatcher demo, dispatcher → family: status update on an incident.
    public static let dispatcherStatus = "dispatcher_status"
    /// 4.1.0 dispatcher demo, dispatcher → family: a witness report arrived nearby.
    public static let witnessReportAlert = "witness_report_alert"
    /// §11b, child → family + dispatcher: the child's quiet "show me on the dispatcher's map"
    /// request (`active: true`) or its end (`active: false`). Not an SOS.
    public static let dispatcherRequest = "dispatcher_request"

    public let type: String
    /// JSON object bytes.
    public let body: Data
    public let sentAt: Int64

    public init(type: String, body: Data, sentAt: Int64) { self.type = type; self.body = body; self.sentAt = sentAt }

    public init(type: String, object: [String: Any], sentAt: Int64) throws {
        self.init(type: type, body: try JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]), sentAt: sentAt)
    }

    public func encode() throws -> Data {
        let bodyObject = try JSONSerialization.jsonObject(with: body)
        return try JSONSerialization.data(withJSONObject: ["type": type, "body": bodyObject, "sentAt": sentAt], options: [.sortedKeys])
    }

    public static func decode(_ data: Data) throws -> WireMessage {
        guard let o = try JSONSerialization.jsonObject(with: data) as? [String: Any], let type = o["type"] as? String else {
            throw WireCrypto.CryptoError.badEncoding
        }
        let body = try JSONSerialization.data(withJSONObject: o["body"] as? [String: Any] ?? [String: Any]())
        return WireMessage(type: type, body: body, sentAt: JSONBody(o).int64("sentAt") ?? 0)
    }

    public var json: JSONBody { JSONBody(data: body) }
}

/// A message decrypted from a known family member. `senderRole` is the member's role from the
/// relay's family member rows ("PARENT" / "CHILD"); nil when the row did not carry one (older
/// relay). Handlers use it to enforce sender-role rules: new SOS 2.0 types fail closed on a nil
/// role, legacy types keep working for compatibility.
public struct Incoming: Sendable {
    public let id: String
    public let sender: String
    public let message: WireMessage
    public let senderRole: String?
    public init(id: String, sender: String, message: WireMessage, senderRole: String? = nil) {
        self.id = id; self.sender = sender; self.message = message; self.senderRole = senderRole
    }
}

public struct FamilySecrets: Sendable, Codable, Equatable {
    public let familyId: String
    public let familyKey: Data
    public init(familyId: String, familyKey: Data) { self.familyId = familyId; self.familyKey = familyKey }
}

/// One queued envelope; already encrypted, so retries resend identical bytes and id.
public struct OutboxItem: Codable, Sendable, Equatable {
    public var envelope: WireCrypto.Envelope
    public var attempts = 0
    public var nextAttemptAt: Int64 = 0
}

/// Persisted sync state.
public struct SyncState: Codable, Sendable, Equatable {
    public var outbox: [OutboxItem] = []
    public var cursor: Int64 = 0
    public var seenIds: [String] = []
    public init() {}
}

public protocol SyncStore: Sendable {
    func load() -> SyncState
    func save(_ state: SyncState)
}

/// JSON file, written atomically.
public struct FileSyncStore: SyncStore {
    let url: URL
    public init(url: URL) { self.url = url }
    public func load() -> SyncState { (try? JSONDecoder().decode(SyncState.self, from: Data(contentsOf: url))) ?? SyncState() }
    public func save(_ state: SyncState) {
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? JSONEncoder().encode(state).write(to: url, options: .atomic)
    }
}

/// In memory (tests, demo).
public final class MemorySyncStore: SyncStore, @unchecked Sendable {
    private let lock = NSLock()
    private var state = SyncState()
    public init() {}
    public func load() -> SyncState { lock.lock(); defer { lock.unlock() }; return state }
    public func save(_ s: SyncState) { lock.lock(); state = s; lock.unlock() }
}

/// Offline-first sync for one family: `send` encrypts and queues, `flush` delivers with
/// exponential backoff, `pull` fetches, decrypts, dedups by message id and acks.
public actor SyncEngine {
    public static let maxBackoffMs: Int64 = 5 * 60_000
    static let page = 100
    static let maxSeen = 2000

    let api: RelayClient
    let secrets: @Sendable () -> FamilySecrets?
    let store: SyncStore
    let clock: @Sendable () -> Int64
    /// Children in this family at the last pull, -1 before the first. A family paired before iOS
    /// parent 1.5.0 / Android 2.18.0 can hold two children: the app warns about it.
    public private(set) var childMembers = -1
    /// The last cursor the relay confirmed; -1 = none since launch (the first pull acks once).
    private var ackedCursor: Int64 = -1

    public init(api: RelayClient, secrets: @escaping @Sendable () -> FamilySecrets?, store: SyncStore,
                clock: @escaping @Sendable () -> Int64 = { Date().millis }) {
        self.api = api; self.secrets = secrets; self.store = store; self.clock = clock
    }

    /// Encrypts and queues; returns the message id, or nil when not paired.
    @discardableResult
    public func send(type: String, body: [String: Any]) throws -> String? {
        guard let s = secrets() else { return nil }
        let now = clock()
        let header = WireCrypto.Header(familyId: s.familyId, sender: api.identity.deviceId, id: UUID().uuidString.lowercased(), ts: now)
        let plaintext = try WireMessage(type: type, object: body, sentAt: now).encode()
        let envelope = try WireCrypto.seal(key: s.familyKey, header: header, plaintext: plaintext)
        var state = store.load()
        state.outbox.append(OutboxItem(envelope: envelope))
        store.save(state)
        return header.id
    }

    public var queued: Int { store.load().outbox.count }

    /// Returns how many envelopes are still queued.
    @discardableResult
    public func flush() async -> Int {
        let now = clock()
        let snapshot = store.load().outbox
        var remaining: [OutboxItem] = []
        for var item in snapshot {
            if item.nextAttemptAt > now { remaining.append(item); continue }
            do {
                try await api.post(item.envelope) // 201, or 200 {duplicate} after a lost reply
            } catch let e as RelayError where e.status == 401 || e.status == 429 {
                // Auth/rate-limit: keep and retry with backoff (mirrors Android isAccessLoss).
                item.attempts += 1
                item.nextAttemptAt = now + Self.backoffMs(item.attempts)
                remaining.append(item)
            } catch let e as RelayError where (400..<500).contains(e.status) {
                // 4.0.7 audit fix: other 4xx are NOT dropped on iOS — a transient relay error
                // (or a relay-side rejection another session is handling with a dead-letter
                // mechanism on Android) must not silently lose queued messages. Keep and retry
                // with backoff; the item stays visible in `queued`.
                item.attempts += 1
                item.nextAttemptAt = now + Self.backoffMs(item.attempts)
                remaining.append(item)
            } catch {
                item.attempts += 1
                item.nextAttemptAt = now + Self.backoffMs(item.attempts)
                remaining.append(item)
            }
        }
        // The actor is re-entrant across `await`: keep anything `send` queued meanwhile.
        let processed = Set(snapshot.map(\.envelope.id))
        var state = store.load()
        state.outbox = remaining + state.outbox.filter { !processed.contains($0.envelope.id) }
        store.save(state)
        return state.outbox.count
    }

    /// 1 s, 2 s, 4 s … capped at 5 min, plus up to 25 % jitter.
    public static func backoffMs(_ attempts: Int) -> Int64 {
        let base = min(maxBackoffMs, Int64(1000) << Int64(min(max(attempts - 1, 0), 20)))
        return base + Int64.random(in: 0...(base / 4))
    }

    /// Pulls everything since the stored cursor; `handle` runs once per new message, in order.
    @discardableResult
    public func pull(_ handle: @Sendable (Incoming) async -> Void) async throws -> Int {
        guard let s = secrets() else { return 0 }
        let memberRows = (try await api.family(s.familyId)).array("members") as? [[String: Any]] ?? []
        let members = Set(memberRows.compactMap { $0["deviceId"] as? String })
        // 4.0: deviceId → role, so handlers can enforce sender-role rules (SOS 2.0 fails closed
        // on a nil role; legacy types keep working for compatibility with older relays).
        var roles: [String: String] = [:]
        for row in memberRows {
            if let id = row["deviceId"] as? String, let role = row["role"] as? String, !role.isEmpty {
                roles[id] = role
            }
        }
        childMembers = roles.values.filter { $0 == "CHILD" }.count
        var state = store.load()
        var seen = state.seenIds
        var seenSet = Set(seen)
        var cursor = state.cursor
        var delivered = 0
        while true {
            let rows = (try await api.fetch(familyId: s.familyId, since: cursor, limit: Self.page)).array("messages") as? [[String: Any]] ?? []
            var advanced = false
            for row in rows {
                if let c = JSONBody(row).int64("cursor") { cursor = max(cursor, c); advanced = true }
                guard let raw = row["envelope"],
                      let data = try? JSONSerialization.data(withJSONObject: raw),
                      let env = try? JSONDecoder().decode(WireCrypto.Envelope.self, from: data),
                      !seenSet.contains(env.id), members.contains(env.sender), env.familyId == s.familyId,
                      env.sender != api.identity.deviceId,
                      let plain = try? WireCrypto.open(key: s.familyKey, envelope: env),
                      let message = try? WireMessage.decode(plain)
                else { continue }
                seen.append(env.id)
                seenSet.insert(env.id)
                await handle(Incoming(id: env.id, sender: env.sender, message: message, senderRole: roles[env.sender]))
                delivered += 1
            }
            if rows.count < Self.page { break }
            // Mirrors Android MessageOutboxAndInboxSync (~293): a full page whose rows carried no
            // usable cursor would refetch the same page forever — stop instead of looping.
            if !advanced { break }
        }
        state = store.load()
        state.seenIds = Array(seen.suffix(Self.maxSeen))
        state.cursor = cursor
        store.save(state)
        // 4.0.6 (iOS): ack only a cursor the relay has not heard yet; acking the same cursor after
        // every empty poll was a third of all sync calls on the relay (2026-12-19/21).
        if cursor > 0, cursor > ackedCursor {
            try await api.ack(familyId: s.familyId, cursor: cursor)
            ackedCursor = cursor
        }
        return delivered
    }
}
