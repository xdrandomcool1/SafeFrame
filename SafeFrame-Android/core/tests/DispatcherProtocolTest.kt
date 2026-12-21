package com.childsafety.engine

import com.childsafety.engine.family.DispatcherRules
import com.childsafety.engine.family.DispatcherSenderRole
import com.childsafety.engine.family.DispatcherStatus
import com.childsafety.engine.family.SosIncident
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.1.0 dispatcher demo protocol foundation: validation, role rejection, dedup, status ordering.
 * Pure Kotlin, no Android imports. Mirrors SafeFrameParentKit DispatcherProtocolTests; shared
 * vectors in docs/test-vectors/dispatcher.json. DEMO ONLY: the dispatcher is simulated, not a
 * real emergency service (docs/PAIRING_PROTOCOL.md §11).
 */
class DispatcherProtocolTest {

    private val now = 1_766_000_000_000L
    private val incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    private val dispatcherId = "dispatcher-device-0001"
    private val parentId = "parent-device-aaaa"
    private val childId = "child-device-0001"

    // --- sender-role enforcement ---

    @Test fun dispatcherChatAllowedFromAllKnownRoles() {
        assertTrue(DispatcherRules.senderRoleAllowed("dispatcher_chat", "DISPATCHER"))
        assertTrue(DispatcherRules.senderRoleAllowed("dispatcher_chat", "PARENT"))
        assertTrue(DispatcherRules.senderRoleAllowed("dispatcher_chat", "CHILD"))
    }

    @Test fun dispatcherChatFailsClosedOnNullOrUnknownRole() {
        assertFalse(DispatcherRules.senderRoleAllowed("dispatcher_chat", null))
        assertFalse(DispatcherRules.senderRoleAllowed("dispatcher_chat", "UNKNOWN"))
        assertFalse(DispatcherRules.senderRoleAllowed("dispatcher_chat", ""))
    }

    @Test fun dispatcherStatusIsDispatcherOnly() {
        assertTrue(DispatcherRules.senderRoleAllowed("dispatcher_status", "DISPATCHER"))
        assertFalse(DispatcherRules.senderRoleAllowed("dispatcher_status", "PARENT"))
        assertFalse(DispatcherRules.senderRoleAllowed("dispatcher_status", "CHILD"))
        assertFalse(DispatcherRules.senderRoleAllowed("dispatcher_status", null))
    }

    @Test fun witnessReportAlertIsDispatcherOnly() {
        assertTrue(DispatcherRules.senderRoleAllowed("witness_report_alert", "DISPATCHER"))
        assertFalse(DispatcherRules.senderRoleAllowed("witness_report_alert", "PARENT"))
        assertFalse(DispatcherRules.senderRoleAllowed("witness_report_alert", "CHILD"))
        assertFalse(DispatcherRules.senderRoleAllowed("witness_report_alert", null))
    }

    @Test fun unknownTypeIsNeverAllowed() {
        assertFalse(DispatcherRules.senderRoleAllowed("some_other_type", "DISPATCHER"))
        assertFalse(DispatcherRules.senderRoleAllowed("some_other_type", "PARENT"))
    }

    // --- text cleaning ---

    @Test fun chatTextIsCleanedAndCapped() {
        assertEquals("Hello dispatcher", DispatcherRules.cleanText("  Hello   dispatcher  ", 280))
        assertEquals("A B", DispatcherRules.cleanText("A\n\nB", 280))
        assertNull(DispatcherRules.cleanText("   ", 280))
        assertNull(DispatcherRules.cleanText(null, 280))
        assertNull(DispatcherRules.cleanText("", 280))
        // 280-char cap
        val long = "x".repeat(300)
        assertEquals(280, DispatcherRules.cleanText(long, 280)?.length)
    }

    @Test fun senderNameIsCleanedAndCapped() {
        assertEquals("Dispatch Center", DispatcherRules.cleanSenderName("  Dispatch   Center  "))
        assertNull(DispatcherRules.cleanSenderName("   "))
        assertNull(DispatcherRules.cleanSenderName(null))
        val long = "x".repeat(50)
        assertEquals(40, DispatcherRules.cleanSenderName(long)?.length)
    }

