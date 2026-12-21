import Foundation
import XCTest
@testable import SafeFrameParentKit

/// 4.1.0 dispatcher invite (docs/PAIRING_PROTOCOL.md §11a), against
/// docs/test-vectors/dispatcher-invite.json. DEMO ONLY: the dispatcher is simulated.
final class DispatcherInviteTests: XCTestCase {

    func vectors() throws -> JSONBody { JSONBody(try json(try repoFile("docs/test-vectors/dispatcher-invite.json"))) }

    func b(_ s: String?) throws -> Data { try XCTUnwrap(s.flatMap(Base64URL.decode)) }

    // MARK: Link

    func testParsesTheVectorLink() throws {
        let v = try vectors()
        let inv = try XCTUnwrap(v.object("invite"))
        let parsed = try DispatcherInvite.parse(try XCTUnwrap(inv.string("link")), now: 1_761_900_000_000, allowLocalHttp: false).get()
        XCTAssertEqual(parsed.baseUrl.absoluteString, inv.string("baseUrl"))
        XCTAssertEqual(parsed.dispatcherDeviceId, inv.string("dispatcherDeviceId"))
        XCTAssertEqual(parsed.dispatcherX25519, inv.string("dispatcherX25519Public"))
        XCTAssertEqual(parsed.inviteId, inv.string("inviteId"))
        XCTAssertEqual(parsed.inviteSecret, inv.string("inviteSecret"))
        XCTAssertEqual(parsed.expiresAt, inv.int64("expiresAt"))
        XCTAssertTrue(DispatcherInvite.looksLikeInvite(try XCTUnwrap(inv.string("link"))))
        XCTAssertFalse(DispatcherInvite.looksLikeInvite("safeframe://pair?sid=x"))
    }

    func testRefusesAnExpiredLink() throws {
        let link = try XCTUnwrap(try vectors().object("invite")?.string("link"))
        XCTAssertEqual(DispatcherInvite.parse(link, now: 1_761_900_900_000, allowLocalHttp: false), .failure(.expired))
        XCTAssertEqual(DispatcherInvite.parse(link, now: 1_761_900_999_999, allowLocalHttp: true), .failure(.expired))
    }

    func testRefusesMissingOrMalformedFields() throws {
        let link = try XCTUnwrap(try vectors().object("invite")?.string("link"))
        let now: Int64 = 1_761_900_000_000
        for name in ["u", "d", "k", "i", "s", "e"] {
            var c = try XCTUnwrap(URLComponents(string: link))
            c.queryItems = c.queryItems?.filter { $0.name != name }
            XCTAssertEqual(DispatcherInvite.parse(c.string!, now: now, allowLocalHttp: false), .failure(.badField(name)), name)
        }
        // A 31-byte key, a 15-byte invite id.
        var c = try XCTUnwrap(URLComponents(string: link))
        c.queryItems = c.queryItems?.map { $0.name == "k" ? URLQueryItem(name: "k", value: Base64URL.encode(Data(count: 31))) : $0 }
        XCTAssertEqual(DispatcherInvite.parse(c.string!, now: now, allowLocalHttp: false), .failure(.badField("k")))
        c = try XCTUnwrap(URLComponents(string: link))
        c.queryItems = c.queryItems?.map { $0.name == "i" ? URLQueryItem(name: "i", value: Base64URL.encode(Data(count: 15))) : $0 }
        XCTAssertEqual(DispatcherInvite.parse(c.string!, now: now, allowLocalHttp: false), .failure(.badField("i")))
        XCTAssertEqual(DispatcherInvite.parse("safeframe://pair?sid=1", now: now, allowLocalHttp: false), .failure(.notDispatcherLink))
        XCTAssertEqual(DispatcherInvite.parse("https://dispatch.example.test", now: now, allowLocalHttp: false), .failure(.notDispatcherLink))
    }

