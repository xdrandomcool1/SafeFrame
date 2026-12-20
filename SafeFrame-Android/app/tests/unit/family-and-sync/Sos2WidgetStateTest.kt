package com.childsafety.engine

import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosIncidentStatus
import com.childsafety.engine.family.SosPrimaryClaim
import com.childsafety.engine.family.SosPrimaryClaimStatus
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.SosResponseEvent
import com.childsafety.engine.widget.ParentWidgetChildSnapshot
import com.childsafety.engine.widget.Sos2ClaimSummary
import com.childsafety.engine.widget.Sos2ResponseSummary
import com.childsafety.engine.widget.Sos2WidgetStateMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0 (SOS 2.0): pure state-mapping tests for the widget incident views. Verifies role gating,
 * response/claim summaries, family scoping, and that unknown data is never fabricated.
 * Mirrors the pure-Kotlin pattern of SosProtocolTest — no Android imports.
 */
class Sos2WidgetStateTest {

    private val now = 1_766_000_000_000L
    private val incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    private val incidentId2 = "b2c3d4e5-f6a7-8901-bcde-f12345678901"
    private val childId = "child-device-0001"
    private val parentA = "parent-device-aaaa"
    private val parentB = "parent-device-bbbb"

    private fun activeIncident(id: String = incidentId, createdAt: Long = now) =
        SosIncidentState(SosIncident(id, childId, createdAt))

    private fun resolvedIncident(id: String = incidentId2, createdAt: Long = now - 10_000L) =
        SosIncidentState(
            SosIncident(id, childId, createdAt, SosIncidentStatus.RESOLVED, now - 5_000L, childId)
        )

    // --- child view ---

    @Test fun childViewEmptyWhenNoIncidents() {
        val state = FamilyState(onboarded = true, role = DeviceRole.CHILD, childName = "Bence")
        val view = Sos2WidgetStateMapper.childView(state, now, "Gyerek")
        assertFalse(view.hasActiveIncident)
        assertNull(view.newestActive)
        assertTrue(view.activeIncidents.isEmpty())
    }

