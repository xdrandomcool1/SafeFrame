package com.childsafety.engine.ui.child

import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.SosChatKind
import com.childsafety.engine.family.SosChatMessage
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0 SOS 2.0 child surface: the pure mapping [Sos2ChildFormat] pins what the child's screen
 * shows — focused incident, latest-per-parent responses, competing claims never hidden, latest
 * unexpired location shares with no history, honest unknown aliases, the child-capability free-text
 * gate. Pure JVM test, no Android.
 */
class Sos2ChildFormatTest {

    private val now = 1_766_000_000_000L
    private val incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    private val childId = "child-device-0001"
    private val parentA = "parent-device-aaaa"
    private val parentB = "parent-device-bbbb"

    private fun incident(
        id: String = incidentId,
        active: Boolean = true,
        createdAt: Long = now - 60_000L,
        resolvedAt: Long? = null
    ) = SosIncident(
        id, createdBy = childId, createdAt = createdAt,
        status = if (active) SosIncidentStatus.ACTIVE else SosIncidentStatus.RESOLVED,
        resolvedAt = resolvedAt
    )

    private fun response(
        id: String, sender: String, r: SosResponse, at: Long, alias: String? = null
    ) = SosResponseEvent(id, incidentId, sender, alias, r, at)

    private fun claim(
        id: String, sender: String, status: SosPrimaryClaimStatus, at: Long, alias: String? = null
    ) = SosPrimaryClaim(id, incidentId, sender, alias, at, status)

    private fun share(
        id: String, sender: String, at: Long, expiresAt: Long, accuracy: Double = 12.0
    ) = SosLocationShare(id, incidentId, sender, 47.5, 19.0, accuracy, at, expiresAt)

    // --- focusIncident ---

    @Test fun noIncidentMeansNoSurface() {
        assertNull(Sos2ChildFormat.focusIncident(emptyList(), now))
    }

    @Test fun activeIncidentWinsOverResolved() {
        val resolved = SosIncidentState(incident(active = false, resolvedAt = now - 1_000L))
        val active = SosIncidentState(incident(id = "b2c3d4e5-f6a7-8901-bcde-f12345678901"))
        // Even listed after the resolved one, the active incident is the focus.
        assertEquals(active.incident.id, Sos2ChildFormat.focusIncident(listOf(resolved, active), now)?.incident?.id)
    }

    @Test fun newestActiveIncidentIsTheFocus() {
        val older = SosIncidentState(incident(id = "b2c3d4e5-f6a7-8901-bcde-f12345678901", createdAt = now - 120_000L))
        val newer = SosIncidentState(incident(createdAt = now - 60_000L))
        // The store keeps active incidents newest first; the focus is the first active one.
        assertEquals(newer.incident.id, Sos2ChildFormat.focusIncident(listOf(newer, older), now)?.incident?.id)
    }

    @Test fun closedIncidentIsNotShown() {
        // 4.0.4: with no SOS in progress the child's "Ma" shows no SOS card at all.
        val resolved = SosIncidentState(incident(active = false, resolvedAt = now - 1_000L))
        assertNull(Sos2ChildFormat.focusIncident(listOf(resolved), now))
    }

    @Test fun resolvedIncidentOlderThanRetentionIsForgotten() {
        val old = SosIncidentState(incident(active = false, resolvedAt = now - SosRules.RESOLVED_RETENTION_MS - 1L))
        assertNull(Sos2ChildFormat.focusIncident(listOf(old), now))
    }

    @Test fun resolvedIncidentWithoutResolvedAtIsNotTheFocus() {
        val broken = SosIncidentState(incident(active = false, resolvedAt = null))
        assertNull(Sos2ChildFormat.focusIncident(listOf(broken), now))
    }

    // --- the child-capability free-text gate ---

