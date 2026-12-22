package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.DispatcherCaseWire
import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.DispatcherCase
import com.childsafety.engine.family.DispatcherCaseRules
import com.childsafety.engine.family.DispatcherCaseStatus
import com.childsafety.engine.family.DispatcherInfo
import com.childsafety.engine.family.DispatcherSenderRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Dispatcher cases in the app's state (4.3.0, docs/PAIRING_PROTOCOL.md §12). DEMO ONLY. */
class DispatcherCaseStateTest {
    private val now = 1_766_000_000_000L
    private val id = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    private val key = WireCrypto.b64u(ByteArray(32) { 3 })
    private var n = 0

    @Before fun reset() = FamilyStore.wipe()

    private fun state() = FamilyStore.state.value
    private fun with(role: DeviceRole, endedAt: Long? = null) = FamilyStore.update {
        it.copy(
            onboarded = true, role = role, sosIncidents = listOf(SosIncidentState(SosIncident(id, "child-1", now))),
            dispatcherCases = listOf(DispatcherCase(id, key, "child-1", now, endedAt = endedAt))
        )
    }
    private fun case(type: String, body: JSONObject, sender: String = "disp", role: String? = "DISPATCHER") =
        FamilyActions.handle(Incoming("m${n++}", sender, WireMessage(type, body.put("incidentId", id), now), role, caseId = id), now)
    private fun status(s: String, at: Long = now + 1) = JSONObject().put("status", s).put("atMillis", at).put("organization", "Teszt Ügyelet")
    private fun chat(text: String) = JSONObject().put("id", "c$n").put("senderName", "Teszt Ügyelet").put("message", text).put("atMillis", now)

    @Test fun aParentLearnsTheCaseFromTheSosAndFollowsIt() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        fun sos(id: String, caseKey: String?) = FamilyActions.handle(
            Incoming("m${n++}", "child-1", WireMessage(WireMessage.SOS_INCIDENT, JSONObject().put("id", id).put("createdAt", now).put("caseKey", caseKey), now), "CHILD"), now
        )
        sos(id, key)
        assertEquals(key, state().dispatcherCases.single().key)
        sos("b1b2c3d4-e5f6-7890-abcd-ef1234567890", null)
        sos("c1b2c3d4-e5f6-7890-abcd-ef1234567890", "broken")
        assertEquals("an SOS without a usable key is an SOS without a case", 1, state().dispatcherCases.size)
        assertEquals(3, state().sosIncidents.size)

        val effect = case(DispatcherCaseWire.STATUS, status("taken"))
        assertEquals("Teszt Ügyelet", (effect as FamilyActions.Effect.DispatcherCaseChanged).case.organization)
        assertTrue(case(DispatcherCaseWire.CHAT, chat("Látjuk.")) is FamilyActions.Effect.DispatcherChatReceived)
        assertEquals(DispatcherSenderRole.DISPATCHER, state().dispatcherChat.single().senderRole)
    }

    @Test fun onlyTheDispatcherChangesTheStatus() {
        with(DeviceRole.PARENT)
        case(DispatcherCaseWire.STATUS, status("closed"), sender = "parent-2", role = "PARENT")
        assertNull(state().dispatcherCases.single().status)
        case(DispatcherCaseWire.CHAT, chat("Úton vagyok."), sender = "parent-2", role = "PARENT")
        assertEquals("a parent stays a parent in the chat", DispatcherSenderRole.PARENT, state().dispatcherChat.single().senderRole)
    }

    @Test fun aCaseMessageNeverActsAsAFamilyMessage() {
        with(DeviceRole.CHILD)
        val before = state()
        case(WireMessage.QUICK_ACTION, JSONObject().put("action", "x"))
        assertEquals(before, state())
        // And a case type sealed with the family key does nothing either.
        FamilyActions.handle(Incoming("x", "parent-1", WireMessage(DispatcherCaseWire.STATUS, status("closed").put("incidentId", id), now), "PARENT"), now)
        assertNull(state().dispatcherCases.single().status)
    }

    @Test fun theChildsPhoneStaysQuietAfterItEndedTheSos() {
        with(DeviceRole.CHILD)
        assertEquals("no notification on the child's phone", FamilyActions.Effect.None, case(DispatcherCaseWire.CHAT, chat("Merre vagy?")))
        assertEquals(1, state().dispatcherChat.size)
        with(DeviceRole.CHILD, endedAt = now)
        FamilyStore.update { it.copy(dispatcherChat = emptyList()) }
        assertEquals(FamilyActions.Effect.None, case(DispatcherCaseWire.CHAT, chat("Jól vagy?")))
        assertTrue(state().dispatcherChat.isEmpty())
        assertEquals(FamilyActions.Effect.None, case(DispatcherCaseWire.STATUS, status("closed")))
        assertFalse(DispatcherCaseRules.visibleToChild(state().dispatcherCases.single()))
    }

    @Test fun aRefusalIsShownButAClosedCaseStaysClosed() {
        with(DeviceRole.CHILD)
        FamilyActions.dispatcherCaseRefused(id, "case_ended", opening = false)
        assertTrue(state().dispatcherCases.single().isOpen)
        FamilyActions.dispatcherCaseRefused(id, "sharing_off", opening = true)
        assertEquals("sharing_off", state().dispatcherCases.single().failure)
        with(DeviceRole.CHILD)
        case(DispatcherCaseWire.STATUS, status("closed"))
        FamilyActions.dispatcherCaseRefused(id, "case_closed", opening = false)
        assertEquals(DispatcherCaseStatus.CLOSED, state().dispatcherCases.single().status)
        assertNull(state().dispatcherCases.single().failure)
        assertFalse("no chat into a closed case", FamilyActions.dispatcherChatReply(id, "x", "Szülő"))
    }

    @Test fun casesAndTheSwitchSurviveARestart() {
        with(DeviceRole.PARENT)
        case(DispatcherCaseWire.STATUS, status("closed").put("reason", "SAFE").put("note", "Rendben."))
        FamilyStore.update { it.copy(dispatcherInfo = DispatcherInfo(true, true, "disp")) }
        val again = FamilyStore.decode(JSONObject(FamilyStore.encode(state()).toString()))
        assertEquals(state().dispatcherCases, again.dispatcherCases)
        assertEquals(state().dispatcherInfo, again.dispatcherInfo)
        val later = FamilyStore.prune(again, now + DispatcherCaseRules.FINISHED_RETENTION_MS + 10)
        assertTrue(later.dispatcherCases.isEmpty())
    }
}
