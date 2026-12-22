import Foundation
import XCTest
@testable import SafeFrameParentKit

/// 4.1.0: a `DISPATCHER` relay member is never a parent or a child — it may send only its own
/// dispatcher types, SOS 2.0 keeps failing closed — and what the parent app shows of it.
final class DispatcherRoleAndPresentationTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    let otherIncident = "b1b2c3d4-e5f6-7890-abcd-ef1234567890"

    func incoming(_ type: String, _ body: [String: Any], role: String?, sender: String = "dispatcher-1") -> Incoming {
        Incoming(id: UUID().uuidString, sender: sender, message: try! WireMessage(type: type, object: body, sentAt: now), senderRole: role)
    }

    // MARK: Roles

    func testDispatcherMayNotSendAnyLegacyType() {
        for t in ["signal", "location", "heartbeat", "checkin", "time_request", "pause_request", "app_list",
                  "time_answer", "pause_answer", "limits_update", "pin_update", "parent_hello", "quick_action"] {
            XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType(t, senderRole: "DISPATCHER"), t)
        }
        // Parent and child behaviour is unchanged.
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("pin_update", senderRole: "PARENT"))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("pin_update", senderRole: "CHILD"))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("signal", senderRole: nil))
    }

    func testDispatcherMayNotSendSos2Types() {
        for t in ["sos_incident", "sos_response", "sos_primary", "sos_primary_accept", "sos_location", "sos_chat", "sos_resolve"] {
            XCTAssertFalse(SosRules.senderRoleAllowedForSosType(t, senderRole: "DISPATCHER"), t)
        }
    }

    func testReducerIgnoresLegacyAndSosMessagesFromADispatcher() {
        var s = ParentState()
        let before = s
        _ = ParentReducer.handle(incoming("signal", ["id": "x", "category": "SOS", "severity": "HIGH", "atMillis": now], role: "DISPATCHER"), state: &s, now: now)
        _ = ParentReducer.handle(incoming("time_request", ["id": 7, "minutes": 15], role: "DISPATCHER"), state: &s, now: now)
        _ = ParentReducer.handle(incoming("sos_incident", ["id": incidentId, "createdAt": now], role: "DISPATCHER"), state: &s, now: now)
        _ = ParentReducer.handle(incoming("heartbeat", ["usedMinutes": 99], role: "DISPATCHER"), state: &s, now: now)
        XCTAssertEqual(s.signals.count, before.signals.count)
        XCTAssertTrue(s.requests.isEmpty)
        XCTAssertTrue(s.sosIncidents.isEmpty)
        XCTAssertEqual(s.usedMinutes, before.usedMinutes)
    }

    func testReducerAcceptsDispatcherStatusOnlyFromTheDispatcherRole() {
        var s = ParentState()
        let body: [String: Any] = ["incidentId": incidentId, "status": "units_dispatched", "estimatedArrivalMin": 7, "atMillis": now]
        XCTAssertTrue(ParentReducer.handle(incoming("dispatcher_status", body, role: "PARENT"), state: &s, now: now).isEmpty)
        XCTAssertTrue(ParentReducer.handle(incoming("dispatcher_status", body, role: nil), state: &s, now: now).isEmpty)
        XCTAssertEqual(ParentReducer.handle(incoming("dispatcher_status", body, role: "DISPATCHER"), state: &s, now: now).count, 1)
        XCTAssertEqual(s.dispatcherStatuses[incidentId]?.estimatedArrivalMin, 7)
    }

    // MARK: Presentation

    func status(_ id: String, _ st: DispatcherStatus, eta: Int? = nil, at: Int64) -> DispatcherStatusUpdate {
        DispatcherStatusUpdate(incidentId: id, status: st, estimatedArrivalMin: eta, atMillis: at)
    }

    func testBandMatchesTheSosIncident() {
        var s = ParentState()
        s.dispatcherStatuses[incidentId] = status(incidentId, .unitsDispatched, eta: 6, at: now)
        s.witnessReports = [WitnessReportAlert(incidentId: incidentId, reportId: "r1", hasPhoto: true, lat: 47.5, lon: 19.0, atMillis: now),
                            WitnessReportAlert(incidentId: otherIncident, reportId: "r2", hasPhoto: false, atMillis: now)]
        s.dispatcherChat = [DispatcherChatMessage(id: "c1", incidentId: incidentId, senderId: "d", senderName: "Diszpécser",
                                                  senderRole: .dispatcher, message: "Úton vagyunk", atMillis: now),
                            DispatcherChatMessage(id: "c2", incidentId: otherIncident, senderId: "d", senderName: "Diszpécser",
                                                  senderRole: .dispatcher, message: "Más", atMillis: now)]
        let band = try? XCTUnwrap(DispatcherPresentation.band(for: incidentId, in: s))
        // Two steps since 2026-12-21 (no units): an old units_dispatched shows as "Beérkezett".
        XCTAssertEqual(band?.stepIndex, 0)
        XCTAssertEqual(band?.etaText, "kb. 6 perc")
        XCTAssertEqual(band?.witnessLine, "Szemtanú jelzett, fotóval")
        XCTAssertEqual(band?.chat.map(\.id), ["c1"])
        XCTAssertEqual(band?.witnessFixes.count, 1)
        XCTAssertEqual(band?.canReply, true)
        XCTAssertNil(DispatcherPresentation.band(for: "c1b2c3d4-e5f6-7890-abcd-ef1234567890", in: s))
    }

    func testEtaOnlyWhileOnTheWayAndResolvedCannotReply() {
        var s = ParentState()
        s.dispatcherStatuses[incidentId] = status(incidentId, .onScene, eta: 0, at: now)
        XCTAssertNil(DispatcherPresentation.band(for: incidentId, in: s)?.etaText)
        s.dispatcherStatuses[incidentId] = status(incidentId, .resolved, at: now + 1)
        XCTAssertEqual(DispatcherPresentation.band(for: incidentId, in: s)?.stepIndex, 1)
        XCTAssertEqual(DispatcherPresentation.steps, ["Beérkezett", "Lezárva"])
        XCTAssertEqual(DispatcherPresentation.band(for: incidentId, in: s)?.canReply, false)
    }

    func testStandaloneCardsForUnmatchedUnresolvedStatusesOnly() {
        var s = ParentState()
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: "child", createdAt: now))]
        let third = "c1b2c3d4-e5f6-7890-abcd-ef1234567890"
        s.dispatcherStatuses[incidentId] = status(incidentId, .received, at: now)          // matched → band, not standalone
        s.dispatcherStatuses[otherIncident] = status(otherIncident, .unitsDispatched, at: now + 5)
        s.dispatcherStatuses[third] = status(third, .resolved, at: now + 9)                 // resolved → leaves "Ma"
        XCTAssertEqual(DispatcherPresentation.standalone(in: s).map(\.incidentId), [otherIncident])
        // The child closed the SOS but the dispatcher has not: the card stays on "Ma" on its own.
        s.sosIncidents[0].incident.status = .resolved
        XCTAssertEqual(DispatcherPresentation.standalone(in: s).map(\.incidentId), [otherIncident, incidentId])
    }

    func testNotificationOnlyOnStatusChangeAndNeverWithLocation() {
        let a = status(incidentId, .unitsDispatched, eta: 8, at: now)
        let b = status(incidentId, .unitsDispatched, eta: 5, at: now + 1)
        XCTAssertNil(DispatcherPresentation.notification(previous: a, next: b, childName: "Anna"))
        let n = DispatcherPresentation.notification(previous: nil, next: a, childName: "Anna")
        XCTAssertEqual(n?.title, "Diszpécser (DEMÓ): Beérkezett")
        XCTAssertTrue(n?.body.contains("kb. 8 perc") ?? false)
        XCTAssertTrue(n?.body.contains("DEMÓ") ?? false)
        XCTAssertNotNil(DispatcherPresentation.notification(previous: a, next: status(incidentId, .onScene, at: now + 2), childName: "Anna"))
    }

    func testWitnessLineVariants() {
        XCTAssertNil(DispatcherPresentation.witnessLine([]))
        let w = WitnessReportAlert(incidentId: incidentId, reportId: "r", hasPhoto: false, atMillis: now)
        XCTAssertEqual(DispatcherPresentation.witnessLine([w]), "Szemtanú jelzett")
        var p = w; p.reportId = "p"; p.hasPhoto = true
        XCTAssertEqual(DispatcherPresentation.witnessLine([w, p]), "2 szemtanú jelzett, fotóval")
    }
}
