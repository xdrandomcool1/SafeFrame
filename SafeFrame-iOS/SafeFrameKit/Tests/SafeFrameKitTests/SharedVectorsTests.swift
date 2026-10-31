import Foundation
import XCTest
@testable import SafeFrameKit

/// Repo root, found from this file: Tests/SafeFrameKitTests → SafeFrameKit → SafeFrame-iOS → repo.
func repoFile(_ relative: String, from file: String = #filePath) throws -> Data {
    var dir = URL(fileURLWithPath: file).deletingLastPathComponent()
    for _ in 0..<6 {
        let candidate = dir.appendingPathComponent(relative)
        if FileManager.default.fileExists(atPath: candidate.path) { return try Data(contentsOf: candidate) }
        dir.deleteLastPathComponent()
    }
    throw XCTSkip("\(relative) not found above \(file)")
}

func json(_ data: Data) throws -> [String: Any] { try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any]) }

/// docs/test-vectors/text-risk.json — the Kotlin suite runs the same file.
final class TextRiskVectorsTests: XCTestCase {
    let classifier = LexiconTextRiskClassifier()

    func testNormalizeVectors() throws {
        let v = try json(repoFile("docs/test-vectors/text-risk.json"))
        for c in try XCTUnwrap(v["normalize"] as? [[String: String]]) {
            XCTAssertEqual(TextNormalizer.normalize(c["input"]!), c["expected"]!, c["input"]!)
        }
    }

    func testRiskVectors() throws {
        let v = try json(repoFile("docs/test-vectors/text-risk.json"))
        let cases = try XCTUnwrap(v["risk"] as? [[String: String]])
        XCTAssertFalse(cases.isEmpty)
        for c in cases {
            let text = c["text"]!
            let r = classifier.classify(text)
            XCTAssertEqual(r.category, RiskCategory(rawValue: c["category"]!), "category for \"\(text)\"")
            let atLeast: RiskLevel = c["atLeast"] == "HIGH" ? .high : c["atLeast"] == "MEDIUM" ? .medium : .low
            XCTAssertGreaterThanOrEqual(r.level, atLeast, "level for \"\(text)\" was \(r.level)")
        }
    }

    func testNoNudgeVectors() throws {
        let v = try json(repoFile("docs/test-vectors/text-risk.json"))
        for text in try XCTUnwrap(v["noNudge"] as? [String]) {
            XCTAssertFalse(classifier.classify(text).shouldNudge, "\"\(text)\" should not nudge")
        }
    }

    func testEmptyAndLongInputs() {
        XCTAssertEqual(classifier.classify("").level, .none)
        let long = String(repeating: "szia ", count: 1000) + "meg akarok halni"
        XCTAssertEqual(classifier.classify(long).category, .selfHarm)
    }
}

/// docs/test-vectors/envelope.json — byte-identical with the Kotlin and TypeScript encoders.
final class EnvelopeContractTests: XCTestCase {
    private func d(_ s: Any?) throws -> Data { try XCTUnwrap(Base64URL.decode(try XCTUnwrap(s as? String))) }

    func testDeviceIdAndSigningKey() throws {
        let id = try XCTUnwrap(try json(repoFile("docs/test-vectors/envelope.json"))["identity"] as? [String: Any])
        let key = try WireCrypto.SigningKey(seed: try d(id["ed25519Seed"]))
        XCTAssertEqual(Base64URL.encode(key.publicKey), id["ed25519Public"] as? String)
        XCTAssertEqual(WireCrypto.deviceId(ed25519Public: key.publicKey), id["deviceId"] as? String)
    }

