package com.childsafety.engine

import com.childsafety.engine.core.sync.PlatformWireContract
import com.childsafety.engine.core.sync.PlatformWireContract.Direction
import com.childsafety.engine.core.sync.PlatformWireContract.PlatformRole
import com.childsafety.engine.core.sync.PlatformWireContract.RoleDecision
import com.childsafety.engine.core.sync.PlatformWireContract.TypeClass
import com.childsafety.engine.core.sync.PlatformWireContract.ViolationKind
import com.childsafety.engine.core.sync.WireMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** docs/test-vectors/migration4.json "wireContract": SafeFrameParentKit checks the same vectors. */
class PlatformContractTest {

    private val v: JSONObject by lazy {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/migration4.json") }
            .first { it.exists() }
        JSONObject(file.readText(Charsets.UTF_8))
    }

    private val w: JSONObject get() = v.getJSONObject("wireContract")

    private fun JSONObject.stringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) getString(key) else null

    @Test
    fun knownTypesMatchTheSharedVectors() {
        val known = w.getJSONObject("knownTypes")
        assertEquals(known.length(), PlatformWireContract.KNOWN_TYPES.size)
        for (type in PlatformWireContract.KNOWN_TYPES.keys) {
            assertTrue("vector must list $type", known.has(type))
            assertEquals("direction of $type", known.getString(type), PlatformWireContract.KNOWN_TYPES.getValue(type).direction.name)
        }
    }

    @Test
    fun registeredTypesAreRealWireMessageTypes() {
        // Every type the contract registry knows must exist as a WireMessage constant (catches
        // typos). The reverse direction is deliberately NOT asserted here: other 4.0 work adds new
        // WireMessage types concurrently, and registering each new type in this contract (both
        // platforms + the shared vectors) is part of the change that introduces it — see
        // docs/PLATFORM_4_WIRE_CONTRACT.md.
        val wireTypes = setOf(
            WireMessage.TIME_REQUEST, WireMessage.TIME_ANSWER, WireMessage.PAUSE_REQUEST, WireMessage.PAUSE_ANSWER,
            WireMessage.SIGNAL, WireMessage.LIMITS_UPDATE, WireMessage.AGREEMENT_UPDATE, WireMessage.QUICK_ACTION,
            WireMessage.HEARTBEAT, WireMessage.LOCATION, WireMessage.PIN_UPDATE, WireMessage.PROTECTION_UPDATE,
            WireMessage.APP_LIST, WireMessage.APP_LIST_REQUEST, WireMessage.CHILD_SETTINGS, WireMessage.PARENT_HELLO,
            WireMessage.CHECKIN,
            WireMessage.SOS_INCIDENT, WireMessage.SOS_RESPONSE, WireMessage.SOS_PRIMARY,
            WireMessage.SOS_PRIMARY_ACCEPT,
            WireMessage.SOS_LOCATION, WireMessage.SOS_CHAT, WireMessage.SOS_RESOLVE,
            WireMessage.DISPATCHER_CHAT, WireMessage.DISPATCHER_STATUS, WireMessage.WITNESS_REPORT_ALERT,
            WireMessage.DISPATCHER_REQUEST
        )
        assertTrue(
            "registered types must exist in WireMessage: ${PlatformWireContract.KNOWN_TYPES.keys - wireTypes}",
            wireTypes.containsAll(PlatformWireContract.KNOWN_TYPES.keys)
        )
    }

    @Test
    fun typeClassificationMatchesTheVectors() {
        assertEquals(w.getInt("maxTypeChars"), PlatformWireContract.MAX_TYPE_CHARS)
        val cases = w.getJSONArray("typeCases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val type = c.stringOrNull("type")
            assertEquals("type case $i ($type)", c.getString("expectClass"), PlatformWireContract.classifyType(type).name)
        }
    }

    @Test
    fun roleDecisionsMatchTheVectors() {
        val cases = w.getJSONArray("roleCases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val type = c.stringOrNull("type")
            val role = PlatformRole.valueOf(c.getString("receiverRole"))
            assertEquals(
                "role case $i ($type, $role)",
                c.getString("expect"),
                PlatformWireContract.decide(type, role).name
            )
        }
    }

    @Test
    fun bodyValidationMatchesTheVectors() {
        val cases = w.getJSONArray("bodyCases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val violations = PlatformWireContract.validateBody(c.getString("type"), c.getJSONObject("body"))
            val actual = violations.map { "${it.kind.name}:${it.field}" }
            val expected = c.getJSONArray("expectViolations").let { a -> (0 until a.length()).map(a::getString) }
            assertEquals("body case $i (${c.getString("type")})", expected, actual)
        }
    }

    @Test
    fun sosTypesAreRegisteredWithDocumentedReceiverDirections() {
        // Receiver-side rules matching FamilyMessageBuilders.kt / IncomingMessageStateUpdater.swift.
        // Sender-side fail-closed checks stay in SosRules.senderRoleAllowedForSosType (vectors in
        // docs/test-vectors/sos2.json) — this contract does not model them and must not weaken them.
        assertEquals(Direction.CHILD_TO_PARENT, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.SOS_INCIDENT).direction)
        assertEquals(Direction.CHILD_TO_PARENT, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.SOS_RESOLVE).direction)
        // Parent → family: every receiver role applies these (shared incident state across
        // parents), so BOTH receiver-side while senders are parent-only.
        assertEquals(Direction.BOTH, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.SOS_RESPONSE).direction)
        assertEquals(Direction.BOTH, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.SOS_PRIMARY).direction)
        assertEquals(Direction.PARENT_TO_CHILD, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.SOS_LOCATION).direction)
        assertEquals(Direction.BOTH, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.SOS_CHAT).direction)
        // The child's accept: parents receive it on the wire; the creating child applies it
        // locally, so a child receiver is IGNORE_WRONG_DIRECTION.
        assertEquals(Direction.CHILD_TO_PARENT, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.SOS_PRIMARY_ACCEPT).direction)
        assertEquals(RoleDecision.APPLY, PlatformWireContract.decide(WireMessage.SOS_PRIMARY_ACCEPT, PlatformRole.PARENT))
        assertEquals(RoleDecision.IGNORE_WRONG_DIRECTION, PlatformWireContract.decide(WireMessage.SOS_PRIMARY_ACCEPT, PlatformRole.CHILD))
        // Parents apply each other's responses; only the child applies location shares.
        assertEquals(RoleDecision.APPLY, PlatformWireContract.decide(WireMessage.SOS_RESPONSE, PlatformRole.PARENT))
        assertEquals(RoleDecision.IGNORE_WRONG_DIRECTION, PlatformWireContract.decide(WireMessage.SOS_LOCATION, PlatformRole.PARENT))
        assertEquals(RoleDecision.APPLY, PlatformWireContract.decide(WireMessage.SOS_LOCATION, PlatformRole.CHILD))
        // Body rules exist for all seven SOS types; optional alias is tolerated. The SOS parser
        // separately rejects supersedesId (claim-only hardening).
        val body = JSONObject()
            .put("id", "e1").put("incidentId", "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
            .put("response", "CAN_GO").put("atMillis", 1L).put("alias", "Anyuka")
        assertTrue(PlatformWireContract.validateBody(WireMessage.SOS_RESPONSE, body).isEmpty())
    }

    @Test
    fun dispatcherTypesAreRegisteredWithDocumentedReceiverDirections() {
        // 4.1.0 dispatcher demo: all three types are BOTH receiver-side (the dispatcher is a
        // virtual family member; every receiver role applies its messages). Sender-side
        // fail-closed checks stay in DispatcherRules.senderRoleAllowed (vectors in
        // docs/test-vectors/dispatcher.json).
        assertEquals(Direction.BOTH, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.DISPATCHER_CHAT).direction)
        assertEquals(Direction.BOTH, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.DISPATCHER_STATUS).direction)
        assertEquals(Direction.BOTH, PlatformWireContract.KNOWN_TYPES.getValue(WireMessage.WITNESS_REPORT_ALERT).direction)
        assertEquals(RoleDecision.APPLY, PlatformWireContract.decide(WireMessage.DISPATCHER_CHAT, PlatformRole.PARENT))
        assertEquals(RoleDecision.APPLY, PlatformWireContract.decide(WireMessage.DISPATCHER_CHAT, PlatformRole.CHILD))
        assertEquals(RoleDecision.APPLY, PlatformWireContract.decide(WireMessage.DISPATCHER_STATUS, PlatformRole.PARENT))
        assertEquals(RoleDecision.APPLY, PlatformWireContract.decide(WireMessage.WITNESS_REPORT_ALERT, PlatformRole.CHILD))
    }

    @Test
    fun nullTypeIsRejectedFailClosed() {
        // Fail-closed: a null type is rejected outright and never applied, on either role and in
        // body validation. (Regression test for the nullable-key compile fix in decide/validateBody.)
        assertEquals(TypeClass.INVALID, PlatformWireContract.classifyType(null))
        assertEquals(RoleDecision.REJECT_INVALID_TYPE, PlatformWireContract.decide(null, PlatformRole.PARENT))
        assertEquals(RoleDecision.REJECT_INVALID_TYPE, PlatformWireContract.decide(null, PlatformRole.CHILD))
        assertTrue(PlatformWireContract.validateBody(null, JSONObject().put("x", 1)).isEmpty())
        assertTrue(PlatformWireContract.decide(null, PlatformRole.PARENT) != RoleDecision.APPLY)
        assertTrue(PlatformWireContract.decide(null, PlatformRole.CHILD) != RoleDecision.APPLY)
        // Unknown but well-formed types are tolerated, also never applied.
        assertTrue(PlatformWireContract.decide("future_message", PlatformRole.PARENT) != RoleDecision.APPLY)
        assertTrue(PlatformWireContract.decide("future_message", PlatformRole.CHILD) != RoleDecision.APPLY)
    }

    @Test
    fun unknownTypesAreToleratedNeverApplied() {
        assertEquals(TypeClass.UNKNOWN_TOLERATED, PlatformWireContract.classifyType("future_message"))
        assertEquals(RoleDecision.IGNORE_UNKNOWN_TYPE, PlatformWireContract.decide("future_message", PlatformRole.PARENT))
        assertEquals(RoleDecision.IGNORE_UNKNOWN_TYPE, PlatformWireContract.decide("future_message", PlatformRole.CHILD))
        assertTrue(PlatformWireContract.validateBody("future_message", JSONObject().put("x", 1)).isEmpty())
        assertEquals(
            PlatformWireContract.DiagnosticCodes.UNKNOWN_TYPE_IGNORED,
            PlatformWireContract.diagnosticCode(RoleDecision.IGNORE_UNKNOWN_TYPE)
        )
        // A known type in the wrong direction is ignored too, with its own code.
        assertEquals(RoleDecision.IGNORE_WRONG_DIRECTION, PlatformWireContract.decide(WireMessage.TIME_REQUEST, PlatformRole.CHILD))
        assertEquals(
            PlatformWireContract.DiagnosticCodes.WRONG_DIRECTION_IGNORED,
            PlatformWireContract.diagnosticCode(RoleDecision.IGNORE_WRONG_DIRECTION)
        )
        // Nothing to report when a message is applied.
        assertNull(PlatformWireContract.diagnosticCode(RoleDecision.APPLY))
    }

    @Test
    fun additiveBodiesTolerateExtraKeys() {
        // A newer sender's extra keys never break an older receiver.
        val body = JSONObject()
            .put("requestId", 7).put("approved", true).put("grantedMinutes", 15)
            .put("note", "ok").put("futureField", JSONObject().put("nested", true))
        assertTrue(PlatformWireContract.validateBody(WireMessage.TIME_ANSWER, body).isEmpty())
        // But a wrong kind is still caught.
        val bad = JSONObject().put("requestId", "7").put("approved", true).put("grantedMinutes", 15)
        val violations = PlatformWireContract.validateBody(WireMessage.TIME_ANSWER, bad)
        assertEquals(1, violations.size)
        assertEquals(ViolationKind.BAD_FIELD_KIND, violations[0].kind)
        assertEquals("requestId", violations[0].field)
    }

    @Test
    fun diagnosticCodesMatchTheVectorsAndAreUnique() {
        val codes = w.getJSONObject("diagnosticCodes")
        assertEquals(codes.getInt("INVALID_TYPE"), PlatformWireContract.DiagnosticCodes.INVALID_TYPE)
        assertEquals(codes.getInt("UNKNOWN_TYPE_IGNORED"), PlatformWireContract.DiagnosticCodes.UNKNOWN_TYPE_IGNORED)
        assertEquals(codes.getInt("WRONG_DIRECTION_IGNORED"), PlatformWireContract.DiagnosticCodes.WRONG_DIRECTION_IGNORED)
        assertEquals(codes.getInt("MISSING_FIELD"), PlatformWireContract.DiagnosticCodes.MISSING_FIELD)
        assertEquals(codes.getInt("BAD_FIELD_KIND"), PlatformWireContract.DiagnosticCodes.BAD_FIELD_KIND)
        val all = listOf(
            PlatformWireContract.DiagnosticCodes.INVALID_TYPE,
            PlatformWireContract.DiagnosticCodes.UNKNOWN_TYPE_IGNORED,
            PlatformWireContract.DiagnosticCodes.WRONG_DIRECTION_IGNORED,
            PlatformWireContract.DiagnosticCodes.MISSING_FIELD,
            PlatformWireContract.DiagnosticCodes.BAD_FIELD_KIND
        )
        assertEquals(all.size, all.toSet().size)
        // Violation -> code mapping.
        assertEquals(
            PlatformWireContract.DiagnosticCodes.MISSING_FIELD,
            PlatformWireContract.diagnosticCode(PlatformWireContract.ContractViolation(ViolationKind.MISSING_FIELD, "x"))
        )
        assertEquals(
            PlatformWireContract.DiagnosticCodes.BAD_FIELD_KIND,
            PlatformWireContract.diagnosticCode(PlatformWireContract.ContractViolation(ViolationKind.BAD_FIELD_KIND, "x"))
        )
        // Direction enum names are part of the shared vector vocabulary.
        assertEquals(setOf("CHILD_TO_PARENT", "PARENT_TO_CHILD", "BOTH"), Direction.entries.map { it.name }.toSet())
    }
}
