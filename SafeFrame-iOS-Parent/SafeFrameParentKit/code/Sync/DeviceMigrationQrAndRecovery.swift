import Foundation

/// 4.0 foundation: guided new-phone migration / recovery — pure, deterministic validation logic
/// only (docs/PLATFORM_4_MIGRATION.md, vectors in docs/test-vectors/migration4.json, mirrored in
/// Android core `crypto-and-sync/DeviceMigrationQrAndRecovery.kt`).
///
/// What this file deliberately is NOT: no key transfer, no relay calls, no UI, no new crypto
/// protocol. The migration QR carries public identifiers only — never a private key, family key,
/// PIN secret or recovery code — and the recovery code here is format + normalization + attempt
/// limiting only; how a code authorizes a key transfer reuses the existing pairing/backup crypto
/// (docs/PAIRING_PROTOCOL.md) in a later change.

/// Why a migration step stopped. `code` is the stable numeric diagnostic: logs carry the code,
/// never the QR, ids or free text. The raw values match the Kotlin `MigrationError` names so the
/// shared vectors compare directly.
public enum MigrationError: String, Error, CaseIterable, Sendable {
    /// Not a `safeframe://migrate` URI, or a query pair without `=`.
    case malformedQr = "MALFORMED_QR"
    /// `v` is missing, not a number, or not `MigrationQr.version`.
    case unsupportedVersion = "UNSUPPORTED_VERSION"
    /// A required query parameter (`v`, `fid`, `cid`, `exp`, `tid`) is absent.
    case missingField = "MISSING_FIELD"
    /// A parameter is present but has the wrong shape (family id, child id, expiry, ticket id).
    case badFieldFormat = "BAD_FIELD_FORMAT"
    /// A secret-shaped parameter (`k`, `p`, `key`, `pin`, `secret`, `token`, …) is in the QR: never allowed.
    case secretFieldPresent = "SECRET_FIELD_PRESENT"
    /// The ticket's `exp` is not in the future.
    case expired = "EXPIRED"
    /// The ticket does not belong to the expected family/child scope.
    case scopeMismatch = "SCOPE_MISMATCH"
    /// The typed recovery code did not normalize to `MigrationRecoveryCode.codeLength` alphabet characters.
    case badCodeFormat = "BAD_CODE_FORMAT"
    /// The recovery-code entry window (`MigrationAttemptGuard.codeTtlMs`) has passed.
    case codeExpired = "CODE_EXPIRED"
    /// A wrong attempt was just recorded; further attempts wait out `MigrationAttemptGuard.failureDelayMs`.
    case locked = "LOCKED"
    /// `MigrationAttemptGuard.maxAttempts` wrong attempts: the code is burned for its window.
    case tooManyAttempts = "TOO_MANY_ATTEMPTS"
    /// The ticket's `exp` is unreasonably far in the future (over `MigrationQr.maxTicketTtlMs` away).
    case expiryTooFar = "EXPIRY_TOO_FAR"

    /// The stable numeric diagnostic code (identical values on both platforms).
    public var code: Int {
        switch self {
        case .malformedQr: return 1001
        case .unsupportedVersion: return 1002
        case .missingField: return 1003
        case .badFieldFormat: return 1004
        case .secretFieldPresent: return 1005
        case .expired: return 1006
        case .scopeMismatch: return 1007
        case .badCodeFormat: return 1008
        case .codeExpired: return 1009
        case .locked: return 1010
        case .tooManyAttempts: return 1011
        case .expiryTooFar: return 1012
        }
    }
}

/// The validated contents of a migration QR: `safeframe://migrate?v=1&fid=…&cid=…&exp=…&tid=…`.
/// Public scoping identifiers and an expiry only — `familyId` and `childId` name WHO the migration
/// is for, `ticketId` is a random public nonce that lets the flow tell two tickets apart. No key
/// material of any kind travels in the QR (see `MigrationError.secretFieldPresent`).
public struct MigrationTicket: Equatable, Sendable {
    public let version: Int
    public let familyId: String
    public let childId: String
    public let expiresAtMs: Int64
    public let ticketId: String

    public init(version: Int, familyId: String, childId: String, expiresAtMs: Int64, ticketId: String) {
        self.version = version
        self.familyId = familyId
        self.childId = childId
        self.expiresAtMs = expiresAtMs
        self.ticketId = ticketId
    }

    public func isExpired(nowMs: Int64) -> Bool { expiresAtMs <= nowMs }

    public func toUri() -> String {
        "safeframe://migrate?v=\(version)&fid=\(Self.enc(familyId))&cid=\(Self.enc(childId))&exp=\(expiresAtMs)&tid=\(Self.enc(ticketId))"
    }

    /// Same safe set as Java's URLEncoder for the alphabets these fields use.
    private static func enc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed.subtracting(CharacterSet(charactersIn: "&=+"))) ?? s
    }
}

/// Explicit family/child scoping: a ticket is only ever used inside the scope it was issued for.
public struct MigrationScope: Equatable, Sendable {
    public let familyId: String
    public let childId: String

