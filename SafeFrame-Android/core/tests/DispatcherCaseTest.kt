package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.DispatcherCaseKey
import com.childsafety.engine.core.sync.DispatcherCaseWire
import com.childsafety.engine.core.sync.DispatcherTarget
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.FileSyncStore
import com.childsafety.engine.core.sync.HttpResponse
import com.childsafety.engine.core.sync.HttpTransport
import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.SyncEngine
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.core.sync.envelopeFromJson
import com.childsafety.engine.core.sync.toJson
import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.DispatcherCase
import com.childsafety.engine.family.DispatcherCaseRules
import com.childsafety.engine.family.DispatcherCaseStatus
import com.childsafety.engine.family.DispatcherCloseReason
import com.childsafety.engine.family.DispatcherInfo
import com.childsafety.engine.family.DispatcherSwitchState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Dispatcher cases (4.3.0, docs/PAIRING_PROTOCOL.md §12) against docs/test-vectors/dispatcher-cases.json,
 * which the relay and SafeFrameParentKit share, plus the sync engine's routing. DEMO ONLY.
 */
class DispatcherCaseTest {

    private val v by lazy {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/dispatcher-cases.json") }.first { it.exists() }
        JSONObject(file.readText(Charsets.UTF_8))
    }
    private val id by lazy { v.getString("caseId") }
    private val caseKey by lazy { WireCrypto.unb64u(v.getString("caseKey")) }
    private val dispatcherId by lazy { v.getJSONObject("dispatcher").getString("deviceId") }
    private val target by lazy { DispatcherTarget(dispatcherId, v.getJSONObject("dispatcher").getString("x25519Public")) }
    private fun message(name: String) = v.getJSONObject("messages").getJSONObject(name)

    /** Same keys and values, whatever the key order and number type. */
    private fun assertSameJson(expected: JSONObject, actual: JSONObject) {
        assertEquals(expected.keySet(), actual.keySet())
        for (k in expected.keySet()) {
            val e = expected.get(k)
            if (e is Number) assertEquals(k, e.toDouble(), actual.getDouble(k), 1e-9) else assertEquals(k, e.toString(), actual.get(k).toString())
        }
    }

    // --- crypto and bodies ---

    @Test fun wrapsTheCaseKeyLikeTheRelayExpects() {
        val child = v.getJSONObject("child")
        val own = WireCrypto.AgreementKey(WireCrypto.unb64u(child.getString("x25519Private")))
        assertEquals(v.getString("wrapKey"), WireCrypto.b64u(DispatcherCaseWire.wrapKey(own, target.x25519Public, id)))
        val expected = v.getJSONObject("wrappedKey")
        val wrapped = DispatcherCaseWire.wrapCaseKey(
            own, child.getString("deviceId"), target, id, caseKey, expected.getLong("ts"), WireCrypto.unb64u(v.getString("wrapNonce"))
        )
        assertSameJson(expected, wrapped.toJson())
        val request = DispatcherCaseWire.openRequest(target, id, wrapped).put("opening", message("open").getJSONObject("envelope"))
        assertEquals(v.getJSONObject("openRequest").keySet(), request.keySet())
        assertEquals(dispatcherId, request.getString("dispatcher"))
        assertArrayEquals(caseKey, DispatcherCaseWire.decodeKey(v.getJSONObject("sosIncident").getString("caseKey")))
        for (bad in listOf(null, "", "abc", "*".repeat(43))) assertNull(DispatcherCaseWire.decodeKey(bad))
    }

    @Test fun bodiesMatchTheVectors() {
        val open = message("open").getJSONObject("body")
        val at = open.getLong("createdAt")
        assertSameJson(open, DispatcherCaseWire.openBody(id, at, "Anna", ChildLocation(47.4979, 19.0402, 12.5, -1.0, at - 5000)))
        assertSameJson(message("openWithoutPosition").getJSONObject("body"), DispatcherCaseWire.openBody(id, at, null, null))
        assertSameJson(message("location").getJSONObject("body"), DispatcherCaseWire.locationBody(id, ChildLocation(47.4985, 19.041, 8.0, -1.0, at + 30000)))
        assertSameJson(message("end").getJSONObject("body"), DispatcherCaseWire.endBody(id, at + 90000))
        val chat = message("familyChat").getJSONObject("body")
        assertSameJson(chat, DispatcherCaseWire.chatBody(chat.getString("id"), id, "Szülő", "Úton vagyok.", at + 40000))
        assertEquals(DispatcherCloseReason.entries.map { it.name }, v.getJSONArray("closeReasons").map { it.toString() })
    }

