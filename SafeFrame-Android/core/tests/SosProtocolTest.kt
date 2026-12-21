package com.childsafety.engine

import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.SosChatKind
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosIncidentStatus
import com.childsafety.engine.family.SosLocationShare
import com.childsafety.engine.family.SosPrimaryClaim
import com.childsafety.engine.family.SosPrimaryClaimStatus
import com.childsafety.engine.family.SosQuickReply
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.SosResponseEvent
import com.childsafety.engine.family.SosRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0 SOS 2.0 protocol foundation: validation, role rejection, dedup, conflicting primary
 * claims, expiry, resolution and legacy compatibility. Pure Kotlin, no Android imports.
 * Mirrors SafeFrameParentKit SosProtocolTests; shared vectors in docs/test-vectors/sos2.json.
 */
class SosProtocolTest {

    private val now = 1_766_000_000_000L
    private val incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    private val childId = "child-device-0001"
    private val parentA = "parent-device-aaaa"
    private val parentB = "parent-device-bbbb"

    // --- incident id validation ---

    @Test fun incidentIdMustBeUuid() {
        assertTrue(SosIncident.isValidId("a1b2c3d4-e5f6-7890-abcd-ef1234567890"))
        assertFalse(SosIncident.isValidId(null))
        assertFalse(SosIncident.isValidId(""))
        assertFalse(SosIncident.isValidId("not-a-uuid"))
        assertFalse(SosIncident.isValidId("A1B2C3D4-E5F6-7890-ABCD-EF1234567890")) // uppercase
        assertFalse(SosIncident.isValidId("a1b2c3d4e5f67890abcdef1234567890")) // no dashes
        assertFalse(SosIncident.isValidId("a1b2c3d4-e5f6-7890-abcd-ef123456789")) // too short
    }

    // --- role checks ---

    @Test fun onlyChildCreatesAndResolves() {
        assertTrue(SosRules.canCreateIncident(DeviceRole.CHILD))
        assertFalse(SosRules.canCreateIncident(DeviceRole.PARENT))
        assertTrue(SosRules.canResolveIncident(DeviceRole.CHILD))
        assertFalse(SosRules.canResolveIncident(DeviceRole.PARENT))
    }

    @Test fun onlyParentRespondsClaimsAndSharesLocation() {
        assertTrue(SosRules.canRespond(DeviceRole.PARENT))
        assertFalse(SosRules.canRespond(DeviceRole.CHILD))
        assertTrue(SosRules.canClaimPrimary(DeviceRole.PARENT))
        assertFalse(SosRules.canClaimPrimary(DeviceRole.CHILD))
        assertTrue(SosRules.canShareLocation(DeviceRole.PARENT))
        assertFalse(SosRules.canShareLocation(DeviceRole.CHILD))
    }

    @Test fun bothRolesChat() {
        assertTrue(SosRules.canChat(DeviceRole.CHILD))
        assertTrue(SosRules.canChat(DeviceRole.PARENT))
    }

    // --- alias cleaning ---

    @Test fun aliasIsCleanedAndNullable() {
        assertEquals("Anyuka", SosRules.cleanAlias("  Anyuka  "))
        assertEquals("A B", SosRules.cleanAlias("A\n\nB"))
        assertNull(SosRules.cleanAlias(null))
        assertNull(SosRules.cleanAlias("   "))
        assertNull(SosRules.cleanAlias(""))
        // 30-char cap
        val long = "x".repeat(50)
        assertEquals(30, SosRules.cleanAlias(long)?.length)
    }

    // --- free text cleaning ---

    @Test fun freeTextIsCappedAt280() {
        val long = "y".repeat(300)
        val cleaned = SosRules.cleanFreeText(long)
        assertNotNull(cleaned)
        assertTrue(cleaned!!.length <= 280)
        assertNull(SosRules.cleanFreeText(null))
        assertNull(SosRules.cleanFreeText("  "))
    }

    // --- parse validation ---