    @Test fun statusMessageIsCleanedAndCapped() {
        assertEquals("2 units on the way", DispatcherRules.cleanText("  2   units on the way  ", 120))
        assertNull(DispatcherRules.cleanText(null, 120))
        val long = "x".repeat(200)
        assertEquals(120, DispatcherRules.cleanText(long, 120)?.length)
    }

    // --- parseChat ---

    @Test fun parseChatAcceptsValidBody() {
        val msg = DispatcherRules.parseChat(
            id = "m1", incidentId = incidentId, senderId = dispatcherId,
            senderName = "Dispatch Center", senderRole = "DISPATCHER",
            message = "Hello, this is the dispatcher.",
            atMillis = now, now = now
        )
        assertNotNull(msg)
        assertEquals("m1", msg!!.id)
        assertEquals(incidentId, msg.incidentId)
        assertEquals(dispatcherId, msg.senderId)
        assertEquals("Dispatch Center", msg.senderName)
        assertEquals(DispatcherSenderRole.DISPATCHER, msg.senderRole)
        assertEquals("Hello, this is the dispatcher.", msg.message)
    }

    @Test fun parseChatRejectsInvalidIncidentId() {
        assertNull(DispatcherRules.parseChat("m1", "not-a-uuid", dispatcherId, "Dispatch", "DISPATCHER", "hi", now, now))
        assertNull(DispatcherRules.parseChat("m1", null, dispatcherId, "Dispatch", "DISPATCHER", "hi", now, now))
        assertNull(DispatcherRules.parseChat("m1", "", dispatcherId, "Dispatch", "DISPATCHER", "hi", now, now))
    }

    @Test fun parseChatRejectsBlankIdOrSender() {
        assertNull(DispatcherRules.parseChat(null, incidentId, dispatcherId, "Dispatch", "DISPATCHER", "hi", now, now))
        assertNull(DispatcherRules.parseChat("", incidentId, dispatcherId, "Dispatch", "DISPATCHER", "hi", now, now))
        assertNull(DispatcherRules.parseChat("m1", incidentId, "", "Dispatch", "DISPATCHER", "hi", now, now))
        assertNull(DispatcherRules.parseChat("m1", incidentId, "  ", "Dispatch", "DISPATCHER", "hi", now, now))
    }

    @Test fun parseChatRejectsUnknownSenderRole() {
        assertNull(DispatcherRules.parseChat("m1", incidentId, dispatcherId, "Dispatch", "UNKNOWN", "hi", now, now))
        assertNull(DispatcherRules.parseChat("m1", incidentId, dispatcherId, "Dispatch", null, "hi", now, now))
        assertNull(DispatcherRules.parseChat("m1", incidentId, dispatcherId, "Dispatch", "", "hi", now, now))
    }

    @Test fun parseChatRejectsBlankNameOrMessage() {
        assertNull(DispatcherRules.parseChat("m1", incidentId, dispatcherId, null, "DISPATCHER", "hi", now, now))
        assertNull(DispatcherRules.parseChat("m1", incidentId, dispatcherId, "  ", "DISPATCHER", "hi", now, now))
        assertNull(DispatcherRules.parseChat("m1", incidentId, dispatcherId, "Dispatch", "DISPATCHER", null, now, now))
        assertNull(DispatcherRules.parseChat("m1", incidentId, dispatcherId, "Dispatch", "DISPATCHER", "  ", now, now))
    }

    @Test fun parseChatAcceptsAllThreeSenderRoles() {
        for (role in listOf("DISPATCHER", "PARENT", "CHILD")) {
            val msg = DispatcherRules.parseChat("m1", incidentId, dispatcherId, "Name", role, "hi", now, now)
            assertNotNull("role=$role should parse", msg)
        }
    }

    @Test fun parseChatClampsFutureTimestamp() {
        val future = now + 10 * 60_000L // 10 min ahead, beyond the 5-min tolerance
        val msg = DispatcherRules.parseChat("m1", incidentId, dispatcherId, "Dispatch", "DISPATCHER", "hi", future, now)
        assertNotNull(msg)
        assertEquals(now, msg!!.atMillis)
    }

