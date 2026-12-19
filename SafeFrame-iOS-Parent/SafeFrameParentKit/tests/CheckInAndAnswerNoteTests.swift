import Foundation
import XCTest
@testable import SafeFrameParentKit

/// 1.7.2 (Android 3.7.6): answer notes and check-ins. The vectors are the file the Kotlin
/// CheckInAndAnswerNoteTest reads.
final class CheckInAndAnswerNoteTests: XCTestCase {
    let now: Int64 = 1_766_000_000_000
    func vectors() throws -> JSONBody { JSONBody(try json(try repoFile("docs/test-vectors/remote-control.json"))) }

    func testNotesMatchVectors() throws {
        let v = try XCTUnwrap(try vectors().object("answerNote"))
        let cases = try XCTUnwrap(v.array("clean"))
        XCTAssertEqual(cases.count, 5)
        for case let raw as [String: Any] in cases {
            XCTAssertEqual(AnswerNote.clean(raw["raw"] as? String), raw["expect"] as? String, "\(raw)")
        }
        func same(_ body: [String: Any], _ key: String) throws {
            let want = try XCTUnwrap(try json(try repoFile("docs/test-vectors/remote-control.json"))["answerNote"] as? [String: Any])[key] as? [String: Any]
            XCTAssertEqual(body as NSDictionary, try XCTUnwrap(want) as NSDictionary)
        }
        try same(WireCodec.timeAnswer(requestId: 1_764_763_200_000, approved: false, granted: 15, note: " Holnap több lesz "), "timeAnswer")
        try same(WireCodec.pauseAnswer(requestId: 1_764_763_200_001, approved: false, note: "Beszéljük meg"), "pauseAnswer")
        try same(WireCodec.timeAnswer(requestId: 1_764_763_200_000, approved: false, granted: 15, note: " "), "timeAnswerWithoutNote")
    }

    func testCheckInsMatchVectors() throws {
        let v = try XCTUnwrap(try vectors().object("checkin"))
        let at = try XCTUnwrap(v.int64("now"))
        for case let raw as [String: Any] in try XCTUnwrap(v.array("cases")) {
            let c = JSONBody(raw)
            let want = c.object("expect").map {
                CheckIn(id: $0.int64("id")!, kind: CheckInKind(rawValue: $0.string("kind")!)!, atMillis: $0.int64("atMillis")!, place: $0.string("place"))
            }
            XCTAssertEqual(CheckIns.fromWire(try XCTUnwrap(c.object("wire")), now: at), want, "\(raw)")
        }
    }

    func testDeclineCarriesTheNoteAndKeepsIt() throws {
        var s = ParentState()
        s.requests = [TimeRequest(id: 2, minutes: 20, requestedAt: now), TimeRequest(id: 1, minutes: 0, requestedAt: now, kind: .protectionPause)]
        let time = ParentReducer.answerAll(requestId: 2, approve: false, granted: nil, note: "Előbb a házi", state: &s, now: now)
        XCTAssertEqual(roundTrip(time[0].body).string("note"), "Előbb a házi")
        XCTAssertEqual(s.requests[0].parentNote, "Előbb a házi")
        let pause = ParentReducer.answerAll(requestId: 1, approve: false, granted: nil, state: &s, now: now)
        XCTAssertFalse(roundTrip(pause[0].body).has("note"))
        let back = try JSONDecoder().decode(ParentState.self, from: JSONEncoder().encode(s))
        XCTAssertEqual(back.requests[0].parentNote, "Előbb a házi")
    }

    func testCheckInIsStoredOnceWithTheKnownPlaceAndCapped() throws {
        var s = ParentState()
        s.places = [Place(id: "p1", name: "Iskola", latitude: 47.5, longitude: 19.0)]
        s.insidePlaces = ["p1"]
        let body: [String: Any] = ["id": now, "kind": "ARRIVED", "atMillis": now]
        XCTAssertEqual(ParentReducer.handle(incoming(WireMessage.checkin, body), state: &s, now: now),
                       [.newCheckIn(CheckIn(id: now, kind: .arrived, atMillis: now, place: "Iskola"))])
        XCTAssertTrue(ParentReducer.handle(incoming(WireMessage.checkin, body), state: &s, now: now).isEmpty, "duplicate id")
        for i in 1...30 {
            _ = ParentReducer.handle(incoming(WireMessage.checkin, ["id": now + Int64(i), "kind": "DEPARTED", "atMillis": now + Int64(i)]), state: &s, now: now + 100)
        }
        XCTAssertEqual(s.checkIns.count, CheckIns.maxKept)
        XCTAssertEqual(s.checkIns.first?.id, now + 30)
        let back = try JSONDecoder().decode(ParentState.self, from: JSONEncoder().encode(s))
        XCTAssertEqual(back.checkIns, s.checkIns)
    }

    func testCheckInNotificationWaitsForTheEndOfQuietHours() throws {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = try XCTUnwrap(TimeZone(identifier: "Europe/Budapest"))
        func at(_ day: Int, _ hour: Int) -> Int64 { cal.date(from: DateComponents(year: 2026, month: 12, day: day, hour: hour))!.millis }
        var p = NotifyPrefs()
        XCTAssertEqual(p.checkInNotifyAt(now: at(4, 23), calendar: cal), at(4, 23))
        p.quietHours = true
        XCTAssertEqual(p.checkInNotifyAt(now: at(4, 23), calendar: cal), at(5, 7))
        XCTAssertEqual(p.checkInNotifyAt(now: at(5, 3), calendar: cal), at(5, 7))
        XCTAssertEqual(p.checkInNotifyAt(now: at(5, 12), calendar: cal), at(5, 12))
        p.onlyHigh = true
        XCTAssertNil(p.checkInNotifyAt(now: at(5, 12), calendar: cal))
    }
}
