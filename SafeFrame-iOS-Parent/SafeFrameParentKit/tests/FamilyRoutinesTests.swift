import Foundation
import XCTest
@testable import SafeFrameParentKit

/// Mirrors Android `core/tests/FamilyRoutinesTest.kt`.
final class FamilyRoutinesTests: XCTestCase {
    override func setUp() {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Europe/Budapest")!
        LimitPolicy.calendar = c
    }

    func at(_ day: Int, _ hour: Int, _ minute: Int = 0) -> Int64 {
        LimitPolicy.calendar.date(from: DateComponents(year: 2026, month: 12, day: day, hour: hour, minute: minute))!.millis
    }

    func routine(
        id: String = "r1",
        kind: RoutineKind = .sleep,
        name: String = "Alvásidő",
        start: Int = 21 * 60,
        end: Int = 7 * 60,
        days: Set<RoutineDay> = RoutineDay.all,
        revision: Int64 = 0
    ) -> FamilyRoutine {
        FamilyRoutine(id: id, kind: kind, name: name,
                      window: RoutineWindow(startMinute: start, endMinute: end),
                      days: days, revision: revision)
    }

    // MARK: - Window wrapping

    func testWindowWrapsMidnight() {
        let w = RoutineWindow(startMinute: 21 * 60, endMinute: 7 * 60)
        XCTAssertTrue(w.wrapsMidnight)
        XCTAssertTrue(w.contains(21 * 60))
        XCTAssertTrue(w.contains(23 * 60 + 59))
        XCTAssertTrue(w.contains(0))
        XCTAssertTrue(w.contains(6 * 60 + 59))
        XCTAssertFalse(w.contains(7 * 60))
        XCTAssertFalse(w.contains(12 * 60))
        XCTAssertFalse(w.contains(20 * 60 + 59))
    }

    func testWindowNonWrapping() {
        let w = RoutineWindow(startMinute: 8 * 60, endMinute: 14 * 60)
        XCTAssertFalse(w.wrapsMidnight)
        XCTAssertFalse(w.contains(7 * 60 + 59))
        XCTAssertTrue(w.contains(8 * 60))
        XCTAssertTrue(w.contains(13 * 60 + 59))
        XCTAssertFalse(w.contains(14 * 60))
    }

    func testEmptyWindowIsNeverActive() {
        let w = RoutineWindow(startMinute: 10 * 60, endMinute: 10 * 60)
        XCTAssertFalse(w.contains(10 * 60))
        XCTAssertFalse(w.contains(0))
        XCTAssertFalse(w.contains(23 * 60))
    }

    // MARK: - Routine active checks

    func testRoutineActiveOnlyOnSelectedDays() {
        let school = routine(kind: .school, name: "Iskola", start: 8 * 60, end: 14 * 60, days: RoutineDay.weekdays)
        XCTAssertTrue(school.isActiveAt(10 * 60, day: .mon))
        XCTAssertTrue(school.isActiveAt(10 * 60, day: .fri))
        XCTAssertFalse(school.isActiveAt(10 * 60, day: .sat))
        XCTAssertFalse(school.isActiveAt(10 * 60, day: .sun))
        XCTAssertFalse(school.isActiveAt(7 * 60, day: .mon))
        XCTAssertFalse(school.isActiveAt(15 * 60, day: .mon))
    }

    func testActiveNowResolvesWrappingWindowAcrossMidnight() {
        let sleep = routine(days: RoutineDay.all)
        // Monday 2026-12-07 23:00 — evening part.
        XCTAssertEqual(1, FamilyRoutines.activeNow([sleep], now: at(7, 23)).count)
        // Tuesday 2026-12-08 06:00 — morning part, Monday (yesterday) selected.
        XCTAssertEqual(1, FamilyRoutines.activeNow([sleep], now: at(8, 6)).count)
        // Tuesday 12:00 — outside the window.
        XCTAssertEqual(0, FamilyRoutines.activeNow([sleep], now: at(8, 12)).count)
    }

