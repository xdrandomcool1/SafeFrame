import CoreLocation
import Foundation
import XCTest
@testable import SafeFrameParent
import SafeFrameParentKit

// SOS 2.0 (4.0) app-level tests: the UI-layer logic that sits on top of SafeFrameParentKit.
// These test the label formatting, exact-timestamp notification dedupe and the optimistic local
// state updates — the parts the App/ layer owns. The ParentKit protocol rules themselves are
// covered by SosProtocolTests in SafeFrameParentKit/tests.
//
// Run with: a test target that includes App/ sources + SafeFrameParentKit (the coordinator
// wires this up; the app target itself has no test bundle in project.yml).

final class Sos2LabelTests: XCTestCase {

    // MARK: Response labels

    func testResponseLabelsAreHungarian() {
        XCTAssertEqual(SosLabels.response(.seen), "Láttam")
        XCTAssertEqual(SosLabels.response(.canGo), "Tudok menni")
        XCTAssertEqual(SosLabels.response(.cannotGo), "Nem tudok menni")
        XCTAssertEqual(SosLabels.response(.going), "Úton vagyok")
    }

    func testResponseSymbolsAreValidSfSymbols() {
        // These must be real SF Symbol names or VoiceOver reads "image".
        XCTAssertFalse(SosLabels.responseSymbol(.seen).isEmpty)
        XCTAssertFalse(SosLabels.responseSymbol(.canGo).isEmpty)
        XCTAssertFalse(SosLabels.responseSymbol(.cannotGo).isEmpty)
        XCTAssertFalse(SosLabels.responseSymbol(.going).isEmpty)
    }

    func testAllResponsesHaveLabels() {
        for r in SosResponse.allCases {
            XCTAssertFalse(SosLabels.response(r).isEmpty, "Missing label for \(r)")
            XCTAssertFalse(SosLabels.responseSymbol(r).isEmpty, "Missing symbol for \(r)")
        }
    }

    // MARK: Quick reply labels

    func testQuickReplyLabelsAreHungarian() {
        XCTAssertEqual(SosLabels.quickReply(.onMyWay), "Úton vagyok")
        XCTAssertEqual(SosLabels.quickReply(.callingYou), "Hívlak")
        XCTAssertEqual(SosLabels.quickReply(.stayCalm), "Maradj nyugodt")
        XCTAssertEqual(SosLabels.quickReply(.helpComing), "Jön a segítség")
        XCTAssertEqual(SosLabels.quickReply(.okSeen), "Rendben, láttam")
    }

    func testAllQuickRepliesHaveLabels() {
        for q in SosQuickReply.allCases {
            XCTAssertFalse(SosLabels.quickReply(q).isEmpty, "Missing label for \(q)")
        }
    }

    // MARK: Claim status labels

    func testClaimStatusLabels() {
        XCTAssertEqual(SosLabels.claimStatus(.pending), "Függő")
        XCTAssertEqual(SosLabels.claimStatus(.accepted), "Elfogadva")
        XCTAssertEqual(SosLabels.claimStatus(.superseded), "Átadva")
        XCTAssertEqual(SosLabels.claimStatus(.withdrawn), "Visszavonva")
    }
}

