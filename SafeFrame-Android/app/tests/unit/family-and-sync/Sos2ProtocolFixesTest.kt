package com.childsafety.engine

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.SosChatKind
import com.childsafety.engine.family.SosChatMessage
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosIncidentStatus
import com.childsafety.engine.family.SosRules
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 4.0.2 protocol fixes (Android side; wire bodies unchanged):
 * 1. the SOS `signal` carries its own validated fix (lat/lon/accuracy/speed/locAt) onto
 *    [SafetySignal.location], persisted across restarts; it never overwrites the current location;
 * 2. `sos_resolve` requires incident.createdBy == authenticated sender (like sos_primary_accept);
 * 3. SOS chat free text is gated on the authenticated incident creator's latest announced cap —
 *    parentCaps, family-wide childCaps and another child's cap never enable it, on send or receive;
 *    quick replies always work, and old children without the capability stay blocked;
 * 4. receiver guards: `sos_incident` is adopted by PARENT receivers only; a CHILD `sos_chat`
 *    sender must be the incident's creator. Authenticated local echo and the role matrix stay.
 */
class Sos2ProtocolFixesTest {

    private val T0 = 1_766_000_000_000L
    private val INCIDENT = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    private val CHILD_A = "child-a-device"
    private val CHILD_B = "child-b-device"
    private val PARENT_P = "parent-p-device"
    private var n = 0

    private fun msg(
        type: String,
        body: JSONObject,
        sender: String = CHILD_A,
        senderRole: String? = SosRules.ROLE_CHILD,
        sentAt: Long = 0L
    ) = Incoming("m${n++}", sender, WireMessage(type, body, sentAt), senderRole)

    @Before fun reset() = FamilyStore.wipe()

