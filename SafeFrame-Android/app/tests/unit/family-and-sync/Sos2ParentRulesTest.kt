package com.childsafety.engine

import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.sync.Sos2ActionReceiver
import com.childsafety.engine.sync.Sos2ActionRules
import com.childsafety.engine.sync.Sos2DedupeRules
import com.childsafety.engine.sync.Sos2LocationShareRules
import com.childsafety.engine.sync.Sos2NotificationIdRules
import com.childsafety.engine.family.SosLocationShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0 (SOS 2.0, parent Android): pure-rule unit tests for the dedupe between the legacy SOS
 * signal and the new sos_incident, the inline notification action mapping, the opt-in
 * parent→child location sharing rules, family-scoped storage keys, and notification ID bands.
 * No Android framework needed.
 */
class Sos2ParentRulesTest {

    // --- dedupe: legacy signal vs sos_incident (the child dual-sends both with the same `now`) ---

    @Test
    fun dedupe_sameTimestamp_isDuplicate() {
        val now = 1_000_000L
        assertTrue(Sos2DedupeRules.isDuplicate(eventAt = now, alreadyAlertedAt = now, now = now))
    }

    @Test
    fun dedupe_distinctTimestamp_isNotDuplicate_evenWithinOldWindow() {
        val now = 1_000_000L
        for (delta in listOf(1L, 5_000L, 30_000L, 90_000L)) {
            assertFalse("repeat press delta=$delta must alert", Sos2DedupeRules.isDuplicate(eventAt = now, alreadyAlertedAt = now - delta, now = now))
            assertFalse("reverse repeat press delta=$delta must alert", Sos2DedupeRules.isDuplicate(eventAt = now - delta, alreadyAlertedAt = now, now = now))
        }
    }

    @Test
    fun dedupe_outsideWindow_notDuplicate() {
        val now = 1_000_000L
        assertFalse(Sos2DedupeRules.isDuplicate(eventAt = now, alreadyAlertedAt = now - 120_000L, now = now))
        assertFalse(Sos2DedupeRules.isDuplicate(eventAt = now, alreadyAlertedAt = now - 91_000L, now = now))
    }

    @Test
    fun dedupe_staleEarlierAlert_neverSuppresses() {
        val now = 1_000_000L
        assertFalse(Sos2DedupeRules.isDuplicate(eventAt = now, alreadyAlertedAt = now - 200_000L, now = now))
    }

    @Test
    fun dedupe_nonPositive_neverDuplicate() {
        val now = 1_000_000L
        assertFalse(Sos2DedupeRules.isDuplicate(eventAt = 0L, alreadyAlertedAt = now, now = now))
        assertFalse(Sos2DedupeRules.isDuplicate(eventAt = now, alreadyAlertedAt = 0L, now = now))
        assertFalse(Sos2DedupeRules.isDuplicate(eventAt = -1L, alreadyAlertedAt = now, now = now))
    }

    @Test
    fun dedupe_implausibleFuture_neverSuppressesAlert() {
        val now = 1_000_000L
        val future = now + Sos2DedupeRules.MAX_FUTURE_SKEW_MS + 1L
        assertFalse(Sos2DedupeRules.isDuplicate(eventAt = future, alreadyAlertedAt = future, now = now))
    }

    // --- reorder: incident first / legacy second, and reverse (review finding C) ---
    //
    // The dedupe decision is symmetric: isDuplicate(a, b) == isDuplicate(b, a) because it uses
    // exact timestamp equality. These tests prove both arrival orders produce exactly one alert,
    // while the distinct-timestamp test above proves a repeat press is never swallowed.

    @Test
    fun reorder_incidentFirst_thenLegacy_isDuplicate() {
        val now = 1_000_000L
        val incidentAt = now
        // Incident alerted first at `now`; legacy signal arrives 3 s later with the same stamp.
        val legacyAt = now
        assertTrue("legacy second half must dedupe against earlier incident alert",
            Sos2DedupeRules.isDuplicate(eventAt = legacyAt, alreadyAlertedAt = incidentAt, now = now + 3_000L))
    }

    @Test
    fun reorder_legacyFirst_thenIncident_isDuplicate() {
        val now = 1_000_000L
        val legacyAt = now
        // Legacy alerted first at `now`; incident arrives 3 s later with the same stamp.
        val incidentAt = now
        assertTrue("incident second half must dedupe against earlier legacy alert",
            Sos2DedupeRules.isDuplicate(eventAt = incidentAt, alreadyAlertedAt = legacyAt, now = now + 3_000L))
    }