    @Test fun parseIncidentRejectsBadInput() {
        assertNull(SosRules.parseIncident(null, now, childId, now))
        assertNull(SosRules.parseIncident("bad", now, childId, now))
        assertNull(SosRules.parseIncident(incidentId, now, "", now)) // blank sender
        val ok = SosRules.parseIncident(incidentId, now, childId, now)
        assertNotNull(ok)
        assertEquals(incidentId, ok!!.id)
        assertEquals(childId, ok.createdBy)
    }

    @Test fun parseIncidentClampsFutureTimestamp() {
        val future = now + 10 * 60_000L // 10 min ahead, beyond 5-min tolerance
        val inc = SosRules.parseIncident(incidentId, future, childId, now)
        assertEquals(now, inc!!.createdAt)
    }

    @Test fun parseResponseRejectsUnknownResponse() {
        assertNull(SosRules.parseResponse("e1", incidentId, "MAYBE", parentA, null, now, now))
        assertNull(SosRules.parseResponse("e1", "bad-id", "SEEN", parentA, null, now, now))
        assertNull(SosRules.parseResponse(null, incidentId, "SEEN", parentA, null, now, now))
        assertNull(SosRules.parseResponse("   ", incidentId, "SEEN", parentA, null, now, now))
        assertNull(SosRules.parseResponse("e1", incidentId, "SEEN", " \t", null, now, now))
        val ok = SosRules.parseResponse("e1", incidentId, "CAN_GO", parentA, " Anyuka ", now, now)
        assertNotNull(ok)
        assertEquals(SosResponse.CAN_GO, ok!!.response)
        assertEquals("Anyuka", ok.senderAlias)
    }

    // --- dedup / idempotency ---

    @Test fun duplicateResponseIsIgnored() {
        val e1 = SosResponseEvent("e1", incidentId, parentA, null, SosResponse.SEEN, now)
        val list = SosRules.applyResponse(emptyList(), e1)
        assertNotNull(list)
        assertEquals(1, list!!.size)
        // Same id again → null (ignored)
        assertNull(SosRules.applyResponse(list, e1))
    }

    @Test fun newerResponseFromSameSenderReplacesOlder() {
        val e1 = SosResponseEvent("e1", incidentId, parentA, null, SosResponse.SEEN, now)
        val e2 = SosResponseEvent("e2", incidentId, parentA, null, SosResponse.GOING, now + 1000)
        var list = SosRules.applyResponse(emptyList(), e1)!!
        list = SosRules.applyResponse(list, e2)!!
        assertEquals(1, list.size)
        assertEquals(SosResponse.GOING, list[0].response)
    }

    @Test fun responsesFromDifferentParentsCoexist() {
        val e1 = SosResponseEvent("e1", incidentId, parentA, null, SosResponse.SEEN, now)
        val e2 = SosResponseEvent("e2", incidentId, parentB, null, SosResponse.CAN_GO, now + 1000)
        var list = SosRules.applyResponse(emptyList(), e1)!!
        list = SosRules.applyResponse(list, e2)!!
        assertEquals(2, list.size)
    }

    // --- conflicting primary claims ---

    @Test fun competingClaimsCoexistWithoutOverwrite() {
        val c1 = SosPrimaryClaim("c1", incidentId, parentA, "Anyuka", now, SosPrimaryClaimStatus.PENDING)
        val c2 = SosPrimaryClaim("c2", incidentId, parentB, "Apu", now + 1000, SosPrimaryClaimStatus.PENDING)
        var list = SosRules.applyPrimaryClaim(emptyList(), c1)!!
        list = SosRules.applyPrimaryClaim(list, c2)!!
        assertEquals(2, list.size)
        assertEquals(2, list.count { it.status == SosPrimaryClaimStatus.PENDING })
        // Neither is ACCEPTED — the conflict is visible, not silently resolved.
        assertEquals(0, list.count { it.status == SosPrimaryClaimStatus.ACCEPTED })
    }