    private fun status(name: String, now: Long = Long.MAX_VALUE / 2) = message(name).getJSONObject("body").let {
        DispatcherCaseRules.parseStatus(it.optString("incidentId"), it.optString("status"), it.optString("organization"), it.optString("reason"), it.optString("note"), it.optLong("atMillis"), now)
    }

    // --- rules ---

    @Test fun aCaseMovesForwardAndClosedIsFinal() {
        val case = DispatcherCase(id, v.getString("caseKey"), "child", 1L)
        val received = DispatcherCaseRules.applyStatus(case, status("statusReceived")!!)!!
        val taken = DispatcherCaseRules.applyStatus(received, status("statusTaken")!!)!!
        assertEquals("Teszt Ügyelet", taken.organization)
        assertNull("a late older status", DispatcherCaseRules.applyStatus(taken, status("statusReceived")!!))
        val back = DispatcherCaseRules.applyStatus(taken, status("statusReceived")!!.copy(atMillis = taken.statusAt + 1))!!
        assertNull("handed back", back.organization)
        val closed = DispatcherCaseRules.applyStatus(taken, status("statusClosed")!!)!!
        assertEquals(DispatcherCloseReason.SAFE, closed.reason)
        assertEquals("A szülő megérkezett.", closed.note)
        assertFalse(closed.isOpen)
        assertNull(DispatcherCaseRules.applyStatus(closed, status("statusTaken")!!.copy(atMillis = closed.statusAt + 1)))
        assertNull(DispatcherCaseRules.parseStatus(id, "on_scene", null, null, null, 1L, 1L))
        assertNull(DispatcherCaseRules.parseStatus("x", "taken", null, null, null, 1L, 1L))
        assertFalse("the key stays out of logs", v.getString("caseKey") in case.toString())
    }

    @Test fun onlyFinalRefusalsEndACase() {
        val case = DispatcherCase(id, "k", "child", 1L)
        assertEquals("sharing_off", DispatcherCaseRules.applyRefusal(case, "sharing_off", opening = true)!!.failure)
        assertEquals("case_closed", DispatcherCaseRules.applyRefusal(case, "case_closed", opening = false)!!.failure)
        assertNull(DispatcherCaseRules.applyRefusal(case, "case_ended", opening = false))
        assertNull(DispatcherCaseRules.applyRefusal(case, "bad_case_message", opening = false))
        assertNull(DispatcherCaseRules.applyRefusal(case.copy(status = DispatcherCaseStatus.CLOSED), "case_closed", opening = false))
    }

    @Test fun positionsGoOnlyToTheChildsOwnOpenCases() {
        val mine = DispatcherCase("a", "k", "me", 1L)
        val list = listOf(
            mine, mine.copy(incidentId = "b", createdBy = "other"), mine.copy(incidentId = "c", endedAt = 5L),
            mine.copy(incidentId = "d", status = DispatcherCaseStatus.CLOSED), mine.copy(incidentId = "e", failure = "sharing_off")
        )
        assertEquals(listOf("a"), DispatcherCaseRules.positionTargets(list, "me").map { it.incidentId })
        assertTrue(DispatcherCaseRules.positionTargets(list, null).isEmpty())
        assertFalse("nothing on the child's phone after it ended the SOS", DispatcherCaseRules.visibleToChild(mine.copy(endedAt = 5L)))
    }

    @Test fun finishedCasesAreForgottenAfterADay() {
        val day = DispatcherCaseRules.FINISHED_RETENTION_MS
        val open = DispatcherCase("a", "k", "me", openedAt = 0L)
        val closed = open.copy(incidentId = "b", status = DispatcherCaseStatus.CLOSED, statusAt = 10L)
        assertEquals(listOf("a", "b"), DispatcherCaseRules.prune(listOf(open, closed), day).map { it.incidentId })
        assertEquals(listOf("a"), DispatcherCaseRules.prune(listOf(open, closed), day + 11).map { it.incidentId })
        assertTrue(DispatcherCaseRules.prune(listOf(open), DispatcherCaseRules.OPEN_RETENTION_MS).isEmpty())
        assertNull(DispatcherCaseRules.add(listOf(open), open.copy(key = "other"), 1L))
    }