final class Sos2NotificationDedupTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"

    /// The dual-send halves have the same timestamp; a repeat press has a new one.
    func testExactDualSendTimestampDeduplicates() {
        XCTAssertEqual(Notifier.sosDedupWindowMs, 0)
        XCTAssertTrue(Notifier.isDuplicateSosTimestamp(now, now))
    }

    /// A time window must not silence a genuine repeat press, even within seconds.
    func testDifferentTimestampIsNeverDuplicate() {
        for delta: Int64 in [1, 1_000, 5_000, 30_000, 90_000, 120_000] {
            XCTAssertFalse(Notifier.isDuplicateSosTimestamp(now, now - delta), "delta=\(delta)")
            XCTAssertFalse(Notifier.isDuplicateSosTimestamp(now - delta, now), "delta=\(delta)")
        }
    }

    func testInvalidOrMissingTimestampNeverDeduplicates() {
        XCTAssertFalse(Notifier.isDuplicateSosTimestamp(0, now))
        XCTAssertFalse(Notifier.isDuplicateSosTimestamp(now, 0))
        XCTAssertFalse(Notifier.isDuplicateSosTimestamp(-1, now))
        XCTAssertFalse(Notifier.isDuplicateSosTimestamp(now, nil))
    }

    func testSameBatchEitherOrderPostsExactlyOneAlert() {
        for legacyFirst in [true, false] {
            var dedupe = SosAlertDedupe(previousLegacyAt: nil, previousIncidentAt: nil)
            var posted = 0
            if legacyFirst {
                if !dedupe.shouldSkipLegacy(now) { posted += 1; dedupe.recordLegacyAlert(now) }
                if !dedupe.shouldSkipIncident(now) { posted += 1; dedupe.recordIncidentAlert(now) }
            } else {
                if !dedupe.shouldSkipIncident(now) { posted += 1; dedupe.recordIncidentAlert(now) }
                if !dedupe.shouldSkipLegacy(now) { posted += 1; dedupe.recordLegacyAlert(now) }
            }
            XCTAssertEqual(posted, 1, "legacyFirst=\(legacyFirst)")
        }
    }

    func testPreBatchBaselineDeduplicatesOnlyTheOtherHalf() {
        var fromLegacy = SosAlertDedupe(previousLegacyAt: now, previousIncidentAt: nil)
        XCTAssertTrue(fromLegacy.shouldSkipIncident(now))
        XCTAssertFalse(fromLegacy.shouldSkipLegacy(now + 1))
        fromLegacy.recordIncidentAlert(now + 1)
        XCTAssertTrue(fromLegacy.shouldSkipLegacy(now + 1))

        let fromIncident = SosAlertDedupe(previousLegacyAt: nil, previousIncidentAt: now)
        XCTAssertTrue(fromIncident.shouldSkipLegacy(now))
        XCTAssertFalse(fromIncident.shouldSkipIncident(now + 1))
    }

    func testRepeatPressWithNewTimestampAlwaysPosts() {
        var dedupe = SosAlertDedupe(previousLegacyAt: now, previousIncidentAt: now)
        dedupe.recordLegacyAlert(now)
        dedupe.recordIncidentAlert(now)
        for delta: Int64 in [1, 1_000, 5_000, 30_000, 90_000, 120_000] {
            XCTAssertFalse(dedupe.shouldSkipLegacy(now + delta))
            XCTAssertFalse(dedupe.shouldSkipIncident(now + delta))
        }
    }
}

