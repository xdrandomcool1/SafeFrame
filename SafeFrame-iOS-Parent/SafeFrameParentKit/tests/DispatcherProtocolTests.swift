import Foundation
import XCTest
@testable import SafeFrameParentKit

/// 4.1.0 dispatcher demo protocol foundation: validation, role rejection, dedup, status
/// ordering. Mirrors Android DispatcherProtocolTest; shared vectors in
/// docs/test-vectors/dispatcher.json. DEMO ONLY: the dispatcher is simulated, not a real
/// emergency service (docs/PAIRING_PROTOCOL.md §11).
final class DispatcherProtocolTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    let dispatcherId = "dispatcher-device-0001"

    // --- sender-role enforcement ---

    func testDispatcherChatAllowedFromAllKnownRoles() {
        XCTAssertTrue(DispatcherRules.senderRoleAllowed("dispatcher_chat", senderRole: "DISPATCHER"))
        XCTAssertTrue(DispatcherRules.senderRoleAllowed("dispatcher_chat", senderRole: "PARENT"))
        XCTAssertTrue(DispatcherRules.senderRoleAllowed("dispatcher_chat", senderRole: "CHILD"))
    }

    func testDispatcherChatFailsClosedOnNilOrUnknownRole() {
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("dispatcher_chat", senderRole: nil))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("dispatcher_chat", senderRole: "UNKNOWN"))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("dispatcher_chat", senderRole: ""))
    }

    func testDispatcherStatusIsDispatcherOnly() {
        XCTAssertTrue(DispatcherRules.senderRoleAllowed("dispatcher_status", senderRole: "DISPATCHER"))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("dispatcher_status", senderRole: "PARENT"))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("dispatcher_status", senderRole: "CHILD"))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("dispatcher_status", senderRole: nil))
    }

    func testWitnessReportAlertIsDispatcherOnly() {
        XCTAssertTrue(DispatcherRules.senderRoleAllowed("witness_report_alert", senderRole: "DISPATCHER"))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("witness_report_alert", senderRole: "PARENT"))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("witness_report_alert", senderRole: "CHILD"))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("witness_report_alert", senderRole: nil))
    }

    func testUnknownTypeIsNeverAllowed() {
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("some_other_type", senderRole: "DISPATCHER"))
        XCTAssertFalse(DispatcherRules.senderRoleAllowed("some_other_type", senderRole: "PARENT"))
    }

    // --- text cleaning ---

    func testChatTextIsCleanedAndCapped() {
        XCTAssertEqual(DispatcherRules.cleanText("  Hello   dispatcher  ", max: 280), "Hello dispatcher")
        XCTAssertEqual(DispatcherRules.cleanText("A\n\nB", max: 280), "A B")
        XCTAssertNil(DispatcherRules.cleanText("   ", max: 280))
        XCTAssertNil(DispatcherRules.cleanText(nil, max: 280))
        XCTAssertNil(DispatcherRules.cleanText("", max: 280))
        let long = String(repeating: "x", count: 300)
        XCTAssertEqual(DispatcherRules.cleanText(long, max: 280)?.count, 280)
    }

    func testSenderNameIsCleanedAndCapped() {
        XCTAssertEqual(DispatcherRules.cleanSenderName("  Dispatch   Center  "), "Dispatch Center")
        XCTAssertNil(DispatcherRules.cleanSenderName("   "))
        XCTAssertNil(DispatcherRules.cleanSenderName(nil))
        let long = String(repeating: "x", count: 50)
        XCTAssertEqual(DispatcherRules.cleanSenderName(long)?.count, 40)
    }

    // --- parseChat ---

    func testParseChatAcceptsValidBody() {
        let msg = DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                             senderName: "Dispatch Center", senderRole: "DISPATCHER",
                                             message: "Hello, this is the dispatcher.",
                                             atMillis: now, now: now)
        XCTAssertNotNil(msg)
        XCTAssertEqual(msg?.id, "m1")
        XCTAssertEqual(msg?.incidentId, incidentId)
        XCTAssertEqual(msg?.senderId, dispatcherId)
        XCTAssertEqual(msg?.senderName, "Dispatch Center")
        XCTAssertEqual(msg?.senderRole, .dispatcher)
        XCTAssertEqual(msg?.message, "Hello, this is the dispatcher.")
    }

    func testParseChatRejectsInvalidIncidentId() {
        XCTAssertNil(DispatcherRules.parseChat(id: "m1", incidentId: "not-a-uuid", senderId: dispatcherId,
                                                senderName: "Dispatch", senderRole: "DISPATCHER",
                                                message: "hi", atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseChat(id: "m1", incidentId: nil, senderId: dispatcherId,
                                                senderName: "Dispatch", senderRole: "DISPATCHER",
                                                message: "hi", atMillis: now, now: now))
    }

    func testParseChatRejectsBlankIdOrSender() {
        XCTAssertNil(DispatcherRules.parseChat(id: nil, incidentId: incidentId, senderId: dispatcherId,
                                                senderName: "Dispatch", senderRole: "DISPATCHER",
                                                message: "hi", atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseChat(id: "", incidentId: incidentId, senderId: dispatcherId,
                                                senderName: "Dispatch", senderRole: "DISPATCHER",
                                                message: "hi", atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: "",
                                                senderName: "Dispatch", senderRole: "DISPATCHER",
                                                message: "hi", atMillis: now, now: now))
    }

    func testParseChatRejectsUnknownSenderRole() {
        XCTAssertNil(DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                                senderName: "Dispatch", senderRole: "UNKNOWN",
                                                message: "hi", atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                                senderName: "Dispatch", senderRole: nil,
                                                message: "hi", atMillis: now, now: now))
    }

    func testParseChatRejectsBlankNameOrMessage() {
        XCTAssertNil(DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                                senderName: nil, senderRole: "DISPATCHER",
                                                message: "hi", atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                                senderName: "  ", senderRole: "DISPATCHER",
                                                message: "hi", atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                                senderName: "Dispatch", senderRole: "DISPATCHER",
                                                message: nil, atMillis: now, now: now))
    }

    func testParseChatAcceptsAllThreeSenderRoles() {
        for role in ["DISPATCHER", "PARENT", "CHILD"] {
            let msg = DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                                 senderName: "Name", senderRole: role,
                                                 message: "hi", atMillis: now, now: now)
            XCTAssertNotNil(msg, "role=\(role) should parse")
        }
    }

    func testParseChatClampsFutureTimestamp() {
        let future = now + 10 * 60_000
        let msg = DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                             senderName: "Dispatch", senderRole: "DISPATCHER",
                                             message: "hi", atMillis: future, now: now)
        XCTAssertNotNil(msg)
        XCTAssertEqual(msg?.atMillis, now)
    }

    // --- parseStatus ---

    func testParseStatusAcceptsAllValidStatuses() {
        for status in ["received", "units_dispatched", "on_scene", "resolved"] {
            let update = DispatcherRules.parseStatus(incidentId: incidentId, status: status,
                                                      message: nil, estimatedArrivalMin: nil,
                                                      atMillis: now, now: now)
            XCTAssertNotNil(update, "status=\(status) should parse")
        }
    }

    func testParseStatusRejectsInvalidStatus() {
        XCTAssertNil(DispatcherRules.parseStatus(incidentId: incidentId, status: nil, message: nil,
                                                  estimatedArrivalMin: nil, atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseStatus(incidentId: incidentId, status: "RECEIVED", message: nil,
                                                  estimatedArrivalMin: nil, atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseStatus(incidentId: incidentId, status: "unknown", message: nil,
                                                  estimatedArrivalMin: nil, atMillis: now, now: now))
    }

    func testParseStatusClampsEstimatedArrival() {
        let ok = DispatcherRules.parseStatus(incidentId: incidentId, status: "units_dispatched",
                                              message: nil, estimatedArrivalMin: 8,
                                              atMillis: now, now: now)
        XCTAssertEqual(ok?.estimatedArrivalMin, 8)
        let tooHigh = DispatcherRules.parseStatus(incidentId: incidentId, status: "units_dispatched",
                                                   message: nil, estimatedArrivalMin: 999,
                                                   atMillis: now, now: now)
        XCTAssertNotNil(tooHigh)
        XCTAssertNil(tooHigh?.estimatedArrivalMin)
        let negative = DispatcherRules.parseStatus(incidentId: incidentId, status: "units_dispatched",
                                                    message: nil, estimatedArrivalMin: -1,
                                                    atMillis: now, now: now)
        XCTAssertNotNil(negative)
        XCTAssertNil(negative?.estimatedArrivalMin)
    }

    // --- parseWitnessReport ---

    func testParseWitnessReportAcceptsValidBody() {
        let alert = DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: "r1",
                                                       hasPhoto: true, description: "Szemtanú jelentés",
                                                       lat: 47.5, lon: 19.0, atMillis: now, now: now)
        XCTAssertNotNil(alert)
        XCTAssertEqual(alert?.incidentId, incidentId)
        XCTAssertEqual(alert?.reportId, "r1")
        XCTAssertEqual(alert?.hasPhoto, true)
        XCTAssertEqual(alert?.description, "Szemtanú jelentés")
        XCTAssertEqual(alert?.lat, 47.5)
        XCTAssertEqual(alert?.lon, 19.0)
    }

    func testParseWitnessReportRejectsInvalidIds() {
        XCTAssertNil(DispatcherRules.parseWitnessReport(incidentId: nil, reportId: "r1", hasPhoto: true,
                                                        description: nil, lat: nil, lon: nil,
                                                        atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseWitnessReport(incidentId: "bad", reportId: "r1", hasPhoto: true,
                                                        description: nil, lat: nil, lon: nil,
                                                        atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: nil, hasPhoto: true,
                                                        description: nil, lat: nil, lon: nil,
                                                        atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: "", hasPhoto: true,
                                                        description: nil, lat: nil, lon: nil,
                                                        atMillis: now, now: now))
    }

    func testParseWitnessReportHandlesMissingCoords() {
        let alert = DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: "r1",
                                                       hasPhoto: false, description: nil,
                                                       lat: nil, lon: nil, atMillis: now, now: now)
        XCTAssertNotNil(alert)
        XCTAssertNil(alert?.lat)
        XCTAssertNil(alert?.lon)
    }

    func testParseWitnessReportRejectsOutOfRangeCoords() {
        let badLat = DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: "r1",
                                                        hasPhoto: false, description: nil,
                                                        lat: 91.0, lon: 19.0, atMillis: now, now: now)
        XCTAssertNotNil(badLat)
        XCTAssertNil(badLat?.lat)
        XCTAssertNil(badLat?.lon)
    }

    // --- dedup / apply ---

    func testApplyChatDeduplicatesById() {
        let msg = DispatcherRules.parseChat(id: "m1", incidentId: incidentId, senderId: dispatcherId,
                                             senderName: "Dispatch", senderRole: "DISPATCHER",
                                             message: "hi", atMillis: now, now: now)!
        let first = DispatcherRules.applyChat([], msg)
        XCTAssertNotNil(first)
        XCTAssertEqual(first?.count, 1)
        let dup = DispatcherRules.applyChat(first!, msg)
        XCTAssertNil(dup)
    }

    func testApplyStatusNewestWins() {
        let older = DispatcherRules.parseStatus(incidentId: incidentId, status: "received",
                                                 message: nil, estimatedArrivalMin: nil,
                                                 atMillis: now, now: now)!
        let newer = DispatcherRules.parseStatus(incidentId: incidentId, status: "units_dispatched",
                                                 message: nil, estimatedArrivalMin: nil,
                                                 atMillis: now + 1000, now: now + 1000)!
        let first = DispatcherRules.applyStatus(nil, older)
        XCTAssertNotNil(first)
        let second = DispatcherRules.applyStatus(first, newer)
        XCTAssertNotNil(second)
        XCTAssertEqual(second?.status, .unitsDispatched)
        // Older does not replace newer
        let third = DispatcherRules.applyStatus(second, older)
        XCTAssertNil(third)
    }

    func testApplyWitnessReportDeduplicatesByReportId() {
        let alert = DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: "r1",
                                                       hasPhoto: true, description: nil,
                                                       lat: nil, lon: nil, atMillis: now, now: now)!
        let first = DispatcherRules.applyWitnessReport([], alert)
        XCTAssertNotNil(first)
        XCTAssertEqual(first?.count, 1)
        let dup = DispatcherRules.applyWitnessReport(first!, alert)
        XCTAssertNil(dup)
    }

    func testApplyWitnessReportNewestFirst() {
        let a1 = DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: "r1",
                                                    hasPhoto: false, description: nil,
                                                    lat: nil, lon: nil, atMillis: now, now: now)!
        let a2 = DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: "r2",
                                                    hasPhoto: false, description: nil,
                                                    lat: nil, lon: nil, atMillis: now + 1, now: now + 1)!
        var list = DispatcherRules.applyWitnessReport([], a1)!
        list = DispatcherRules.applyWitnessReport(list, a2)!
        XCTAssertEqual(list.count, 2)
        XCTAssertEqual(list.first?.reportId, "r2")
        XCTAssertEqual(list.last?.reportId, "r1")
    }
}