    func testHttpsOnlyExceptLocalHostsInDebug() throws {
        let link = try XCTUnwrap(try vectors().object("invite")?.string("link"))
        let now: Int64 = 1_761_900_000_000
        func with(_ base: String) throws -> String {
            var c = try XCTUnwrap(URLComponents(string: link))
            c.queryItems = c.queryItems?.map { $0.name == "u" ? URLQueryItem(name: "u", value: Base64URL.encode(Data(base.utf8))) : $0 }
            return c.string!
        }
        XCTAssertEqual(DispatcherInvite.parse(try with("http://dispatch.example.test"), now: now, allowLocalHttp: true), .failure(.insecureBaseUrl))
        XCTAssertEqual(DispatcherInvite.parse(try with("http://localhost:8080"), now: now, allowLocalHttp: false), .failure(.insecureBaseUrl))
        XCTAssertEqual(DispatcherInvite.parse(try with("ftp://dispatch.example.test"), now: now, allowLocalHttp: true), .failure(.insecureBaseUrl))
        for local in ["http://localhost:8080", "http://127.0.0.1:3000", "http://10.0.2.2:8080"] {
            XCTAssertEqual(try DispatcherInvite.parse(try with(local), now: now, allowLocalHttp: true).get().baseUrl.absoluteString, local)
        }
        XCTAssertEqual(DispatcherInvite.parse(try with("not a url"), now: now, allowLocalHttp: true), .failure(.badField("u")))
    }

    // MARK: Crypto and body

    func testSharedSecretKeyAndWrappedKeyMatchTheVectors() throws {
        let v = try vectors()
        let parent = try WireCrypto.AgreementKey(privateKey: try b(v.object("parent")?.string("x25519Private")))
        XCTAssertEqual(Base64URL.encode(parent.publicKey), v.object("parent")?.string("x25519Public"))
        let dispatcherPub = try XCTUnwrap(v.object("invite")?.string("dispatcherX25519Public"))
        let shared = try parent.sharedSecret(peerPublic: try b(dispatcherPub))
        XCTAssertEqual(Base64URL.encode(shared), v.string("sharedSecret"))
        let inviteId = try XCTUnwrap(v.object("invite")?.string("inviteId"))
        let key = try DispatcherJoin.dispatcherKey(own: parent, dispatcherX25519: dispatcherPub, inviteId: inviteId)
        XCTAssertEqual(Base64URL.encode(key), v.string("dispatcherKey"))

        let want = try XCTUnwrap(v.object("wrappedFamilyKey"))
        let env = try DispatcherJoin.wrapFamilyKey(dispatcherKey: key, familyKey: try b(v.string("familyKey")), inviteId: inviteId,
                                                   sender: try XCTUnwrap(v.object("parent")?.string("deviceId")),
                                                   now: try XCTUnwrap(want.int64("ts")), nonce: try b(v.string("wrapNonce")))
        XCTAssertEqual(env.familyId, "dispatcher")
        XCTAssertEqual(env.id, want.string("id"))
        XCTAssertEqual(env.sender, want.string("sender"))
        XCTAssertEqual(env.nonce, want.string("nonce"))
        XCTAssertEqual(env.ct, want.string("ct"))
        // The dispatcher side opens it with its own private key.
        let dispatcher = try WireCrypto.AgreementKey(privateKey: try b(v.object("dispatcher")?.string("x25519Private")))
        let back = try DispatcherJoin.dispatcherKey(own: dispatcher, dispatcherX25519: Base64URL.encode(parent.publicKey), inviteId: inviteId)
        XCTAssertEqual(try WireCrypto.open(key: back, envelope: env), try b(v.string("familyKey")))
    }