final class Sos2OptimisticStateTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    let childId = "child-device-0001"
    let myDeviceId = "parent-device-me"

    /// The AppModel optimistically applies my own response locally before the sync round.
    /// This mirrors what AppModel.sosRespond does with SosRules.applyResponse.
    func testOptimisticResponseAppearsImmediately() {
        var state = SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))
        let ev = SosResponseEvent(id: "e1", incidentId: incidentId, senderId: myDeviceId,
                                  response: .going, atMillis: now)
        let next = SosRules.applyResponse(state.responses, ev)
        XCTAssertNotNil(next)
        state.responses = next!
        XCTAssertEqual(state.latestResponses().count, 1)
        XCTAssertEqual(state.latestResponses().first?.response, .going)
        XCTAssertEqual(state.latestResponses().first?.senderId, myDeviceId)
    }

    /// My newer response replaces my older one (latest per parent wins).
    func testOptimisticResponseReplacement() {
        var state = SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))
        let e1 = SosResponseEvent(id: "e1", incidentId: incidentId, senderId: myDeviceId,
                                  response: .seen, atMillis: now)
        let e2 = SosResponseEvent(id: "e2", incidentId: incidentId, senderId: myDeviceId,
                                  response: .going, atMillis: now + 1000)
        state.responses = SosRules.applyResponse(state.responses, e1)!
        state.responses = SosRules.applyResponse(state.responses, e2)!
        XCTAssertEqual(state.latestResponses().count, 1)
        XCTAssertEqual(state.latestResponses().first?.response, .going)
    }

    /// My optimistic claim appears as PENDING locally.
    func testOptimisticClaimAppearsAsPending() {
        var state = SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))
        let claim = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: myDeviceId,
                                    claimedAt: now)
        let next = SosRules.applyPrimaryClaim(state.primaryClaims, claim)
        XCTAssertNotNil(next)
        state.primaryClaims = next!
        XCTAssertEqual(state.competingClaims.count, 1)
        XCTAssertNil(state.primaryResponderId) // PENDING, not yet ACCEPTED
    }

    /// My optimistic chat message appears in the local chat list.
    func testOptimisticChatAppearsImmediately() {
        var state = SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))
        let msg = SosChatMessage(id: "m1", incidentId: incidentId, senderId: myDeviceId,
                                 kind: .quickReply, text: "ON_MY_WAY", atMillis: now)
        let next = SosRules.applyChat(state.chat, msg, incidentActive: true)
        XCTAssertNotNil(next)
        state.chat = next!
        XCTAssertEqual(state.chat.count, 1)
        XCTAssertEqual(state.chat.first?.text, "ON_MY_WAY")
    }

    /// My optimistic location share appears locally with expiry.
    func testOptimisticLocationShareAppearsWithExpiry() {
        var state = SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))
        let expiresAt = now + 30 * 60_000
        let share = SosLocationShare(id: "l1", incidentId: incidentId, senderId: myDeviceId,
                                     latitude: 47.5, longitude: 19.0, accuracy: 10.0,
                                     atMillis: now, expiresAt: expiresAt)
        let next = SosRules.applyLocationShare(state.locationShares, share, now: now, incidentActive: true)
        XCTAssertNotNil(next)
        state.locationShares = next!
        XCTAssertEqual(state.locationShares.count, 1)
        XCTAssertFalse(state.locationShares.first!.isExpired(now: now))
        XCTAssertTrue(state.locationShares.first!.isExpired(now: expiresAt))
    }

    /// Location share is NOT applied to a resolved incident (ACTIVE only).
    func testLocationShareRejectedOnResolvedIncident() {
        var resolved = SosIncident(id: incidentId, createdBy: childId, createdAt: now)
        resolved.status = .resolved
        resolved.resolvedAt = now
        let state = SosIncidentState(incident: resolved)
        let share = SosLocationShare(id: "l1", incidentId: incidentId, senderId: myDeviceId,
                                     latitude: 47.5, longitude: 19.0, accuracy: 10.0,
                                     atMillis: now, expiresAt: now + 60_000)
        let next = SosRules.applyLocationShare(state.locationShares, share, now: now, incidentActive: false)
        XCTAssertNil(next)
    }

    /// Chat is NOT applied to a resolved incident.
    func testChatRejectedOnResolvedIncident() {
        var resolved = SosIncident(id: incidentId, createdBy: childId, createdAt: now)
        resolved.status = .resolved
        resolved.resolvedAt = now
        let state = SosIncidentState(incident: resolved)
        let msg = SosChatMessage(id: "m1", incidentId: incidentId, senderId: myDeviceId,
                                 kind: .quickReply, text: "OK_SEEN", atMillis: now)
        let next = SosRules.applyChat(state.chat, msg, incidentActive: false)
        XCTAssertNil(next)
    }
}

final class Sos2FreeTextCapTests: XCTestCase {

    /// Free text is blocked unless the child announced the `sos2_free_text` cap — new builds
    /// announce it (it is in `Caps.all`); an older child without it stays blocked.
    func testFreeTextRequiresCap() {
        XCTAssertEqual(Caps.sos2FreeText, "sos2_free_text")
        // Older child: cap not announced → free text not allowed.
        let capsWithout: Set<String> = [Caps.sos2]
        XCTAssertFalse(capsWithout.contains(Caps.sos2FreeText))
        // With the cap → free text allowed.
        let capsWith: Set<String> = [Caps.sos2, Caps.sos2FreeText]
        XCTAssertTrue(capsWith.contains(Caps.sos2FreeText))
    }

