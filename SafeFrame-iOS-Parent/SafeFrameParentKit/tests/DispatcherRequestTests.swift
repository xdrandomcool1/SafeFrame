import XCTest
@testable import SafeFrameParentKit

/// §11b dispatcher_request: the child's quiet "show me on the dispatcher's map" request (not an
/// SOS). Shared vectors in docs/test-vectors/dispatcher.json; Android checks the same
/// (DispatcherRequestAndInviteTest). DEMO ONLY: the dispatcher is simulated.
final class DispatcherRequestTests: XCTestCase {
    let now: Int64 = 1_766_000_000_000
    let child = "child-device-0001"

    func vectors() throws -> [String: Any] { try json(try repoFile("docs/test-vectors/dispatcher.json")) }

    func incoming(_ body: [String: Any], role: String?, sender: String? = nil) throws -> Incoming {
        Incoming(id: UUID().uuidString, sender: sender ?? child,
                 message: try WireMessage(type: WireMessage.dispatcherRequest, object: body, sentAt: now),
                 senderRole: role)
    }

    func testSenderRoleMatrixFromVectors() throws {
        let cases = try XCTUnwrap((try vectors()["senderRoleEnforcement"] as? [String: Any])?["cases"] as? [[String: Any]])
        for c in cases {
            let type = try XCTUnwrap(c["type"] as? String)
            let role = c["role"] as? String
            XCTAssertEqual(DispatcherRules.senderRoleAllowed(type, senderRole: role), c["expect"] as? Bool, "\(type) / \(role ?? "nil")")
        }
    }

    func testParentAppliesOpenAndCloseFromTheCreatorOnly() throws {
        let r = try XCTUnwrap(try vectors()["dispatcherRequest"] as? [String: Any])
        let open = try XCTUnwrap(r["open"] as? [String: Any])
        let close = try XCTUnwrap(r["close"] as? [String: Any])
        var s = ParentState()

        // A parent or the dispatcher cannot open one (fail closed on the relay role).
        XCTAssertEqual(ParentReducer.handle(try incoming(open, role: "PARENT"), state: &s, now: now), [])
        XCTAssertEqual(ParentReducer.handle(try incoming(open, role: nil), state: &s, now: now), [])
        XCTAssertTrue(s.dispatcherRequests.isEmpty)

        let effects = ParentReducer.handle(try incoming(open, role: "CHILD"), state: &s, now: now)
        XCTAssertEqual(s.dispatcherRequests.count, 1)
        XCTAssertEqual(s.dispatcherRequests.first?.lat, 47.4979)
        XCTAssertEqual(effects, [.dispatcherRequestOpened(s.dispatcherRequests[0])])
        // A repeat is no second request and no second notification.
        XCTAssertEqual(ParentReducer.handle(try incoming(open, role: "CHILD"), state: &s, now: now), [])

        // The standalone "Ma" card shows it before the dispatcher answers.
        let bands = DispatcherPresentation.standalone(in: s)
        XCTAssertEqual(bands.map(\.incidentId), [open["id"] as? String])
        XCTAssertEqual(bands.first?.isRequest, true)
        XCTAssertEqual(bands.first?.canReply, true)

        // Another child device cannot close it; its creator can.
        _ = ParentReducer.handle(try incoming(close, role: "CHILD", sender: "child-device-0002"), state: &s, now: now)
        XCTAssertTrue(s.dispatcherRequests[0].isActive)
        _ = ParentReducer.handle(try incoming(close, role: "CHILD"), state: &s, now: now + 600_000)
        XCTAssertFalse(s.dispatcherRequests[0].isActive)
        XCTAssertTrue(DispatcherPresentation.standalone(in: s).isEmpty)
    }

    func testInvalidBodiesAndDroppedPosition() throws {
        let r = try XCTUnwrap(try vectors()["dispatcherRequest"] as? [String: Any])
        for bad in try XCTUnwrap(r["invalid"] as? [[String: Any]]) {
            var s = ParentState()
            XCTAssertEqual(ParentReducer.handle(try incoming(bad, role: "CHILD"), state: &s, now: now), [], "\(bad)")
        }
        var s = ParentState()
        _ = ParentReducer.handle(try incoming(try XCTUnwrap(r["positionDropped"] as? [String: Any]), role: "CHILD"), state: &s, now: now)
        XCTAssertEqual(s.dispatcherRequests.count, 1)
        XCTAssertNil(s.dispatcherRequests[0].lat)
        XCTAssertTrue(PlatformWireContract.validateBody(WireMessage.dispatcherRequest, body: try XCTUnwrap(r["open"] as? [String: Any])).isEmpty)
    }

    func testStatusStepsAndRequestTexts() throws {
        let steps = try XCTUnwrap((try vectors()["statusDisplay"] as? [String: Any])?["steps"] as? [String])
        XCTAssertEqual(DispatcherPresentation.steps.count, steps.count)
        let id = "b2c3d4e5-f6a7-8901-bcde-f12345678901"
        let n = DispatcherPresentation.notification(previous: nil,
                                                    next: DispatcherStatusUpdate(incidentId: id, status: .received, atMillis: now),
                                                    childName: "Anna", isRequest: true)
        XCTAssertTrue(n?.body.contains("térképen") ?? false)
        XCTAssertTrue(DispatcherPresentation.requestNotification(childName: "Anna").body.contains("Nem SOS"))
    }

    func testStateRoundTripKeepsRequests() throws {
        var s = ParentState()
        s.dispatcherRequests = [DispatcherRequest(id: "b2c3d4e5-f6a7-8901-bcde-f12345678901", createdBy: child, createdAt: now, lat: 1, lon: 2)]
        let back = try JSONDecoder().decode(ParentState.self, from: try JSONEncoder().encode(s))
        XCTAssertEqual(back.dispatcherRequests, s.dispatcherRequests)
    }
}