    func testPairingAgreementAndSas() throws {
        let p = try XCTUnwrap(try json(repoFile("docs/test-vectors/envelope.json"))["pairing"] as? [String: Any])
        let child = try WireCrypto.AgreementKey(privateKey: try d(p["childX25519Private"]))
        let parent = try WireCrypto.AgreementKey(privateKey: try d(p["parentX25519Private"]))
        XCTAssertEqual(Base64URL.encode(child.publicKey), p["childX25519Public"] as? String)
        XCTAssertEqual(Base64URL.encode(parent.publicKey), p["parentX25519Public"] as? String)
        let shared = try child.sharedSecret(peerPublic: parent.publicKey)
        XCTAssertEqual(shared, try parent.sharedSecret(peerPublic: child.publicKey))
        XCTAssertEqual(Base64URL.encode(shared), p["sharedSecret"] as? String)
        let sid = try XCTUnwrap(p["sid"] as? String)
        XCTAssertEqual(Base64URL.encode(WireCrypto.pairKey(shared: shared, sid: sid)), p["pairKey"] as? String)
        let sas = WireCrypto.sasIndices(shared: shared, sid: sid)
        XCTAssertEqual(sas, p["sasIndices"] as? [Int])
        XCTAssertEqual(sas.map { WireCrypto.sasEmoji[$0] }.joined(), p["sasEmoji"] as? String)
    }

    func testSealIsByteIdenticalAndOpens() throws {
        let e = try XCTUnwrap(try json(repoFile("docs/test-vectors/envelope.json"))["envelope"] as? [String: Any])
        let h = try XCTUnwrap(e["header"] as? [String: Any])
        let header = WireCrypto.Header(familyId: h["familyId"] as! String, sender: h["sender"] as! String,
                                       id: h["id"] as! String, ts: (h["ts"] as! NSNumber).int64Value)
        let key = try d(e["familyKey"])
        let plaintext = try XCTUnwrap(e["plaintext"] as? String)
        let sealed = try WireCrypto.seal(key: key, header: header, plaintext: Data(plaintext.utf8), nonce: try d(e["nonce"]))
        let expected = try JSONDecoder().decode(WireCrypto.Envelope.self, from: JSONSerialization.data(withJSONObject: e["expected"]!))
        XCTAssertEqual(sealed, expected)
        XCTAssertEqual(String(decoding: try WireCrypto.open(key: key, envelope: expected), as: UTF8.self), plaintext)

        var tampered = expected
        tampered.ts += 1
        XCTAssertThrowsError(try WireCrypto.open(key: key, envelope: tampered))
        tampered = expected
        tampered.sender = "AAAAAAAAAAAAAAAAAAAAAA"
        XCTAssertThrowsError(try WireCrypto.open(key: key, envelope: tampered))
    }

    func testWrappedFamilyKeyOpensWithPairKey() throws {
        let v = try json(repoFile("docs/test-vectors/envelope.json"))
        let w = try XCTUnwrap(v["wrappedFamilyKey"] as? [String: Any])
        let env = try JSONDecoder().decode(WireCrypto.Envelope.self, from: JSONSerialization.data(withJSONObject: w["expected"]!))
        let familyKey = try WireCrypto.open(key: try d(w["pairKey"]), envelope: env)
        XCTAssertEqual(Base64URL.encode(familyKey), (v["envelope"] as? [String: Any])?["familyKey"] as? String)
    }

    func testCanonicalRequestAndSignature() throws {
        let v = try json(repoFile("docs/test-vectors/envelope.json"))
        let r = try XCTUnwrap(v["signedRequest"] as? [String: String])
        let canonical = WireCrypto.canonicalRequest(method: r["method"]!, pathAndQuery: r["path"]!, timestamp: r["timestamp"]!,
                                                    nonce: r["nonce"]!, body: Data(r["body"]!.utf8))
        XCTAssertEqual(canonical, r["canonical"])
        let id = try XCTUnwrap(v["identity"] as? [String: Any])
        let key = try WireCrypto.SigningKey(seed: try d(id["ed25519Seed"]))
        // The fixture signature (from the TS/Kotlin side) must verify here.
        XCTAssertTrue(WireCrypto.verify(ed25519Public: key.publicKey, message: Data(canonical.utf8), signature: try d(r["signature"])))
        let own = try key.sign(Data(canonical.utf8))
        XCTAssertTrue(WireCrypto.verify(ed25519Public: key.publicKey, message: Data(canonical.utf8), signature: own))
        XCTAssertFalse(WireCrypto.verify(ed25519Public: key.publicKey, message: Data((canonical + "x").utf8), signature: own))
        #if !canImport(CryptoKit)
        // swift-crypto (BoringSSL) signs deterministically like Node and BouncyCastle;
        // CryptoKit adds randomness, so the byte comparison only runs off Apple platforms.
        XCTAssertEqual(Base64URL.encode(own), r["signature"])
        #endif
    }
}
