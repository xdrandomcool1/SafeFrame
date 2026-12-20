package com.childsafety.engine

import com.childsafety.engine.core.watch.WatchAction
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.SosChatKind
import com.childsafety.engine.family.SosChatMessage
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosIncidentStatus
import com.childsafety.engine.family.SosLocationShare
import com.childsafety.engine.family.SosPrimaryClaim
import com.childsafety.engine.family.SosPrimaryClaimStatus
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.SosResponseEvent
import com.childsafety.engine.wear.WatchBridge
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0 (SOS 2.0): pure tests for the watch bridge SOS paths —
 * [WatchBridge.sosSnapshotFields] (how FamilyState.sosIncidents populates the optional,
 * locale-neutral WatchSnapshot sos* fields) and [WatchBridge.resolveSosRespondScope] (which
 * family slot a watch SosRespond may be sent in). Verifies role gating (childName null on
 * child, set on parent), active-vs-resolved filtering, structured response/claim fields
 * (counts, enum names, aliases — never pre-localised strings), competing-claim detection,
 * strict no-op for unknown/ambiguous incident ids or missing family scope, and that no
 * location, chat text or Hungarian pre-localised string leaks into either the snapshot
 * fields or the action JSON.
 *
 * Mirrors the pure-Kotlin pattern of Sos2WidgetStateTest — the functions under test take
 * plain data, no Android Context needed.
 */
class WatchBridgeSosTest {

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

    private fun map(s: FamilyState, isParent: Boolean) =
        WatchBridge.sosSnapshotFields(s, isParent, "Gyerek")

    // --- empty / resolved only ---

    @Test fun noIncidentsProducesEmptyFields() {
        val s = FamilyState(onboarded = true, role = DeviceRole.CHILD, childName = "Bence")
        val f = map(s, isParent = false)
        assertEquals(0, f.activeCount)
        assertNull(f.incidentId)
        assertNull(f.childName)
        assertEquals(0L, f.createdAt)
        assertEquals(0, f.responseCount)
        assertNull(f.latestResponseAlias)
        assertNull(f.latestResponseName)
        assertNull("no active incident → claimStateName null, not NONE", f.claimStateName)
        assertNull(f.primaryAlias)
        assertEquals(0, f.competingCount)
    }

