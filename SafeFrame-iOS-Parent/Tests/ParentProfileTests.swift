import Foundation
import XCTest
@testable import SafeFrameParent
import SafeFrameParentKit

// Parent onboarding (app level): the pure profile logic — the parent's own name cleaning
// (`SosRules.cleanAlias`: one line, no control characters, at most `SosRules.maxAliasChars` = 30).
// The SwiftUI gates, the UserDefaults persistence/migration and the real Google OAuth flow are NOT
// covered here (no UI/OAuth tests; persistence was verified separately with an ad-hoc harness run
// against the real ParentProfile.swift).
//
// Run with: a test target that includes App/ sources + SafeFrameParentKit (the coordinator
// wires this up; the app target itself has no test bundle in project.yml) — the same wiring
// Sos2UiTests.swift documents. These tests were NOT run as part of the app build, because no such
// target exists and project.yml must not be edited for this change.

final class ParentProfileTests: XCTestCase {

    func testCleanedNameTrimsAndCollapsesWhitespace() {
        XCTAssertEqual(ParentProfile.cleanedName("  Kovács   Anna "), "Kovács Anna")
        XCTAssertEqual(ParentProfile.cleanedName("Kovács Anna"), "Kovács Anna")
    }

    func testCleanedNameStripsControlCharacters() {
        // Newlines and tabs become spaces, then collapse — one line always.
        XCTAssertEqual(ParentProfile.cleanedName("Kovács\nAnna\t"), "Kovács Anna")
        XCTAssertEqual(ParentProfile.cleanedName("a\u{0000}b"), "a b")
    }

    func testCleanedNameCapsAtThirtyCharacters() {
        XCTAssertEqual(ParentProfile.cleanedName(String(repeating: "a", count: 40)).count, 30)
        XCTAssertEqual(ParentProfile.cleanedName(String(repeating: "a", count: 30)).count, 30)
        XCTAssertEqual(ParentProfile.cleanedName(String(repeating: "a", count: 31)).count, 30)
        XCTAssertEqual(ParentProfile.cleanedName(String(repeating: "a", count: 40)).count, SosRules.maxAliasChars)
    }

    func testCleanedNameEmptyBlankOrNilIsEmpty() {
        XCTAssertEqual(ParentProfile.cleanedName(""), "")
        XCTAssertEqual(ParentProfile.cleanedName("   "), "")
        XCTAssertEqual(ParentProfile.cleanedName("\n\t"), "")
        XCTAssertEqual(ParentProfile.cleanedName(nil), "")
    }

    func testCleanedNameKeepsHungarianCharacters() {
        XCTAssertEqual(ParentProfile.cleanedName("Kovács Árvíztűrő"), "Kovács Árvíztűrő")
    }
}