    @Test fun parentHandoffViaSupersedesIdIsRejected() {
        // 4.0: sos_primary is claim-only. Any supersedesId is rejected at parse time.
        assertNull(SosRules.parsePrimaryClaim("c2", incidentId, parentB, null, now + 1000, "c1", now))
        assertNull(SosRules.parsePrimaryClaim("  ", incidentId, parentB, null, now + 1000, null, now))
        // applyPrimaryClaim never marks ACCEPTED, even if the input object carries it.
        val c1 = SosPrimaryClaim("c1", incidentId, parentA, null, now, SosPrimaryClaimStatus.PENDING)
        var list = SosRules.applyPrimaryClaim(emptyList(), c1)!!
        val forged = SosPrimaryClaim("c2", incidentId, parentB, null, now + 1000,
            SosPrimaryClaimStatus.ACCEPTED, supersedesId = "c1")
        list = SosRules.applyPrimaryClaim(list, forged)!!
        // The forged ACCEPTED/supersedesId is stripped: c2 is PENDING, c1 untouched.
        assertEquals(SosPrimaryClaimStatus.PENDING, list.first { it.id == "c2" }.status)
        assertEquals(SosPrimaryClaimStatus.PENDING, list.first { it.id == "c1" }.status)
        assertNull(list.first { it.id == "c2" }.supersedesId)
        assertEquals(0, list.count { it.status == SosPrimaryClaimStatus.ACCEPTED })
    }

    @Test fun acceptClaimResolvesConflict() {
        val c1 = SosPrimaryClaim("c1", incidentId, parentA, null, now, SosPrimaryClaimStatus.PENDING)
        val c2 = SosPrimaryClaim("c2", incidentId, parentB, null, now + 1000, SosPrimaryClaimStatus.PENDING)
        var list = SosRules.applyPrimaryClaim(emptyList(), c1)!!
        list = SosRules.applyPrimaryClaim(list, c2)!!
        // Child explicitly accepts c2
        val after = SosRules.acceptClaim(list, "c2", now + 2000)!!
        assertEquals(SosPrimaryClaimStatus.ACCEPTED, after.first { it.id == "c2" }.status)
        assertEquals(SosPrimaryClaimStatus.WITHDRAWN, after.first { it.id == "c1" }.status)
        // Accepting a non-pending or unknown claim is a no-op
        assertNull(SosRules.acceptClaim(after, "c2", now + 3000))
        assertNull(SosRules.acceptClaim(after, "nope", now + 3000))
    }

    @Test fun parsePrimaryAcceptValidation() {
        // Valid
        val ok = SosRules.parsePrimaryAccept(incidentId, "claim-1", now, now)
        assertNotNull(ok)
        assertEquals(incidentId, ok!!.first)
        assertEquals("claim-1", ok.second)
        // Invalid incident id
        assertNull(SosRules.parsePrimaryAccept("bad-id", "claim-1", now, now))
        assertNull(SosRules.parsePrimaryAccept(null, "claim-1", now, now))
        // Blank claim id
        assertNull(SosRules.parsePrimaryAccept(incidentId, "", now, now))
        assertNull(SosRules.parsePrimaryAccept(incidentId, " \n", now, now))
        assertNull(SosRules.parsePrimaryAccept(incidentId, null, now, now))
        // Future timestamp clamped
        val future = SosRules.parsePrimaryAccept(incidentId, "claim-1", now + 10 * 60_000L, now)
        assertEquals(now, future!!.third)
    }

    @Test fun primaryAcceptRoleRequiresChild() {
        assertTrue(SosRules.senderRoleAllowedForSosType("sos_primary_accept", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_primary_accept", SosRules.ROLE_PARENT))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_primary_accept", null))
    }

    @Test fun duplicateClaimIsIgnored() {
        val c1 = SosPrimaryClaim("c1", incidentId, parentA, null, now)
        val list = SosRules.applyPrimaryClaim(emptyList(), c1)!!
        assertNull(SosRules.applyPrimaryClaim(list, c1))
    }

    // --- location share expiry ---

    @Test fun expiredLocationShareIsRejected() {
        val share = SosLocationShare("l1", incidentId, parentA, 47.5, 19.0, 10.0, now - 1000, now - 500)
        assertTrue(share.isExpired(now))
        assertNull(SosRules.parseLocationShare("l1", incidentId, parentA, 47.5, 19.0, 10.0, now - 1000, now - 500, now))
    }