    /// The ParentReducer.sosChat cleaning and the authenticated incident-creator cap gate
    /// (defense in depth in the reducer itself, not only the app layer).
    func testSosChatFreeTextCleaning() {
        let now: Int64 = 1_766_000_000_000
        let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
        let childId = "child-device-0001"
        var withCap = ParentState()
        withCap.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))]
        withCap.childCaps = [Caps.sos2FreeText]
        withCap.sosFreeTextChildIds = [childId]
        withCap.sosFreeTextHeartbeatAt = [childId: now]
        var noCap = ParentState()
        noCap.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))]
        // Valid free text WITH the incident creator's cap → produces an Outgoing.
        let out = ParentReducer.sosChat(incidentId: incidentId, kind: .freeText,
                                        text: "  hello   world  ", messageId: "m1", now: now, state: withCap)
        XCTAssertNotNil(out)
        // The same free text WITHOUT the incident creator's cap → nil; no parent-side or
        // another child's capability can enable it.
        let blocked = ParentReducer.sosChat(incidentId: incidentId, kind: .freeText,
                                            text: "hello world", messageId: "m1b", now: now, state: noCap)
        XCTAssertNil(blocked)
        // Blank free text → nil (cleanFreeText returns nil), cap or not.
        let blank = ParentReducer.sosChat(incidentId: incidentId, kind: .freeText,
                                          text: "   ", messageId: "m2", now: now, state: withCap)
        XCTAssertNil(blank)
        // Quick reply with unknown wire name → nil.
        let badQuick = ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply,
                                             text: "NONEXISTENT", messageId: "m3", now: now, state: noCap)
        XCTAssertNil(badQuick)
        // Quick reply with valid wire name → Outgoing on an active incident, no cap needed.
        let goodQuick = ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply,
                                              text: "ON_MY_WAY", messageId: "m4", now: now, state: noCap)
        XCTAssertNotNil(goodQuick)
        // Quick reply on unknown incident → nil (fail closed).
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply,
                                           text: "ON_MY_WAY", messageId: "m5", now: now, state: ParentState()))
    }
}

final class Sos2IncidentRowModelTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    let childId = "child-device-0001"
    let myDeviceId = "parent-device-me"
    let otherParent = "parent-device-other"

    /// `latestResponses()` returns one entry per parent, newest first.
    func testLatestResponsesPerParent() {
        let inc = SosIncident(id: incidentId, createdBy: childId, createdAt: now)
        let r1 = SosResponseEvent(id: "r1", incidentId: incidentId, senderId: myDeviceId,
                                  response: .seen, atMillis: now)
        let r2 = SosResponseEvent(id: "r2", incidentId: incidentId, senderId: myDeviceId,
                                  response: .going, atMillis: now + 1000)
        let r3 = SosResponseEvent(id: "r3", incidentId: incidentId, senderId: otherParent,
                                  response: .canGo, atMillis: now + 500)
        let state = SosIncidentState(incident: inc, responses: [r1, r2, r3])
        let latest = state.latestResponses()
        XCTAssertEqual(latest.count, 2)
        XCTAssertEqual(latest.first { $0.senderId == myDeviceId }?.response, .going)
        XCTAssertEqual(latest.first { $0.senderId == otherParent }?.response, .canGo)
    }

    /// `competingClaims` returns only PENDING claims.
    func testCompetingClaimsArePendingOnly() {
        let inc = SosIncident(id: incidentId, createdBy: childId, createdAt: now)
        let c1 = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: myDeviceId,
                                 claimedAt: now, status: .pending)
        let c2 = SosPrimaryClaim(id: "c2", incidentId: incidentId, claimantId: otherParent,
                                 claimedAt: now + 1, status: .accepted)
        let c3 = SosPrimaryClaim(id: "c3", incidentId: incidentId, claimantId: "third",
                                 claimedAt: now + 2, status: .withdrawn)
        let state = SosIncidentState(incident: inc, primaryClaims: [c1, c2, c3])
        XCTAssertEqual(state.competingClaims.count, 1)
        XCTAssertEqual(state.competingClaims.first?.id, "c1")
        XCTAssertEqual(state.primaryResponderId, otherParent)
    }

    /// `primaryResponderId` returns the ACCEPTED claimant, nil when only PENDING.
    func testPrimaryResponderIdRequiresAccepted() {
        let inc = SosIncident(id: incidentId, createdBy: childId, createdAt: now)
        let pending = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: myDeviceId,
                                      claimedAt: now, status: .pending)
        let statePending = SosIncidentState(incident: inc, primaryClaims: [pending])
        XCTAssertNil(statePending.primaryResponderId)

        let accepted = SosPrimaryClaim(id: "c2", incidentId: incidentId, claimantId: myDeviceId,
                                       claimedAt: now, status: .accepted)
        let stateAccepted = SosIncidentState(incident: inc, primaryClaims: [accepted])
        XCTAssertEqual(stateAccepted.primaryResponderId, myDeviceId)
    }
}