    @Test
    fun reorder_bothDirections_symmetricDecision() {
        val now = 1_000_000L
        for (delta in listOf(0L, 1_000L, 5_000L, 30_000L, 89_000L, 90_000L)) {
            assertEquals("symmetry at delta=$delta",
                Sos2DedupeRules.isDuplicate(now, now - delta, now),
                Sos2DedupeRules.isDuplicate(now - delta, now, now))
        }
    }

    // --- family-scoped storage keys (review finding: cross-family suppression) ---

    @Test
    fun familyKeys_differentFamilies_produceDifferentKeys() {
        val familyA = "family-aaa"
        val familyB = "family-bbb"
        for (base in listOf(
            Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT,
            Sos2DedupeRules.KEY_LAST_INCIDENT_ALERT_AT,
            Sos2DedupeRules.KEY_LAST_INCIDENT_ID
        )) {
            val keyA = Sos2DedupeRules.scopedKey(familyA, base)
            val keyB = Sos2DedupeRules.scopedKey(familyB, base)
            assertTrue("keys must differ across families for $base", keyA != keyB)
        }
    }

    @Test
    fun familyKeys_sameFamily_producesSameKey() {
        val family = "family-xyz"
        val base = Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT
        assertEquals(
            Sos2DedupeRules.scopedKey(family, base),
            Sos2DedupeRules.scopedKey(family, base)
        )
    }

    @Test
    fun familyKeys_belongsToFamily_correctlyIdentifiesScope() {
        val familyA = "family-aaa"
        val familyB = "family-bbb"
        val keyA = Sos2DedupeRules.scopedKey(familyA, Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT)
        val keyB = Sos2DedupeRules.scopedKey(familyB, Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT)
        assertTrue(Sos2DedupeRules.belongsToFamily(keyA, familyA))
        assertFalse(Sos2DedupeRules.belongsToFamily(keyA, familyB))
        assertTrue(Sos2DedupeRules.belongsToFamily(keyB, familyB))
        assertFalse(Sos2DedupeRules.belongsToFamily(keyB, familyA))
    }

    @Test
    fun familyKeys_clearFamilyOnlyRemovesOwnKeys() {
        // Simulates the clearFamily filter: given a set of keys from two families, only the
        // target family's keys match belongsToFamily.
        val familyA = "family-aaa"
        val familyB = "family-bbb"
        val allKeys = listOf(
            Sos2DedupeRules.scopedKey(familyA, Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT),
            Sos2DedupeRules.scopedKey(familyA, Sos2DedupeRules.KEY_LAST_INCIDENT_ALERT_AT),
            Sos2DedupeRules.scopedKey(familyA, Sos2DedupeRules.KEY_LAST_INCIDENT_ID),
            Sos2DedupeRules.scopedKey(familyB, Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT),
            Sos2DedupeRules.scopedKey(familyB, Sos2DedupeRules.KEY_LAST_INCIDENT_ALERT_AT),
            Sos2DedupeRules.scopedKey(familyB, Sos2DedupeRules.KEY_LAST_INCIDENT_ID)
        )
        val removedForA = allKeys.filter { Sos2DedupeRules.belongsToFamily(it, familyA) }
        val remainingAfterClearA = allKeys.filterNot { Sos2DedupeRules.belongsToFamily(it, familyA) }
        assertEquals(3, removedForA.size)
        assertEquals(3, remainingAfterClearA.size)
        assertTrue(remainingAfterClearA.all { Sos2DedupeRules.belongsToFamily(it, familyB) })
    }

    // --- notification ID bands (review finding B/P2) ---

    @Test
    fun notificationIds_sos2BandDoesNotOverlapExisting() {
        // For every family slot (0..7 children), the SOS2 band must not overlap any existing
        // notification ID base.
        for (familyIndex in 0..7) {
            val idBase = familyIndex * 10_000
            assertFalse(
                "SOS2 band overlaps existing ID at familyIndex=$familyIndex idBase=$idBase",
                Sos2NotificationIdRules.overlapsExisting(idBase)
            )
        }
    }

    @Test
    fun notificationIds_sos2BandDoesNotOverlapOtherFamilies() {
        // Family slots are 10_000 apart; the 256-wide SOS2 band must never cross into a
        // neighbouring family's band.
        for (familyIndex in 0..7) {
            val idBase = familyIndex * 10_000
            for (otherIndex in 0..7) {
                if (otherIndex == familyIndex) continue
                val otherIdBase = otherIndex * 10_000
                assertFalse(
                    "SOS2 band overlap: family $familyIndex vs $otherIndex",
                    Sos2NotificationIdRules.overlapsOtherFamily(idBase, otherIdBase)
                )
            }
        }
    }