    @Test fun freeTextIsAnnouncedButStillRequiresTheChildCapability() {
        assertFalse(Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet()))
        assertFalse(Sos2ChildFormat.freeTextAllowed(setOf(Caps.SOS2), setOf(Caps.SOS2)))
        // New builds announce the cap; an older child that does not announce it stays blocked.
        assertTrue(Caps.SOS2_FREE_TEXT in Caps.ALL)
        assertTrue("the production child role uses its own Caps.ALL for its own incident",
            Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet(), DeviceRole.CHILD, childId, emptySet(), childId))
        assertFalse("a child cannot use its own cap for another child's incident",
            Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet(), DeviceRole.CHILD, childId, emptySet(), "child-device-0002"))
        assertFalse("unknown local identity fails closed",
            Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet(), DeviceRole.CHILD, childId, emptySet(), null))
        assertFalse("family childCaps alone is not parent authority",
            Sos2ChildFormat.freeTextAllowed(emptySet(), Caps.ALL, DeviceRole.PARENT, childId, emptySet()))
        assertTrue("the authenticated incident creator's own cap enables it",
            Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet(), DeviceRole.PARENT, childId, setOf(childId),
                sosFreeTextHeartbeatAt = mapOf(childId to 100L)))
    }

    @Test fun freeTextOnlyWithTheIncidentCreatorsOwnCapability() {
        assertFalse("a parent's announcement alone never enables free text",
            Sos2ChildFormat.freeTextAllowed(setOf(Caps.SOS2_FREE_TEXT), emptySet(), DeviceRole.PARENT, childId, emptySet()))
        assertFalse("family-wide childCaps alone never enables free text",
            Sos2ChildFormat.freeTextAllowed(emptySet(), setOf(Caps.SOS2_FREE_TEXT), DeviceRole.PARENT, childId, emptySet()))
        assertFalse("a blank creator never enables this incident",
            Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet(), DeviceRole.PARENT, "  ", setOf("  ")))
        assertFalse("another child's cap never enables this incident",
            Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet(), DeviceRole.PARENT, "child-device-0002", setOf(childId),
                sosFreeTextHeartbeatAt = mapOf(childId to 100L)))
        assertFalse("a future-dated proof is denied at the gate",
            Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet(), DeviceRole.PARENT, childId, setOf(childId),
                sosFreeTextHeartbeatAt = mapOf(childId to 200L), receivedAt = 100L))
        assertTrue(
            Sos2ChildFormat.freeTextAllowed(emptySet(), emptySet(), DeviceRole.PARENT, childId, setOf(childId),
                sosFreeTextHeartbeatAt = mapOf(childId to 100L), receivedAt = 100L)
        )
    }

    // --- accuracy formatting ---

    @Test fun accuracyRoundsToWholeMetresHalvesUp() {
        assertEquals("±12 m", Sos2ChildFormat.formatAccuracy(12.4))
        assertEquals("±13 m", Sos2ChildFormat.formatAccuracy(12.5))
        assertEquals("±1501 m", Sos2ChildFormat.formatAccuracy(1500.6))
    }

    @Test fun accuracyNeverDropsBelowOneMetre() {
        assertEquals("±1 m", Sos2ChildFormat.formatAccuracy(0.0))
        assertEquals("±1 m", Sos2ChildFormat.formatAccuracy(0.2))
    }

    @Test fun insaneAccuracyIsOmittedNotGuessed() {
        assertNull(Sos2ChildFormat.formatAccuracy(Double.NaN))
        assertNull(Sos2ChildFormat.formatAccuracy(Double.POSITIVE_INFINITY))
        assertNull(Sos2ChildFormat.formatAccuracy(-3.0))
    }

    // --- honest display names ---

    @Test fun blankAliasIsUnknownNotFabricated() {
        assertNull(Sos2ChildFormat.displayName(null))
        assertNull(Sos2ChildFormat.displayName(""))
        assertNull(Sos2ChildFormat.displayName("   "))
        assertEquals("Anya", Sos2ChildFormat.displayName("Anya"))
    }

    // --- location shares: latest unexpired per parent, no history, active only ---

    @Test fun resolvedIncidentShowsNoLocationAtAll() {
        val state = SosIncidentState(
            incident(active = false, resolvedAt = now - 1_000L),
            locationShares = listOf(share("s1", parentA, now - 10_000L, now + 60_000L))
        )
        assertTrue(Sos2ChildFormat.activeLocationShares(state, now).isEmpty())
        val view = Sos2ChildFormat.view(state, now, emptySet(), emptySet())
        assertTrue(view.locationShares.isEmpty())
        assertFalse("a resolved incident never claims live shares", view.hadLocationShares)
    }

    @Test fun expiredSharesAreFilteredOut() {
        val state = SosIncidentState(
            incident(),
            locationShares = listOf(
                share("s1", parentA, now - 100_000L, now - 1L), // expired one ms ago
                share("s2", parentB, now - 10_000L, now + 60_000L)
            )
        )
        val shares = Sos2ChildFormat.activeLocationShares(state, now)
        assertEquals(1, shares.size)
        assertEquals(parentB, shares[0].senderId)
    }

    @Test fun latestSharePerParentWinsNoHistory() {
        val state = SosIncidentState(
            incident(),
            locationShares = listOf(
                share("s1", parentA, now - 50_000L, now + 60_000L),
                share("s2", parentA, now - 10_000L, now + 60_000L), // same parent, newer
                share("s3", parentB, now - 30_000L, now + 60_000L)
            )
        )
        val shares = Sos2ChildFormat.activeLocationShares(state, now)
        assertEquals(2, shares.size)
        assertEquals("s2", shares[0].id) // newest first
        assertEquals("s3", shares[1].id)
        assertTrue(shares.none { it.id == "s1" }) // the older fix of parent A is history, hidden
    }

    // --- responses: latest per parent ---

    @Test fun latestResponsePerParentNewestFirst() {
        val state = SosIncidentState(
            incident(),
            responses = listOf(
                response("r1", parentA, SosResponse.SEEN, now - 50_000L, "Anya"),
                response("r2", parentA, SosResponse.GOING, now - 10_000L, "Anya"), // newer wins
                response("r3", parentB, SosResponse.CANNOT_GO, now - 30_000L)
            )
        )
        val rows = Sos2ChildFormat.view(state, now, emptySet(), emptySet()).responses
        assertEquals(2, rows.size)
        assertEquals(SosResponse.GOING, rows[0].response)
        assertEquals(parentA, rows[0].senderId)
        assertEquals("Anya", rows[0].displayName)
        assertEquals(SosResponse.CANNOT_GO, rows[1].response)
        assertNull("no alias given stays honestly unknown", rows[1].displayName)
    }

    // --- primary claims: conflicts are shown, never hidden ---

    @Test fun competingClaimsCoexistInTheView() {
        val state = SosIncidentState(
            incident(),
            primaryClaims = listOf(
                claim("c1", parentA, SosPrimaryClaimStatus.PENDING, now - 50_000L, "Anya"),
                claim("c2", parentB, SosPrimaryClaimStatus.PENDING, now - 10_000L, "Apa")
            )
        )
        val view = Sos2ChildFormat.view(state, now, emptySet(), emptySet())
        assertNull(view.acceptedClaim)
        assertEquals(2, view.competingClaims.size)
        assertEquals(setOf(parentA, parentB), view.competingClaims.map { it.claimantId }.toSet())
    }

    @Test fun acceptedClaimIsSingledOutAndPendingOnesStayVisible() {
        val state = SosIncidentState(
            incident(),
            primaryClaims = listOf(
                claim("c1", parentA, SosPrimaryClaimStatus.ACCEPTED, now - 50_000L, "Anya"),
                claim("c2", parentB, SosPrimaryClaimStatus.PENDING, now - 10_000L, "Apa")
            )
        )
        val view = Sos2ChildFormat.view(state, now, emptySet(), emptySet())
        assertEquals(parentA, view.acceptedClaim?.claimantId)
        assertEquals(1, view.competingClaims.size)
        assertEquals(parentB, view.competingClaims[0].claimantId)
    }

    // --- claim acceptance: only on the child's own active incident ---

    @Test fun acceptClaimsOnlyOnOwnActiveIncident() {
        // The fixture incident is created by "child-device-0001" (see incident()).
        val mine = SosIncidentState(incident())
        assertTrue(
            "the creating child may accept on its own active incident",
            Sos2ChildFormat.view(mine, now, emptySet(), emptySet(), ownDeviceId = "child-device-0001").canAcceptClaims
        )
        assertFalse(
            "another device id never gets the accept button",
            Sos2ChildFormat.view(mine, now, emptySet(), emptySet(), ownDeviceId = "parent-device-aaaa").canAcceptClaims
        )
        assertFalse(
            "unknown local device id fails closed (no button until the identity is read)",
            Sos2ChildFormat.view(mine, now, emptySet(), emptySet()).canAcceptClaims
        )
    }

    @Test fun resolvedIncidentNeverOffersClaimAcceptance() {
        val resolved = SosIncidentState(incident(active = false, resolvedAt = now - 1_000L))
        assertFalse(
            Sos2ChildFormat.view(resolved, now, emptySet(), emptySet(), ownDeviceId = "child-device-0001").canAcceptClaims
        )
    }

    @Test fun acceptButtonUsesClaimIdNotDeviceId() {
        // The UI calls sosAcceptPrimary(incidentId, claim.id) — the row must carry the claim id.
        val state = SosIncidentState(
            incident(),
            primaryClaims = listOf(claim("c9", parentA, SosPrimaryClaimStatus.PENDING, now - 10_000L, "Anya"))
        )
        val view = Sos2ChildFormat.view(state, now, emptySet(), emptySet(), ownDeviceId = "child-device-0001")
        assertTrue(view.canAcceptClaims)
        assertEquals("c9", view.competingClaims.single().claimId)
        assertEquals("Anya", view.competingClaims.single().displayName)
    }

    // --- resolve stops chat/location input ---

    @Test fun resolvedIncidentCannotChatOrResolveAgain() {
        val active = Sos2ChildFormat.view(SosIncidentState(incident()), now, emptySet(), emptySet())
        assertTrue(active.canChat)
        assertTrue(active.canResolve)
        val resolved = Sos2ChildFormat.view(
            SosIncidentState(incident(active = false, resolvedAt = now - 1_000L)), now, emptySet(), emptySet()
        )
        assertFalse(resolved.canChat)
        assertFalse(resolved.canResolve)
        assertFalse(resolved.active)
        assertEquals(now - 1_000L, resolved.resolvedAt)
    }

    @Test fun expiredSharesAreSaidToHaveExisted() {
        val state = SosIncidentState(
            incident(),
            locationShares = listOf(share("s1", parentA, now - 100_000L, now - 1L))
        )
        val view = Sos2ChildFormat.view(state, now, emptySet(), emptySet())
        assertTrue(view.locationShares.isEmpty())
        assertTrue("the UI must say the share expired, not pretend nothing was shared", view.hadLocationShares)
    }

    // --- chat mapping + the location alias learned from real events ---

    @Test fun chatRowsKeepKindAndText() {
        val state = SosIncidentState(
            incident(),
            chat = listOf(
                SosChatMessage("m1", incidentId, parentA, "Anya", SosChatKind.QUICK_REPLY, "STAY_CALM", now - 10_000L),
                SosChatMessage("m2", incidentId, parentB, null, SosChatKind.FREE_TEXT, "Hívlak", now - 5_000L)
            )
        )
        // The incident creator's authenticated cap enables the composer; family/parent caps alone do not.
        val view = Sos2ChildFormat.view(
            state, now, emptySet(), setOf(Caps.SOS2_FREE_TEXT), sosFreeTextChildIds = setOf(childId),
            sosFreeTextHeartbeatAt = mapOf(childId to 100L)
        )
        assertEquals(2, view.chat.size)
        assertEquals(SosChatKind.QUICK_REPLY, view.chat[0].kind)
        assertEquals("STAY_CALM", view.chat[0].text) // wire name kept; the UI localises it
        assertEquals(SosChatKind.FREE_TEXT, view.chat[1].kind)
        assertNull(view.chat[1].displayName)
        assertTrue(view.freeTextAllowed)
        // parentCaps alone must never enable free text (4.0.2)
        assertFalse(Sos2ChildFormat.view(state, now, setOf(Caps.SOS2_FREE_TEXT), emptySet()).freeTextAllowed)
    }

    @Test fun locationShareNameComesOnlyFromRealAliases() {
        val state = SosIncidentState(
            incident(),
            responses = listOf(response("r1", parentA, SosResponse.SEEN, now - 10_000L, "Anya")),
            locationShares = listOf(
                share("s1", parentA, now - 5_000L, now + 60_000L),
                share("s2", parentB, now - 4_000L, now + 60_000L) // parent B never gave an alias
            )
        )
        val view = Sos2ChildFormat.view(state, now, emptySet(), emptySet())
        assertEquals(2, view.locationShares.size)
        val bySender = view.locationShares.associateBy { it.senderId }
        assertEquals("Anya", bySender[parentA]?.displayName)
        assertNull("no fabricated name for the silent parent", bySender[parentB]?.displayName)
        assertEquals("±12 m", bySender[parentA]?.accuracyText)
    }

    // --- the child's own quick replies ---

    @Test fun childQuickRepliesAreValidProtocolWireNames() {
        assertTrue(Sos2ChildFormat.CHILD_QUICK_REPLIES.isNotEmpty())
        Sos2ChildFormat.CHILD_QUICK_REPLIES.forEach {
            assertEquals(it, SosQuickReply.fromWire(it.wire))
            assertTrue(SosQuickReply.entries.contains(it))
        }
        assertTrue(Sos2ChildFormat.CHILD_QUICK_REPLIES.contains(SosQuickReply.OK_SEEN))
        assertTrue(Sos2ChildFormat.CHILD_QUICK_REPLIES.contains(SosQuickReply.CALLING_YOU))
    }
}
