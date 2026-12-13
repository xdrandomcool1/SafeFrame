import XCTest
@testable import SafeFrameParentKit

/// Mirrors Android `app/tests/unit/ui/SignalGuideTest.kt` (3.0.0).
final class SignalGuideTests: XCTestCase {
    func testEveryCategoryHasAGuide() {
        for c in SignalCategory.allCases {
            let g = SignalGuide.of(c)
            XCTAssertFalse(g.what.isEmpty, "\(c) what")
            XCTAssertFalse(g.ask.isEmpty, "\(c) ask")
            XCTAssertTrue((2...3).contains(g.steps.count), "\(c) has \(g.steps.count) steps")
            XCTAssertTrue(g.steps.allSatisfy { !$0.isEmpty }, "\(c) blank step")
        }
    }

    func testTheGuideNeverPretendsToKnowTheContent() {
        for c in SignalCategory.allCases {
            let g = SignalGuide.of(c)
            for text in [g.what, g.ask] + g.steps {
                XCTAssertFalse(text.contains("%"), "\(c): \(text)")
                XCTAssertFalse(text.contains("\\("), "\(c): \(text)")
            }
        }
    }

    func testSameTextAsAndroid() {
        // One sentence per kind, copied from Android res/values/strings_v300.xml.
        XCTAssertEqual(SignalGuide.of(.sos).steps.first, "Hívd fel most.")
        XCTAssertEqual(SignalGuide.of(.selfHarm).steps.last, "Ha veszélyt érzel, hívd a 112-t. Tanácsért a Kék Vonal (116-111) szülőknek is ingyen hívható.")
        XCTAssertEqual(SignalGuide.footer, "A SafeFrame csak a témát és az időpontot küldi el, az üzenetet és a képet soha.")
    }
}