    @Test fun staleLocationShareIsRejected() {
        // Fix is 15 minutes old on arrival (max age is 10 min)
        val oldAt = now - 15 * 60_000L
        assertNull(SosRules.parseLocationShare("l1", incidentId, parentA, 47.5, 19.0, 10.0, oldAt, now + 3_600_000L, now))
    }

    @Test fun locationShareTtlIsCapped() {
        val share = SosRules.parseLocationShare("l1", incidentId, parentA, 47.5, 19.0, 10.0,
            now, now + 99_000_000L, now) // asks for ~27 hours
        assertNotNull(share)
        assertTrue(share!!.expiresAt <= now + SosLocationShare.MAX_TTL_MS)
    }

    @Test fun invalidCoordinatesRejected() {
        assertNull(SosRules.parseLocationShare("l1", incidentId, parentA, 123.0, 19.0, 10.0, now, now + 60_000, now))
        assertNull(SosRules.parseLocationShare("l1", incidentId, parentA, 47.5, 999.0, 10.0, now, now + 60_000, now))
        assertNull(SosRules.parseLocationShare("l1", incidentId, parentA, 47.5, 19.0, -1.0, now, now + 60_000, now))
    }

    @Test fun locationNotAcceptedAfterResolve() {
        val share = SosLocationShare("l1", incidentId, parentA, 47.5, 19.0, 10.0, now, now + 60_000)
        assertNull(SosRules.applyLocationShare(emptyList(), share, now, incidentActive = false))
        val accepted = SosRules.applyLocationShare(emptyList(), share, now, incidentActive = true)
        assertNotNull(accepted)
    }

    @Test fun latestLocationPerParentWins() {
        val l1 = SosLocationShare("l1", incidentId, parentA, 47.5, 19.0, 10.0, now, now + 60_000)
        val l2 = SosLocationShare("l2", incidentId, parentA, 47.6, 19.1, 5.0, now + 1000, now + 61_000)
        var list = SosRules.applyLocationShare(emptyList(), l1, now, true)!!
        list = SosRules.applyLocationShare(list, l2, now + 1000, true)!!
        assertEquals(1, list.size)
        assertEquals("l2", list[0].id)
    }

    // --- chat ---

    @Test fun quickReplyRequiresKnownWire() {
        assertNull(SosRules.parseChat("m1", incidentId, parentA, null, "QUICK_REPLY", "NONEXISTENT", now, now, false))
        val ok = SosRules.parseChat("m1", incidentId, parentA, null, "QUICK_REPLY", "ON_MY_WAY", now, now, false)
        assertNotNull(ok)
        assertEquals(SosChatKind.QUICK_REPLY, ok!!.kind)
    }

    @Test fun freeTextRequiresCapability() {
        // Without the capability, FREE_TEXT is rejected
        assertNull(SosRules.parseChat("m1", incidentId, parentA, null, "FREE_TEXT", "hello", now, now, false))
        // With the capability, it is cleaned and accepted
        val ok = SosRules.parseChat("m1", incidentId, parentA, null, "FREE_TEXT", "  hello   world  ", now, now, true)
        assertNotNull(ok)
        assertEquals("hello world", ok!!.text)
    }

    @Test fun chatNotAcceptedAfterResolve() {
        val msg = SosRules.parseChat("m1", incidentId, parentA, null, "QUICK_REPLY", "OK_SEEN", now, now, false)!!
        assertNull(SosRules.applyChat(emptyList(), msg, incidentActive = false))
        assertNotNull(SosRules.applyChat(emptyList(), msg, incidentActive = true))
    }

    @Test fun duplicateChatIgnored() {
        val msg = SosRules.parseChat("m1", incidentId, parentA, null, "QUICK_REPLY", "OK_SEEN", now, now, false)!!
        val list = SosRules.applyChat(emptyList(), msg, true)!!
        assertNull(SosRules.applyChat(list, msg, true))
    }

    // --- resolution ---

    @Test fun resolveIsIdempotent() {
        val inc = SosIncident(incidentId, childId, now)
        val resolved = SosRules.resolve(inc, childId, now + 1000)
        assertEquals(SosIncidentStatus.RESOLVED, resolved.status)
        assertEquals(now + 1000, resolved.resolvedAt)
        // Resolving again is a no-op
        val again = SosRules.resolve(resolved, childId, now + 2000)
        assertEquals(resolved, again)
    }