    @Test fun theSwitchNeverClaimsMoreThanTheRelaySaid() {
        val on = DispatcherInfo(available = true, sharing = true, deviceId = "D")
        val old = setOf(Caps.SOS2)
        assertEquals(DispatcherSwitchState.UNAVAILABLE, DispatcherCaseRules.switchState(null, "D", emptySet()))
        assertEquals(DispatcherSwitchState.UNAVAILABLE, DispatcherCaseRules.switchState(on.copy(available = false), "D", emptySet()))
        assertEquals(DispatcherSwitchState.APP_TOO_OLD, DispatcherCaseRules.switchState(on.copy(deviceId = "E"), "D", emptySet()))
        assertEquals(DispatcherSwitchState.OFF, DispatcherCaseRules.switchState(on.copy(sharing = false), "D", old))
        assertEquals(DispatcherSwitchState.ON_CHILD_TOO_OLD, DispatcherCaseRules.switchState(on, "D", old))
        assertEquals(DispatcherSwitchState.ON, DispatcherCaseRules.switchState(on, "D", Caps.CHILD))
        assertTrue(DispatcherCaseRules.opensCase(on, "D"))
        for (info in listOf(null, on.copy(sharing = false), on.copy(available = false), on.copy(deviceId = "E"))) assertFalse(DispatcherCaseRules.opensCase(info, "D"))
        assertFalse(DispatcherCaseRules.opensCase(on.copy(deviceId = ""), ""))
        assertFalse("only a child opens cases", Caps.DISPATCHER_CASE in Caps.ALL)
    }

    // --- sync engine ---

    private val familyId = "f_fixture"
    private val familyKey = ByteArray(32) { 7 }