    func testActiveNowWrappingMorningRequiresYesterdaySelected() {
        // Sleep only on Friday night (wraps into Saturday morning).
        let sleep = routine(days: [.fri])
        // Saturday 2026-12-12 06:00 — Friday is yesterday and selected: active.
        XCTAssertEqual(1, FamilyRoutines.activeNow([sleep], now: at(12, 6)).count)
        // Saturday 23:00 — Saturday not selected: inactive.
        XCTAssertEqual(0, FamilyRoutines.activeNow([sleep], now: at(12, 23)).count)
        // Sunday 2026-12-13 06:00 — Saturday (yesterday) not selected: inactive.
        XCTAssertEqual(0, FamilyRoutines.activeNow([sleep], now: at(13, 6)).count)
    }

    func testActiveForChildIsPerChild() {
        let sleep = routine(id: "sleep", kind: .sleep)
        let school = routine(id: "school", kind: .school, start: 8 * 60, end: 14 * 60)
        let selections: [String: [FamilyRoutine]] = [
            "child-a": [sleep],
            "child-b": [school]
        ]
        let mondayNight = at(7, 22)
        XCTAssertEqual(["sleep"], FamilyRoutines.activeForChild(selections, childId: "child-a", now: mondayNight).map { $0.id })
        XCTAssertEqual([], FamilyRoutines.activeForChild(selections, childId: "child-b", now: mondayNight).map { $0.id })
        XCTAssertEqual([], FamilyRoutines.activeForChild(selections, childId: "child-c", now: mondayNight).map { $0.id })
    }

    // MARK: - Validation and cleaning

    func testCleanNameFlattensAndTruncates() {
        XCTAssertEqual("Alvásidő", FamilyRoutines.cleanName("  Alvásidő  "))
        XCTAssertEqual("a b c", FamilyRoutines.cleanName("a\n\tb   c"))
        XCTAssertNil(FamilyRoutines.cleanName("   "))
        XCTAssertNil(FamilyRoutines.cleanName(nil))
        let long = String(repeating: "x", count: 100)
        XCTAssertEqual(40, FamilyRoutines.cleanName(long)!.count)
    }

    func testCleanIdRejectsBlankAndTooLong() {
        XCTAssertEqual("r1", FamilyRoutines.cleanId(" r1 "))
        XCTAssertNil(FamilyRoutines.cleanId(""))
        XCTAssertNil(FamilyRoutines.cleanId(nil))
        XCTAssertNil(FamilyRoutines.cleanId(String(repeating: "x", count: 65)))
    }

    func testValidateRejectsEmptyDaysAndEmptyWindow() {
        XCTAssertNil(FamilyRoutines.validate(routine(days: [])))
        XCTAssertNil(FamilyRoutines.validate(routine(start: 600, end: 600)))
        XCTAssertNil(FamilyRoutines.validate(routine(name: "  ")))
        let ok = FamilyRoutines.validate(routine(name: "  Alvás  "))
        XCTAssertEqual("Alvás", ok?.name)
    }

    // MARK: - Upsert / remove

    func testUpsertReplacesByIdAndCapsList() {
        let r1 = routine(id: "r1", name: "One")
        let r2 = routine(id: "r2", name: "Two")
        var list = [r1]
        list = FamilyRoutines.upsert(list, r2)!
        XCTAssertEqual(2, list.count)
        let r1b = routine(id: "r1", name: "One v2")
        list = FamilyRoutines.upsert(list, r1b)!
        XCTAssertEqual(2, list.count)
        XCTAssertEqual("One v2", list.first { $0.id == "r1" }!.name)
        // Fill to cap, then a new id is refused.
        var full: [FamilyRoutine] = []
        for i in 1...FamilyRoutines.maxRoutinesPerChild {
            full = FamilyRoutines.upsert(full, routine(id: "r\(i)", name: "R\(i)"))!
        }
        XCTAssertNil(FamilyRoutines.upsert(full, routine(id: "new", name: "New")))
        XCTAssertEqual(FamilyRoutines.maxRoutinesPerChild,
                       FamilyRoutines.upsert(full, routine(id: "r1", name: "R1 v2"))!.count)
    }

    func testRemoveById() {
        let list = [routine(id: "r1"), routine(id: "r2")]
        XCTAssertEqual(1, FamilyRoutines.remove(list, id: "r1").count)
        XCTAssertEqual(2, FamilyRoutines.remove(list, id: "nope").count)
    }

    // MARK: - Apply state: explicit active/pending, no silent adoption