    @Test
    fun notificationIds_specificCollisionRegression() {
        // The old formula 7300 + (hash and 0x3FF) collided with CHECKIN_NOTIFICATION_ID = 7376
        // when (hash and 0x3FF) == 76. The new band must not contain 7376.
        val idBase = 0
        val range = Sos2NotificationIdRules.sos2Range(idBase)
        assertFalse("SOS2 band must not contain checkin ID 7376", 7376 in range)
        assertFalse("SOS2 band must not contain legacy SOS ID 7101", 7101 in range)
        assertFalse("SOS2 band must not contain FGS ID 7199", 7199 in range)
        assertFalse("SOS2 band must not contain battery ID 7002", 7002 in range)
        assertFalse("SOS2 band must not contain places ID 7103", 7103 in range)
        assertFalse("SOS2 band must not contain answered ID 7001", 7001 in range)
    }

    @Test
    fun notificationIds_sameIncidentStableAcrossCalls() {
        // The slot allocator guarantees stability: same incident always gets the same slot.
        val incidentId = "550e8400-e29b-41d4-a716-446655440000"
        val assignments = emptyMap<String, Int>()
        val slot1 = Sos2NotificationIdRules.allocateSlot(incidentId, assignments)
        val withAssignment = mapOf(incidentId to slot1!!)
        val slot2 = Sos2NotificationIdRules.allocateSlot(incidentId, withAssignment)
        assertEquals("same incident must keep its slot", slot1, slot2)
    }

    @Test
    fun notificationIds_differentIncidentsCanShareSlot_butBandIsBounded() {
        val range = Sos2NotificationIdRules.sos2Range(0)
        assertEquals(256, range.count())
        assertTrue(range.all { it >= Sos2NotificationIdRules.SOS2_BASE })
        assertTrue(range.all { it <= Sos2NotificationIdRules.SOS2_BASE + Sos2NotificationIdRules.SOS2_HASH_MASK })
    }

    // --- collision-safe slot allocation (review follow-up: 8-bit hash collision) ---

    @Test
    fun slotAllocator_noCollision_twentyIncidents() {
        // 20 concurrent active incidents (SosRules.MAX_INCIDENTS) must all get unique slots.
        // A raw 8-bit hash has ~52% collision probability here (birthday paradox).
        val assignments = HashMap<String, Int>()
        val slots = HashSet<Int>()
        for (i in 0 until 20) {
            val incidentId = "incident-$i-uuid"
            val slot = Sos2NotificationIdRules.allocateSlot(incidentId, assignments)
            assertNotNull("slot must be allocated for incident $i", slot)
            assertTrue("slot $slot must be unique (collision with incident $i)", slots.add(slot!!))
            assignments[incidentId] = slot
        }
        assertEquals(20, slots.size)
    }

    @Test
    fun slotAllocator_sameIncidentStableAcrossReconcile() {
        val incidentId = "incident-stable"
        val assignments = hashMapOf(incidentId to 5)
        // Reconcile with the incident still active: slot is kept.
        val reconciled = Sos2NotificationIdRules.reconcile(assignments, setOf(incidentId))
        assertEquals(5, reconciled[incidentId])
        // Allocate again: same slot returned.
        val slot = Sos2NotificationIdRules.allocateSlot(incidentId, reconciled)
        assertEquals(5, slot)
    }

    @Test
    fun slotAllocator_reconcileFreesResolvedIncidents() {
        val assignments = hashMapOf(
            "active-1" to 0,
            "active-2" to 1,
            "resolved-1" to 2,
            "resolved-2" to 3
        )
        val activeIds = setOf("active-1", "active-2")
        val reconciled = Sos2NotificationIdRules.reconcile(assignments, activeIds)
        assertEquals(2, reconciled.size)
        assertTrue("active-1" in reconciled)
        assertTrue("active-2" in reconciled)
        assertFalse("resolved-1" in reconciled)
        assertFalse("resolved-2" in reconciled)
        // Freed slots are reusable: slots 2 and 3 were freed, so the next allocation gets slot 2.
        val newSlot = Sos2NotificationIdRules.allocateSlot("new-incident", reconciled)
        assertEquals(2, newSlot)
    }

    @Test
    fun slotAllocator_freedSlotIsReused() {
        val assignments = hashMapOf("a" to 0, "b" to 1, "c" to 2)
        val afterFree = Sos2NotificationIdRules.freeSlot("b", assignments)
        assertEquals(2, afterFree.size)
        assertFalse("b" in afterFree)
        // New incident gets the lowest free slot, which is now 1 (b's old slot).
        val newSlot = Sos2NotificationIdRules.allocateSlot("d", afterFree)
        assertEquals(1, newSlot)
    }