    @Test fun resolvedIncidentsArePrunedAfterRetention() {
        val active = SosIncidentState(SosIncident("aaaaaaaa-0000-0000-0000-000000000001", childId, now))
        val resolvedRecent = SosIncidentState(
            SosIncident("aaaaaaaa-0000-0000-0000-000000000002", childId, now - 1000,
                SosIncidentStatus.RESOLVED, now - 500, childId)
        )
        val resolvedOld = SosIncidentState(
            SosIncident("aaaaaaaa-0000-0000-0000-000000000003", childId, now - 48 * 3_600_000L,
                SosIncidentStatus.RESOLVED, now - 47 * 3_600_000L, childId)
        )
        val pruned = SosRules.pruneIncidents(listOf(active, resolvedRecent, resolvedOld), now)
        assertEquals(2, pruned.size)
        assertTrue(pruned.any { it.incident.id == active.incident.id })
        assertTrue(pruned.any { it.incident.id == resolvedRecent.incident.id })
        assertFalse(pruned.any { it.incident.id == resolvedOld.incident.id })
    }

    // --- event ordering ---

    @Test fun explicitOrderingByTimestampThenId() {
        assertTrue(SosRules.compareEvents(100, "b", 200, "a") < 0)
        assertTrue(SosRules.compareEvents(200, "a", 100, "b") > 0)
        assertTrue(SosRules.compareEvents(100, "a", 100, "b") < 0)
        assertTrue(SosRules.compareEvents(100, "b", 100, "a") > 0)
        assertEquals(0, SosRules.compareEvents(100, "a", 100, "a"))
    }

    // --- legacy compatibility ---

    @Test fun legacySosSignalCategoryStillExists() {
        // The legacy SOS path (category SOS / severity HIGH) is untouched.
        assertEquals("SOS", com.childsafety.engine.family.SignalCategory.SOS.name)
        assertEquals("HIGH", com.childsafety.engine.family.Severity.HIGH.name)
    }

    @Test fun sos2CapabilityName() {
        assertEquals("sos2", com.childsafety.engine.family.Caps.SOS2)
        assertEquals("sos2_free_text", com.childsafety.engine.family.Caps.SOS2_FREE_TEXT)
        assertTrue(com.childsafety.engine.family.Caps.ALL.contains(com.childsafety.engine.family.Caps.SOS2))
        assertTrue(com.childsafety.engine.family.Caps.ALL.contains(com.childsafety.engine.family.Caps.SOS2_FREE_TEXT))
    }

    // --- incident state aggregation ---

    @Test fun incidentStateExposesPrimaryAndCompeting() {
        val inc = SosIncident(incidentId, childId, now)
        val c1 = SosPrimaryClaim("c1", incidentId, parentA, null, now, SosPrimaryClaimStatus.ACCEPTED)
        val c2 = SosPrimaryClaim("c2", incidentId, parentB, null, now + 1, SosPrimaryClaimStatus.PENDING)
        val state = SosIncidentState(inc, primaryClaims = listOf(c1, c2))
        assertEquals(parentA, state.primaryResponderId)
        assertEquals(1, state.competingClaims.size)
        assertEquals("c2", state.competingClaims[0].id)
    }

    @Test fun latestResponsesPerParent() {
        val inc = SosIncident(incidentId, childId, now)
        val r1 = SosResponseEvent("r1", incidentId, parentA, null, SosResponse.SEEN, now)
        val r2 = SosResponseEvent("r2", incidentId, parentA, null, SosResponse.GOING, now + 1000)
        val r3 = SosResponseEvent("r3", incidentId, parentB, null, SosResponse.CAN_GO, now + 500)
        val state = SosIncidentState(inc, responses = listOf(r1, r2, r3))
        val latest = state.latestResponses()
        assertEquals(2, latest.size)
        assertEquals(SosResponse.GOING, latest.first { it.senderId == parentA }.response)
        assertEquals(SosResponse.CAN_GO, latest.first { it.senderId == parentB }.response)
    }

