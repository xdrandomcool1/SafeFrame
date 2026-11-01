import Foundation
import XCTest
import SafeFrameKit
@testable import SafeFrameSync

/// docs/test-vectors/backup.json — the Kotlin suite checks the same bytes.
final class FamilyBackupTests: XCTestCase {
    private func vector(file: String = #filePath) throws -> [String: Any] {
        var dir = URL(fileURLWithPath: file).deletingLastPathComponent()
        for _ in 0..<6 {
            let candidate = dir.appendingPathComponent("docs/test-vectors/backup.json")
            if FileManager.default.fileExists(atPath: candidate.path) {
                return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: candidate)) as? [String: Any])
            }
            dir.deleteLastPathComponent()
        }
        throw XCTSkip("backup.json not found")
    }

    func testCodeNormalisation() throws {
        let v = try vector()
        XCTAssertEqual(FamilyBackup.normalize(v["codeAsTyped"] as! String), v["codeNormalized"] as? String)
        XCTAssertEqual(FamilyBackup.display(v["codeNormalized"] as! String), v["codeDisplay"] as? String)
        XCTAssertEqual(FamilyBackup.normalize("oOiL-abcd-efgh"), "0011ABCDEFGH")
        XCTAssertNil(FamilyBackup.normalize("K7QM-2XRA-9DPU"))
        for _ in 0..<20 {
            let code = FamilyBackup.newCode()
            XCTAssertEqual(FamilyBackup.normalize(code), code)
        }
    }

    func testDerivedKeyAndSealMatchTheVector() throws {
        let v = try vector()
        let salt = try XCTUnwrap(Base64URL.decode(v["salt"] as! String))
        let iterations = v["iterations"] as! Int
        XCTAssertEqual(Base64URL.encode(FamilyBackup.derive(v["codeNormalized"] as! String, salt: salt, iterations: iterations)),
                       v["derivedKey"] as? String)
        let family = FamilySecrets(familyId: v["familyId"] as! String, familyKey: try XCTUnwrap(Base64URL.decode(v["familyKey"] as! String)))
        let blob = try FamilyBackup.seal(code: v["codeDisplay"] as! String, family: family, iterations: iterations,
                                         salt: salt, nonce: try XCTUnwrap(Base64URL.decode(v["nonce"] as! String)))
        let inner = try XCTUnwrap(JSONSerialization.jsonObject(with: try XCTUnwrap(Base64URL.decode(blob))) as? [String: Any])
        XCTAssertEqual(inner["ct"] as? String, v["ct"] as? String)
    }

    func testOpensTheVectorBlobAndRejectsWrongCode() throws {
        let v = try vector()
        let opened = try FamilyBackup.open(code: v["codeAsTyped"] as! String, familyId: v["familyId"] as! String, blob: v["blob"] as! String)
        XCTAssertEqual(Base64URL.encode(opened.familyKey), v["familyKey"] as? String)
        XCTAssertThrowsError(try FamilyBackup.open(code: "K7QM-2XRA-9DPW", familyId: v["familyId"] as! String, blob: v["blob"] as! String)) {
            XCTAssertTrue($0 is FamilyBackup.WrongCode)
        }
    }

    func testProofAndVerifier() throws {
        let v = try vector()
        let key = try XCTUnwrap(Base64URL.decode(v["familyKey"] as! String))
        XCTAssertEqual(Base64URL.encode(FamilyBackup.proof(familyKey: key)), v["proof"] as? String)
        XCTAssertEqual(FamilyBackup.verifier(familyKey: key), v["verifier"] as? String)
    }
}
