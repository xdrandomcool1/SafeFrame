import SafeFrameKit
import SafeFrameSync
import XCTest
@testable import SafeFrame

/// App-level rules that the shared vectors in SafeFrameKit do not cover.
final class FamilyActionsTests: XCTestCase {
    override func setUp() {
        super.setUp()
        var s = FamilyState()
        s.onboarded = true
        s.role = .child
        s.childName = "Bence"
        s.requests = [TimeRequest(id: 42, minutes: 25, requestedAt: Date().millis, reason: .finishGame)]
        SharedStore.saveState(s)
    }

    private func incoming(_ type: String, _ body: [String: Any], id: String = UUID().uuidString) throws -> Incoming {
        Incoming(id: id, sender: "parent", message: WireMessage(type: type, body: try JSONSerialization.data(withJSONObject: body), sentAt: 0))
    }

    func testRetriedAnswerNeverGrantsTwice() throws {
        let answer = try incoming(WireMessage.timeAnswer, ["requestId": 42, "approved": true, "grantedMinutes": 20])
        FamilyActions.handle(answer)
        FamilyActions.handle(answer)
        FamilyActions.handle(try incoming(WireMessage.timeAnswer, ["requestId": 42, "approved": true, "grantedMinutes": 20]))
        let s = SharedStore.loadState()
        XCTAssertEqual(s.requests.first?.status, .approved)
        XCTAssertEqual(s.requests.first?.grantedMinutes, 20)
        XCTAssertEqual(LimitPolicy.bonusToday(s, now: Date().millis), 20)
    }

    func testQuickActionsApplyOnTheChildPhone() throws {
        FamilyActions.handle(try incoming(WireMessage.quickAction, ["action": "PAUSE_NOW", "at": Date().millis]))
        XCTAssertGreaterThan(SharedStore.loadState().pauseUntil, Date().millis)
        FamilyActions.handle(try incoming(WireMessage.quickAction, ["action": "PAUSE_END", "at": Date().millis]))
        XCTAssertEqual(SharedStore.loadState().pauseUntil, 0)
    }

    func testParentMessagesAreIgnoredOnTheWrongRole() throws {
        // A child phone must not accept a "time_request" as if it were the parent.
        FamilyActions.handle(try incoming(WireMessage.timeRequest, ["id": 7, "minutes": 30, "requestedAt": 1]))
        XCTAssertFalse(SharedStore.loadState().requests.contains { $0.id == 7 })
    }

    func testParentKeepsOnlyTheNewestLocation() throws {
        SharedStore.update { $0.role = .parent }
        let now = Date().millis
        FamilyActions.handle(try incoming(WireMessage.location, ["lat": 47.53, "lon": 19.28, "accuracy": 12.0, "speed": 5.0, "at": now]))
        // An older position delivered late must not move the pin back.
        FamilyActions.handle(try incoming(WireMessage.location, ["lat": 47.0, "lon": 19.0, "accuracy": 5.0, "speed": 0.0, "at": now - 60_000]))
        let loc = try XCTUnwrap(SharedStore.loadState().location)
        XCTAssertEqual(loc.latitude, 47.53, accuracy: 0.0001)
        XCTAssertEqual(loc.kmh, 18)
        XCTAssertEqual(loc.motion, .cycling)
        // Out-of-range coordinates are dropped.
        FamilyActions.handle(try incoming(WireMessage.location, ["lat": 123.0, "lon": 19.0, "accuracy": 5.0, "speed": 0.0, "at": now + 1]))
        XCTAssertEqual(SharedStore.loadState().location?.atMillis, now)
    }

    func testChildIgnoresIncomingLocation() throws {
        FamilyActions.handle(try incoming(WireMessage.location, ["lat": 47.5, "lon": 19.2, "accuracy": 5.0, "speed": 1.0, "at": Date().millis]))
        XCTAssertNil(SharedStore.loadState().location)
    }

    func testLimitsUpdateIsEnforcedLocally() throws {
        let limits = ["dailyLimitMinutes": 45, "downtime": ["startMinute": 1200, "endMinute": 420, "enabled": true],
                      "alwaysAllowed": [String](), "blockedCategories": [String]()] as [String: Any]
        FamilyActions.handle(try incoming(WireMessage.limitsUpdate, ["limits": limits, "revision": 1]))
        XCTAssertEqual(SharedStore.loadState().limits.dailyLimitMinutes, 45)
        XCTAssertEqual(SharedStore.loadState().limits.downtime.startMinute, 1200)
    }
}

final class PinVaultTests: XCTestCase {
    func testPinRecoveryAndLockout() {
        PinVault.wipe()
        let code = PinVault.set(pin: "4071")
        XCTAssertEqual(PinVault.check("4071"), .ok)
        XCTAssertTrue(PinVault.checkRecovery(code.lowercased()))
        for _ in 0..<4 { XCTAssertEqual(PinVault.check("0000"), .wrong) }
        if case .locked = PinVault.check("0000") {} else { XCTFail("fifth wrong PIN must lock") }
        if case .locked = PinVault.check("4071") {} else { XCTFail("locked even with the right PIN") }
        PinVault.wipe()
    }
}