    func testJoinBodyMatchesTheVector() throws {
        let v = try vectors()
        let invite = try DispatcherInvite.parse(try XCTUnwrap(v.object("invite")?.string("link")), now: 1_761_900_000_000, allowLocalHttp: false).get()
        let parent = try WireCrypto.AgreementKey(privateKey: try b(v.object("parent")?.string("x25519Private")))
        let want = try XCTUnwrap(v.object("joinBody"))
        let key = try DispatcherJoin.dispatcherKey(own: parent, dispatcherX25519: invite.dispatcherX25519, inviteId: invite.inviteId)
        let env = try DispatcherJoin.wrapFamilyKey(dispatcherKey: key, familyKey: try b(v.string("familyKey")), inviteId: invite.inviteId,
                                                   sender: "CrYn_MaOujrogLx19bgpYm", now: 1_761_900_000_000, nonce: try b(v.string("wrapNonce")))
        let body = try DispatcherJoin.joinBody(invite: invite, familyId: "f_fixture", parentDeviceId: "CrYn_MaOujrogLx19bgpYm",
                                               parentX25519: Base64URL.encode(parent.publicKey), childName: "  Anna ", wrapped: env)
        let got = try JSONSerialization.data(withJSONObject: body, options: [.sortedKeys])
        let expect = try JSONSerialization.data(withJSONObject: want.raw, options: [.sortedKeys])
        XCTAssertEqual(String(data: got, encoding: .utf8), String(data: expect, encoding: .utf8))
    }

    func testChildNameIsCleanedAndDefaulted() {
        XCTAssertEqual(DispatcherJoin.cleanChildName(""), "A gyerek")
        XCTAssertEqual(DispatcherJoin.cleanChildName("  \n "), "A gyerek")
        XCTAssertEqual(DispatcherJoin.cleanChildName(String(repeating: "á", count: 60)).count, 40)
    }

    // MARK: Flow and rollback

