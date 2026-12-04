import Foundation
import XCTest
@testable import SafeFrameParentKit

/// iOS parent 1.5.0 (Android 2.18.0, relay 1.14.0): several children on one iPhone, one family each,
/// and the optional Google restore. docs/PAIRING_PROTOCOL.md §3 "Several children", "Restore with Google".
final class SeveralChildrenTests: XCTestCase {
    let base = URL(string: "https://relay.test")!

    // MARK: Household (same cases as Android core HouseholdTest)

    func testHouseholdKeepsOrderAndTheFirstChildsStorage() throws {
        var h = Household()
        XCTAssertNil(h.active)
        h = try XCTUnwrap(h.adding("f_anna"))
        h = try XCTUnwrap(h.adding("f_bence"))
        XCTAssertEqual(h.familyIds, ["f_anna", "f_bence"])
        XCTAssertEqual(h.active, "f_bence") // a new child is selected
        XCTAssertEqual(h.slot(of: "f_anna"), Household.primarySlot)
        XCTAssertEqual(h.slot(of: "f_bence"), "f_bence")
        XCTAssertEqual(h.adding("f_anna")?.familyIds, ["f_anna", "f_bence"]) // idempotent
        XCTAssertEqual(h.selecting("f_unknown"), h)
    }

    func testHouseholdIsFullAtEight() throws {
        var h = Household()
        for i in 0..<Household.maxChildren { h = try XCTUnwrap(h.adding("f_\(i)")) }
        XCTAssertTrue(h.isFull)
        XCTAssertNil(h.adding("f_9"))
    }

    func testRemovingTheFirstChildPromotesTheNext() throws {
        let h = try XCTUnwrap(Household().adding("f_anna")?.adding("f_bence")?.adding("f_cili"))
        XCTAssertEqual(h.promoted(by: "f_anna"), "f_bence")
        XCTAssertNil(h.promoted(by: "f_bence"))
        let r = h.removing("f_anna")
        XCTAssertEqual(r.primary, "f_bence")
        XCTAssertEqual(r.slot(of: "f_bence"), Household.primarySlot)
        XCTAssertEqual(r.active, "f_cili")
        let s = h.selecting("f_bence").removing("f_bence")
        XCTAssertEqual(s.active, "f_anna") // the selected one went: back to the first
    }

    func testSafeNameKeepsIdsAndGuardsOddOnes() {
        XCTAssertEqual(Household.safeName("f_Ab-9"), "f_Ab-9")
        XCTAssertEqual(Household.safeName("../x"), "___x")
    }

    func testANewChildStartsFromThisPhonesSettingsOnly() {
        var parent = ParentState()
        parent.childName = "Anna"
        parent.notify.onlyHigh = true
        parent.places = [Place(id: "home", name: "Otthon", latitude: 47.5, longitude: 19.0, radiusM: 150)]
        parent.signalsSeenAt = 5
        parent.familyChildren = 1
        let b = ParentState.forNewChild(from: parent)
        XCTAssertEqual(b.childName, "")
        XCTAssertTrue(b.notify.onlyHigh)
        XCTAssertEqual(b.places.map(\.id), ["home"])
        XCTAssertEqual(b.signalsSeenAt, 0)
        XCTAssertEqual(b.familyChildren, -1)
    }

    func testOldStateFilesDecodeWithoutTheChildCount() throws {
        let old = try JSONSerialization.data(withJSONObject: ["childName": "Anna"])
        let s = try JSONDecoder().decode(ParentState.self, from: old)
        XCTAssertEqual(s.childName, "Anna")
        XCTAssertEqual(s.familyChildren, -1)
        var t = s
        t.familyChildren = 2
        XCTAssertEqual(try JSONDecoder().decode(ParentState.self, from: JSONEncoder().encode(t)).familyChildren, 2)
    }

    // MARK: Pairing a second child

    private func invite(_ relay: FakeRelay, child: DeviceIdentity) throws -> PairingInvite {
        relay.childX25519 = child.x25519Public
        let key = Data(repeating: 9, count: 16)
        relay.pinVerifier = PinProof.verifier(pinKey: key, hash: PinProof.hash(pin: "2580", salt: relay.pinSalt, iterations: UInt32(relay.pinIter)))
        return try XCTUnwrap(PairingInvite.parse("safeframe://pair?sid=abc123&k=\(child.x25519Public)&c=012345&p=\(Base64URL.encode(key))"))
    }