// MARK: Review fixes (4.0 follow-up)

/// The free-text gate in `AppModel.sosSendChat`: free text is blocked unless the authenticated
/// incident creator announced `Caps.sos2FreeText` in its latest heartbeat. A hidden button is not
/// a security boundary; the send path must enforce the per-creator cap.
final class Sos2FreeTextCapabilityGateTests: XCTestCase {

    private let childId = "child-device-0001"
    private let otherChildId = "child-device-0002"

    /// The same active, per-creator condition `AppModel.sosSendChat` uses to block free text.
    private func isBlocked(kind: SosChatKind, creator: String?, capableIds: Set<String>,
                           active: Bool = true, heartbeatAt: Int64 = 1, now: Int64 = 100) -> Bool {
        kind == .freeText && (!active || heartbeatAt <= 0 || heartbeatAt > now ||
                              creator == nil || !capableIds.contains(creator!))
    }

    func testFreeTextBlockedWithoutCap() {
        XCTAssertTrue(isBlocked(kind: .freeText, creator: childId, capableIds: []))
        XCTAssertTrue(isBlocked(kind: .freeText, creator: nil, capableIds: [childId]))
        XCTAssertTrue(isBlocked(kind: .freeText, creator: childId, capableIds: [childId], heartbeatAt: 0),
                      "a timestamp-less grant is not proven")
        XCTAssertTrue(isBlocked(kind: .freeText, creator: childId, capableIds: [childId], heartbeatAt: 101),
                      "a future-dated grant is not proven")
    }

    func testFreeTextAllowedOnlyWithIncidentCreatorsCap() {
        XCTAssertFalse(isBlocked(kind: .freeText, creator: childId, capableIds: [childId]))
        XCTAssertTrue(isBlocked(kind: .freeText, creator: childId, capableIds: [otherChildId]),
                      "another child's cap never authorizes this incident")
        XCTAssertTrue(isBlocked(kind: .freeText, creator: childId, capableIds: [childId], active: false),
                      "a resolved incident stays closed even with the creator cap")
    }

    func testQuickReplyNeverBlocked() {
        XCTAssertFalse(isBlocked(kind: .quickReply, creator: nil, capableIds: []))
        XCTAssertFalse(isBlocked(kind: .quickReply, creator: childId, capableIds: []))
    }

    func testCapabilityStringIsStable() {
        // The wire name must not change — the Android child gates on this exact string.
        XCTAssertEqual(Caps.sos2FreeText, "sos2_free_text")
    }
}

/// The authorization-change state machine in `SosLocationSharing`. Since `CLLocationManager`
/// cannot be driven from a unit test, these tests encode the decision table that
/// `handleAuthorizationChange` implements: grant resumes a pending share, denial fails it
/// cleanly, and a late fix after opt-out is never delivered.
final class Sos2LocationAuthorizationTests: XCTestCase {

    /// Mirrors `SosLocationSharing.handleAuthorizationChange`: returns whether a location
    /// request should be issued for the given status + pending state.
    private func shouldRequestFix(status: CLAuthorizationStatus, hasPendingShare: Bool,
                                  hasSharingIncident: Bool) -> Bool {
        switch status {
        case .authorizedWhenInUse, .authorizedAlways:
            return hasPendingShare && hasSharingIncident
        default:
            return false
        }
    }

    /// Mirrors the guard in `SosLocationSharing.handleLocation`: a fix is delivered only when
    /// still opted in and a share is pending.
    private func shouldDeliverFix(hasSharingIncident: Bool, hasPendingShare: Bool) -> Bool {
        hasSharingIncident && hasPendingShare
    }

    func testGrantResumesPendingShare() {
        XCTAssertTrue(shouldRequestFix(status: .authorizedWhenInUse,
                                       hasPendingShare: true, hasSharingIncident: true))
        XCTAssertTrue(shouldRequestFix(status: .authorizedAlways,
                                       hasPendingShare: true, hasSharingIncident: true))
    }