    @Test
    fun slotAllocator_bandFull_returnsNull() {
        // Fill all 256 slots.
        val assignments = HashMap<String, Int>()
        for (i in 0 until Sos2NotificationIdRules.SLOT_COUNT) {
            assignments["incident-$i"] = i
        }
        // 257th incident: band is full.
        val slot = Sos2NotificationIdRules.allocateSlot("overflow", assignments)
        assertNull("band full must return null", slot)
    }

    @Test
    fun slotAllocator_notificationIdForSlot_inBand() {
        for (slot in listOf(0, 1, 127, 255)) {
            val id = Sos2NotificationIdRules.notificationIdForSlot(slot, 0)
            assertTrue("slot $slot ID $id must be in SOS2 band", id in Sos2NotificationIdRules.sos2Range(0))
        }
        // With idBase (family slot).
        val id = Sos2NotificationIdRules.notificationIdForSlot(0, 10_000)
        assertTrue(id in Sos2NotificationIdRules.sos2Range(10_000))
    }

    // --- inline notification action mapping ---

    @Test
    fun actionMapping_allFourResponses() {
        assertEquals(SosResponse.SEEN, Sos2ActionRules.responseForAction(Sos2ActionReceiver.ACTION_SEEN))
        assertEquals(SosResponse.CAN_GO, Sos2ActionRules.responseForAction(Sos2ActionReceiver.ACTION_CAN_GO))
        assertEquals(SosResponse.CANNOT_GO, Sos2ActionRules.responseForAction(Sos2ActionReceiver.ACTION_CANNOT_GO))
        assertEquals(SosResponse.GOING, Sos2ActionRules.responseForAction(Sos2ActionReceiver.ACTION_GOING))
    }

    @Test
    fun actionMapping_unknownAction_isNull() {
        assertNull(Sos2ActionRules.responseForAction("com.childsafety.engine.SOMETHING_ELSE"))
        assertNull(Sos2ActionRules.responseForAction(null))
        assertNull(Sos2ActionRules.responseForAction(""))
    }

    @Test
    fun actionMapping_roundTrip() {
        for (r in SosResponse.entries) {
            assertEquals(r, Sos2ActionRules.responseForAction(Sos2ActionRules.actionForResponse(r)))
        }
    }

    // --- location sharing rules ---

    @Test
    fun locationShareMode_permissionMatrix() {
        assertEquals(
            Sos2LocationShareRules.SharingMode.NOT_PERMITTED,
            Sos2LocationShareRules.modeFor(hasForeground = false, hasBackground = false)
        )
        assertEquals(
            Sos2LocationShareRules.SharingMode.NOT_PERMITTED,
            Sos2LocationShareRules.modeFor(hasForeground = false, hasBackground = true)
        )
        assertEquals(
            Sos2LocationShareRules.SharingMode.FOREGROUND_ONLY,
            Sos2LocationShareRules.modeFor(hasForeground = true, hasBackground = false)
        )
        assertEquals(
            Sos2LocationShareRules.SharingMode.BACKGROUND,
            Sos2LocationShareRules.modeFor(hasForeground = true, hasBackground = true)
        )
    }

    @Test
    fun locationShareTtl_neverExceedsProtocolCap() {
        assertTrue(Sos2LocationShareRules.shareTtlMs() <= SosLocationShare.MAX_TTL_MS)
        assertTrue(Sos2LocationShareRules.shareTtlMs() > 0L)
    }

    @Test
    fun locationShareExpiresAt_cappedByProtocol() {
        val now = 1_000_000L
        val exp = Sos2LocationShareRules.expiresAt(now, now)
        assertTrue(exp <= now + SosLocationShare.MAX_TTL_MS)
        assertTrue(exp > now)
    }

    @Test
    fun locationShareMayShare_allGatesRequired() {
        assertTrue(Sos2LocationShareRules.mayShare(isParent = true, optedIn = true, incidentActive = true, hasForegroundPermission = true))
        assertFalse(Sos2LocationShareRules.mayShare(isParent = false, optedIn = true, incidentActive = true, hasForegroundPermission = true))
        assertFalse(Sos2LocationShareRules.mayShare(isParent = true, optedIn = false, incidentActive = true, hasForegroundPermission = true))
        assertFalse(Sos2LocationShareRules.mayShare(isParent = true, optedIn = true, incidentActive = false, hasForegroundPermission = true))
        assertFalse(Sos2LocationShareRules.mayShare(isParent = true, optedIn = true, incidentActive = true, hasForegroundPermission = false))
    }
}