    @Test fun resolvedOnlyProducesEmptyFields() {
        val s = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(resolvedIncident())
        )
        val f = map(s, isParent = false)
        assertEquals(0, f.activeCount)
        assertNull(f.incidentId)
        assertEquals(0, f.responseCount)
        assertNull(f.latestResponseName)
        assertNull("resolved-only → no active incident → claimStateName null", f.claimStateName)
        assertEquals(0, f.competingCount)
    }

    @Test fun resolvedAndActiveCountsOnlyActive() {
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(resolvedIncident(), activeIncident())
        )
        val f = map(s, isParent = true)
        assertEquals(1, f.activeCount)
        assertEquals(incidentId, f.incidentId)
    }

    // --- role gating for childName ---

    @Test fun childRoleHasNullChildName() {
        val s = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(activeIncident())
        )
        val f = map(s, isParent = false)
        assertNull("child watch does not get sosChildName", f.childName)
        assertEquals(1, f.activeCount)
        assertEquals(incidentId, f.incidentId)
    }

    @Test fun parentRoleGetsChildName() {
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(activeIncident())
        )
        val f = map(s, isParent = true)
        assertEquals("Bence", f.childName)
    }

    @Test fun parentRoleBlankChildNameFallsBackToDefault() {
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "",
            sosIncidents = listOf(activeIncident())
        )
        val f = map(s, isParent = true)
        assertEquals("Gyerek", f.childName)
    }

    // --- response fields (locale-neutral: count + enum name + alias) ---

    @Test fun activeIncidentNoResponsesHasZeroCountAndNullLatest() {
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(activeIncident())
        )
        val f = map(s, isParent = true)
        assertEquals(0, f.responseCount)
        assertNull(f.latestResponseAlias)
        assertNull(f.latestResponseName)
        assertEquals(now, f.createdAt)
    }

    @Test fun activeIncidentWithResponsesMapsLatestPerParent() {
        val inc = activeIncident().copy(
            responses = listOf(
                SosResponseEvent("r1", incidentId, parentA, "Anyuka", SosResponse.SEEN, now - 3_000L),
                SosResponseEvent("r2", incidentId, parentA, "Anyuka", SosResponse.GOING, now - 1_000L),
                SosResponseEvent("r3", incidentId, parentB, "Apuka", SosResponse.CAN_GO, now - 2_000L)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = true)
        // One active incident; latest per parent: Anyuka's GOING (newest) wins over her SEEN,
        // Apuka's CAN_GO is the other parent → 2 responders. Newest overall: Anyuka GOING.
        assertEquals(1, f.activeCount)
        assertEquals(2, f.responseCount)
        assertEquals("Anyuka", f.latestResponseAlias)
        assertEquals("GOING", f.latestResponseName)
    }

    @Test fun noAliasStaysNullWatchLocalisesGenericLabel() {
        // Locale-neutral contract: the phone sends null, the watch substitutes its own
        // localised generic parent label. No "Szülő" fallback string on the phone.
        val inc = activeIncident().copy(
            responses = listOf(
                SosResponseEvent("r1", incidentId, parentA, null, SosResponse.SEEN, now - 1_000L)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.CHILD, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = false)
        assertEquals(1, f.responseCount)
        assertNull(f.latestResponseAlias)
        assertEquals("SEEN", f.latestResponseName)
    }

    // --- claim fields (locale-neutral: state name + primary alias + competing count) ---

    @Test fun noClaimsHasNoneClaimState() {
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(activeIncident())
        )
        val f = map(s, isParent = true)
        // Active incident with no claims → "NONE" (null would mean no active incident).
        assertEquals("NONE", f.claimStateName)
        assertNull(f.primaryAlias)
        assertEquals(0, f.competingCount)
    }

    @Test fun acceptedClaimShowsAlias() {
        val inc = activeIncident().copy(
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, "Anyuka", now - 500L, SosPrimaryClaimStatus.ACCEPTED)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = true)
        assertEquals("ACCEPTED", f.claimStateName)
        assertEquals("Anyuka", f.primaryAlias)
        assertEquals(0, f.competingCount)
    }

    @Test fun acceptedClaimWithoutAliasHasNullPrimaryAlias() {
        // No "Szülő" fallback on the phone — the watch localises the generic label itself.
        val inc = activeIncident().copy(
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, null, now - 500L, SosPrimaryClaimStatus.ACCEPTED)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = true)
        assertEquals("ACCEPTED", f.claimStateName)
        assertNull(f.primaryAlias)
    }

    @Test fun singlePendingClaimHasPendingOneState() {
        val inc = activeIncident().copy(
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, "Anyuka", now - 500L, SosPrimaryClaimStatus.PENDING)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = true)
        assertEquals("PENDING_ONE", f.claimStateName)
        assertNull(f.primaryAlias)
        assertEquals(1, f.competingCount)
    }

    @Test fun twoPendingClaimsAreCompeting() {
        val inc = activeIncident().copy(
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, "Anyuka", now - 2_000L, SosPrimaryClaimStatus.PENDING),
                SosPrimaryClaim("c2", incidentId, parentB, "Apuka", now - 1_000L, SosPrimaryClaimStatus.PENDING)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = true)
        assertEquals("COMPETING", f.claimStateName)
        assertEquals(2, f.competingCount)
        assertNull(f.primaryAlias)
    }

    @Test fun acceptedClaimSuppressesCompetingCount() {
        // One ACCEPTED + one PENDING: the accepted one wins, no conflict is reported.
        val inc = activeIncident().copy(
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, "Anyuka", now - 2_000L, SosPrimaryClaimStatus.ACCEPTED),
                SosPrimaryClaim("c2", incidentId, parentB, "Apuka", now - 1_000L, SosPrimaryClaimStatus.PENDING)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = true)
        assertEquals("ACCEPTED", f.claimStateName)
        assertEquals(0, f.competingCount)
        assertEquals("Anyuka", f.primaryAlias)
    }

    // --- multiple active incidents ---

    @Test fun multipleActiveIncidentsCountAllNewestFeedsDisplay() {
        val older = activeIncident(incidentId, now - 10_000L)
        val newer = activeIncident(incidentId2, now - 1_000L).copy(
            responses = listOf(
                SosResponseEvent("r1", incidentId2, parentA, "Anyuka", SosResponse.GOING, now - 500L)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(older, newer)
        )
        val f = map(s, isParent = true)
        assertEquals(2, f.activeCount)
        assertEquals(incidentId2, f.incidentId)
        assertEquals(now - 1_000L, f.createdAt)
        assertEquals(1, f.responseCount)
        assertEquals("Anyuka", f.latestResponseAlias)
        assertEquals("GOING", f.latestResponseName)
    }

    // --- privacy: no location, no chat text, no pre-localised strings ---

    /** Every string the mapping can emit, for leak assertions. */
    private fun WatchBridge.SosFields.allStrings(): List<String> =
        listOfNotNull(incidentId, childName, latestResponseAlias, latestResponseName, claimStateName, primaryAlias)

    @Test fun noLocationOrChatTextLeaksIntoFields() {
        val inc = activeIncident().copy(
            locationShares = listOf(
                SosLocationShare("loc1", incidentId, parentA, 47.5, 19.0, 10.0, now - 1_000L, now + 3_600_000L)
            ),
            chat = listOf(
                SosChatMessage("m1", incidentId, parentA, "ChatOnlyAlias", SosChatKind.QUICK_REPLY, "ON_MY_WAY", now - 500L),
                SosChatMessage("m2", incidentId, childId, null, SosChatKind.FREE_TEXT, "secret message text", now - 400L)
            ),
            responses = listOf(
                SosResponseEvent("r1", incidentId, parentA, "Anyuka", SosResponse.SEEN, now - 300L)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = true)
        // The alias comes from the response event, never from chat (chat carries a distinctive
        // alias that must not appear anywhere) and never a raw device id.
        assertEquals("Anyuka", f.latestResponseAlias)
        for (string in f.allStrings()) {
            assertFalse("chat alias must not leak", string.contains("ChatOnlyAlias"))
            assertFalse("chat quick-reply wire name must not leak", string.contains("ON_MY_WAY"))
            assertFalse("chat free text must not leak", string.contains("secret"))
            assertFalse("latitude must not leak", string.contains("47.5"))
            assertFalse("longitude must not leak", string.contains("19.0"))
            assertFalse("raw device id must not leak", string.contains(parentA))
            assertFalse("raw device id must not leak", string.contains(childId))
        }
    }

    @Test fun snapshotFieldsContainNoPrelocalizedHungarianStrings() {
        // The contract is locale-neutral: the watch localises every user-facing word itself.
        // Guard that no Hungarian UI token (old summary formats, labels, fallbacks) is emitted.
        val inc = activeIncident().copy(
            responses = listOf(
                SosResponseEvent("r1", incidentId, parentA, "Anyuka", SosResponse.GOING, now - 300L)
            ),
            primaryClaims = listOf(
                SosPrimaryClaim("c1", incidentId, parentA, "Anyuka", now - 500L, SosPrimaryClaimStatus.ACCEPTED)
            )
        )
        val s = FamilyState(
            onboarded = true, role = DeviceRole.PARENT, childName = "Bence",
            sosIncidents = listOf(inc)
        )
        val f = map(s, isParent = true)
        val hungarianTokens = listOf(
            "válasz", "Elsődleges", "segítő", "Szülő", "ütközés", "függőben",
            "Láttam", "Úton", "Megyek", "Nem érek", "jelentkezett"
        )
        for (string in f.allStrings()) {
            for (token in hungarianTokens) {
                assertFalse("pre-localised token '$token' must not cross the Data Layer: '$string'", string.contains(token))
            }
        }
        // Structured values are exactly the contract's wire values.
        assertEquals("GOING", f.latestResponseName)
        val claimWireValues = setOf<String?>("NONE", "PENDING_ONE", "COMPETING", "ACCEPTED")
        assertTrue("claimStateName must be a contract wire value", f.claimStateName in claimWireValues)
        assertEquals("ACCEPTED", f.claimStateName)
    }

    // --- SosRespond action validation (the pure parts of handleSosRespond) ---

    @Test fun sosRespondActionParsesValidResponses() {
        val valid = listOf("SEEN", "CAN_GO", "CANNOT_GO", "GOING")
        for (name in valid) {
            assertTrue("$name must parse", SosResponse.entries.any { it.name == name })
        }
    }

    @Test fun sosRespondActionRejectsInvalidResponseNames() {
        assertFalse(SosResponse.entries.any { it.name == "INVALID" })
        assertFalse(SosResponse.entries.any { it.name == "seen" }) // case-sensitive
        assertFalse(SosResponse.entries.any { it.name == "" })
    }

    @Test fun sosRespondActionRejectsInvalidIncidentIds() {
        assertFalse(SosIncident.isValidId("not-a-uuid"))
        assertFalse(SosIncident.isValidId(""))
        assertFalse(SosIncident.isValidId(null))
        assertFalse(SosIncident.isValidId("A1B2C3D4-E5F6-7890-ABCD-EF1234567890")) // uppercase
        assertTrue(SosIncident.isValidId(incidentId))
    }

    // --- SosRespond family-scope resolution (resolveSosRespondScope) ---
    //
    // Slot model mirrors Household.slotOf: the primary family's slot is "" (PRIMARY_SLOT),
    // every other family's slot is its family id.

    private val singleFamily = listOf("fam-a" to "")
    private val twoFamilies = listOf("fam-a" to "", "fam-b" to "fam-b")

    private fun resolve(
        id: String,
        slots: List<Pair<String, String>>,
        idsBySlot: Map<String, List<String>>
    ) = WatchBridge.resolveSosRespondScope(id, slots) { slot -> idsBySlot[slot].orEmpty() }

    @Test fun unknownIncidentIdIsStrictNoOp() {
        // The incident exists in no local slot: the response must be dropped, never sent
        // into the currently selected family.
        assertNull(resolve(incidentId, singleFamily, mapOf("" to listOf(incidentId2))))
        assertNull(resolve(incidentId, twoFamilies, mapOf("" to listOf(incidentId2), "fam-b" to emptyList())))
    }

    @Test fun missingFamilyScopeIsStrictNoOp() {
        // No family slots at all (unpaired / household empty): nothing to scope to.
        assertNull(resolve(incidentId, emptyList(), emptyMap()))
    }

    @Test fun uniqueIncidentResolvesToItsOwnFamily() {
        assertEquals("fam-a" to "", resolve(incidentId, singleFamily, mapOf("" to listOf(incidentId))))
        // Multi-child: the incident lives in the second child's family, not the selected one.
        assertEquals(
            "fam-b" to "fam-b",
            resolve(incidentId, twoFamilies, mapOf("" to listOf(incidentId2), "fam-b" to listOf(incidentId)))
        )
        assertEquals(
            "fam-a" to "",
            resolve(incidentId, twoFamilies, mapOf("" to listOf(incidentId), "fam-b" to listOf(incidentId2)))
        )
    }

    @Test fun ambiguousIncidentInTwoFamiliesIsStrictNoOp() {
        // The same incident id in two slots (forged or corrupted state): never pick one.
        assertNull(
            resolve(incidentId, twoFamilies, mapOf("" to listOf(incidentId), "fam-b" to listOf(incidentId)))
        )
    }

    @Test fun slotWithNoIncidentsNeverMatches() {
        assertNull(resolve(incidentId, twoFamilies, mapOf("" to emptyList(), "fam-b" to emptyList())))
    }

    // --- action path carries no location or chat text ---

    @Test fun sosRespondJsonCarriesOnlyTypeIncidentAndResponse() {
        val o = JSONObject(WatchAction.SosRespond(incidentId, "GOING").toJson())
        val keys = o.keys().asSequence().toSet()
        assertEquals(setOf("type", "incidentId", "response"), keys)
        assertEquals("sos_respond", o.getString("type"))
        assertEquals(incidentId, o.getString("incidentId"))
        assertEquals("GOING", o.getString("response"))
        // No location, no chat text, no alias, no free-text field of any kind.
        for (leak in listOf("lat", "lon", "accuracy", "chat", "text", "message", "alias")) {
            assertFalse("key '$leak' must not appear", o.has(leak))
        }
    }
}
