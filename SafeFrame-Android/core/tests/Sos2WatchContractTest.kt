package com.childsafety.engine

import com.childsafety.engine.core.watch.WatchAction
import com.childsafety.engine.core.watch.WatchGlance
import com.childsafety.engine.core.watch.WatchProtection
import com.childsafety.engine.core.watch.WatchSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0 (SOS 2.0): watch contract tests for the locale-neutral SOS incident fields and the
 * SosRespond action. Verifies round-trip serialization, backward compatibility with older
 * phones, that no pre-localised string crosses the Data Layer, and that the SOS_ACTIVE glance
 * kind takes priority correctly. Pure Kotlin, no Android imports.
 */
class Sos2WatchContractTest {

    private val now = 1_766_000_000_000L
    private val utc = java.util.TimeZone.getTimeZone("UTC")
    private val incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"

    private val baseChild = WatchSnapshot(
        isParent = false, paired = true, childName = "Bence",
        usedMinutes = 84, limitMinutes = 120, leftMinutes = 36, updatedAt = now,
        protection = WatchProtection.RUNNING, openRequests = 0
    )

    private val baseParent = WatchSnapshot(
        isParent = true, paired = true, childName = "Bence",
        usedMinutes = 84, limitMinutes = 120, leftMinutes = 36, updatedAt = now,
        protection = WatchProtection.RUNNING, openRequests = 0
    )

    private fun glance(s: WatchSnapshot?, at: Long = now) = WatchGlance.of(s, at, utc)

    // --- snapshot round-trip with locale-neutral SOS fields ---

    @Test fun sosFieldsRoundTrip() {
        val s = baseParent.copy(
            sosActiveCount = 1,
            sosIncidentId = incidentId,
            sosChildName = "Bence",
            sosCreatedAt = now - 5_000L,
            sosResponseCount = 2,
            sosLatestResponseAlias = "Anyuka",
            sosLatestResponseName = "GOING",
            sosClaimStateName = "ACCEPTED",
            sosPrimaryAlias = "Anyuka",
            sosCompetingCount = 0
        )
        assertEquals(s, WatchSnapshot.parse(s.toJson()))
    }

    @Test fun sosFieldsDefaultWhenAbsent() {
        // A pre-4.0 phone sends none of the SOS keys.
        val old = WatchSnapshot.parse(
            """{"isParent":true,"paired":true,"childName":"Bence","used":84,"limit":120,"left":36,"updatedAt":$now}"""
        )!!
        assertEquals(0, old.sosActiveCount)
        assertNull(old.sosIncidentId)
        assertNull(old.sosChildName)
        assertEquals(0L, old.sosCreatedAt)
        assertEquals(0, old.sosResponseCount)
        assertNull(old.sosLatestResponseAlias)
        assertNull(old.sosLatestResponseName)
        assertNull(old.sosClaimStateName)
        assertNull(old.sosPrimaryAlias)
        assertEquals(0, old.sosCompetingCount)
        assertFalse(old.hasActiveSos)
    }

    @Test fun hasActiveSosRequiresCountAndId() {
        assertFalse(baseParent.hasActiveSos)
        assertFalse(baseParent.copy(sosActiveCount = 1).hasActiveSos) // no id
        assertFalse(baseParent.copy(sosIncidentId = incidentId).hasActiveSos) // no count
        assertTrue(baseParent.copy(sosActiveCount = 1, sosIncidentId = incidentId).hasActiveSos)
    }

    @Test fun competingClaimsRoundTrip() {
        val s = baseParent.copy(
            sosActiveCount = 1, sosIncidentId = incidentId,
            sosClaimStateName = "COMPETING",
            sosCompetingCount = 2
        )
        val back = WatchSnapshot.parse(s.toJson())!!
        assertEquals("COMPETING", back.sosClaimStateName)
        assertEquals(2, back.sosCompetingCount)
    }

    @Test fun noPreLocalizedStringsInSosFields() {
        // Guard: the SOS contract fields must carry enum names / counts / aliases only,
        // never pre-localised Hungarian or English sentences. The watch localises itself.
        val s = baseParent.copy(
            sosActiveCount = 1, sosIncidentId = incidentId,
            sosResponseCount = 2,
            sosLatestResponseAlias = "Anyuka",
            sosLatestResponseName = "GOING",
            sosClaimStateName = "ACCEPTED",
            sosPrimaryAlias = "Anyuka",
            sosCompetingCount = 0
        )
        val json = s.toJson()
        // No Hungarian-specific characters or words in the serialized SOS fields.
        assertFalse("no pre-localised HU text", json.contains("válasz"))
        assertFalse("no pre-localised HU text", json.contains("segítő"))
        assertFalse("no pre-localised HU text", json.contains("ütközés"))
        assertFalse("no pre-localised EN text", json.contains("responses ·"))
        // Enum names are locale-neutral wire values.
        assertTrue(json.contains("\"sosLatestResponseName\":\"GOING\""))
        assertTrue(json.contains("\"sosClaimStateName\":\"ACCEPTED\""))
    }