    public init?(familyId: String, childId: String) {
        guard MigrationQr.isFamilyId(familyId), MigrationQr.isChildId(childId) else { return nil }
        self.familyId = familyId
        self.childId = childId
    }

    public func matches(_ ticket: MigrationTicket) -> Bool {
        ticket.familyId == familyId && ticket.childId == childId
    }
}

public enum MigrationQr {
    public static let version = 1
    /// A ticket's `exp` may be at most this far ahead of the scanning phone's clock.
    public static let maxTicketTtlMs: Int64 = 24 * 3_600_000
    public static let ticketIdBytes = 16

    /// The exact ASCII set the Kotlin regexes `[A-Za-z0-9_-]` accept — `Character.isLetter` would
    /// also accept non-ASCII letters, which must stay invalid on both platforms.
    private static let idScalars = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-")

    /// Family ids look like `f_anna` (2.18.0 several-children storage).
    public static func isFamilyId(_ s: String) -> Bool {
        s.count >= 3 && s.count <= 34 && s.hasPrefix("f_") && s.dropFirst(2).unicodeScalars.allSatisfy { idScalars.contains($0) }
    }

    /// A child is scoped by its device id: 22 base64url characters, the shape `WireCrypto.deviceId` produces.
    public static func isChildId(_ s: String) -> Bool {
        s.count == 22 && s.unicodeScalars.allSatisfy { idScalars.contains($0) }
    }

    private static func isTicketId(_ s: String) -> Bool {
        s.count == 22 && s.unicodeScalars.allSatisfy { idScalars.contains($0) }
    }

    /// Parameter names that must never appear in a migration QR. The pairing QR legitimately
    /// carries `k`/`p` (docs/PAIRING_PROTOCOL.md §3a); the migrate QR must not carry anything like
    /// them, so their presence is refused outright instead of silently ignored.
    private static let secretNames: Set<String> = [
        "k", "key", "sk", "pk", "ck", "p", "pin", "pinkey", "secret", "token", "pw", "password",
        "familykey", "ikm", "seed"
    ]

    /// A fresh random public ticket id (16 bytes, base64url, no padding).
    public static func newTicketId() -> String {
        Base64URL.encode(WireCrypto.randomBytes(ticketIdBytes))
    }

    /// Validates a scanned URI. Unknown extra query parameters are tolerated (additive senders),
    /// except the secret-shaped ones. `expectedScope`, when given, binds the ticket to one
    /// family/child: a ticket for any other scope is `.scopeMismatch`.
    public static func parse(_ uri: String, nowMs: Int64, expectedScope: MigrationScope? = nil) -> Result<MigrationTicket, MigrationError> {
        guard let params = queryParams(uri) else { return .failure(.malformedQr) }

        // Secrets first: a QR that carries key material is refused for that reason alone.
        if params.keys.contains(where: { secretNames.contains($0.lowercased()) }) {
            return .failure(.secretFieldPresent)
        }

        guard let v = params["v"] else { return .failure(.missingField) }
        guard let version = Int(v) else { return .failure(.unsupportedVersion) }
        guard version == Self.version else { return .failure(.unsupportedVersion) }

        guard let fid = params["fid"] else { return .failure(.missingField) }
        guard let cid = params["cid"] else { return .failure(.missingField) }
        guard let expText = params["exp"] else { return .failure(.missingField) }
        guard let tid = params["tid"] else { return .failure(.missingField) }

        guard isFamilyId(fid), isChildId(cid), isTicketId(tid),
              let exp = Int64(expText), expText.allSatisfy({ $0.isNumber }), expText.count <= 19 else {
            return .failure(.badFieldFormat)
        }
        guard let ticketIdData = Base64URL.decode(tid), ticketIdData.count == ticketIdBytes else {
            return .failure(.badFieldFormat)
        }
        if exp <= nowMs { return .failure(.expired) }
        if exp > nowMs + maxTicketTtlMs { return .failure(.expiryTooFar) }

        let ticket = MigrationTicket(version: version, familyId: fid, childId: cid, expiresAtMs: exp, ticketId: tid)
        if let scope = expectedScope, !scope.matches(ticket) { return .failure(.scopeMismatch) }
        return .success(ticket)
    }

