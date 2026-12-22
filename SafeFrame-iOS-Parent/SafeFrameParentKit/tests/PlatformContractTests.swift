import Foundation
import XCTest
@testable import SafeFrameParentKit

/// docs/test-vectors/migration4.json "wireContract" — the Kotlin core tests (PlatformContractTest)
/// check the same vectors.
final class PlatformContractTests: XCTestCase {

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

    private func wireContract() throws -> JSONBody {
        try XCTUnwrap(try vectors().object("wireContract"))
    }

    private func bodies(_ v: JSONBody, _ key: String) throws -> [JSONBody] {
        try XCTUnwrap(v.array(key)).map { JSONBody(try XCTUnwrap($0 as? [String: Any])) }
    }

    func testKnownTypesMatchSharedVectors() throws {
        let known = try XCTUnwrap(try wireContract().object("knownTypes"))
        XCTAssertEqual(known.raw.count, PlatformWireContract.knownTypes.count)
        for (type, rule) in PlatformWireContract.knownTypes {
            XCTAssertEqual(known.string(type), rule.direction.rawValue, "direction of \(type)")
        }
    }

    func testRegisteredTypesAreRealWireMessageTypes() {
        // Every type the contract registry knows must exist as a WireMessage constant (catches
        // typos). The reverse direction is deliberately NOT asserted: other 4.0 work adds new
        // WireMessage types concurrently (e.g. sos_*), and registering each new type in this
        // contract (both platforms + the shared vectors) is part of the change that introduces
        // it — see docs/PLATFORM_4_WIRE_CONTRACT.md.
        let wire: Set<String> = [
            WireMessage.timeRequest, WireMessage.timeAnswer, WireMessage.pauseRequest, WireMessage.pauseAnswer,
            WireMessage.signal, WireMessage.limitsUpdate, WireMessage.agreementUpdate, WireMessage.quickAction,
            WireMessage.heartbeat, WireMessage.location, WireMessage.pinUpdate, WireMessage.protectionUpdate,
            WireMessage.appList, WireMessage.appListRequest, WireMessage.childSettings, WireMessage.parentHello,
            WireMessage.checkin,
            WireMessage.sosIncident, WireMessage.sosResponse, WireMessage.sosPrimary,
            WireMessage.sosPrimaryAccept,
            WireMessage.sosLocation, WireMessage.sosChat, WireMessage.sosResolve,
            WireMessage.dispatcherChat, WireMessage.dispatcherStatus, WireMessage.witnessReportAlert,
            WireMessage.dispatcherRequest
        ]
        XCTAssertTrue(wire.isSuperset(of: Set(PlatformWireContract.knownTypes.keys)),
                      "registered types must exist in WireMessage: \(Set(PlatformWireContract.knownTypes.keys).subtracting(wire))")
    }

    func testTypeClassificationMatchesVectors() throws {
        let w = try wireContract()
        XCTAssertEqual(w.int("maxTypeChars"), PlatformWireContract.maxTypeChars)
        for c in try bodies(w, "typeCases") {
            let type = c.string("type")
            XCTAssertEqual(PlatformWireContract.classifyType(type).rawValue, c.string("expectClass"),
                           "type case \(type ?? "nil")")
        }
    }

    func testRoleDecisionsMatchVectors() throws {
        for c in try bodies(try wireContract(), "roleCases") {
            let role = try XCTUnwrap(PlatformWireContract.PlatformRole(rawValue: try XCTUnwrap(c.string("receiverRole"))))
            let type = c.string("type")
            XCTAssertEqual(PlatformWireContract.decide(type, receiverRole: role).rawValue, c.string("expect"),
                           "role case \(type ?? "nil") as \(role)")
        }
    }

    func testBodyValidationMatchesVectors() throws {
        for c in try bodies(try wireContract(), "bodyCases") {
            let body = try XCTUnwrap(c.object("body")).raw
            let violations = PlatformWireContract.validateBody(c.string("type"), body: body)
            let actual = violations.map { "\($0.kind.rawValue):\($0.field)" }
            let arr = try XCTUnwrap(c.array("expectViolations"))
            let expected = try arr.map { try XCTUnwrap($0 as? String) }
            XCTAssertEqual(actual, expected, "body case \(c.string("type") ?? "?")")
        }
    }