    func testASecondChildGetsItsOwnFamilyAndKey() async throws {
        let relay = FakeRelay()
        relay.separateFamilies = true
        relay.claimFamilyId = "f_bence"
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        let inv = try invite(relay, child: child)
        let anna = FamilySecrets(familyId: "f_anna", familyKey: WireCrypto.randomBytes(32))
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: parent, transport: relay), existing: anna, newFamily: true)
        let ch = try await pairing.prepare(inv)
        XCTAssertTrue(ch.separateFamilies)
        _ = try await pairing.claim(inv, pin: "2580", now: 1)
        XCTAssertEqual(relay.claimBody["newFamily"] as? Bool, true)
        let childSide = try Pairing.secrets(own: child.agreement, peerX25519: parent.x25519Public, sid: "abc123")
        let sentKey = try Pairing.unwrap(pairKey: childSide.pairKey, wrapped: try XCTUnwrap(relay.claimBody["wrappedFamilyKey"] as? String))
        XCTAssertNotEqual(sentKey, anna.familyKey) // never the sibling's key
        relay.pairing = ["status": "confirmed"]
        let done = try await pairing.finish()
        XCTAssertEqual(done, FamilySecrets(familyId: "f_bence", familyKey: sentKey))
    }

    func testAnOlderRelayIsRefusedBeforeTheClaim() async throws {
        let relay = FakeRelay() // no separateFamilies: relay 1.13.0 or older
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        let inv = try invite(relay, child: child)
        let anna = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: parent, transport: relay), existing: anna, newFamily: true)
        do { _ = try await pairing.prepare(inv); XCTFail("paired a second child on an old relay") } catch {
            XCTAssertEqual(error as? PairingError, .relayTooOldForChildren)
        }
        XCTAssertTrue(relay.claimBody.isEmpty)
        // The first child pairs on an old relay as before (no family yet on this iPhone).
        let first = ParentPairing(api: RelayClient(baseURL: base, identity: parent, transport: relay), existing: nil, newFamily: true)
        _ = try await first.prepare(inv)
        _ = try await first.claim(inv, pin: "2580", now: 1)
        XCTAssertNotNil(relay.claimBody["wrappedFamilyKey"])
    }

    func testARelayThatAnswersWithTheSiblingsFamilyIsRefused() async throws {
        let relay = FakeRelay()
        relay.separateFamilies = true
        relay.claimFamilyId = "f_anna" // says it can, then joins the existing family
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        let inv = try invite(relay, child: child)
        let anna = FamilySecrets(familyId: "f_anna", familyKey: WireCrypto.randomBytes(32))
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: parent, transport: relay), existing: anna, newFamily: true)
        do { _ = try await pairing.claim(inv, pin: "2580", now: 1); XCTFail("joined the sibling's family") } catch {
            XCTAssertEqual(error as? PairingError, .relayTooOldForChildren)
        }
    }

    func testAChildWithAFamilySuppliesItsKey() async throws {
        // A second parent, or this iPhone pairing a child that already has another parent.
        let relay = FakeRelay()
        relay.separateFamilies = true
        relay.childHasFamily = true
        relay.childSuppliesKey = true
        relay.claimFamilyId = "f_cili"
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        let inv = try invite(relay, child: child)
        let anna = FamilySecrets(familyId: "f_anna", familyKey: WireCrypto.randomBytes(32))
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: parent, transport: relay), existing: anna, newFamily: true)
        _ = try await pairing.claim(inv, pin: "2580", now: 1)
        XCTAssertNil(relay.claimBody["wrappedFamilyKey"])
        let childSide = try Pairing.secrets(own: child.agreement, peerX25519: parent.x25519Public, sid: "abc123")
        let ciliKey = WireCrypto.randomBytes(32)
        let wrapped = try Pairing.wrap(pairKey: childSide.pairKey, familyKey: ciliKey, sid: "abc123", sender: "child", now: 2)
        relay.pairing = ["status": "confirmed", "wrappedKeyFromChild": wrapped]
        let done = try await pairing.finish()
        XCTAssertEqual(done, FamilySecrets(familyId: "f_cili", familyKey: ciliKey))
    }

    func testTheOldCallStaysTheOldBody() async throws {
        let relay = FakeRelay()
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        let inv = try invite(relay, child: child)
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: parent, transport: relay), existing: nil)
        _ = try await pairing.claim(inv, pin: "2580", now: 1)
        XCTAssertNil(relay.claimBody["newFamily"])
    }

    func testTheEngineCountsTheChildrenInTheFamily() async throws {
        let relay = FakeRelay()
        let parent = DeviceIdentity.generate()
        relay.members = [parent.deviceId, "kid1", "kid2"]
        relay.roles = [parent.deviceId: "PARENT", "kid1": "CHILD", "kid2": "CHILD"]
        let secrets = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))
        let engine = SyncEngine(api: RelayClient(baseURL: base, identity: parent, transport: relay), secrets: { secrets }, store: MemorySyncStore())
        let before = await engine.childMembers
        XCTAssertEqual(before, -1)
        _ = try await engine.pull { _ in }
        let after = await engine.childMembers
        XCTAssertEqual(after, 2)
    }

    // MARK: Backup (docs/test-vectors/backup.json, same bytes as Kotlin)

    func testBackupVector() throws {
        let v = try json(repoFile("docs/test-vectors/backup.json"))
        func d(_ k: String) throws -> Data { try XCTUnwrap(Base64URL.decode(try XCTUnwrap(v[k] as? String))) }
        let iter = UInt32(try XCTUnwrap(v["iterations"] as? Int))
        let familyId = try XCTUnwrap(v["familyId"] as? String)
        let family = FamilySecrets(familyId: familyId, familyKey: try d("familyKey"))
        XCTAssertEqual(FamilyBackup.normalize(try XCTUnwrap(v["codeAsTyped"] as? String)), v["codeNormalized"] as? String)
        XCTAssertEqual(FamilyBackup.display(try XCTUnwrap(v["codeNormalized"] as? String)), v["codeDisplay"] as? String)
        let key = try FamilyBackup.sealingKey(code: try XCTUnwrap(v["codeAsTyped"] as? String), iterations: iter, salt: try d("salt"))
        XCTAssertEqual(key.key, try d("derivedKey"))
        let blob = try FamilyBackup.seal(key: key, family: family, nonce: try d("nonce"))
        XCTAssertEqual(blob, v["blob"] as? String)
        XCTAssertEqual(try FamilyBackup.open(code: "k7qm2xra9dpv", familyId: familyId, blob: blob), family)
        XCTAssertEqual(Base64URL.encode(FamilyBackup.proof(familyKey: family.familyKey)), v["proof"] as? String)
        XCTAssertEqual(FamilyBackup.verifier(familyKey: family.familyKey), v["verifier"] as? String)
        XCTAssertThrowsError(try FamilyBackup.open(code: "K7QM2XRA9DPW", familyId: familyId, blob: blob)) { XCTAssertTrue($0 is FamilyBackup.WrongCode) }
        XCTAssertThrowsError(try FamilyBackup.open(code: "K7QM2XRA9DPV", familyId: "f_other", blob: blob)) { XCTAssertTrue($0 is FamilyBackup.WrongCode) }
    }

    func testOneCodeOpensEveryChildsBackup() throws {
        let key = try FamilyBackup.sealingKey(code: "K7QM-2XRA-9DPV", iterations: 1000, salt: Data(repeating: 1, count: 16))
        let anna = FamilySecrets(familyId: "f_anna", familyKey: WireCrypto.randomBytes(32))
        let bence = FamilySecrets(familyId: "f_bence", familyKey: WireCrypto.randomBytes(32))
        let other = try FamilyBackup.seal(code: "0000-1111-2222", family: FamilySecrets(familyId: "f_x", familyKey: WireCrypto.randomBytes(32)), iterations: 1000)
        let opened = try FamilyBackup.openAll(code: "k7qm 2xra 9dpv", blobs: [
            ("f_anna", try FamilyBackup.seal(key: key, family: anna)),
            ("f_x", other),
            ("f_bence", try FamilyBackup.seal(key: key, family: bence)),
            ("f_junk", "not-a-blob")
        ])
        XCTAssertEqual(opened.map(\.secrets), [anna, bence])
        XCTAssertEqual(opened.first?.key, key)
        XCTAssertThrowsError(try FamilyBackup.openAll(code: "ZZZZ-ZZZZ-ZZZZ", blobs: [("f_anna", try FamilyBackup.seal(key: key, family: anna))])) {
            XCTAssertTrue($0 is FamilyBackup.WrongCode)
        }
    }

    func testSealingKeyKeepsItsShapeInTheKeychain() throws {
        let key = FamilyBackup.SealingKey(key: Data(repeating: 7, count: 32), salt: Data(repeating: 8, count: 16), iterations: 600_000)
        let data = try JSONEncoder().encode(key)
        let o = try json(data)
        XCTAssertEqual(Set(o.keys), ["k", "s", "i"])
        XCTAssertEqual(try JSONDecoder().decode(FamilyBackup.SealingKey.self, from: data), key)
    }

    func testNewCodesNormalize() {
        for _ in 0..<20 {
            let c = FamilyBackup.newCode()
            XCTAssertEqual(FamilyBackup.normalize(FamilyBackup.display(c)), c)
        }
        XCTAssertNil(FamilyBackup.normalize("abc"))
    }

    // MARK: Google sign-in without the SDK

    func testGoogleClientIdAndRedirect() throws {
        XCTAssertNil(GoogleOAuth(clientId: ""))
        XCTAssertNil(GoogleOAuth(clientId: nil))
        XCTAssertNil(GoogleOAuth(clientId: "$(GOOGLE_IOS_CLIENT_ID)")) // an unset build setting
        let g = try XCTUnwrap(GoogleOAuth(clientId: " 1234-abc.apps.googleusercontent.com "))
        XCTAssertEqual(g.callbackScheme, "com.googleusercontent.apps.1234-abc")
        XCTAssertEqual(g.redirectURI, "com.googleusercontent.apps.1234-abc:/oauth2redirect")
    }

    func testPkceMatchesRfc7636() {
        XCTAssertEqual(GoogleOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"), "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
        XCTAssertEqual(GoogleOAuth.newVerifier().count, 43)
    }

    func testAuthorizationUrlAsksForOpenIdOnly() throws {
        let g = try XCTUnwrap(GoogleOAuth(clientId: "1234-abc.apps.googleusercontent.com"))
        let a = g.attempt(verifier: "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk", state: "st8")
        let items = try XCTUnwrap(URLComponents(url: a.url, resolvingAgainstBaseURL: false)?.queryItems)
        func q(_ n: String) -> String? { items.first { $0.name == n }?.value }
        XCTAssertEqual(a.url.host, "accounts.google.com")
        XCTAssertEqual(q("scope"), "openid")
        XCTAssertEqual(q("response_type"), "code")
        XCTAssertEqual(q("code_challenge"), "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
        XCTAssertEqual(q("code_challenge_method"), "S256")
        XCTAssertEqual(q("state"), "st8")
        XCTAssertEqual(q("redirect_uri"), g.redirectURI)
        XCTAssertNil(q("client_secret"))
    }

    func testCallbackChecksTheState() throws {
        let g = try XCTUnwrap(GoogleOAuth(clientId: "1234-abc.apps.googleusercontent.com"))
        let a = g.attempt(state: "st8")
        XCTAssertEqual(try g.code(from: URL(string: "\(g.redirectURI)?state=st8&code=4/abc")!, attempt: a), "4/abc")
        XCTAssertThrowsError(try g.code(from: URL(string: "\(g.redirectURI)?state=evil&code=4/abc")!, attempt: a)) {
            XCTAssertEqual($0 as? GoogleOAuth.SignInError, .stateMismatch)
        }
        XCTAssertThrowsError(try g.code(from: URL(string: "\(g.redirectURI)?error=access_denied&state=st8")!, attempt: a)) {
            XCTAssertEqual($0 as? GoogleOAuth.SignInError, .cancelled)
        }
    }

    func testCodeExchangeSendsTheVerifierAndReturnsTheIdToken() async throws {
        final class Token: HTTPTransport, @unchecked Sendable {
            var body = ""
            var contentType = ""
            func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
                self.body = String(data: body ?? Data(), encoding: .utf8) ?? ""
                contentType = headers["content-type"] ?? ""
                return HTTPResponse(status: 200, body: try JSONSerialization.data(withJSONObject: ["id_token": "aaa.bbb.ccc", "access_token": "x"]))
            }
        }
        let g = try XCTUnwrap(GoogleOAuth(clientId: "1234-abc.apps.googleusercontent.com"))
        let a = g.attempt(verifier: "v3r1f13r", state: "s")
        let t = Token()
        let id = try await g.exchange(code: "4/a b", attempt: a, transport: t)
        XCTAssertEqual(id, "aaa.bbb.ccc")
        XCTAssertEqual(t.contentType, "application/x-www-form-urlencoded")
        XCTAssertTrue(t.body.contains("code_verifier=v3r1f13r"))
        XCTAssertTrue(t.body.contains("code=4%2Fa%20b"))
        XCTAssertTrue(t.body.contains("grant_type=authorization_code"))
        XCTAssertFalse(t.body.contains("secret"))
        XCTAssertThrowsError(try GoogleOAuth.idToken(from: HTTPResponse(status: 400, body: Data("{\"error\":\"invalid_grant\"}".utf8)))) {
            XCTAssertEqual($0 as? GoogleOAuth.SignInError, .google("invalid_grant"))
        }
    }
}