    // --- sender-role enforcement (4.0 gap 1) ---

    @Test fun parentCannotForgeChildSosIncident() {
        // A parent-role sender trying to send sos_incident is rejected (fail closed).
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_incident", SosRules.ROLE_PARENT))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_incident", null))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_incident", "UNKNOWN"))
        // Only a child-role sender may create incidents.
        assertTrue(SosRules.senderRoleAllowedForSosType("sos_incident", SosRules.ROLE_CHILD))
    }

    @Test fun parentCannotForgeChildSosResolve() {
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_resolve", SosRules.ROLE_PARENT))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_resolve", null))
        assertTrue(SosRules.senderRoleAllowedForSosType("sos_resolve", SosRules.ROLE_CHILD))
    }

    @Test fun childCannotForgeParentResponses() {
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_response", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_response", null))
        assertTrue(SosRules.senderRoleAllowedForSosType("sos_response", SosRules.ROLE_PARENT))
    }

    @Test fun childCannotForgeParentPrimaryClaims() {
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_primary", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_primary", null))
        assertTrue(SosRules.senderRoleAllowedForSosType("sos_primary", SosRules.ROLE_PARENT))
    }

    @Test fun childCannotForgeParentLocation() {
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_location", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_location", null))
        assertTrue(SosRules.senderRoleAllowedForSosType("sos_location", SosRules.ROLE_PARENT))
    }

    @Test fun chatAllowsBothRolesButNotUnknown() {
        assertTrue(SosRules.senderRoleAllowedForSosType("sos_chat", SosRules.ROLE_CHILD))
        assertTrue(SosRules.senderRoleAllowedForSosType("sos_chat", SosRules.ROLE_PARENT))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_chat", null))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_chat", "UNKNOWN"))
    }

    @Test fun unknownSosTypeAlwaysRejected() {
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_unknown", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_unknown", SosRules.ROLE_PARENT))
        assertFalse(SosRules.senderRoleAllowedForSosType("sos_unknown", null))
    }

    // --- legacy sender-role enforcement ---

    @Test fun parentCannotForgeLegacySignalWhenRoleKnown() {
        assertFalse(SosRules.senderRoleAllowedForLegacyType("signal", SosRules.ROLE_PARENT))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("location", SosRules.ROLE_PARENT))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("heartbeat", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("signal", SosRules.ROLE_CHILD))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("location", SosRules.ROLE_CHILD))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("heartbeat", SosRules.ROLE_CHILD))
    }

    @Test fun legacyTypesAllowedWhenRoleUnknown() {
        // Older relay without role in member rows: legacy types keep working (compatibility).
        assertTrue(SosRules.senderRoleAllowedForLegacyType("signal", null))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("location", null))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("heartbeat", null))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("time_answer", null))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("limits_update", null))
    }

    @Test fun childCannotForgeParentDirectionTypesWhenRoleKnown() {
        // 4.0 hardening: a known CHILD sender must not forge parent-direction types.
        assertFalse(SosRules.senderRoleAllowedForLegacyType("time_answer", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("pause_answer", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("limits_update", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("agreement_update", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("quick_action", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("protection_update", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("child_settings", SosRules.ROLE_CHILD))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("app_list_request", SosRules.ROLE_CHILD))
        // ...and a known PARENT sender passes them.
        assertTrue(SosRules.senderRoleAllowedForLegacyType("time_answer", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("pause_answer", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("limits_update", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("agreement_update", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("quick_action", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("protection_update", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("child_settings", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("app_list_request", SosRules.ROLE_PARENT))
    }

    @Test fun bidirectionalLegacyTypesAllowedFromEitherKnownRole() {
        // pin_update and parent_hello are bidirectional / either-role.
        assertTrue(SosRules.senderRoleAllowedForLegacyType("pin_update", SosRules.ROLE_CHILD))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("pin_update", SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType("parent_hello", SosRules.ROLE_PARENT))
    }

    // --- newest-wins regression tests (4.0 hardening, issue 2) ---

    @Test fun lateOlderResponseNeverReplacesNewer() {
        // Newer event arrives first.
        val newer = SosResponseEvent("e2", incidentId, parentA, null, SosResponse.GOING, now + 1000)
        var list = SosRules.applyResponse(emptyList(), newer)!!
        assertEquals(1, list.size)
        assertEquals(SosResponse.GOING, list[0].response)
        // Late-arriving older event from the same sender: must be ignored (newest-wins).
        val older = SosResponseEvent("e1", incidentId, parentA, null, SosResponse.SEEN, now)
        assertNull(SosRules.applyResponse(list, older))
        assertEquals(1, list.size)
        assertEquals(SosResponse.GOING, list[0].response)
    }

    @Test fun responseTieBreakByIdWhenSameTimestamp() {
        // Same timestamp: the lexicographically larger id wins.
        val a = SosResponseEvent("aaa", incidentId, parentA, null, SosResponse.SEEN, now)
        val b = SosResponseEvent("bbb", incidentId, parentA, null, SosResponse.GOING, now)
        var list = SosRules.applyResponse(emptyList(), a)!!
        // "bbb" > "aaa" at the same timestamp: b is newer, replaces a.
        list = SosRules.applyResponse(list, b)!!
        assertEquals(1, list.size)
        assertEquals("bbb", list[0].id)
        // Now the reverse: "aaa" arriving after "bbb" at the same timestamp is older, ignored.
        assertNull(SosRules.applyResponse(list, a))
        assertEquals("bbb", list[0].id)
    }

    @Test fun lateOlderLocationShareNeverReplacesNewer() {
        val newer = SosLocationShare("l2", incidentId, parentA, 47.6, 19.1, 5.0, now + 1000, now + 61_000)
        var list = SosRules.applyLocationShare(emptyList(), newer, now + 1000, true)!!
        assertEquals(1, list.size)
        assertEquals("l2", list[0].id)
        // Late-arriving older share from the same sender: must be ignored.
        val older = SosLocationShare("l1", incidentId, parentA, 47.5, 19.0, 10.0, now, now + 60_000)
        assertNull(SosRules.applyLocationShare(list, older, now + 1000, true))
        assertEquals(1, list.size)
        assertEquals("l2", list[0].id)
    }

    @Test fun locationShareTieBreakByIdWhenSameTimestamp() {
        val a = SosLocationShare("aaa", incidentId, parentA, 47.5, 19.0, 10.0, now, now + 60_000)
        val b = SosLocationShare("bbb", incidentId, parentA, 47.6, 19.1, 5.0, now, now + 60_000)
        var list = SosRules.applyLocationShare(emptyList(), a, now, true)!!
        list = SosRules.applyLocationShare(list, b, now, true)!!
        assertEquals(1, list.size)
        assertEquals("bbb", list[0].id)
        assertNull(SosRules.applyLocationShare(list, a, now, true))
        assertEquals("bbb", list[0].id)
    }

    @Test fun outOfOrderDeliveryIsDeterministic() {
        // Deliver events in reverse order; the final state must be the same as in-order delivery.
        val e1 = SosResponseEvent("e1", incidentId, parentA, null, SosResponse.SEEN, now)
        val e2 = SosResponseEvent("e2", incidentId, parentA, null, SosResponse.CAN_GO, now + 1000)
        val e3 = SosResponseEvent("e3", incidentId, parentA, null, SosResponse.GOING, now + 2000)
        // In-order: e1, e2, e3
        var inOrder = SosRules.applyResponse(emptyList(), e1)!!
        inOrder = SosRules.applyResponse(inOrder, e2)!!
        inOrder = SosRules.applyResponse(inOrder, e3)!!
        // Out-of-order: e3, e1, e2
        var outOfOrder = SosRules.applyResponse(emptyList(), e3)!!
        outOfOrder = SosRules.applyResponse(outOfOrder, e1) ?: outOfOrder
        outOfOrder = SosRules.applyResponse(outOfOrder, e2) ?: outOfOrder
        assertEquals(inOrder.size, outOfOrder.size)
        assertEquals(inOrder[0].id, outOfOrder[0].id)
        assertEquals(SosResponse.GOING, outOfOrder[0].response)
    }
}