    private fun parent() = FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
    private fun child() = FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }

    private fun sosSignal(atMillis: Long, lat: Any? = 47.5, lon: Any? = 19.0, accuracy: Any? = 15.0, speed: Any? = 0.0, locAt: Long? = null) =
        JSONObject().apply {
            put("category", "SOS"); put("severity", "HIGH"); put("atMillis", atMillis)
            if (lat != null) put("lat", lat)
            if (lon != null) put("lon", lon)
            if (accuracy != null) put("accuracy", accuracy)
            if (speed != null) put("speed", speed)
            if (locAt != null) put("locAt", locAt)
        }

    private fun locationEnvelope(lat: Double, lon: Double, at: Long) =
        JSONObject().put("lat", lat).put("lon", lon).put("accuracy", 10.0).put("speed", 1.0).put("at", at)

    private fun seedIncident(createdBy: String = CHILD_A, createdAt: Long = T0 - 60_000L) =
        FamilyStore.update {
            it.copy(sosIncidents = listOf(SosIncidentState(SosIncident(INCIDENT, createdBy, createdAt))) + it.sosIncidents)
        }

    private fun chatBody(id: String, kind: String, text: String, atMillis: Long = T0) =
        JSONObject().put("id", id).put("incidentId", INCIDENT).put("kind", kind).put("text", text).put("atMillis", atMillis)

    private fun heartbeat(sender: String, caps: List<String>? = null, sentAt: Long = 0L) =
        msg(
            WireMessage.HEARTBEAT,
            JSONObject().apply { if (caps != null) put("caps", JSONArray(caps)) },
            sender,
            SosRules.ROLE_CHILD,
            sentAt
        )

    // --- fix 1: the signal's own fix ---

    @Test fun signalFix_validFixIsAttachedToTheSignalOnly() {
        parent()
        val e = FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 1_000L, locAt = T0 - 2_000L)), now = T0)
        assertTrue(e is FamilyActions.Effect.NewSignal)
        val s = FamilyStore.state.value
        val sig = s.signals.first()
        assertEquals(SignalCategory.SOS, sig.category)
        assertEquals(Severity.HIGH, sig.severity)
        val loc = sig.location
        assertNotNull(loc)
        assertEquals(47.5, loc!!.latitude, 1e-9)
        assertEquals(19.0, loc.longitude, 1e-9)
        assertEquals(15.0, loc.accuracy, 1e-9)
        assertEquals(0.0, loc.speed, 1e-9)
        assertEquals(T0 - 2_000L, loc.atMillis)
        // The signal's own fix never becomes the family's current location.
        assertNull(s.location)
    }

    @Test fun signalFix_invalidOrMissingFields_yieldNullButKeepTheSignal() {
        val cases = listOf(
            sosSignal(T0 - 1L, lat = 91.0),            // latitude out of range
            sosSignal(T0 - 2L, lon = 181.0),           // longitude out of range
            sosSignal(T0 - 3L, accuracy = -1.0),       // negative accuracy
            sosSignal(T0 - 4L, accuracy = null),       // accuracy absent
            sosSignal(T0 - 5L, lat = null),            // lat absent
            sosSignal(T0 - 6L, lat = "not-a-number")   // non-numeric lat -> NaN -> rejected
        )
        cases.forEachIndexed { i, body ->
            FamilyStore.wipe(); parent()
            FamilyActions.handle(msg(WireMessage.SIGNAL, body), now = T0)
            val signals = FamilyStore.state.value.signals
            assertEquals("case $i keeps the signal", 1, signals.size)
            assertNull("case $i has no usable fix", signals.first().location)
        }
    }

    @Test fun signalFix_locAtFallbackAndFutureClamp() {
        parent()
        // The handler prepends, so the just-handled signal is always signals[0].
        // locAt absent -> the signal's own atMillis.
        FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 10L)), now = T0)
        assertEquals(T0 - 10L, FamilyStore.state.value.signals[0].location!!.atMillis)
        // locAt <= 0 -> fallback to the signal's atMillis.
        FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 20L, locAt = 0L)), now = T0)
        assertEquals(T0 - 20L, FamilyStore.state.value.signals[0].location!!.atMillis)
        // locAt implausibly far in the future (> 5 min tolerance) -> clamped to receive time.
        FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 30L, locAt = T0 + 10 * 60_000L)), now = T0)
        assertEquals(T0, FamilyStore.state.value.signals[0].location!!.atMillis)
        // A plausible past locAt is kept exactly.
        FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 40L, locAt = T0 - 5_000L)), now = T0)
        assertEquals(T0 - 5_000L, FamilyStore.state.value.signals[0].location!!.atMillis)
        assertEquals(4, FamilyStore.state.value.signals.size)
    }

    @Test fun signalFix_outOfOrder_newerCurrentLocationAlwaysWins() {
        // Signal first (own older fix), then the LOCATION envelope with a newer fix.
        parent()
        FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 120_000L, lat = 47.0, locAt = T0 - 130_000L)), now = T0)
        FamilyActions.handle(msg(WireMessage.LOCATION, locationEnvelope(48.0, 20.0, T0 - 60_000L)), now = T0)
        var s = FamilyStore.state.value
        assertEquals(48.0, s.location!!.latitude, 1e-9)
        assertEquals(47.0, s.signals.first().location!!.latitude, 1e-9)

        // Reverse order: current location first, then a late old SOS signal with its own old fix.
        FamilyStore.wipe(); parent()
        FamilyActions.handle(msg(WireMessage.LOCATION, locationEnvelope(48.0, 20.0, T0 - 60_000L)), now = T0)
        FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 120_000L, lat = 47.0, locAt = T0 - 130_000L)), now = T0)
        s = FamilyStore.state.value
        assertEquals("an old SOS fix never moves the current pin back", 48.0, s.location!!.latitude, 1e-9)
        assertEquals("the signal keeps its own fix", 47.0, s.signals.first().location!!.latitude, 1e-9)
    }

    @Test fun signalFix_backlog_oldSignalKeepsOwnFix_currentLocationUntouched() {
        parent()
        FamilyActions.handle(msg(WireMessage.LOCATION, locationEnvelope(48.0, 20.0, T0 - 60_000L)), now = T0)
        // A backlogged SOS signal sent an hour ago, delivered late, with its own hour-old fix.
        FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 3_600_000L, lat = 46.0, locAt = T0 - 3_700_000L)), now = T0)
        val s = FamilyStore.state.value
        assertEquals(48.0, s.location!!.latitude, 1e-9)
        val loc = s.signals.first().location!!
        assertEquals(46.0, loc.latitude, 1e-9)
        assertEquals(T0 - 3_700_000L, loc.atMillis)
    }

    @Test fun signalFix_replayDedup_firstFixWins() {
        parent()
        FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 1_000L, lat = 47.0, locAt = T0 - 2_000L)), now = T0)
        // Same category + atMillis replayed with a different fix: deduped, first fix wins.
        val e = FamilyActions.handle(msg(WireMessage.SIGNAL, sosSignal(T0 - 1_000L, lat = 49.0, locAt = T0 - 2_000L)), now = T0)
        assertEquals(FamilyActions.Effect.None, e)
        val signals = FamilyStore.state.value.signals
        assertEquals(1, signals.size)
        assertEquals(47.0, signals.first().location!!.latitude, 1e-9)
    }

    @Test fun signalFix_processRestart_roundTripPreservesAndValidatesTheFix() {
        parent()
        FamilyActions.handle(
            msg(WireMessage.SIGNAL, sosSignal(T0 - 1_000L, lat = 47.5, lon = 19.0, accuracy = 15.0, speed = 3.0, locAt = T0 - 2_000L)),
            now = T0
        )
        val encoded = FamilyStore.encode(FamilyStore.state.value)
        val restored = FamilyStore.decode(encoded)
        val loc = restored.signals.first().location
        assertNotNull(loc)
        assertEquals(47.5, loc!!.latitude, 1e-9)
        assertEquals(19.0, loc.longitude, 1e-9)
        assertEquals(15.0, loc.accuracy, 1e-9)
        assertEquals(3.0, loc.speed, 1e-9)
        assertEquals(T0 - 2_000L, loc.atMillis)

        // A tampered/invalid persisted fix is validated on read: null, but the signal survives.
        encoded.getJSONArray("signals").getJSONObject(0).getJSONObject("loc").put("lat", 91.0)
        val restoredBad = FamilyStore.decode(encoded)
        assertEquals(1, restoredBad.signals.size)
        assertNull(restoredBad.signals.first().location)
    }

    // --- fix 2: sos_resolve requires the creator ---

    @Test fun sosResolve_onlyTheCreatorChildMayResolve() {
        parent()
        seedIncident(createdBy = CHILD_A)
        val body = JSONObject().put("incidentId", INCIDENT).put("resolvedAt", T0)
        // Another child (legacy shared-key family) cannot end someone else's incident.
        val e1 = FamilyActions.handle(msg(WireMessage.SOS_RESOLVE, body, sender = CHILD_B, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertEquals(FamilyActions.Effect.None, e1)
        assertTrue(FamilyStore.state.value.sosIncidents.first().incident.isActive)
        // The creating child can.
        val e2 = FamilyActions.handle(msg(WireMessage.SOS_RESOLVE, body, sender = CHILD_A, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertTrue(e2 is FamilyActions.Effect.SosIncidentResolved)
        val inc = FamilyStore.state.value.sosIncidents.first().incident
        assertEquals(SosIncidentStatus.RESOLVED, inc.status)
        assertEquals(CHILD_A, inc.resolvedBy)
    }

    @Test fun closingAnSosErasesItsConversation() {
        parent()
        seedIncident(createdBy = CHILD_A)
        val m = SosChatMessage("m1", INCIDENT, PARENT_P, null, SosChatKind.QUICK_REPLY, "STAY_CALM", T0 - 1_000L)
        FamilyStore.update { s -> s.copy(sosIncidents = s.sosIncidents.map { it.copy(chat = listOf(m)) }) }
        val body = JSONObject().put("incidentId", INCIDENT).put("resolvedAt", T0)
        // A refused close keeps the messages; the creator's close removes them.
        FamilyActions.handle(msg(WireMessage.SOS_RESOLVE, body, sender = CHILD_B, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertEquals(1, FamilyStore.state.value.sosIncidents.first().chat.size)
        FamilyActions.handle(msg(WireMessage.SOS_RESOLVE, body, sender = CHILD_A, senderRole = SosRules.ROLE_CHILD), now = T0)
        val closed = FamilyStore.state.value.sosIncidents.first()
        assertEquals(SosIncidentStatus.RESOLVED, closed.incident.status)
        assertTrue(closed.chat.isEmpty())
        // A state file of an older build, closed but still with its messages, loses them on read.
        val old = FamilyStore.encode(FamilyStore.state.value.copy(sosIncidents = listOf(closed.copy(chat = listOf(m)))))
        assertTrue(FamilyStore.decode(old).sosIncidents.first().chat.isEmpty())
    }

    @Test fun sosResolve_parentOrUnknownRole_rejectedAtTheGate() {
        parent()
        seedIncident(createdBy = CHILD_A)
        val body = JSONObject().put("incidentId", INCIDENT).put("resolvedAt", T0)
        // sos_resolve is child-only: a PARENT-role sender never reaches the handler.
        FamilyActions.handle(msg(WireMessage.SOS_RESOLVE, body, sender = PARENT_P, senderRole = SosRules.ROLE_PARENT), now = T0)
        assertTrue(FamilyStore.state.value.sosIncidents.first().incident.isActive)
        // Unknown role fails closed too.
        FamilyActions.handle(msg(WireMessage.SOS_RESOLVE, body, sender = CHILD_A, senderRole = null), now = T0)
        assertTrue(FamilyStore.state.value.sosIncidents.first().incident.isActive)
    }

    // --- fix 3: free text belongs to the authenticated incident creator ---

    @Test fun freeTextCap_helperUsesCreatorDeviceOnParentAndOwnCapsOnChild() {
        parent()
        FamilyStore.update {
            it.copy(
                parentCaps = setOf(Caps.SOS2_FREE_TEXT),
                childCaps = setOf(Caps.SOS2_FREE_TEXT),
                sosFreeTextChildIds = emptySet()
            )
        }
        assertFalse("parentCaps/family childCaps alone never enables free text",
            FamilyActions.sosFreeTextAllowed(FamilyStore.state.value, CHILD_A))
        assertFalse("an unknown creator fails closed", FamilyActions.sosFreeTextAllowed(FamilyStore.state.value))
        assertFalse("a blank creator fails closed", FamilyActions.sosFreeTextAllowed(FamilyStore.state.value, "  "))
        FamilyStore.update {
            it.copy(sosFreeTextChildIds = setOf(CHILD_A), sosFreeTextHeartbeatAt = mapOf(CHILD_A to 100L))
        }
        assertTrue(FamilyActions.sosFreeTextAllowed(FamilyStore.state.value, CHILD_A))
        assertFalse("a set entry without a positive high-water timestamp is not proven",
            FamilyActions.sosFreeTextAllowed(FamilyStore.state.value.copy(sosFreeTextHeartbeatAt = emptyMap()), CHILD_A))
        assertFalse("another child's cap never authorizes this creator",
            FamilyActions.sosFreeTextAllowed(FamilyStore.state.value, CHILD_B))

        child()
        FamilyStore.update { it.copy(parentCaps = emptySet(), childCaps = emptySet(), sosFreeTextChildIds = emptySet()) }
        assertTrue("the new child uses its own Caps.ALL only for its own incident",
            FamilyActions.sosFreeTextAllowed(FamilyStore.state.value, CHILD_A, CHILD_A))
        assertFalse("a legacy child receiver cannot accept another child's incident",
            FamilyActions.sosFreeTextAllowed(FamilyStore.state.value, CHILD_B, CHILD_A))
        assertFalse("unknown local identity fails closed",
            FamilyActions.sosFreeTextAllowed(FamilyStore.state.value, CHILD_A, null))
        assertTrue(Caps.SOS2_FREE_TEXT in Caps.ALL)
    }

    @Test fun freeTextCap_heartbeatTracksEachSenderAndFailsClosedWhenCapsDisappear() {
        parent()
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 100L), now = T0)
        FamilyActions.handle(heartbeat(CHILD_B, listOf(Caps.SOS2_FREE_TEXT), sentAt = 200L), now = T0 + 1)
        assertEquals(setOf(CHILD_A, CHILD_B), FamilyStore.state.value.sosFreeTextChildIds)

        // An old/downgraded heartbeat has no caps array: only that sender loses free text.
        FamilyActions.handle(heartbeat(CHILD_A, null, sentAt = 300L), now = T0 + 2)
        assertEquals(setOf(CHILD_B), FamilyStore.state.value.sosFreeTextChildIds)
        // A present but capless report also removes only its own sender.
        FamilyActions.handle(heartbeat(CHILD_B, emptyList(), sentAt = 400L), now = T0 + 3)
        assertTrue(FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 500L), now = T0 + 4)
        FamilyActions.handle(heartbeat(CHILD_B, listOf(Caps.SOS2_FREE_TEXT), sentAt = 500L), now = T0 + 5)
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2), sentAt = 600L), now = T0 + 6)
        assertEquals(setOf(CHILD_B), FamilyStore.state.value.sosFreeTextChildIds)
    }

    @Test fun freeTextCap_delayedEqualAndBlankHeartbeatsFailClosed() {
        parent()
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 100L), now = T0)
        assertEquals(setOf(CHILD_A), FamilyStore.state.value.sosFreeTextChildIds)
        FamilyActions.handle(heartbeat(CHILD_A, null, sentAt = 300L), now = T0)
        assertTrue(FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        assertEquals(300L, FamilyStore.state.value.sosFreeTextHeartbeatAt[CHILD_A])

        // A delayed cap-present report must not resurrect the revoked grant.
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 200L), now = T0)
        assertTrue(FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        assertEquals(300L, FamilyStore.state.value.sosFreeTextHeartbeatAt[CHILD_A])
        // Raw zero must not be replaced by now and resurrect the grant; high-water survives.
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 0L), now = T0)
        assertTrue(FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        assertEquals(300L, FamilyStore.state.value.sosFreeTextHeartbeatAt[CHILD_A])
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 200L), now = T0)
        assertTrue("old reports stay stale after a zero timestamp", FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        // Equal timestamps are ambiguous and revoke; only a strictly newer report may grant again.
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 300L), now = T0)
        assertTrue(FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 400L), now = T0)
        assertEquals(setOf(CHILD_A), FamilyStore.state.value.sosFreeTextChildIds)
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 400L), now = T0)
        assertTrue("an equal duplicate is not allowed to preserve an unproven grant",
            FamilyStore.state.value.sosFreeTextChildIds.isEmpty())

        FamilyActions.handle(heartbeat(CHILD_B, listOf(Caps.SOS2_FREE_TEXT), sentAt = 400L), now = T0)
        FamilyActions.handle(heartbeat("  ", listOf(Caps.SOS2_FREE_TEXT), sentAt = 500L), now = T0)
        assertTrue("blank authenticated identity clears earlier grants",
            FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        assertTrue(FamilyStore.state.value.sosFreeTextHeartbeatAt.isEmpty())
    }

    @Test fun freeTextCap_futureHeartbeatNeverGrantsOrPinsHighWater() {
        parent()
        val future = T0 + 60_000L
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = future), now = T0)
        assertTrue(FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        assertNull(FamilyStore.state.value.sosFreeTextHeartbeatAt[CHILD_A])

        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = 100L), now = T0)
        assertEquals(setOf(CHILD_A), FamilyStore.state.value.sosFreeTextChildIds)
        FamilyActions.handle(heartbeat(CHILD_A, listOf(Caps.SOS2_FREE_TEXT), sentAt = future), now = T0)
        assertTrue("a future report revokes without advancing high-water",
            FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        assertEquals(100L, FamilyStore.state.value.sosFreeTextHeartbeatAt[CHILD_A])
        FamilyActions.handle(heartbeat(CHILD_A, null, sentAt = 200L), now = T0)
        assertTrue(FamilyStore.state.value.sosFreeTextChildIds.isEmpty())
        assertEquals(200L, FamilyStore.state.value.sosFreeTextHeartbeatAt[CHILD_A])

        val forged = FamilyStore.state.value.copy(
            sosFreeTextChildIds = setOf(CHILD_A),
            sosFreeTextHeartbeatAt = mapOf(CHILD_A to future)
        )
        assertFalse("even a persisted future proof is denied at the gate",
            FamilyActions.sosFreeTextAllowed(forged, CHILD_A, receivedAt = T0))
    }

    @Test fun freeTextCap_receive_requiresTheIncidentCreatorsOwnCap() {
        parent()
        seedIncident(createdBy = CHILD_A)
        FamilyStore.update {
            it.copy(
                parentCaps = setOf(Caps.SOS2_FREE_TEXT),
                childCaps = setOf(Caps.SOS2_FREE_TEXT),
                sosFreeTextChildIds = emptySet()
            )
        }
        val e1 = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("c1", "FREE_TEXT", "hello there"), sender = CHILD_A, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertEquals(FamilyActions.Effect.None, e1)
        FamilyStore.update {
            it.copy(sosFreeTextChildIds = setOf(CHILD_B), sosFreeTextHeartbeatAt = mapOf(CHILD_B to 100L))
        }
        val e2 = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("c2", "FREE_TEXT", "hello there"), sender = CHILD_A, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertEquals(FamilyActions.Effect.None, e2)
        assertTrue(FamilyStore.state.value.sosIncidents.first().chat.isEmpty())
        FamilyStore.update {
            it.copy(sosFreeTextChildIds = setOf(CHILD_A), sosFreeTextHeartbeatAt = mapOf(CHILD_A to 100L))
        }
        val e3 = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("c3", "FREE_TEXT", "hello there"), sender = CHILD_A, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertTrue(e3 is FamilyActions.Effect.SosChatReceived)
        val chat = FamilyStore.state.value.sosIncidents.first().chat
        assertEquals(1, chat.size)
        assertEquals(SosChatKind.FREE_TEXT, chat.first().kind)
    }

    @Test fun freeTextCap_actualSendRejectsBeforeLocalEchoOrOutbox() {
        parent()
        seedIncident(createdBy = CHILD_A)
        FamilyStore.update {
            it.copy(
                parentCaps = setOf(Caps.SOS2_FREE_TEXT),
                childCaps = setOf(Caps.SOS2_FREE_TEXT),
                sosFreeTextChildIds = setOf(CHILD_B),
                sosFreeTextHeartbeatAt = mapOf(CHILD_B to 100L)
            )
        }
        val before = FamilyStore.state.value
        assertFalse(FamilyActions.sosChat(INCIDENT, SosChatKind.FREE_TEXT, "must not send", now = T0))
        assertEquals("no local echo and no state/outbox mutation", before, FamilyStore.state.value)
        assertTrue(FamilyStore.state.value.sosIncidents.first().chat.isEmpty())
    }

    @Test fun freeTextCap_childRejectsAnotherChildsPersistedIncident() {
        child()
        seedIncident(createdBy = CHILD_A)
        val before = FamilyStore.state.value
        // JVM has no Android Keystore identity, so this also pins the unknown-local-id fail-closed path.
        assertFalse(FamilyActions.sosChat(INCIDENT, SosChatKind.FREE_TEXT, "must not echo", now = T0))
        assertEquals(before, FamilyStore.state.value)
        val incoming = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("child-x1", "FREE_TEXT", "must not arrive"),
                sender = PARENT_P, senderRole = SosRules.ROLE_PARENT),
            now = T0
        )
        assertEquals(FamilyActions.Effect.None, incoming)
        assertTrue(FamilyStore.state.value.sosIncidents.first().chat.isEmpty())
        // Quick replies keep their existing behavior on the same persisted incident.
        val quick = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("child-q1", "QUICK_REPLY", "ON_MY_WAY"),
                sender = PARENT_P, senderRole = SosRules.ROLE_PARENT),
            now = T0
        )
        assertTrue(quick is FamilyActions.Effect.SosChatReceived)
    }

    @Test fun freeTextCap_processRestartRoundTripAndLegacyDefault() {
        parent()
        FamilyStore.update {
            it.copy(
                sosFreeTextChildIds = setOf(CHILD_A, CHILD_B),
                sosFreeTextHeartbeatAt = mapOf(CHILD_A to 100L, CHILD_B to 200L)
            )
        }
        val encoded = FamilyStore.encode(FamilyStore.state.value)
        val restored = FamilyStore.decode(encoded)
        assertEquals(setOf(CHILD_A, CHILD_B), restored.sosFreeTextChildIds)
        assertEquals(mapOf(CHILD_A to 100L, CHILD_B to 200L), restored.sosFreeTextHeartbeatAt)
        assertTrue(FamilyActions.sosFreeTextAllowed(restored, CHILD_A))
        encoded.remove("sosFreeTextHeartbeatAt")
        val setOnly = FamilyStore.decode(encoded)
        assertTrue(setOnly.sosFreeTextChildIds.isNotEmpty())
        assertFalse("a persisted set without its high-water proof is not authority",
            FamilyActions.sosFreeTextAllowed(setOnly, CHILD_A))
        encoded.remove("sosFreeTextChildIds")
        val legacy = FamilyStore.decode(encoded)
        assertTrue("a pre-capability state file starts fail closed", legacy.sosFreeTextChildIds.isEmpty())
        assertTrue(legacy.sosFreeTextHeartbeatAt.isEmpty())
        assertFalse(FamilyActions.sosFreeTextAllowed(legacy, CHILD_A))
    }

    @Test fun freeTextCap_quickRepliesAlwaysAllowed() {
        parent()
        seedIncident()
        // No caps at all: quick replies still work, from either role.
        val e1 = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("q1", "QUICK_REPLY", "ON_MY_WAY"), sender = PARENT_P, senderRole = SosRules.ROLE_PARENT), now = T0)
        assertTrue(e1 is FamilyActions.Effect.SosChatReceived)
        assertEquals(SosChatKind.QUICK_REPLY, FamilyStore.state.value.sosIncidents.first().chat.first().kind)
        // An unknown quick-reply wire name is still rejected.
        val e2 = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("q2", "QUICK_REPLY", "NOPE"), sender = PARENT_P, senderRole = SosRules.ROLE_PARENT), now = T0)
        assertEquals(FamilyActions.Effect.None, e2)
        assertEquals(1, FamilyStore.state.value.sosIncidents.first().chat.size)
    }

    // --- fix 4: receiver direction / same-role guards ---

    @Test fun sosIncident_directionGuard_parentReceiverOnly() {
        // A child-role receiver must not adopt another child's incident.
        child()
        val body = JSONObject().put("id", INCIDENT).put("createdAt", T0 - 1_000L)
        val e1 = FamilyActions.handle(msg(WireMessage.SOS_INCIDENT, body, sender = CHILD_B, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertEquals(FamilyActions.Effect.None, e1)
        assertTrue(FamilyStore.state.value.sosIncidents.isEmpty())
        // A parent receiver adopts it; createdBy is the authenticated sender.
        parent()
        val e2 = FamilyActions.handle(msg(WireMessage.SOS_INCIDENT, body, sender = CHILD_A, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertTrue(e2 is FamilyActions.Effect.SosIncidentOpened)
        val inc = FamilyStore.state.value.sosIncidents.first().incident
        assertEquals(INCIDENT, inc.id)
        assertEquals(CHILD_A, inc.createdBy)
        // Replay of the same incident id is deduped.
        val e3 = FamilyActions.handle(msg(WireMessage.SOS_INCIDENT, body, sender = CHILD_A, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertEquals(FamilyActions.Effect.None, e3)
        assertEquals(1, FamilyStore.state.value.sosIncidents.size)
        // A PARENT-role sender is rejected at the gate even on a parent receiver.
        FamilyStore.wipe(); parent()
        val e4 = FamilyActions.handle(msg(WireMessage.SOS_INCIDENT, body, sender = PARENT_P, senderRole = SosRules.ROLE_PARENT), now = T0)
        assertEquals(FamilyActions.Effect.None, e4)
        assertTrue(FamilyStore.state.value.sosIncidents.isEmpty())
    }

    @Test fun sosChat_sameRoleGuard_childSenderMustBeTheCreator() {
        parent()
        seedIncident(createdBy = CHILD_A)
        // A second child cannot inject chat into another child's incident.
        val e1 = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("x1", "QUICK_REPLY", "ON_MY_WAY"), sender = CHILD_B, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertEquals(FamilyActions.Effect.None, e1)
        assertTrue(FamilyStore.state.value.sosIncidents.first().chat.isEmpty())
        // The creator child can.
        val e2 = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("x2", "QUICK_REPLY", "STAY_CALM"), sender = CHILD_A, senderRole = SosRules.ROLE_CHILD), now = T0)
        assertTrue(e2 is FamilyActions.Effect.SosChatReceived)
        // Parent senders are unchanged (they coordinate the response).
        val e3 = FamilyActions.handle(
            msg(WireMessage.SOS_CHAT, chatBody("x3", "QUICK_REPLY", "CALLING_YOU"), sender = PARENT_P, senderRole = SosRules.ROLE_PARENT), now = T0)
        assertTrue(e3 is FamilyActions.Effect.SosChatReceived)
        assertEquals(2, FamilyStore.state.value.sosIncidents.first().chat.size)
    }
}