    // --- parseStatus ---

    @Test fun parseStatusAcceptsAllValidStatuses() {
        for (status in listOf("received", "units_dispatched", "on_scene", "resolved")) {
            val update = DispatcherRules.parseStatus(incidentId, status, null, null, now, now)
            assertNotNull("status=$status should parse", update)
        }
    }

    @Test fun parseStatusRejectsInvalidStatus() {
        assertNull(DispatcherRules.parseStatus(incidentId, null, null, null, now, now))
        assertNull(DispatcherRules.parseStatus(incidentId, "", null, null, now, now))
        assertNull(DispatcherRules.parseStatus(incidentId, "RECEIVED", null, null, now, now))
        assertNull(DispatcherRules.parseStatus(incidentId, "dispatched", null, null, now, now))
        assertNull(DispatcherRules.parseStatus(incidentId, "unknown", null, null, now, now))
    }

    @Test fun parseStatusRejectsInvalidIncidentId() {
        assertNull(DispatcherRules.parseStatus(null, "received", null, null, now, now))
        assertNull(DispatcherRules.parseStatus("not-a-uuid", "received", null, null, now, now))
    }

    @Test fun parseStatusClampsEstimatedArrival() {
        val ok = DispatcherRules.parseStatus(incidentId, "units_dispatched", null, 8, now, now)
        assertNotNull(ok)
        assertEquals(8, ok!!.estimatedArrivalMin)
        // Out of range → null
        val tooHigh = DispatcherRules.parseStatus(incidentId, "units_dispatched", null, 999, now, now)
        assertNotNull(tooHigh)
        assertNull(tooHigh!!.estimatedArrivalMin)
        val negative = DispatcherRules.parseStatus(incidentId, "units_dispatched", null, -1, now, now)
        assertNotNull(negative)
        assertNull(negative!!.estimatedArrivalMin)
    }

    @Test fun parseStatusCleansOptionalMessage() {
        val withMsg = DispatcherRules.parseStatus(incidentId, "units_dispatched", "  2   units  ", null, now, now)
        assertNotNull(withMsg)
        assertEquals("2 units", withMsg!!.message)
        val blankMsg = DispatcherRules.parseStatus(incidentId, "received", "   ", null, now, now)
        assertNotNull(blankMsg)
        assertNull(blankMsg!!.message)
    }

    // --- parseWitnessReport ---

    @Test fun parseWitnessReportAcceptsValidBody() {
        val alert = DispatcherRules.parseWitnessReport(
            incidentId, "r1", hasPhoto = true,
            description = "Szemtanú jelentés", lat = 47.5, lon = 19.0,
            atMillis = now, now = now
        )
        assertNotNull(alert)
        assertEquals(incidentId, alert!!.incidentId)
        assertEquals("r1", alert.reportId)
        assertTrue(alert.hasPhoto)
        assertEquals("Szemtanú jelentés", alert.description)
        assertEquals(47.5, alert.lat!!, 1e-9)
        assertEquals(19.0, alert.lon!!, 1e-9)
    }

    @Test fun parseWitnessReportRejectsInvalidIds() {
        assertNull(DispatcherRules.parseWitnessReport(null, "r1", true, null, Double.NaN, Double.NaN, now, now))
        assertNull(DispatcherRules.parseWitnessReport("bad", "r1", true, null, Double.NaN, Double.NaN, now, now))
        assertNull(DispatcherRules.parseWitnessReport(incidentId, null, true, null, Double.NaN, Double.NaN, now, now))
        assertNull(DispatcherRules.parseWitnessReport(incidentId, "", true, null, Double.NaN, Double.NaN, now, now))
    }

    @Test fun parseWitnessReportHandlesMissingCoords() {
        val noCoords = DispatcherRules.parseWitnessReport(incidentId, "r1", false, null, Double.NaN, Double.NaN, now, now)
        assertNotNull(noCoords)
        assertNull(noCoords!!.lat)
        assertNull(noCoords.lon)
    }