    // --- WatchGlance SOS_ACTIVE kind ---

    @Test fun sosActiveTakesPriorityOverEverything() {
        val s = baseParent.copy(
            sosActiveCount = 1, sosIncidentId = incidentId,
            pendingId = 42, pendingMinutes = 25,
            sosResponseCount = 1,
            sosLatestResponseName = "SEEN"
        )
        val g = glance(s)
        assertEquals("active SOS beats a pending time request", WatchGlance.Kind.SOS_ACTIVE, g.kind)
        assertTrue(g.hasActiveSos)
        assertEquals(1, g.sosActiveCount)
        assertEquals(1, g.sosResponseCount)
        assertEquals("SEEN", g.sosLatestResponseName)
    }

    @Test fun sosActiveOnChildWatch() {
        val s = baseChild.copy(
            sosActiveCount = 1, sosIncidentId = incidentId,
            sosResponseCount = 1,
            sosLatestResponseAlias = "Anyuka",
            sosLatestResponseName = "GOING",
            sosClaimStateName = "ACCEPTED",
            sosPrimaryAlias = "Anyuka"
        )
        val g = glance(s)
        assertEquals(WatchGlance.Kind.SOS_ACTIVE, g.kind)
        assertEquals(1, g.sosResponseCount)
        assertEquals("Anyuka", g.sosLatestResponseAlias)
        assertEquals("GOING", g.sosLatestResponseName)
        assertEquals("ACCEPTED", g.sosClaimStateName)
        assertEquals("Anyuka", g.sosPrimaryAlias)
    }

    @Test fun noSosFieldsMeansNormalGlance() {
        assertEquals(WatchGlance.Kind.LEFT, glance(baseChild).kind)
        assertEquals(WatchGlance.Kind.USED, glance(baseParent).kind)
        assertFalse(glance(baseChild).hasActiveSos)
        assertFalse(glance(baseParent).hasActiveSos)
    }

    @Test fun sosFromYesterdayIsNotActive() {
        val yesterday = now - 86_400_000L
        val s = baseParent.copy(
            updatedAt = yesterday,
            sosActiveCount = 1, sosIncidentId = incidentId,
            sosResponseCount = 1,
            sosLatestResponseName = "SEEN",
            sosClaimStateName = "ACCEPTED"
        )
        val g = glance(s, at = now)
        assertEquals("yesterday's SOS says nothing about today", WatchGlance.Kind.UNKNOWN, g.kind)
        assertEquals(0, g.sosActiveCount)
        assertEquals(0, g.sosResponseCount)
        assertNull(g.sosLatestResponseName)
        assertNull(g.sosClaimStateName)
        assertFalse(g.hasActiveSos)
    }

    @Test fun sosGlanceCarriesNoMinutes() {
        val s = baseParent.copy(sosActiveCount = 1, sosIncidentId = incidentId)
        val g = glance(s)
        assertNull("SOS_ACTIVE has no minute number", g.minutes)
        assertFalse(g.hasNumber)
    }

    @Test fun unpairedOrNullSnapshotHasNoSos() {
        assertEquals(WatchGlance.Kind.NO_DATA, glance(null).kind)
        assertEquals(WatchGlance.Kind.NO_DATA, glance(baseParent.copy(paired = false)).kind)
        assertFalse(glance(null).hasActiveSos)
    }

    // --- SosRespond action ---

    @Test fun sosRespondActionRoundTrip() {
        val actions = listOf(
            WatchAction.SosRespond(incidentId, "SEEN"),
            WatchAction.SosRespond(incidentId, "CAN_GO"),
            WatchAction.SosRespond(incidentId, "CANNOT_GO"),
            WatchAction.SosRespond(incidentId, "GOING")
        )
        actions.forEach { assertEquals(it, WatchAction.parse(it.toJson())) }
    }

    @Test fun existingActionsStillRoundTrip() {
        listOf(
            WatchAction.Answer(42, approve = true, minutes = 15),
            WatchAction.Answer(42, approve = false, minutes = null),
            WatchAction.Quick("PAUSE_NOW"),
            WatchAction.Request(25)
        ).forEach { assertEquals(it, WatchAction.parse(it.toJson())) }
    }

    @Test fun unknownActionTypeParsesToNull() {
        assertNull(WatchAction.parse("{\"type\":\"wipe\"}"))
        assertNull(WatchAction.parse("{\"type\":\"sos_respond\"}")) // missing fields
        assertNull(WatchAction.parse("not json"))
    }

    @Test fun sosRespondJsonShape() {
        val json = WatchAction.SosRespond(incidentId, "GOING").toJson()
        assertTrue(json.contains("\"type\":\"sos_respond\""))
        assertTrue(json.contains("\"incidentId\":\"$incidentId\""))
        assertTrue(json.contains("\"response\":\"GOING\""))
    }
}