    /// The query parameters of a `safeframe://migrate` URI; nil when it is not one or is
    /// structurally broken (a pair without `=`, bad percent-encoding). Parsed by hand from the
    /// percent-encoded query so the behaviour matches the Kotlin `URI` + `URLDecoder` parser
    /// exactly (`+` decodes to a space, like Java).
    private static func queryParams(_ uri: String) -> [String: String]? {
        let trimmed = uri.trimmingCharacters(in: .whitespaces)
        // Java's URI (the Kotlin side) rejects a malformed % anywhere in the URI; Foundation's
        // URLComponents silently repairs it (%zz → %25zz) before we can see the original text,
        // so enforce the strict rule on the input first: every % must be followed by exactly
        // two hex digits.
        let bytes = Array(trimmed.utf8)
        var i = 0
        while i < bytes.count {
            if bytes[i] == 0x25 { // '%'
                guard i + 2 < bytes.count, isHex(bytes[i + 1]), isHex(bytes[i + 2]) else { return nil }
                i += 3
            } else {
                i += 1
            }
        }
        guard let components = URLComponents(string: trimmed) else { return nil }
        guard components.scheme == "safeframe", components.host == "migrate" else { return nil }
        guard let rawQuery = components.percentEncodedQuery else { return [:] }
        var out: [String: String] = [:]
        for pair in rawQuery.split(separator: "&", omittingEmptySubsequences: true) {
            let parts = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            guard parts.count == 2 else { return nil }
            let rawValue = parts[1].replacingOccurrences(of: "+", with: " ")
            guard let value = rawValue.removingPercentEncoding else { return nil }
            out[String(parts[0])] = value
        }
        return out
    }

    private static func isHex(_ byte: UInt8) -> Bool {
        (0x30...0x39).contains(byte) || (0x41...0x46).contains(byte) || (0x61...0x66).contains(byte)
    }
}

/// The migration recovery code: 16 Crockford base32 characters (80 bits), shown as
/// `XXXX-XXXX-XXXX-XXXX`. Deliberately a different length from the 12-character Google-restore
/// code (`FamilyBackup`) so the two are never typed into each other's flow; the alphabet and the
/// typing tolerance are the same family convention (lower case, spaces, dashes, O for 0, I/L for 1).
///
/// Format and normalization only: what the code authorizes is defined with the relay flow later,
/// reusing the existing crypto — no new derivation here.
public enum MigrationRecoveryCode {
    public static let codeLength = 16
    private static let alphabet = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ")

    /// A fresh random code. 256 is a multiple of 32, so the byte-to-character map is uniform.
    public static func newCode() -> String {
        fromBytes(WireCrypto.randomBytes(codeLength))
    }

    /// Deterministic mapping for vectors and tests; exactly `codeLength` bytes.
    public static func fromBytes(_ bytes: Data) -> String {
        precondition(bytes.count == codeLength, "need exactly \(codeLength) bytes")
        return String(bytes.map { alphabet[Int($0) % 32] })
    }

    public static func display(_ code: String) -> String {
        var parts: [String] = []
        var rest = Substring(code)
        while !rest.isEmpty { parts.append(String(rest.prefix(4))); rest = rest.dropFirst(4) }
        return parts.joined(separator: "-")
    }

    /// Accepts what a person types: lower case, spaces, dashes, O for 0, I/L for 1. Nil when invalid.
    public static func normalize(_ input: String) -> String? {
        let s = String(input.uppercased().filter { $0 != "-" && !$0.isWhitespace }.map { c -> Character in
            switch c { case "O": "0"; case "I", "L": "1"; default: c }
        })
        guard s.count == codeLength, s.allSatisfy({ alphabet.contains($0) }) else { return nil }
        return s
    }

    /// The single clear error for a typed code, for screens that prefer an error over a nil.
    public static func validate(_ input: String) -> MigrationError? {
        normalize(input) == nil ? .badCodeFormat : nil
    }
}

/// Expiry and attempt limits for typing the recovery code on the new phone — pure state in, state
/// out, no clocks or threads inside. Policy (docs/PLATFORM_4_MIGRATION.md):
///
/// - the code is enterable for `codeTtlMs` from issue, then `.codeExpired`;
/// - each wrong attempt starts a `failureDelayMs` lockout (`.locked`) so online guessing is slowed
///   even before the code is burned;
/// - `maxAttempts` wrong attempts burn the code for the rest of its window (`.tooManyAttempts`);
///   a new code starts a fresh `State`.
public enum MigrationAttemptGuard {
    public static let codeTtlMs: Int64 = 30 * 60_000
    public static let maxAttempts = 5
    public static let failureDelayMs: Int64 = 30_000

    public struct State: Equatable, Sendable {
        public let startedAtMs: Int64
        public let failures: Int
        public let lockedUntilMs: Int64

        public init(startedAtMs: Int64, failures: Int = 0, lockedUntilMs: Int64 = 0) {
            self.startedAtMs = startedAtMs
            self.failures = failures
            self.lockedUntilMs = lockedUntilMs
        }

        public static func fresh(nowMs: Int64) -> State { State(startedAtMs: nowMs) }
    }

    /// Nil when an attempt may proceed now, else the single clear reason it may not.
    public static func check(_ state: State, nowMs: Int64) -> MigrationError? {
        if nowMs - state.startedAtMs >= codeTtlMs { return .codeExpired }
        if nowMs < state.lockedUntilMs { return .locked }
        if state.failures >= maxAttempts { return .tooManyAttempts }
        return nil
    }

    /// Records one wrong attempt: the failure count grows and a fresh lockout starts.
    public static func recordFailure(_ state: State, nowMs: Int64) -> State {
        State(startedAtMs: state.startedAtMs, failures: state.failures + 1, lockedUntilMs: nowMs + failureDelayMs)
    }
}