    func testApplyStateFollowsRevisionHonesty() {
        XCTAssertEqual(.active, RoutineApplyState.of(sentRevision: 0, appliedRevision: nil, childReports: true))
        XCTAssertEqual(.active, RoutineApplyState.of(sentRevision: 100, appliedRevision: 100, childReports: true))
        XCTAssertEqual(.active, RoutineApplyState.of(sentRevision: 100, appliedRevision: 101, childReports: true))
        XCTAssertEqual(.pending, RoutineApplyState.of(sentRevision: 100, appliedRevision: 99, childReports: true))
        XCTAssertEqual(.unconfirmed, RoutineApplyState.of(sentRevision: 100, appliedRevision: nil, childReports: false))
    }

    func testNeverAdoptsChildValuesOverPendingEdit() {
        XCTAssertTrue(FamilyRoutines.mayAdoptChildValues(pendingSentRevision: 0, childAppliedRevision: 50, childReports: true))
        XCTAssertTrue(FamilyRoutines.mayAdoptChildValues(pendingSentRevision: 100, childAppliedRevision: 100, childReports: true))
        XCTAssertFalse(FamilyRoutines.mayAdoptChildValues(pendingSentRevision: 100, childAppliedRevision: 99, childReports: true))
        XCTAssertFalse(FamilyRoutines.mayAdoptChildValues(pendingSentRevision: 100, childAppliedRevision: nil, childReports: false))
        XCTAssertFalse(FamilyRoutines.mayAdoptChildValues(pendingSentRevision: 0, childAppliedRevision: nil, childReports: false))
    }

    // MARK: - Next transition

    func testMinutesUntilNextTransitionFindsNearestStart() {
        let school = routine(kind: .school, start: 8 * 60, end: 14 * 60, days: RoutineDay.weekdays)
        // Monday 07:00: school starts in 60 minutes today.
        XCTAssertEqual(60, FamilyRoutines.minutesUntilNextTransition(school, minuteOfDay: 7 * 60, day: .mon))
        // Monday 15:00: next start is Tuesday 08:00 = 17 hours.
        XCTAssertEqual(17 * 60, FamilyRoutines.minutesUntilNextTransition(school, minuteOfDay: 15 * 60, day: .mon))
        // Friday 15:00: next start is Monday 08:00 = 65 hours.
        XCTAssertEqual(65 * 60,
                       FamilyRoutines.minutesUntilNextTransition(school, minuteOfDay: 15 * 60, day: .fri))
    }

    func testMinutesUntilNextTransitionWrappingMorningEnd() {
        // Sleep Friday only, 21:00 → 07:00 (wraps midnight).
        let sleep = routine(days: [.fri])
        // Saturday 06:00 is inside the morning part that started Friday: the next transition
        // is the end at 07:00 today, 60 minutes away.
        XCTAssertEqual(60, FamilyRoutines.minutesUntilNextTransition(sleep, minuteOfDay: 6 * 60, day: .sat))
        // Saturday 12:00 (outside the window): next start is Friday 21:00 = 6 days + 9 hours.
        XCTAssertEqual(6 * 24 * 60 + 9 * 60,
                       FamilyRoutines.minutesUntilNextTransition(sleep, minuteOfDay: 12 * 60, day: .sat))
    }

    func testMinutesUntilNextTransitionSameWeekdayNextWeek() {
        // School Monday only; Monday 15:00 is past the window, so the next start is next
        // Monday 08:00 = 7 days - 7 hours = 9660 minutes.
        let school = routine(kind: .school, start: 8 * 60, end: 14 * 60, days: [.mon])
        XCTAssertEqual(7 * 24 * 60 - 7 * 60,
                       FamilyRoutines.minutesUntilNextTransition(school, minuteOfDay: 15 * 60, day: .mon))
    }

    func testMinutesUntilNextTransitionNilWhenNoDays() {
        let r = routine(days: [])
        XCTAssertNil(FamilyRoutines.minutesUntilNextTransition(r, minuteOfDay: 12 * 60, day: .mon))
    }

    // MARK: - RoutineDay

    func testRoutineDayOfMillis() {
        // 2026-12-07 is a Monday.
        XCTAssertEqual(.mon, RoutineDay.of(at(7, 12)))
        // 2026-12-06 is a Sunday.
        XCTAssertEqual(.sun, RoutineDay.of(at(6, 12)))
        // 2026-12-12 is a Saturday.
        XCTAssertEqual(.sat, RoutineDay.of(at(12, 12)))
    }
}