    final class Recorder: HTTPTransport, @unchecked Sendable {
        let lock = NSLock()
        var calls: [(method: String, url: String, body: [String: Any], signed: Bool)] = []
        var addStatus = 201
        var addError = ""
        var joinStatus = 201
        var joinBody: [String: Any] = ["ok": true, "dispatcherName": "Demó Diszpécser"]
        func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
            lock.withLock {
                let obj = body.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] } ?? [:]
                calls.append((method, url.absoluteString, obj, headers["x-sf-signature"] != nil))
                if url.path.hasSuffix("/dispatcher"), method == "POST" {
                    return HTTPResponse(status: addStatus, body: try! JSONSerialization.data(withJSONObject: addStatus < 300 ? [:] : ["error": addError]))
                }
                if url.path.hasSuffix("/dispatcher"), method == "DELETE" { return HTTPResponse(status: 200, body: Data("{}".utf8)) }
                if url.path.hasSuffix("/bridge/join") {
                    return HTTPResponse(status: joinStatus, body: try! JSONSerialization.data(withJSONObject: joinBody))
                }
                return HTTPResponse(status: 404, body: Data("{}".utf8))
            }
        }
    }

    func setup(_ r: Recorder) throws -> (DispatcherInvite, RelayClient, DispatcherBridgeClient, FamilySecrets) {
        let v = try vectors()
        let invite = try DispatcherInvite.parse(try XCTUnwrap(v.object("invite")?.string("link")), now: 1_761_900_000_000, allowLocalHttp: false).get()
        let api = RelayClient(baseURL: URL(string: "https://relay.example.test")!, identity: .generate(), transport: r)
        return (invite, api, DispatcherBridgeClient(transport: r), FamilySecrets(familyId: "f_fixture", familyKey: try b(v.string("familyKey"))))
    }

    func testFlowAddsTheMemberThenJoins() async throws {
        let r = Recorder()
        let (invite, api, bridge, fam) = try setup(r)
        let link = try await DispatcherInviteFlow.run(invite: invite, family: fam, childName: "", api: api, bridge: bridge, now: 1_761_900_000_000)
        XCTAssertEqual(link.dispatcherName, "Demó Diszpécser")
        XCTAssertEqual(link.dispatcherDeviceId, invite.dispatcherDeviceId)
        XCTAssertEqual(r.calls.count, 2)
        XCTAssertEqual(r.calls[0].method, "POST")
        XCTAssertEqual(r.calls[0].url, "https://relay.example.test/families/f_fixture/dispatcher")
        XCTAssertEqual(r.calls[0].body["deviceId"] as? String, invite.dispatcherDeviceId)
        XCTAssertTrue(r.calls[0].signed)
        XCTAssertEqual(r.calls[1].url, "https://dispatch.example.test/api/dispatcher/bridge/join")
        XCTAssertFalse(r.calls[1].signed, "the bridge join is plain JSON")
        let body = JSONBody(r.calls[1].body)
        XCTAssertEqual(body.string("childName"), "A gyerek")
        XCTAssertEqual(body.string("parentDeviceId"), api.identity.deviceId)
        XCTAssertEqual(body.string("parentX25519"), api.identity.x25519Public)
        XCTAssertEqual(body.object("wrappedFamilyKey")?.string("familyId"), "dispatcher")
        XCTAssertEqual(body.object("wrappedFamilyKey")?.string("id"), invite.inviteId)
    }

    func testDispatcherExistsIsReportedWithoutJoining() async throws {
        let r = Recorder()
        r.addStatus = 409; r.addError = "dispatcher_exists"
        let (invite, api, bridge, fam) = try setup(r)
        do {
            _ = try await DispatcherInviteFlow.run(invite: invite, family: fam, childName: "Anna", api: api, bridge: bridge, now: 1_761_900_000_000)
            XCTFail("expected dispatcherExists")
        } catch let e as DispatcherInviteError {
            XCTAssertEqual(e, .dispatcherExists)
        }
        XCTAssertEqual(r.calls.count, 1)
    }

    func testFailedJoinRemovesTheMemberAgain() async throws {
        let r = Recorder()
        r.joinStatus = 410; r.joinBody = ["error": "invite_used"]
        let (invite, api, bridge, fam) = try setup(r)
        do {
            _ = try await DispatcherInviteFlow.run(invite: invite, family: fam, childName: "Anna", api: api, bridge: bridge, now: 1_761_900_000_000)
            XCTFail("expected join error")
        } catch let e as DispatcherInviteError {
            XCTAssertEqual(e, .join("invite_used"))
        }
        XCTAssertEqual(r.calls.map(\.method), ["POST", "POST", "DELETE"])
        XCTAssertEqual(r.calls[2].url, "https://relay.example.test/families/f_fixture/dispatcher")
        XCTAssertTrue(r.calls[2].signed)
    }

    func testExpiredInviteSendsNothing() async throws {
        let r = Recorder()
        let (invite, api, bridge, fam) = try setup(r)
        do {
            _ = try await DispatcherInviteFlow.run(invite: invite, family: fam, childName: "Anna", api: api, bridge: bridge, now: invite.expiresAt)
            XCTFail("expected expired")
        } catch let e as DispatcherInviteError {
            XCTAssertEqual(e, .expired)
        }
        XCTAssertTrue(r.calls.isEmpty)
    }

    func testRelayErrorOtherThanExistsDoesNotJoin() async throws {
        let r = Recorder()
        r.addStatus = 403; r.addError = "not_parent"
        let (invite, api, bridge, fam) = try setup(r)
        do {
            _ = try await DispatcherInviteFlow.run(invite: invite, family: fam, childName: "Anna", api: api, bridge: bridge, now: 1_761_900_000_000)
            XCTFail("expected relay error")
        } catch let e as DispatcherInviteError {
            XCTAssertEqual(e, .relay("not_parent"))
        }
        XCTAssertEqual(r.calls.count, 1)
    }

    // MARK: Local state

    func testDispatcherLinkPersistsInParentStateAndOldFilesDecode() throws {
        var s = ParentState()
        s.dispatcherLink = DispatcherLink(dispatcherName: "Demó", dispatcherDeviceId: "d", baseUrl: "https://x.test", invitedAt: 5)
        let back = try JSONDecoder().decode(ParentState.self, from: JSONEncoder().encode(s))
        XCTAssertEqual(back.dispatcherLink, s.dispatcherLink)
        let old = try JSONDecoder().decode(ParentState.self, from: Data("{\"childName\":\"Anna\"}".utf8))
        XCTAssertNil(old.dispatcherLink)
        XCTAssertNil(ParentState.forNewChild(from: s).dispatcherLink, "a new child never inherits a dispatcher")
    }
}
