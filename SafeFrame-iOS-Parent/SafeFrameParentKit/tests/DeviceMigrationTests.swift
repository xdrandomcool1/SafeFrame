import Foundation
import XCTest
@testable import SafeFrameParentKit

/// docs/test-vectors/migration4.json — the Kotlin core tests (DeviceMigrationTest) check the same
/// vectors. Repo root, found from this file: tests → SafeFrameParentKit → SafeFrame-iOS-Parent → repo.
final class DeviceMigrationTests: XCTestCase {

    private func vectors() throws -> JSONBody {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        for _ in 0..<6 {
            let candidate = dir.appendingPathComponent("docs/test-vectors/migration4.json")
            if FileManager.default.fileExists(atPath: candidate.path) {
                let data = try Data(contentsOf: candidate)
                return JSONBody(try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any]))
            }
            dir.deleteLastPathComponent()
        }
        throw XCTSkip("docs/test-vectors/migration4.json not found above \(#filePath)")
    }

    private func bodies(_ v: JSONBody, _ key: String) throws -> [JSONBody] {
        try XCTUnwrap(v.array(key)).map { JSONBody(try XCTUnwrap($0 as? [String: Any])) }
    }

    func testValidQrParsesToExpectedTicket() throws {
        let qr = try XCTUnwrap(try vectors().object("qr"))
        let nowMs = try XCTUnwrap(qr.int64("nowMs"))
        let result = MigrationQr.parse(try XCTUnwrap(qr.string("validUri")), nowMs: nowMs)
        guard case .success(let t) = result else { return XCTFail("valid URI must parse, got \(result)") }
        let e = try XCTUnwrap(qr.object("validExpected"))
        XCTAssertEqual(t.version, e.int("version"))
        XCTAssertEqual(t.familyId, e.string("familyId"))
        XCTAssertEqual(t.childId, e.string("childId"))
        XCTAssertEqual(t.expiresAtMs, e.int64("expiresAtMs"))
        XCTAssertEqual(t.ticketId, e.string("ticketId"))
        XCTAssertFalse(t.isExpired(nowMs: nowMs))
        XCTAssertTrue(t.isExpired(nowMs: t.expiresAtMs))
        // Round-trip: what we build parses back to the same ticket.
        let again = MigrationQr.parse(t.toUri(), nowMs: nowMs)
        guard case .success(let t2) = again else { return XCTFail("round-trip must parse, got \(again)") }
        XCTAssertEqual(t, t2)
    }

    func testQrCasesProduceExpectedErrors() throws {
        let qr = try XCTUnwrap(try vectors().object("qr"))
        for c in try bodies(qr, "cases") {
            let name = c.string("name") ?? "?"
            var scope: MigrationScope?
            if let s = c.object("expectedScope") {
                scope = MigrationScope(familyId: s.string("familyId") ?? "", childId: s.string("childId") ?? "")
                XCTAssertNotNil(scope, "scope ids in '\(name)' must be well-formed")
            }
            let result = MigrationQr.parse(c.string("uri") ?? "", nowMs: c.int64("nowMs") ?? 0, expectedScope: scope)
            if let expected = c.string("expectError") {
                guard case .failure(let error) = result else { return XCTFail("case '\(name)' must be invalid, got \(result)") }
                XCTAssertEqual(error.rawValue, expected, "case '\(name)'")
            } else {
                guard case .success = result else { return XCTFail("case '\(name)' must be valid, got \(result)") }
            }
        }
    }

    func testGeneratedTicketsAreValidAndScoped() throws {
        let now: Int64 = 1_800_000_000_000
        let tid = MigrationQr.newTicketId()
        XCTAssertEqual(tid.count, 22)
        XCTAssertEqual(Base64URL.decode(tid)?.count, MigrationQr.ticketIdBytes)
        let ticket = MigrationTicket(version: 1, familyId: "f_anna", childId: "AAAAAAAAAAAAAAAAAAAAAA",
                                     expiresAtMs: now + 60_000, ticketId: tid)
        let scope = try XCTUnwrap(MigrationScope(familyId: "f_anna", childId: "AAAAAAAAAAAAAAAAAAAAAA"))
        XCTAssertTrue(scope.matches(ticket))
        guard case .success = MigrationQr.parse(ticket.toUri(), nowMs: now, expectedScope: scope) else {
            return XCTFail("own scope must parse")
        }
        // A ticket for another child in the same family is refused.
        let other = try XCTUnwrap(MigrationScope(familyId: "f_anna", childId: "BBBBBBBBBBBBBBBBBBBBBB"))
        guard case .failure(let err) = MigrationQr.parse(ticket.toUri(), nowMs: now, expectedScope: other) else {
            return XCTFail("other child's scope must be refused")
        }
        XCTAssertEqual(err, .scopeMismatch)
        // Malformed scope ids are not a scope at all; non-ASCII ids are invalid on both platforms.
        XCTAssertNil(MigrationScope(familyId: "anna", childId: "AAAAAAAAAAAAAAAAAAAAAA"))
        XCTAssertNil(MigrationScope(familyId: "f_anna", childId: "short"))
        XCTAssertNil(MigrationScope(familyId: "f_anné", childId: "AAAAAAAAAAAAAAAAAAAAAA"))
    }

    func testRecoveryCodeMatchesVectors() throws {
        let rc = try XCTUnwrap(try vectors().object("recoveryCode"))
        XCTAssertEqual(rc.int("codeLength"), MigrationRecoveryCode.codeLength)
        for c in try bodies(rc, "codes") {
            let bytes = try XCTUnwrap(Base64URL.decode(try XCTUnwrap(c.string("bytesB64u"))))
            let fromBytes = MigrationRecoveryCode.fromBytes(bytes)
            XCTAssertEqual(fromBytes, c.string("normalized"))
            XCTAssertEqual(MigrationRecoveryCode.display(fromBytes), c.string("display"))
            let asTyped = try XCTUnwrap(c.string("asTyped"))
            XCTAssertEqual(MigrationRecoveryCode.normalize(asTyped), c.string("normalized"))
            XCTAssertNil(MigrationRecoveryCode.validate(asTyped))
        }
        for bad in try XCTUnwrap(rc.array("invalidInputs")) {
            let input = try XCTUnwrap(bad as? String)
            XCTAssertNil(MigrationRecoveryCode.normalize(input), "input '\(input)' must not normalize")
            XCTAssertEqual(MigrationRecoveryCode.validate(input), .badCodeFormat)
        }
    }

    func testNewRecoveryCodesSurviveNormalization() {
        for _ in 0..<20 {
            let code = MigrationRecoveryCode.newCode()
            XCTAssertEqual(code.count, MigrationRecoveryCode.codeLength)
            XCTAssertEqual(MigrationRecoveryCode.normalize(code), code)
            XCTAssertEqual(MigrationRecoveryCode.normalize(MigrationRecoveryCode.display(code).lowercased()), code)
        }
        // Never confusable with the 12-character Google-restore code (FamilyBackup): too short here.
        XCTAssertNil(MigrationRecoveryCode.normalize("K7QM2XRA9DPV"))
    }

    func testAttemptGuardMatchesVectors() throws {
        let g = try XCTUnwrap(try vectors().object("attemptGuard"))
        XCTAssertEqual(g.int64("codeTtlMs"), MigrationAttemptGuard.codeTtlMs)
        XCTAssertEqual(g.int("maxAttempts"), MigrationAttemptGuard.maxAttempts)
        XCTAssertEqual(g.int64("failureDelayMs"), MigrationAttemptGuard.failureDelayMs)

        for c in try bodies(g, "checkCases") {
            let s = try XCTUnwrap(c.object("state"))
            let state = MigrationAttemptGuard.State(
                startedAtMs: try XCTUnwrap(s.int64("startedAtMs")),
                failures: s.int("failures") ?? 0,
                lockedUntilMs: s.int64("lockedUntilMs") ?? 0)
            let actual = MigrationAttemptGuard.check(state, nowMs: try XCTUnwrap(c.int64("nowMs")))
            XCTAssertEqual(actual?.rawValue, c.string("expectError"), "case '\(c.string("name") ?? "?")'")
        }

        let p = try XCTUnwrap(g.object("progression"))
        var state = MigrationAttemptGuard.State.fresh(nowMs: try XCTUnwrap(p.int64("startNowMs")))
        for (i, step) in try bodies(p, "steps").enumerated() {
            switch step.string("action") {
            case "recordFailure":
                state = MigrationAttemptGuard.recordFailure(state, nowMs: try XCTUnwrap(step.int64("nowMs")))
                let e = try XCTUnwrap(step.object("expectState"))
                XCTAssertEqual(state.failures, e.int("failures"), "step \(i)")
                XCTAssertEqual(state.lockedUntilMs, e.int64("lockedUntilMs"), "step \(i)")
            case "check":
                let actual = MigrationAttemptGuard.check(state, nowMs: try XCTUnwrap(step.int64("nowMs")))
                XCTAssertEqual(actual?.rawValue, step.string("expectError"), "step \(i)")
            default:
                return XCTFail("unknown action in step \(i)")
            }
        }
    }

    func testErrorCodesAreStableAndUnique() throws {
        let codes = try XCTUnwrap(try vectors().object("migrationErrorCodes"))
        var seen = Set<Int>()
        for error in MigrationError.allCases {
            XCTAssertEqual(codes.int(error.rawValue), error.code, "code of \(error.rawValue)")
            XCTAssertTrue(seen.insert(error.code).inserted, "duplicate diagnostic code \(error.code)")
        }
        XCTAssertEqual(codes.raw.count, MigrationError.allCases.count)
    }
}