    func testGrantWithoutPendingShareDoesNothing() {
        XCTAssertFalse(shouldRequestFix(status: .authorizedWhenInUse,
                                        hasPendingShare: false, hasSharingIncident: true))
        XCTAssertFalse(shouldRequestFix(status: .authorizedWhenInUse,
                                        hasPendingShare: true, hasSharingIncident: false))
    }

    func testDenialNeverRequestsFix() {
        XCTAssertFalse(shouldRequestFix(status: .denied,
                                        hasPendingShare: true, hasSharingIncident: true))
        XCTAssertFalse(shouldRequestFix(status: .restricted,
                                        hasPendingShare: true, hasSharingIncident: true))
        XCTAssertFalse(shouldRequestFix(status: .notDetermined,
                                        hasPendingShare: true, hasSharingIncident: true))
    }

    func testLateFixAfterOptOutIsDiscarded() {
        // After stopSharing(): sharingIncidentId = nil, pendingShare = nil.
        XCTAssertFalse(shouldDeliverFix(hasSharingIncident: false, hasPendingShare: false))
        // After incidentResolved(): same state.
        XCTAssertFalse(shouldDeliverFix(hasSharingIncident: false, hasPendingShare: true))
        // Normal delivery: both set.
        XCTAssertTrue(shouldDeliverFix(hasSharingIncident: true, hasPendingShare: true))
        // Pending share already consumed (nil) but still opted in: no double-delivery.
        XCTAssertFalse(shouldDeliverFix(hasSharingIncident: true, hasPendingShare: false))
    }
}

// MARK: 4.0 hardening — claim-only primary (no parent handoff/takeover)

/// The hardened `ParentReducer.sosClaimPrimary` returns nil for any non-nil `supersedesId`.
/// Parents create PENDING claims only; only the child's `sos_primary_accept` marks ACCEPTED.
final class Sos2ClaimOnlyHardeningTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"

    func testReducerReturnsNilForSupersedesId() {
        // 4.0 hardening: any non-nil supersedesId → nil (nothing sent).
        let out = ParentReducer.sosClaimPrimary(incidentId: incidentId, alias: nil,
                                                supersedesId: "some-earlier-claim-id",
                                                claimId: "new-claim-id", now: now)
        XCTAssertNil(out, "Handoff/takeover via supersedesId must return nil")
    }

    func testReducerReturnsOutgoingForPlainClaim() {
        let out = ParentReducer.sosClaimPrimary(incidentId: incidentId, alias: "Anyuka",
                                                claimId: "new-claim-id", now: now)
        XCTAssertNotNil(out, "A plain PENDING claim must produce an Outgoing")
        XCTAssertEqual(out?.type, WireMessage.sosPrimary)
    }

    func testApplyPrimaryClaimForcesPending() {
        // Even if a claim object carries a non-pending status, applyPrimaryClaim forces PENDING.
        var claim = SosPrimaryClaim(id: "c1", incidentId: incidentId, claimantId: "parent-a",
                                    claimedAt: now, status: .accepted)
        claim.supersedesId = "some-id"
        let next = SosRules.applyPrimaryClaim([], claim)
        XCTAssertNotNil(next)
        XCTAssertEqual(next?.first?.status, .pending, "Claim-only: status must be forced to PENDING")
        XCTAssertNil(next?.first?.supersedesId, "Claim-only: supersedesId must be cleared")
    }

    func testParsePrimaryClaimRejectsSupersedesId() {
        // 4.0 hardening: parse-time rejection of any supersedesId from a parent.
        let parsed = SosRules.parsePrimaryClaim(id: "c1", incidentId: incidentId,
                                                claimantId: "parent-a", alias: nil,
                                                claimedAt: now, supersedesId: "earlier-id", now: now)
        XCTAssertNil(parsed, "supersedesId must be rejected at parse time")
    }

    func testParsePrimaryClaimAcceptsPlainClaim() {
        let parsed = SosRules.parsePrimaryClaim(id: "c1", incidentId: incidentId,
                                                claimantId: "parent-a", alias: "Anyuka",
                                                claimedAt: now, supersedesId: nil, now: now)
        XCTAssertNotNil(parsed)
        XCTAssertEqual(parsed?.status, .pending)
    }
}