    @Test fun childViewNotForParentRole() {
        val state = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(activeIncident())
        )
        val view = Sos2WidgetStateMapper.childView(state, now, "Gyerek")
        assertFalse("parent role must not get a child incident view", view.hasActiveIncident)
        assertTrue(view.activeIncidents.isEmpty())
    }

    @Test fun childViewShowsActiveIncidentWithNoResponses() {
        val state = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(activeIncident())
        )
        val view = Sos2WidgetStateMapper.childView(state, now, "Gyerek")
        assertTrue(view.hasActiveIncident)
        val item = view.newestActive!!
        assertTrue(item.isActive)
        assertEquals(Sos2ResponseSummary.NO_RESPONSE, item.responseSummary)
        assertEquals(0, item.responseCount)
        assertEquals(Sos2ClaimSummary.NONE, item.claimSummary)
        assertNull(item.primaryAlias)
        assertNull("child view items carry no family scope", item.familyId)
        assertEquals("Bence", item.childName)
    }

    @Test fun childViewShowsResponsesAndAcceptedClaim() {
        val inc = activeIncident()
        val withData = inc.copy(
            responses = listOf(
                SosResponseEvent("r1", incidentId, parentA, "Anyuka", SosResponse.SEEN, now - 3_000L),
                SosResponseEvent("r2", incidentId, parentA, "Anyuka", SosResponse.GOING, now - 1_000L),
                SosResponseEvent("r3", incidentId, parentB, "Apuka", SosResponse.CAN_GO, now - 2_000L)
            ),
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, "Anyuka", now - 500L, SosPrimaryClaimStatus.ACCEPTED)
            )
        )
        val state = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(withData)
        )
        val view = Sos2WidgetStateMapper.childView(state, now, "Gyerek")
        val item = view.newestActive!!
        assertEquals(Sos2ResponseSummary.HAS_RESPONSES, item.responseSummary)
        // Latest per parent: Anyuka's GOING (newer) wins over her SEEN; Apuka's CAN_GO.
        assertEquals(2, item.responseCount)
        assertEquals(SosResponse.GOING, item.latestResponses.first { it.senderAlias == "Anyuka" }.response)
        assertEquals(SosResponse.CAN_GO, item.latestResponses.first { it.senderAlias == "Apuka" }.response)
        assertEquals(Sos2ClaimSummary.ACCEPTED, item.claimSummary)
        assertEquals("Anyuka", item.primaryAlias)
        assertEquals(0, item.competingCount)
    }

    @Test fun childViewShowsCompetingClaims() {
        val inc = activeIncident().copy(
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, "Anyuka", now - 2_000L, SosPrimaryClaimStatus.PENDING),
                SosPrimaryClaim("c2", incidentId, parentB, "Apuka", now - 1_000L, SosPrimaryClaimStatus.PENDING)
            )
        )
        val state = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val item = Sos2WidgetStateMapper.childView(state, now, "Gyerek").newestActive!!
        assertEquals(Sos2ClaimSummary.COMPETING, item.claimSummary)
        assertEquals(2, item.competingCount)
        assertNull(item.primaryAlias)
    }

    @Test fun childViewShowsSinglePendingClaim() {
        val inc = activeIncident().copy(
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, null, now - 1_000L, SosPrimaryClaimStatus.PENDING)
            )
        )
        val state = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val item = Sos2WidgetStateMapper.childView(state, now, "Gyerek").newestActive!!
        assertEquals(Sos2ClaimSummary.PENDING_ONE, item.claimSummary)
        assertEquals(1, item.competingCount)
    }

    @Test fun childViewActiveFirstThenResolved() {
        val state = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(resolvedIncident(), activeIncident())
        )
        val view = Sos2WidgetStateMapper.childView(state, now, "Gyerek")
        assertEquals(2, view.activeIncidents.size)
        assertTrue("active incident sorts first", view.activeIncidents[0].isActive)
        assertFalse("resolved incident sorts after", view.activeIncidents[1].isActive)
        assertTrue(view.hasActiveIncident)
    }

    @Test fun childViewResolvedOnlyHasNoActiveIncident() {
        val state = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(resolvedIncident())
        )
        val view = Sos2WidgetStateMapper.childView(state, now, "Gyerek")
        assertFalse(view.hasActiveIncident)
        assertNull(view.newestActive?.takeIf { it.isActive })
        // The resolved incident is still listed (labelled), just not active.
        assertEquals(1, view.activeIncidents.size)
        assertFalse(view.activeIncidents[0].isActive)
    }

    @Test fun childViewBlankNameFallsBackToDefault() {
        val state = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "",
            sosIncidents = listOf(activeIncident())
        )
        val item = Sos2WidgetStateMapper.childView(state, now, "Gyerek").newestActive!!
        assertEquals("Gyerek", item.childName)
    }

    // --- parent view ---

    @Test fun parentViewEmptyWhenNoIncidents() {
        val children = listOf(
            ParentWidgetChildSnapshot("fam-a", "primary", "Bence",
                FamilyState(onboarded = true, role = DeviceRole.PARENT, childName = "Bence"), 0)
        )
        val view = Sos2WidgetStateMapper.parentView(children, "Gyerek")
        assertTrue(view.isEmpty)
        assertEquals(0, view.totalActive)
        assertFalse(view.multiChild)
    }

    @Test fun parentViewNotForChildRole() {
        val children = listOf(
            ParentWidgetChildSnapshot("fam-a", "primary", "Bence",
                FamilyState(onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
                    sosIncidents = listOf(activeIncident())), 0)
        )
        val view = Sos2WidgetStateMapper.parentView(children, "Gyerek")
        assertTrue("child-role state must not produce parent incident items", view.isEmpty)
    }

    @Test fun parentViewAggregatesAcrossChildrenWithFamilyScope() {
        val childA = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(activeIncident(incidentId, now - 5_000L))
        )
        val childB = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Anna",
            sosIncidents = listOf(activeIncident(incidentId2, now - 1_000L))
        )
        val view = Sos2WidgetStateMapper.parentView(
            listOf(
                ParentWidgetChildSnapshot("fam-a", "primary", "Bence", childA, 0),
                ParentWidgetChildSnapshot("fam-b", "fam-b", "Anna", childB, 0)
            ),
            "Gyerek"
        )
        assertEquals(2, view.totalActive)
        assertTrue(view.multiChild)
        assertEquals(2, view.activeIncidents.size)
        // Newest first: Anna's incident (now-1000) before Bence's (now-5000).
        assertEquals("Anna", view.activeIncidents[0].childName)
        assertEquals("fam-b", view.activeIncidents[0].familyId)
        assertEquals("Bence", view.activeIncidents[1].childName)
        assertEquals("fam-a", view.activeIncidents[1].familyId)
    }

    @Test fun parentViewKeepsFamilyIdForInlineActions() {
        val childA = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(activeIncident())
        )
        val view = Sos2WidgetStateMapper.parentView(
            listOf(ParentWidgetChildSnapshot("fam-a", "primary", "Bence", childA, 0)),
            "Gyerek"
        )
        assertEquals("fam-a", view.activeIncidents[0].familyId)
        assertEquals(incidentId, view.activeIncidents[0].incidentId)
    }

    @Test fun parentViewSingleChildIsNotMultiChild() {
        val childA = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(activeIncident())
        )
        val view = Sos2WidgetStateMapper.parentView(
            listOf(ParentWidgetChildSnapshot(null, "primary", "Bence", childA, 0)),
            "Gyerek"
        )
        assertFalse(view.multiChild)
        assertEquals(1, view.totalActive)
    }

    @Test fun parentViewResolvedIncidentsLabelledNotActive() {
        val childA = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(resolvedIncident(), activeIncident())
        )
        val view = Sos2WidgetStateMapper.parentView(
            listOf(ParentWidgetChildSnapshot("fam-a", "primary", "Bence", childA, 0)),
            "Gyerek"
        )
        assertEquals(1, view.totalActive)
        assertEquals(2, view.activeIncidents.size)
        assertTrue(view.activeIncidents[0].isActive)
        assertFalse(view.activeIncidents[1].isActive)
        assertEquals(SosIncidentStatus.RESOLVED.name,
            if (view.activeIncidents[1].isActive) "ACTIVE" else "RESOLVED")
    }

    @Test fun parentViewCapsAtMaxShown() {
        val many = (1..10).map { i ->
            activeIncident(
                id = "a1b2c3d4-e5f6-7890-abcd-ef12345678%02d".format(i),
                createdAt = now - i * 1_000L
            )
        }
        val childA = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = many
        )
        val view = Sos2WidgetStateMapper.parentView(
            listOf(ParentWidgetChildSnapshot("fam-a", "primary", "Bence", childA, 0)),
            "Gyerek"
        )
        assertEquals(Sos2WidgetStateMapper.MAX_INCIDENTS_SHOWN, view.activeIncidents.size)
        assertEquals(10, view.totalActive)
    }

    @Test fun noLocationOrChatTextLeaksIntoWidgetItems() {
        // An incident with location shares and chat messages must not leak either into the item.
        val inc = activeIncident().copy(
            locationShares = listOf(
                com.childsafety.engine.family.SosLocationShare(
                    "loc1", incidentId, parentA, 47.5, 19.0, 10.0, now - 1_000L, now + 3_600_000L
                )
            ),
            chat = listOf(
                com.childsafety.engine.family.SosChatMessage(
                    "m1", incidentId, parentA, "Anyuka",
                    com.childsafety.engine.family.SosChatKind.QUICK_REPLY, "ON_MY_WAY", now - 500L
                )
            )
        )
        val state = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val item = Sos2WidgetStateMapper.childView(state, now, "Gyerek").newestActive!!
        // The item type has no location or chat fields — this test guards the mapping never adds any.
        assertEquals(0, item.latestResponses.size)
        assertNull(item.primaryAlias)
    }
}