    func testSosTypesAreRegisteredWithDocumentedReceiverDirections() {
        // Receiver-side rules matching FamilyMessageBuilders.kt / IncomingMessageStateUpdater.swift.
        // Sender-side fail-closed checks stay in SosRules.senderRoleAllowedForSosType (vectors in
        // docs/test-vectors/sos2.json) — this contract does not model them and must not weaken them.
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.sosIncident]?.direction, .childToParent)
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.sosResolve]?.direction, .childToParent)
        // Parent → family: every receiver role applies these (shared incident state across
        // parents), so .both receiver-side while senders are parent-only.
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.sosResponse]?.direction, .both)
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.sosPrimary]?.direction, .both)
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.sosLocation]?.direction, .parentToChild)
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.sosChat]?.direction, .both)
        // The child's accept: parents receive it on the wire; the creating child applies it
        // locally, so a child receiver is .ignoreWrongDirection.
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.sosPrimaryAccept]?.direction, .childToParent)
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.sosPrimaryAccept, receiverRole: .parent), .apply)
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.sosPrimaryAccept, receiverRole: .child), .ignoreWrongDirection)
        // Parents apply each other's responses; only the child applies location shares.
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.sosResponse, receiverRole: .parent), .apply)
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.sosLocation, receiverRole: .parent), .ignoreWrongDirection)
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.sosLocation, receiverRole: .child), .apply)
        // Body rules exist for all seven SOS types; optional alias is tolerated. The SOS parser
        // separately rejects supersedesId (claim-only hardening).
        let body: [String: Any] = ["id": "e1", "incidentId": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
                                   "response": "CAN_GO", "atMillis": 1, "alias": "Anyuka"]
        XCTAssertTrue(PlatformWireContract.validateBody(WireMessage.sosResponse, body: body).isEmpty)
    }

    func testDispatcherTypesAreRegisteredWithDocumentedReceiverDirections() {
        // 4.1.0 dispatcher demo: all three types are .both receiver-side (the dispatcher is a
        // virtual family member; every receiver role applies its messages). Sender-side
        // fail-closed checks stay in DispatcherRules.senderRoleAllowed (vectors in
        // docs/test-vectors/dispatcher.json).
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.dispatcherChat]?.direction, .both)
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.dispatcherStatus]?.direction, .both)
        XCTAssertEqual(PlatformWireContract.knownTypes[WireMessage.witnessReportAlert]?.direction, .both)
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.dispatcherChat, receiverRole: .parent), .apply)
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.dispatcherChat, receiverRole: .child), .apply)
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.dispatcherStatus, receiverRole: .parent), .apply)
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.witnessReportAlert, receiverRole: .child), .apply)
    }

    func testNullTypeIsRejectedFailClosed() {
        // Fail-closed: a nil type is rejected outright and never applied, on either role and in
        // body validation.
        XCTAssertEqual(PlatformWireContract.classifyType(nil), .invalid)
        XCTAssertEqual(PlatformWireContract.decide(nil, receiverRole: .parent), .rejectInvalidType)
        XCTAssertEqual(PlatformWireContract.decide(nil, receiverRole: .child), .rejectInvalidType)
        XCTAssertTrue(PlatformWireContract.validateBody(nil, body: ["x": 1]).isEmpty)
        XCTAssertNotEqual(PlatformWireContract.decide(nil, receiverRole: .parent), .apply)
        XCTAssertNotEqual(PlatformWireContract.decide(nil, receiverRole: .child), .apply)
        // Unknown but well-formed types are tolerated, also never applied.
        XCTAssertNotEqual(PlatformWireContract.decide("future_message", receiverRole: .parent), .apply)
        XCTAssertNotEqual(PlatformWireContract.decide("future_message", receiverRole: .child), .apply)
    }

    func testUnknownTypesAreToleratedNeverApplied() {
        XCTAssertEqual(PlatformWireContract.classifyType("future_message"), .unknownTolerated)
        XCTAssertEqual(PlatformWireContract.decide("future_message", receiverRole: .parent), .ignoreUnknownType)
        XCTAssertEqual(PlatformWireContract.decide("future_message", receiverRole: .child), .ignoreUnknownType)
        XCTAssertTrue(PlatformWireContract.validateBody("future_message", body: ["x": 1]).isEmpty)
        XCTAssertEqual(PlatformWireContract.diagnosticCode(.ignoreUnknownType),
                       PlatformWireContract.DiagnosticCodes.unknownTypeIgnored)
        // A known type in the wrong direction is ignored too, with its own code.
        XCTAssertEqual(PlatformWireContract.decide(WireMessage.timeRequest, receiverRole: .child), .ignoreWrongDirection)
        XCTAssertEqual(PlatformWireContract.diagnosticCode(.ignoreWrongDirection),
                       PlatformWireContract.DiagnosticCodes.wrongDirectionIgnored)
        // Nothing to report when a message is applied.
        XCTAssertNil(PlatformWireContract.diagnosticCode(.apply))
    }

    func testAdditiveBodiesTolerateExtraKeys() {
        // A newer sender's extra keys never break an older receiver.
        let body: [String: Any] = ["requestId": 7, "approved": true, "grantedMinutes": 15,
                                   "note": "ok", "futureField": ["nested": true]]
        XCTAssertTrue(PlatformWireContract.validateBody(WireMessage.timeAnswer, body: body).isEmpty)
        // But a wrong kind is still caught.
        let bad: [String: Any] = ["requestId": "7", "approved": true, "grantedMinutes": 15]
        let violations = PlatformWireContract.validateBody(WireMessage.timeAnswer, body: bad)
        XCTAssertEqual(violations.count, 1)
        XCTAssertEqual(violations[0].kind, .badFieldKind)
        XCTAssertEqual(violations[0].field, "requestId")
    }

    func testDiagnosticCodesMatchVectorsAndAreUnique() throws {
        let codes = try XCTUnwrap(try wireContract().object("diagnosticCodes"))
        XCTAssertEqual(codes.int("INVALID_TYPE"), PlatformWireContract.DiagnosticCodes.invalidType)
        XCTAssertEqual(codes.int("UNKNOWN_TYPE_IGNORED"), PlatformWireContract.DiagnosticCodes.unknownTypeIgnored)
        XCTAssertEqual(codes.int("WRONG_DIRECTION_IGNORED"), PlatformWireContract.DiagnosticCodes.wrongDirectionIgnored)
        XCTAssertEqual(codes.int("MISSING_FIELD"), PlatformWireContract.DiagnosticCodes.missingField)
        XCTAssertEqual(codes.int("BAD_FIELD_KIND"), PlatformWireContract.DiagnosticCodes.badFieldKind)
        let all = [
            PlatformWireContract.DiagnosticCodes.invalidType,
            PlatformWireContract.DiagnosticCodes.unknownTypeIgnored,
            PlatformWireContract.DiagnosticCodes.wrongDirectionIgnored,
            PlatformWireContract.DiagnosticCodes.missingField,
            PlatformWireContract.DiagnosticCodes.badFieldKind
        ]
        XCTAssertEqual(Set(all).count, all.count)
        // Violation -> code mapping.
        XCTAssertEqual(PlatformWireContract.diagnosticCode(PlatformWireContract.ContractViolation(kind: .missingField, field: "x")),
                       PlatformWireContract.DiagnosticCodes.missingField)
        XCTAssertEqual(PlatformWireContract.diagnosticCode(PlatformWireContract.ContractViolation(kind: .badFieldKind, field: "x")),
                       PlatformWireContract.DiagnosticCodes.badFieldKind)
        // Direction raw values are part of the shared vector vocabulary.
        XCTAssertEqual(Set(PlatformWireContract.Direction.allCases.map { $0.rawValue }),
                       ["CHILD_TO_PARENT", "PARENT_TO_CHILD", "BOTH"])
    }
}