    /** Answers posts from [reply] (path → response) and serves [mailbox]. */
    private inner class FakeRelay : HttpTransport {
        val posts = mutableListOf<Pair<String, JSONObject>>()
        val mailbox = mutableListOf<JSONObject>()
        var reply: (String) -> HttpResponse = { HttpResponse(201, "{}") }
        override fun execute(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResponse {
            val path = url.substringAfter("relay.test")
            if (method == "GET" && "/messages?" !in path) return HttpResponse(200, JSONObject()
                .put("members", JSONArray().put(JSONObject().put("deviceId", "parent-1").put("role", "PARENT")))
                .put("dispatcher", JSONObject().put("available", true).put("sharing", true).put("deviceId", dispatcherId)).toString())
            if (method == "GET") {
                val since = path.substringAfter("since=").substringBefore("&").toLong()
                return HttpResponse(200, JSONObject().put("messages", JSONArray(mailbox.filter { it.getLong("cursor") > since })).toString())
            }
            if (path.endsWith("/ack")) return HttpResponse(204, "")
            posts += path to JSONObject(body!!.decodeToString())
            return reply(path)
        }
        fun deliver(key: ByteArray, sender: String, type: String, body: JSONObject) {
            val n = mailbox.size + 1L
            val env = WireCrypto.seal(key, WireCrypto.Header(familyId, sender, "m$n", 1L), WireMessage(type, body, 1L).encode())
            mailbox += JSONObject().put("cursor", n).put("envelope", env.toJson())
        }
    }

    private class Setup(val engine: SyncEngine, val store: FileSyncStore, val refused: MutableList<Triple<String, String, Boolean>>)

    private var clock = 1_000_000L
    private fun setup(relay: FakeRelay): Setup {
        val me = DeviceIdentity.generate()
        val store = FileSyncStore(Files.createTempDirectory("sf-case").toFile())
        val refused = mutableListOf<Triple<String, String, Boolean>>()
        val engine = SyncEngine(
            RelayApi("https://relay.test", me, relay), me, { FamilySecrets(familyId, familyKey) }, store, store, store, clock = { clock },
            dispatcherDeviceId = dispatcherId, caseKeys = { listOf(DispatcherCaseKey(id, caseKey)) },
            onCaseRefused = { c, code, opening -> refused += Triple(c, code, opening) }
        )
        return Setup(engine, store, refused)
    }

    private val casesPath = "/families/f_fixture/dispatcher/cases"
    private val request get() = JSONObject().put("caseId", id).put("dispatcher", dispatcherId)
    private fun SyncEngine.queueSos() {
        send(WireMessage.SOS_INCIDENT, JSONObject().put("id", id))
        sendCase(id, caseKey, DispatcherCaseWire.OPEN, JSONObject().put("incidentId", id), request)
        sendCase(id, caseKey, DispatcherCaseWire.LOCATION, JSONObject().put("incidentId", id))
    }

    @Test fun theParentsMessageLeavesFirstThenTheCaseThenItsMessages() {
        val relay = FakeRelay()
        val s = setup(relay)
        s.engine.queueSos()
        assertEquals("the queue survives a restart with its routes", listOf(null, id, id), s.store.load().map { it.case?.caseId })
        assertEquals(0, s.engine.flush())
        assertEquals(listOf("/families/f_fixture/messages", casesPath, "$casesPath/$id/messages"), relay.posts.map { it.first })
        val opening = envelopeFromJson(relay.posts[1].second.getJSONObject("opening"))
        assertEquals(DispatcherCaseWire.OPEN, WireMessage.decode(WireCrypto.open(caseKey, opening)).type)
        assertTrue("the dispatcher's copy does not open with the family key", runCatching { WireCrypto.open(familyKey, opening) }.isFailure)
    }

    @Test fun messagesOfACaseWaitForItsOpening() {
        val relay = FakeRelay()
        val s = setup(relay)
        s.engine.queueSos()
        relay.reply = { if (it == casesPath) throw IOException("offline") else HttpResponse(201, "{}") }
        assertEquals("the parents have it, the case and its message wait", 2, s.engine.flush())
        assertEquals(2, relay.posts.size)
        assertTrue(s.refused.isEmpty())
        clock += 60_000
        relay.reply = { HttpResponse(201, "{}") }
        assertEquals(0, s.engine.flush())
    }

    @Test fun aRefusedCaseIsReportedOnceAndNeverHoldsBackTheParents() {
        val relay = FakeRelay()
        val s = setup(relay)
        s.engine.queueSos()
        relay.reply = { if (it == casesPath) HttpResponse(403, "{\"error\":\"sharing_off\"}") else HttpResponse(201, "{}") }
        assertEquals(0, s.engine.flush())
        assertEquals(listOf(Triple(id, "sharing_off", true)), s.refused)
        assertEquals("its later messages are not even tried", 2, relay.posts.size)
        assertEquals("no undeliverable-message warning", 0, s.engine.deadLetterSummary().count)
    }

    @Test fun aCaseKeyOpensCaseMessagesOnly() {
        val relay = FakeRelay()
        val s = setup(relay)
        val body = JSONObject().put("incidentId", id)
        relay.deliver(caseKey, dispatcherId, DispatcherCaseWire.STATUS, body)
        relay.deliver(caseKey, "parent-1", DispatcherCaseWire.CHAT, body)
        relay.deliver(familyKey, "parent-1", WireMessage.PARENT_HELLO, JSONObject())
        // None of these may get through:
        relay.deliver(caseKey, dispatcherId, WireMessage.TIME_ANSWER, body)
        relay.deliver(caseKey, dispatcherId, DispatcherCaseWire.STATUS, JSONObject().put("incidentId", "another"))
        relay.deliver(caseKey, "stranger", DispatcherCaseWire.STATUS, body)
        relay.deliver(familyKey, dispatcherId, WireMessage.PROTECTION_UPDATE, JSONObject())
        relay.deliver(ByteArray(32), dispatcherId, DispatcherCaseWire.STATUS, body)
        val got = mutableListOf<Incoming>()
        s.engine.pull { got += it }
        assertEquals(
            listOf(Triple(DispatcherCaseWire.STATUS, "DISPATCHER", id), Triple(DispatcherCaseWire.CHAT, "PARENT", id), Triple(WireMessage.PARENT_HELLO, "PARENT", null)),
            got.map { Triple(it.message.type, it.senderRole, it.caseId) }
        )
        assertEquals(DispatcherInfo(true, true, dispatcherId), s.engine.dispatcherInfo)
        assertNotNull(got.first().message.body)
    }
}
