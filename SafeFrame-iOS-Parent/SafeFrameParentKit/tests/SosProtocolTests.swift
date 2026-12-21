import Foundation
import XCTest
@testable import SafeFrameParentKit

/// 4.0 SOS 2.0 protocol foundation: validation, role rejection, dedup, conflicting primary
/// claims, expiry, resolution and legacy compatibility. Mirrors Android SosProtocolTest;
/// shared vectors in docs/test-vectors/sos2.json.
final class SosProtocolTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    let childId = "child-device-0001"
    let parentA = "parent-device-aaaa"
    let parentB = "parent-device-bbbb"

    // --- incident id validation ---

    func testIncidentIdMustBeUuid() {
        XCTAssertTrue(SosIncident.isValidId("a1b2c3d4-e5f6-7890-abcd-ef1234567890"))
        XCTAssertFalse(SosIncident.isValidId(nil))
        XCTAssertFalse(SosIncident.isValidId(""))
        XCTAssertFalse(SosIncident.isValidId("not-a-uuid"))
        XCTAssertFalse(SosIncident.isValidId("A1B2C3D4-E5F6-7890-ABCD-EF1234567890"))
        XCTAssertFalse(SosIncident.isValidId("a1b2c3d4e5f67890abcdef1234567890"))
    }

    // --- role checks ---

    func testOnlyChildCreatesAndResolves() {
        XCTAssertTrue(SosRules.canCreateIncident(role: .child))
        XCTAssertFalse(SosRules.canCreateIncident(role: .parent))
        XCTAssertTrue(SosRules.canResolveIncident(role: .child))
        XCTAssertFalse(SosRules.canResolveIncident(role: .parent))
    }

    func testOnlyParentRespondsClaimsAndSharesLocation() {
        XCTAssertTrue(SosRules.canRespond(role: .parent))
        XCTAssertFalse(SosRules.canRespond(role: .child))
        XCTAssertTrue(SosRules.canClaimPrimary(role: .parent))
        XCTAssertFalse(SosRules.canClaimPrimary(role: .child))
        XCTAssertTrue(SosRules.canShareLocation(role: .parent))
        XCTAssertFalse(SosRules.canShareLocation(role: .child))
    }

    func testBothRolesChat() {
        XCTAssertTrue(SosRules.canChat(role: .child))
        XCTAssertTrue(SosRules.canChat(role: .parent))
    }

    // --- alias / free text cleaning ---

    func testAliasIsCleanedAndNullable() {
        XCTAssertEqual(SosRules.cleanAlias("  Anyuka  "), "Anyuka")
        XCTAssertEqual(SosRules.cleanAlias("A\n\nB"), "A B")
        XCTAssertNil(SosRules.cleanAlias(nil))
        XCTAssertNil(SosRules.cleanAlias("   "))
        XCTAssertEqual(SosRules.cleanAlias(String(repeating: "x", count: 50))?.count, 30)
    }

    func testFreeTextIsCappedAt280() {
        let cleaned = SosRules.cleanFreeText(String(repeating: "y", count: 300))
        XCTAssertNotNil(cleaned)
        XCTAssertLessThanOrEqual(cleaned!.count, 280)
        XCTAssertNil(SosRules.cleanFreeText(nil))
        XCTAssertNil(SosRules.cleanFreeText("  "))
    }

    // --- parse validation ---

    func testParseIncidentRejectsBadInput() {
        XCTAssertNil(SosRules.parseIncident(id: nil, createdAt: now, senderId: childId, now: now))
        XCTAssertNil(SosRules.parseIncident(id: "bad", createdAt: now, senderId: childId, now: now))
        XCTAssertNil(SosRules.parseIncident(id: incidentId, createdAt: now, senderId: "", now: now))
        let ok = SosRules.parseIncident(id: incidentId, createdAt: now, senderId: childId, now: now)
        XCTAssertNotNil(ok)
        XCTAssertEqual(ok!.id, incidentId)
        XCTAssertEqual(ok!.createdBy, childId)
    }

    func testParseIncidentClampsFutureTimestamp() {
        let future = now + 10 * 60_000
        let inc = SosRules.parseIncident(id: incidentId, createdAt: future, senderId: childId, now: now)
        XCTAssertEqual(inc!.createdAt, now)
    }

    func testParseResponseRejectsUnknownResponse() {
        XCTAssertNil(SosRules.parseResponse(id: "e1", incidentId: incidentId, response: "MAYBE",
                                             senderId: parentA, alias: nil, atMillis: now, now: now))
        XCTAssertNil(SosRules.parseResponse(id: "e1", incidentId: "bad-id", response: "SEEN",
                                             senderId: parentA, alias: nil, atMillis: now, now: now))
        XCTAssertNil(SosRules.parseResponse(id: "   ", incidentId: incidentId, response: "SEEN",
                                             senderId: parentA, alias: nil, atMillis: now, now: now))
        XCTAssertNil(SosRules.parseResponse(id: "e1", incidentId: incidentId, response: "SEEN",
                                             senderId: " \t", alias: nil, atMillis: now, now: now))
        let ok = SosRules.parseResponse(id: "e1", incidentId: incidentId, response: "CAN_GO",
                                        senderId: parentA, alias: " Anyuka ", atMillis: now, now: now)
        XCTAssertNotNil(ok)
        XCTAssertEqual(ok!.response, .canGo)
        XCTAssertEqual(ok!.senderAlias, "Anyuka")
    }

    // --- dedup / idempotency ---

    func testDuplicateResponseIsIgnored() {
        let e1 = SosResponseEvent(id: "e1", incidentId: incidentId, senderId: parentA, response: .seen, atMillis: now)
        let list = SosRules.applyResponse([], e1)
        XCTAssertNotNil(list)
        XCTAssertEqual(list!.count, 1)
        XCTAssertNil(SosRules.applyResponse(list!, e1))
    }

    func testNewerResponseFromSameSenderReplacesOlder() {
        let e1 = SosResponseEvent(id: "e1", incidentId: incidentId, senderId: parentA, response: .seen, atMillis: now)
        let e2 = SosResponseEvent(id: "e2", incidentId: incidentId, senderId: parentA, response: .going, atMillis: now + 1000)
        var list = SosRules.applyResponse([], e1)!
        list = SosRules.applyResponse(list, e2)!
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].response, .going)
    }

    func testResponsesFromDifferentParentsCoexist() {
        let e1 = SosResponseEvent(id: "e1", incidentId: incidentId, senderId: parentA, response: .seen, atMillis: now)
        let e2 = SosResponseEvent(id: "e2", incidentId: incidentId, senderId: parentB, response: .canGo, atMillis: now + 1000)
        var list = SosRules.applyResponse([], e1)!
        list = SosRules.applyResponse(list, e2)!
        XCTAssertEqual(list.count, 2)
    }

    // --- conflicting primary claims ---

    func testCompetingClaimsCoexistWithoutOverwrite() {
        let c1 = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: parentA, claimantAlias: "Anyuka", claimedAt: now)
        let c2 = SosPrimaryClaim(id: "c2", incidentId: incidentId, claimantId: parentB, claimantAlias: "Apu", claimedAt: now + 1000)
        var list = SosRules.applyPrimaryClaim([], c1)!
        list = SosRules.applyPrimaryClaim(list, c2)!
        XCTAssertEqual(list.count, 2)
        XCTAssertEqual(list.filter { $0.status == .pending }.count, 2)
        XCTAssertEqual(list.filter { $0.status == .accepted }.count, 0)
    }

    func testParentHandoffViaSupersedesIdIsRejected() {
        // 4.0: sos_primary is claim-only. Any supersedesId is rejected at parse time.
        XCTAssertNil(SosRules.parsePrimaryClaim(id: "c2", incidentId: incidentId, claimantId: parentB,
                                                 alias: nil, claimedAt: now + 1000, supersedesId: "c1", now: now))
        XCTAssertNil(SosRules.parsePrimaryClaim(id: "  ", incidentId: incidentId, claimantId: parentB,
                                                 alias: nil, claimedAt: now + 1000, supersedesId: nil, now: now))
        // applyPrimaryClaim never marks ACCEPTED, even if the input object carries it.
        let c1 = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: parentA, claimedAt: now)
        var list = SosRules.applyPrimaryClaim([], c1)!
        let forged = SosPrimaryClaim(id: "c2", incidentId: incidentId, claimantId: parentB,
                                     claimedAt: now + 1000, status: .accepted, supersedesId: "c1")
        list = SosRules.applyPrimaryClaim(list, forged)!
        XCTAssertEqual(list.first { $0.id == "c2" }!.status, .pending)
        XCTAssertEqual(list.first { $0.id == "c1" }!.status, .pending)
        XCTAssertNil(list.first { $0.id == "c2" }!.supersedesId)
        XCTAssertEqual(list.filter { $0.status == .accepted }.count, 0)
    }

    func testAcceptClaimResolvesConflict() {
        let c1 = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: parentA, claimedAt: now)
        let c2 = SosPrimaryClaim(id: "c2", incidentId: incidentId, claimantId: parentB, claimedAt: now + 1000)
        var list = SosRules.applyPrimaryClaim([], c1)!
        list = SosRules.applyPrimaryClaim(list, c2)!
        let after = SosRules.acceptClaim(list, claimId: "c2", now: now + 2000)!
        XCTAssertEqual(after.first { $0.id == "c2" }!.status, .accepted)
        XCTAssertEqual(after.first { $0.id == "c1" }!.status, .withdrawn)
        XCTAssertNil(SosRules.acceptClaim(after, claimId: "c2", now: now + 3000))
        XCTAssertNil(SosRules.acceptClaim(after, claimId: "nope", now: now + 3000))
    }

    func testParsePrimaryAcceptValidation() {
        let ok = SosRules.parsePrimaryAccept(incidentId: incidentId, claimId: "claim-1", acceptedAt: now, now: now)
        XCTAssertNotNil(ok)
        XCTAssertEqual(ok!.0, incidentId)
        XCTAssertEqual(ok!.1, "claim-1")
        XCTAssertNil(SosRules.parsePrimaryAccept(incidentId: "bad-id", claimId: "claim-1", acceptedAt: now, now: now))
        XCTAssertNil(SosRules.parsePrimaryAccept(incidentId: nil, claimId: "claim-1", acceptedAt: now, now: now))
        XCTAssertNil(SosRules.parsePrimaryAccept(incidentId: incidentId, claimId: "", acceptedAt: now, now: now))
        XCTAssertNil(SosRules.parsePrimaryAccept(incidentId: incidentId, claimId: " \n", acceptedAt: now, now: now))
        XCTAssertNil(SosRules.parsePrimaryAccept(incidentId: incidentId, claimId: nil, acceptedAt: now, now: now))
        let future = SosRules.parsePrimaryAccept(incidentId: incidentId, claimId: "claim-1",
                                                  acceptedAt: now + 10 * 60_000, now: now)
        XCTAssertEqual(future!.2, now)
    }

    func testPrimaryAcceptRoleRequiresChild() {
        XCTAssertTrue(SosRules.senderRoleAllowedForSosType("sos_primary_accept", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_primary_accept", senderRole: SosRules.roleParent))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_primary_accept", senderRole: nil))
    }

    func testDuplicateClaimIsIgnored() {
        let c1 = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: parentA, claimedAt: now)
        let list = SosRules.applyPrimaryClaim([], c1)!
        XCTAssertNil(SosRules.applyPrimaryClaim(list, c1))
    }

    // --- location share expiry ---

    func testExpiredLocationShareIsRejected() {
        let share = SosLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                     latitude: 47.5, longitude: 19.0, accuracy: 10.0,
                                     atMillis: now - 1000, expiresAt: now - 500)
        XCTAssertTrue(share.isExpired(now: now))
        XCTAssertNil(SosRules.parseLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                                  lat: 47.5, lon: 19.0, accuracy: 10.0,
                                                  atMillis: now - 1000, expiresAt: now - 500, now: now))
    }

    func testStaleLocationShareIsRejected() {
        let oldAt = now - 15 * 60_000
        XCTAssertNil(SosRules.parseLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                                  lat: 47.5, lon: 19.0, accuracy: 10.0,
                                                  atMillis: oldAt, expiresAt: now + 3_600_000, now: now))
    }

    func testLocationShareTtlIsCapped() {
        let share = SosRules.parseLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                                 lat: 47.5, lon: 19.0, accuracy: 10.0,
                                                 atMillis: now, expiresAt: now + 99_000_000, now: now)
        XCTAssertNotNil(share)
        XCTAssertLessThanOrEqual(share!.expiresAt, now + SosLocationShare.maxTtlMs)
    }

    func testInvalidCoordinatesRejected() {
        XCTAssertNil(SosRules.parseLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                                  lat: 123.0, lon: 19.0, accuracy: 10.0,
                                                  atMillis: now, expiresAt: now + 60_000, now: now))
        XCTAssertNil(SosRules.parseLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                                  lat: 47.5, lon: 999.0, accuracy: 10.0,
                                                  atMillis: now, expiresAt: now + 60_000, now: now))
        XCTAssertNil(SosRules.parseLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                                  lat: 47.5, lon: 19.0, accuracy: -1.0,
                                                  atMillis: now, expiresAt: now + 60_000, now: now))
    }

    func testLocationNotAcceptedAfterResolve() {
        let share = SosLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                     latitude: 47.5, longitude: 19.0, accuracy: 10.0,
                                     atMillis: now, expiresAt: now + 60_000)
        XCTAssertNil(SosRules.applyLocationShare([], share, now: now, incidentActive: false))
        XCTAssertNotNil(SosRules.applyLocationShare([], share, now: now, incidentActive: true))
    }

    func testLatestLocationPerParentWins() {
        let l1 = SosLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                  latitude: 47.5, longitude: 19.0, accuracy: 10.0,
                                  atMillis: now, expiresAt: now + 60_000)
        let l2 = SosLocationShare(id: "l2", incidentId: incidentId, senderId: parentA,
                                  latitude: 47.6, longitude: 19.1, accuracy: 5.0,
                                  atMillis: now + 1000, expiresAt: now + 61_000)
        var list = SosRules.applyLocationShare([], l1, now: now, incidentActive: true)!
        list = SosRules.applyLocationShare(list, l2, now: now + 1000, incidentActive: true)!
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].id, "l2")
    }

    // --- chat ---

    func testQuickReplyRequiresKnownWire() {
        XCTAssertNil(SosRules.parseChat(id: "m1", incidentId: incidentId, senderId: parentA, alias: nil,
                                        kind: "QUICK_REPLY", text: "NONEXISTENT", atMillis: now, now: now, freeTextAllowed: false))
        let ok = SosRules.parseChat(id: "m1", incidentId: incidentId, senderId: parentA, alias: nil,
                                    kind: "QUICK_REPLY", text: "ON_MY_WAY", atMillis: now, now: now, freeTextAllowed: false)
        XCTAssertNotNil(ok)
        XCTAssertEqual(ok!.kind, .quickReply)
    }

    func testFreeTextRequiresCapability() {
        XCTAssertNil(SosRules.parseChat(id: "m1", incidentId: incidentId, senderId: parentA, alias: nil,
                                        kind: "FREE_TEXT", text: "hello", atMillis: now, now: now, freeTextAllowed: false))
        let ok = SosRules.parseChat(id: "m1", incidentId: incidentId, senderId: parentA, alias: nil,
                                    kind: "FREE_TEXT", text: "  hello   world  ", atMillis: now, now: now, freeTextAllowed: true)
        XCTAssertNotNil(ok)
        XCTAssertEqual(ok!.text, "hello world")
    }

    func testChatNotAcceptedAfterResolve() {
        let msg = SosRules.parseChat(id: "m1", incidentId: incidentId, senderId: parentA, alias: nil,
                                     kind: "QUICK_REPLY", text: "OK_SEEN", atMillis: now, now: now, freeTextAllowed: false)!
        XCTAssertNil(SosRules.applyChat([], msg, incidentActive: false))
        XCTAssertNotNil(SosRules.applyChat([], msg, incidentActive: true))
    }

    func testDuplicateChatIgnored() {
        let msg = SosRules.parseChat(id: "m1", incidentId: incidentId, senderId: parentA, alias: nil,
                                     kind: "QUICK_REPLY", text: "OK_SEEN", atMillis: now, now: now, freeTextAllowed: false)!
        let list = SosRules.applyChat([], msg, incidentActive: true)!
        XCTAssertNil(SosRules.applyChat(list, msg, incidentActive: true))
    }

    // --- resolution ---

    func testResolveIsIdempotent() {
        let inc = SosIncident(id: incidentId, createdBy: childId, createdAt: now)
        let resolved = SosRules.resolve(inc, resolvedBy: childId, now: now + 1000)
        XCTAssertEqual(resolved.status, .resolved)
        XCTAssertEqual(resolved.resolvedAt, now + 1000)
        let again = SosRules.resolve(resolved, resolvedBy: childId, now: now + 2000)
        XCTAssertEqual(again.status, .resolved)
        XCTAssertEqual(again.resolvedAt, now + 1000)
    }

    func testClosedIncidentHidesItsLegacySosSignal() {
        let open = SosIncidentState(incident: SosIncident(id: "aaaaaaaa-0000-0000-0000-000000000011", createdBy: childId, createdAt: now))
        let closed = SosRules.close(open, resolvedBy: childId, now: now + 60_000)
        XCTAssertTrue(SosRules.signalClosed(atMillis: now, incidents: [closed]))
        XCTAssertFalse(SosRules.signalClosed(atMillis: now, incidents: [open]))
        // No incident (an older child) or one far from the signal: the signal stays.
        XCTAssertFalse(SosRules.signalClosed(atMillis: now, incidents: []))
        XCTAssertFalse(SosRules.signalClosed(atMillis: now + 10 * 60_000, incidents: [closed]))
    }

    func testResolvedIncidentsArePrunedAfterRetention() {
        let active = SosIncidentState(incident: SosIncident(id: "aaaaaaaa-0000-0000-0000-000000000001", createdBy: childId, createdAt: now))
        let resolvedRecent = SosIncidentState(incident: SosIncident(id: "aaaaaaaa-0000-0000-0000-000000000002", createdBy: childId,
            createdAt: now - 1000, status: .resolved, resolvedAt: now - 500, resolvedBy: childId))
        let resolvedOld = SosIncidentState(incident: SosIncident(id: "aaaaaaaa-0000-0000-0000-000000000003", createdBy: childId,
            createdAt: now - 48 * 3_600_000, status: .resolved, resolvedAt: now - 47 * 3_600_000, resolvedBy: childId))
        let pruned = SosRules.pruneIncidents([active, resolvedRecent, resolvedOld], now: now)
        XCTAssertEqual(pruned.count, 2)
        XCTAssertTrue(pruned.contains { $0.incident.id == active.incident.id })
        XCTAssertTrue(pruned.contains { $0.incident.id == resolvedRecent.incident.id })
        XCTAssertFalse(pruned.contains { $0.incident.id == resolvedOld.incident.id })
    }

    // --- event ordering ---

    func testExplicitOrderingByTimestampThenId() {
        XCTAssertLessThan(SosRules.compareEvents(aAt: 100, aId: "b", bAt: 200, bId: "a"), 0)
        XCTAssertGreaterThan(SosRules.compareEvents(aAt: 200, aId: "a", bAt: 100, bId: "b"), 0)
        XCTAssertLessThan(SosRules.compareEvents(aAt: 100, aId: "a", bAt: 100, bId: "b"), 0)
        XCTAssertGreaterThan(SosRules.compareEvents(aAt: 100, aId: "b", bAt: 100, bId: "a"), 0)
        XCTAssertEqual(SosRules.compareEvents(aAt: 100, aId: "a", bAt: 100, bId: "a"), 0)
    }

    // --- legacy compatibility ---

    func testLegacySosSignalCategoryStillExists() {
        XCTAssertEqual(SignalCategory.sos.rawValue, "SOS")
        XCTAssertEqual(Severity.high.rawValue, "HIGH")
    }

    func testSos2CapabilityName() {
        XCTAssertEqual(Caps.sos2, "sos2")
        XCTAssertEqual(Caps.sos2FreeText, "sos2_free_text")
        XCTAssertTrue(Caps.all.contains(Caps.sos2))
        XCTAssertTrue(Caps.all.contains(Caps.sos2FreeText))
    }

    // --- incident state aggregation ---

    func testIncidentStateExposesPrimaryAndCompeting() {
        let inc = SosIncident(id: incidentId, createdBy: childId, createdAt: now)
        let c1 = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: parentA, claimedAt: now, status: .accepted)
        let c2 = SosPrimaryClaim(id: "c2", incidentId: incidentId, claimantId: parentB, claimedAt: now + 1, status: .pending)
        let state = SosIncidentState(incident: inc, primaryClaims: [c1, c2])
        XCTAssertEqual(state.primaryResponderId, parentA)
        XCTAssertEqual(state.competingClaims.count, 1)
        XCTAssertEqual(state.competingClaims[0].id, "c2")
    }

    func testLatestResponsesPerParent() {
        let inc = SosIncident(id: incidentId, createdBy: childId, createdAt: now)
        let r1 = SosResponseEvent(id: "r1", incidentId: incidentId, senderId: parentA, response: .seen, atMillis: now)
        let r2 = SosResponseEvent(id: "r2", incidentId: incidentId, senderId: parentA, response: .going, atMillis: now + 1000)
        let r3 = SosResponseEvent(id: "r3", incidentId: incidentId, senderId: parentB, response: .canGo, atMillis: now + 500)
        let state = SosIncidentState(incident: inc, responses: [r1, r2, r3])
        let latest = state.latestResponses()
        XCTAssertEqual(latest.count, 2)
        XCTAssertEqual(latest.first { $0.senderId == parentA }!.response, .going)
        XCTAssertEqual(latest.first { $0.senderId == parentB }!.response, .canGo)
    }

    // --- wire codec round-trip ---

    func testSosWireCodecRoundTrip() throws {
        let body = WireCodec.sosResponse(id: "e1", incidentId: incidentId, response: .canGo,
                                         atMillis: now, alias: " Anyuka ")
        let json = JSONBody(body)
        XCTAssertEqual(json.string("id"), "e1")
        XCTAssertEqual(json.string("incidentId"), incidentId)
        XCTAssertEqual(json.string("response"), "CAN_GO")
        XCTAssertEqual(json.int64("atMillis"), now)
        XCTAssertEqual(json.string("alias"), "Anyuka")

        let loc = WireCodec.sosLocation(id: "l1", incidentId: incidentId, lat: 47.5, lon: 19.0,
                                        accuracy: 10.0, at: now, expiresAt: now + 3_600_000)
        let lj = JSONBody(loc)
        XCTAssertEqual(lj.double("lat"), 47.5)
        XCTAssertEqual(lj.int64("expiresAt"), now + 3_600_000)

        let chat = WireCodec.sosChat(id: "m1", incidentId: incidentId, kind: .quickReply,
                                     text: "ON_MY_WAY", atMillis: now)
        let cj = JSONBody(chat)
        XCTAssertEqual(cj.string("kind"), "QUICK_REPLY")
        XCTAssertEqual(cj.string("text"), "ON_MY_WAY")

        let resolve = WireCodec.sosResolve(incidentId: incidentId, resolvedAt: now)
        let rj = JSONBody(resolve)
        XCTAssertEqual(rj.string("incidentId"), incidentId)
        XCTAssertEqual(rj.int64("resolvedAt"), now)
    }

    // --- reducer integration ---

    func testReducerHandlesSosIncidentAndResolve() {
        var s = ParentState()
        let incBody: [String: Any] = ["id": incidentId, "createdAt": now]
        let effects = ParentReducer.handle(incoming(WireMessage.sosIncident, incBody, sender: childId, role: "CHILD"), state: &s, now: now)
        XCTAssertEqual(effects.count, 1)
        guard case .sosIncidentOpened(let inc) = effects[0] else { return XCTFail("wrong effect") }
        XCTAssertEqual(inc.id, incidentId)
        XCTAssertEqual(s.sosIncidents.count, 1)

        // Duplicate incident ignored
        let dup = ParentReducer.handle(incoming(WireMessage.sosIncident, incBody, sender: childId, role: "CHILD"), state: &s, now: now)
        XCTAssertTrue(dup.isEmpty)

        let msg = SosChatMessage(id: "m0", incidentId: incidentId, senderId: parentA, senderAlias: nil,
                                 kind: .quickReply, text: "STAY_CALM", atMillis: now)
        s.sosIncidents[0].chat = [msg]

        // Resolve: the conversation goes with it (4.0.3)
        let resBody: [String: Any] = ["incidentId": incidentId, "resolvedAt": now + 1000]
        let resEffects = ParentReducer.handle(incoming(WireMessage.sosResolve, resBody, sender: childId, role: "CHILD"), state: &s, now: now + 1000)
        XCTAssertEqual(resEffects.count, 1)
        XCTAssertEqual(s.sosIncidents[0].incident.status, .resolved)
        XCTAssertTrue(s.sosIncidents[0].chat.isEmpty)

        // A state saved by an older build still has the messages: gone on load.
        var old = s
        old.sosIncidents[0].chat = [msg]
        let loaded = try? JSONDecoder().decode(ParentState.self, from: JSONEncoder().encode(old))
        XCTAssertEqual(loaded?.sosIncidents.first?.chat.isEmpty, true)

        // Chat after resolve is rejected
        let chatBody: [String: Any] = ["id": "m1", "incidentId": incidentId, "kind": "QUICK_REPLY",
                                        "text": "OK_SEEN", "atMillis": now + 2000]
        let chatEffects = ParentReducer.handle(incoming(WireMessage.sosChat, chatBody, sender: parentA, role: "PARENT"), state: &s, now: now + 2000)
        XCTAssertTrue(chatEffects.isEmpty)
    }

    func testReducerHandlesConflictingPrimaryClaims() {
        var s = ParentState()
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))]

        let c1Body: [String: Any] = ["id": "c1", "incidentId": incidentId, "claimedAt": now]
        let e1 = ParentReducer.handle(incoming(WireMessage.sosPrimary, c1Body, sender: parentA, role: "PARENT"), state: &s, now: now)
        XCTAssertEqual(e1.count, 1)

        let c2Body: [String: Any] = ["id": "c2", "incidentId": incidentId, "claimedAt": now + 1000]
        let e2 = ParentReducer.handle(incoming(WireMessage.sosPrimary, c2Body, sender: parentB, role: "PARENT"), state: &s, now: now + 1000)
        XCTAssertEqual(e2.count, 1)

        // Both are PENDING — the conflict is visible
        let claims = s.sosIncidents[0].primaryClaims
        XCTAssertEqual(claims.count, 2)
        XCTAssertEqual(claims.filter { $0.status == .pending }.count, 2)
        XCTAssertNil(s.sosIncidents[0].primaryResponderId)
    }

    // --- sender-role enforcement (4.0 gap 1) ---

    func testParentCannotForgeChildSosIncident() {
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_incident", senderRole: SosRules.roleParent))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_incident", senderRole: nil))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_incident", senderRole: "UNKNOWN"))
        XCTAssertTrue(SosRules.senderRoleAllowedForSosType("sos_incident", senderRole: SosRules.roleChild))
    }

    func testParentCannotForgeChildSosResolve() {
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_resolve", senderRole: SosRules.roleParent))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_resolve", senderRole: nil))
        XCTAssertTrue(SosRules.senderRoleAllowedForSosType("sos_resolve", senderRole: SosRules.roleChild))
    }

    func testChildCannotForgeParentResponses() {
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_response", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_response", senderRole: nil))
        XCTAssertTrue(SosRules.senderRoleAllowedForSosType("sos_response", senderRole: SosRules.roleParent))
    }

    func testChildCannotForgeParentPrimaryClaims() {
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_primary", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_primary", senderRole: nil))
        XCTAssertTrue(SosRules.senderRoleAllowedForSosType("sos_primary", senderRole: SosRules.roleParent))
    }

    func testChildCannotForgeParentLocation() {
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_location", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_location", senderRole: nil))
        XCTAssertTrue(SosRules.senderRoleAllowedForSosType("sos_location", senderRole: SosRules.roleParent))
    }

    func testChatAllowsBothRolesButNotUnknown() {
        XCTAssertTrue(SosRules.senderRoleAllowedForSosType("sos_chat", senderRole: SosRules.roleChild))
        XCTAssertTrue(SosRules.senderRoleAllowedForSosType("sos_chat", senderRole: SosRules.roleParent))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_chat", senderRole: nil))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_chat", senderRole: "UNKNOWN"))
    }

    func testUnknownSosTypeAlwaysRejected() {
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_unknown", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_unknown", senderRole: SosRules.roleParent))
        XCTAssertFalse(SosRules.senderRoleAllowedForSosType("sos_unknown", senderRole: nil))
    }

    // --- legacy sender-role enforcement ---

    func testParentCannotForgeLegacySignalWhenRoleKnown() {
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("signal", senderRole: SosRules.roleParent))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("location", senderRole: SosRules.roleParent))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("heartbeat", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("signal", senderRole: SosRules.roleChild))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("location", senderRole: SosRules.roleChild))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("heartbeat", senderRole: SosRules.roleChild))
    }

    func testLegacyTypesAllowedWhenRoleUnknown() {
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("signal", senderRole: nil))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("location", senderRole: nil))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("heartbeat", senderRole: nil))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("time_answer", senderRole: nil))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("limits_update", senderRole: nil))
    }

    func testChildCannotForgeParentDirectionTypesWhenRoleKnown() {
        // 4.0 hardening: a known CHILD sender must not forge parent-direction types.
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("time_answer", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("pause_answer", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("limits_update", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("agreement_update", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("quick_action", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("protection_update", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("child_settings", senderRole: SosRules.roleChild))
        XCTAssertFalse(SosRules.senderRoleAllowedForLegacyType("app_list_request", senderRole: SosRules.roleChild))
        // ...and a known PARENT sender passes them.
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("time_answer", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("pause_answer", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("limits_update", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("agreement_update", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("quick_action", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("protection_update", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("child_settings", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("app_list_request", senderRole: SosRules.roleParent))
    }

    func testBidirectionalLegacyTypesAllowedFromEitherKnownRole() {
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("pin_update", senderRole: SosRules.roleChild))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("pin_update", senderRole: SosRules.roleParent))
        XCTAssertTrue(SosRules.senderRoleAllowedForLegacyType("parent_hello", senderRole: SosRules.roleParent))
    }

    // --- newest-wins regression tests (4.0 hardening, issue 2) ---

    func testLateOlderResponseNeverReplacesNewer() {
        let newer = SosResponseEvent(id: "e2", incidentId: incidentId, senderId: parentA, response: .going, atMillis: now + 1000)
        var list = SosRules.applyResponse([], newer)!
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].response, .going)
        // Late-arriving older event from the same sender: must be ignored (newest-wins).
        let older = SosResponseEvent(id: "e1", incidentId: incidentId, senderId: parentA, response: .seen, atMillis: now)
        XCTAssertNil(SosRules.applyResponse(list, older))
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].response, .going)
    }

    func testResponseTieBreakByIdWhenSameTimestamp() {
        let a = SosResponseEvent(id: "aaa", incidentId: incidentId, senderId: parentA, response: .seen, atMillis: now)
        let b = SosResponseEvent(id: "bbb", incidentId: incidentId, senderId: parentA, response: .going, atMillis: now)
        var list = SosRules.applyResponse([], a)!
        list = SosRules.applyResponse(list, b)!
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].id, "bbb")
        XCTAssertNil(SosRules.applyResponse(list, a))
        XCTAssertEqual(list[0].id, "bbb")
    }

    func testLateOlderLocationShareNeverReplacesNewer() {
        let newer = SosLocationShare(id: "l2", incidentId: incidentId, senderId: parentA,
                                     latitude: 47.6, longitude: 19.1, accuracy: 5.0,
                                     atMillis: now + 1000, expiresAt: now + 61_000)
        var list = SosRules.applyLocationShare([], newer, now: now + 1000, incidentActive: true)!
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].id, "l2")
        let older = SosLocationShare(id: "l1", incidentId: incidentId, senderId: parentA,
                                     latitude: 47.5, longitude: 19.0, accuracy: 10.0,
                                     atMillis: now, expiresAt: now + 60_000)
        XCTAssertNil(SosRules.applyLocationShare(list, older, now: now + 1000, incidentActive: true))
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].id, "l2")
    }

    func testLocationShareTieBreakByIdWhenSameTimestamp() {
        let a = SosLocationShare(id: "aaa", incidentId: incidentId, senderId: parentA,
                                 latitude: 47.5, longitude: 19.0, accuracy: 10.0,
                                 atMillis: now, expiresAt: now + 60_000)
        let b = SosLocationShare(id: "bbb", incidentId: incidentId, senderId: parentA,
                                 latitude: 47.6, longitude: 19.1, accuracy: 5.0,
                                 atMillis: now, expiresAt: now + 60_000)
        var list = SosRules.applyLocationShare([], a, now: now, incidentActive: true)!
        list = SosRules.applyLocationShare(list, b, now: now, incidentActive: true)!
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].id, "bbb")
        XCTAssertNil(SosRules.applyLocationShare(list, a, now: now, incidentActive: true))
        XCTAssertEqual(list[0].id, "bbb")
    }

    func testOutOfOrderDeliveryIsDeterministic() {
        let e1 = SosResponseEvent(id: "e1", incidentId: incidentId, senderId: parentA, response: .seen, atMillis: now)
        let e2 = SosResponseEvent(id: "e2", incidentId: incidentId, senderId: parentA, response: .canGo, atMillis: now + 1000)
        let e3 = SosResponseEvent(id: "e3", incidentId: incidentId, senderId: parentA, response: .going, atMillis: now + 2000)
        // In-order: e1, e2, e3
        var inOrder = SosRules.applyResponse([], e1)!
        inOrder = SosRules.applyResponse(inOrder, e2)!
        inOrder = SosRules.applyResponse(inOrder, e3)!
        // Out-of-order: e3, e1, e2
        var outOfOrder = SosRules.applyResponse([], e3)!
        outOfOrder = SosRules.applyResponse(outOfOrder, e1) ?? outOfOrder
        outOfOrder = SosRules.applyResponse(outOfOrder, e2) ?? outOfOrder
        XCTAssertEqual(inOrder.count, outOfOrder.count)
        XCTAssertEqual(inOrder[0].id, outOfOrder[0].id)
        XCTAssertEqual(outOfOrder[0].response, .going)
    }

    // --- reducer rejects forged sender roles ---

    func testReducerRejectsParentForgedSosIncident() {
        var s = ParentState()
        let body: [String: Any] = ["id": incidentId, "createdAt": now]
        // Parent-role sender tries to create an incident — must be rejected.
        let effects = ParentReducer.handle(incoming(WireMessage.sosIncident, body, sender: parentA, role: "PARENT"), state: &s, now: now)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertTrue(s.sosIncidents.isEmpty)
        // Nil role also rejected (fail closed).
        let effects2 = ParentReducer.handle(incoming(WireMessage.sosIncident, body, sender: parentA, role: nil), state: &s, now: now)
        XCTAssertTrue(effects2.isEmpty)
        XCTAssertTrue(s.sosIncidents.isEmpty)
        // Child-role sender accepted.
        let effects3 = ParentReducer.handle(incoming(WireMessage.sosIncident, body, sender: childId, role: "CHILD"), state: &s, now: now)
        XCTAssertEqual(effects3.count, 1)
        XCTAssertEqual(s.sosIncidents.count, 1)
    }

    func testReducerRejectsChildForgedSosResponse() {
        var s = ParentState()
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))]
        let body: [String: Any] = ["id": "e1", "incidentId": incidentId, "response": "SEEN", "atMillis": now]
        // Child-role sender tries to respond — must be rejected.
        let effects = ParentReducer.handle(incoming(WireMessage.sosResponse, body, sender: childId, role: "CHILD"), state: &s, now: now)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertTrue(s.sosIncidents[0].responses.isEmpty)
        // Parent-role sender accepted.
        let effects2 = ParentReducer.handle(incoming(WireMessage.sosResponse, body, sender: parentA, role: "PARENT"), state: &s, now: now)
        XCTAssertEqual(effects2.count, 1)
        XCTAssertEqual(s.sosIncidents[0].responses.count, 1)
    }

    func testReducerRejectsForgedLegacySignalFromParent() {
        var s = ParentState()
        let body: [String: Any] = ["category": "SOS", "severity": "HIGH", "atMillis": now]
        // Parent-role sender forging a child signal — rejected when role is known.
        let effects = ParentReducer.handle(incoming(WireMessage.signal, body, sender: parentA, role: "PARENT"), state: &s, now: now)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertTrue(s.signals.isEmpty)
        // Unknown role: allowed for compatibility.
        let effects2 = ParentReducer.handle(incoming(WireMessage.signal, body, sender: childId, role: nil), state: &s, now: now)
        XCTAssertEqual(effects2.count, 1)
        // Child role: allowed.
        let body2: [String: Any] = ["category": "BULLYING", "severity": "MEDIUM", "atMillis": now + 1]
        let effects3 = ParentReducer.handle(incoming(WireMessage.signal, body2, sender: childId, role: "CHILD"), state: &s, now: now)
        XCTAssertEqual(effects3.count, 1)
    }

    // --- sos_primary_accept reducer tests (4.0 Option A) ---

    func testReducerChildAcceptResolvesCompetingClaims() {
        var s = ParentState()
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))]
        // Two parent claims arrive
        let c1: [String: Any] = ["id": "c1", "incidentId": incidentId, "claimedAt": now]
        _ = ParentReducer.handle(incoming(WireMessage.sosPrimary, c1, sender: parentA, role: "PARENT"), state: &s, now: now)
        let c2: [String: Any] = ["id": "c2", "incidentId": incidentId, "claimedAt": now + 1000]
        _ = ParentReducer.handle(incoming(WireMessage.sosPrimary, c2, sender: parentB, role: "PARENT"), state: &s, now: now + 1000)
        XCTAssertEqual(s.sosIncidents[0].primaryClaims.filter { $0.status == .pending }.count, 2)
        // Child accepts c2
        let accept: [String: Any] = ["incidentId": incidentId, "claimId": "c2", "acceptedAt": now + 2000]
        let effects = ParentReducer.handle(incoming(WireMessage.sosPrimaryAccept, accept, sender: childId, role: "CHILD"), state: &s, now: now + 2000)
        XCTAssertEqual(effects.count, 1)
        XCTAssertEqual(s.sosIncidents[0].primaryClaims.first { $0.id == "c2" }!.status, .accepted)
        XCTAssertEqual(s.sosIncidents[0].primaryClaims.first { $0.id == "c1" }!.status, .withdrawn)
        XCTAssertEqual(s.sosIncidents[0].primaryResponderId, parentB)
        // Idempotent: accepting again is a no-op
        let dup = ParentReducer.handle(incoming(WireMessage.sosPrimaryAccept, accept, sender: childId, role: "CHILD"), state: &s, now: now + 3000)
        XCTAssertTrue(dup.isEmpty)
    }

    func testReducerWrongChildCannotAccept() {
        var s = ParentState()
        // Incident created by childId, but a DIFFERENT child tries to accept
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))]
        let c1: [String: Any] = ["id": "c1", "incidentId": incidentId, "claimedAt": now]
        _ = ParentReducer.handle(incoming(WireMessage.sosPrimary, c1, sender: parentA, role: "PARENT"), state: &s, now: now)
        let accept: [String: Any] = ["incidentId": incidentId, "claimId": "c1", "acceptedAt": now + 1000]
        // Wrong child sender (legacy shared-key family scenario)
        let effects = ParentReducer.handle(incoming(WireMessage.sosPrimaryAccept, accept, sender: "other-child", role: "CHILD"), state: &s, now: now + 1000)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertEqual(s.sosIncidents[0].primaryClaims.first { $0.id == "c1" }!.status, .pending)
        // Parent role also rejected
        let effects2 = ParentReducer.handle(incoming(WireMessage.sosPrimaryAccept, accept, sender: parentA, role: "PARENT"), state: &s, now: now + 1000)
        XCTAssertTrue(effects2.isEmpty)
    }

    func testReducerParentTakeoverViaSupersedesIdRejected() {
        var s = ParentState()
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))]
        let c1: [String: Any] = ["id": "c1", "incidentId": incidentId, "claimedAt": now]
        _ = ParentReducer.handle(incoming(WireMessage.sosPrimary, c1, sender: parentA, role: "PARENT"), state: &s, now: now)
        // Parent B tries to take over via supersedesId
        let takeover: [String: Any] = ["id": "c2", "incidentId": incidentId, "claimedAt": now + 1000, "supersedesId": "c1"]
        let effects = ParentReducer.handle(incoming(WireMessage.sosPrimary, takeover, sender: parentB, role: "PARENT"), state: &s, now: now + 1000)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertEqual(s.sosIncidents[0].primaryClaims.count, 1)
        XCTAssertEqual(s.sosIncidents[0].primaryClaims[0].status, .pending)
        XCTAssertNil(s.sosIncidents[0].primaryResponderId)
    }

    // MARK: helpers

    private func incoming(_ type: String, _ body: [String: Any], sender: String = "sender-device", role: String? = nil) -> Incoming {
        let data = try! JSONSerialization.data(withJSONObject: body)
        return Incoming(id: UUID().uuidString, sender: sender,
                        message: WireMessage(type: type, body: data, sentAt: now),
                        senderRole: role)
    }
}