    @Test fun parseWitnessReportRejectsOutOfRangeCoords() {
        val badLat = DispatcherRules.parseWitnessReport(incidentId, "r1", false, null, 91.0, 19.0, now, now)
        assertNotNull(badLat)
        assertNull(badLat!!.lat)
        assertNull(badLat.lon)
        val badLon = DispatcherRules.parseWitnessReport(incidentId, "r1", false, null, 47.5, 181.0, now, now)
        assertNotNull(badLon)
        assertNull(badLon!!.lat)
        assertNull(badLon.lon)
    }

    @Test fun parseWitnessReportRequiresBothCoords() {
        // Only lat without lon → both nil
        val latOnly = DispatcherRules.parseWitnessReport(incidentId, "r1", false, null, 47.5, Double.NaN, now, now)
        assertNotNull(latOnly)
        assertNull(latOnly!!.lat)
        assertNull(latOnly.lon)
    }

    // --- dedup / apply ---

    @Test fun applyChatDeduplicatesById() {
        val msg = DispatcherRules.parseChat("m1", incidentId, dispatcherId, "Dispatch", "DISPATCHER", "hi", now, now)!!
        val first = DispatcherRules.applyChat(emptyList(), msg)
        assertNotNull(first)
        assertEquals(1, first!!.size)
        // Same id again → null (duplicate)
        val dup = DispatcherRules.applyChat(first, msg)
        assertNull(dup)
    }

    @Test fun applyChatCapsAtMaxPerIncident() {
        var list = emptyList<com.childsafety.engine.family.DispatcherChatMessage>()
        for (i in 1..150) {
            val msg = DispatcherRules.parseChat("m$i", incidentId, dispatcherId, "Dispatch", "DISPATCHER", "msg $i", now + i, now + i)!!
            list = DispatcherRules.applyChat(list, msg)!!
        }
        assertEquals(DispatcherRules.MAX_CHAT_PER_INCIDENT, list.size)
        // The oldest were dropped
        assertEquals("m150", list.last().id)
    }

    @Test fun applyStatusNewestWins() {
        val older = DispatcherRules.parseStatus(incidentId, "received", null, null, now, now)!!
        val newer = DispatcherRules.parseStatus(incidentId, "units_dispatched", null, null, now + 1000, now + 1000)!!
        // First status applies
        val first = DispatcherRules.applyStatus(null, older)
        assertNotNull(first)
        // Newer replaces
        val second = DispatcherRules.applyStatus(first, newer)
        assertNotNull(second)
        assertEquals(DispatcherStatus.UNITS_DISPATCHED, second!!.status)
        // Older does not replace newer
        val third = DispatcherRules.applyStatus(second, older)
        assertNull(third)
        // Equal timestamp does not replace
        val equal = DispatcherRules.parseStatus(incidentId, "on_scene", null, null, now + 1000, now + 1000)!!
        val fourth = DispatcherRules.applyStatus(second, equal)
        assertNull(fourth)
    }

    @Test fun applyWitnessReportDeduplicatesByReportId() {
        val alert = DispatcherRules.parseWitnessReport(incidentId, "r1", true, null, Double.NaN, Double.NaN, now, now)!!
        val first = DispatcherRules.applyWitnessReport(emptyList(), alert)
        assertNotNull(first)
        assertEquals(1, first!!.size)
        val dup = DispatcherRules.applyWitnessReport(first, alert)
        assertNull(dup)
    }

    @Test fun applyWitnessReportNewestFirst() {
        val a1 = DispatcherRules.parseWitnessReport(incidentId, "r1", false, null, Double.NaN, Double.NaN, now, now)!!
        val a2 = DispatcherRules.parseWitnessReport(incidentId, "r2", false, null, Double.NaN, Double.NaN, now + 1, now + 1)!!
        var list = DispatcherRules.applyWitnessReport(emptyList(), a1)!!
        list = DispatcherRules.applyWitnessReport(list, a2)!!
        assertEquals(2, list.size)
        assertEquals("r2", list.first().reportId) // newest first
        assertEquals("r1", list.last().reportId)
    }
}
