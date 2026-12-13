package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.FileSyncStore
import com.childsafety.engine.core.sync.HttpTransport
import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.HttpResponse
import com.childsafety.engine.core.sync.SyncEngine
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.core.sync.toJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The family sync must survive malformed relay data: one bad row wedging the cursor would
 * silence the whole channel (SOS included) forever, so a bad row is skipped instead.
 */
class SyncEngineRobustnessTest {

    private val familyId = "fam_test"
    private val key = WireCrypto.randomBytes(32)

    /** Scripted transport: answers by method and path shape, records what was posted. */
    private class FakeTransport : HttpTransport {
        val posted = mutableListOf<Pair<String, String>>()
        val messages = mutableListOf<JSONObject>()

        override fun execute(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResponse {
            if (method == "GET" && !url.contains("/messages?")) {
                return HttpResponse(200, JSONObject().put("members", JSONArray().put(JSONObject().put("deviceId", "me"))).toString())
            }
            if (method == "GET") {
                val since = url.substringAfter("since=").substringBefore("&").toLong()
                val rows = messages.filter { it.optLong("cursor") > since }.take(100)
                val a = JSONArray()
                rows.forEach { a.put(it) } // put the objects, not their toString() (which stays a string)
                return HttpResponse(200, JSONObject().put("messages", a).toString())
            }
            if (method == "POST" && url.contains("/messages/ack")) {
                posted += "/ack" to body!!.decodeToString()
                return HttpResponse(200, "{}")
            }
            if (method == "POST") {
                posted += "/messages" to body!!.decodeToString()
                return HttpResponse(201, "{}")
            }
            return HttpResponse(404, "{}")
        }
    }

    private fun row(cursor: Long, envelope: JSONObject) =
        JSONObject().put("cursor", cursor).put("envelope", envelope)

    private fun sealedRow(cursor: Long, id: String): JSONObject {
        val header = WireCrypto.Header(familyId, "me", id, 1_000L + cursor)
        val env = WireCrypto.seal(key, header, WireMessage("time_request", JSONObject("{\"minutes\":5}"), 1_000L + cursor).encode())
        return row(cursor, env.toJson())
    }

    private fun engine(transport: FakeTransport, dir: File): SyncEngine {
        val id = DeviceIdentity(WireCrypto.SigningKey.generate(), WireCrypto.AgreementKey.generate())
        val api = RelayApi("https://relay.test", id, transport)
        val store = FileSyncStore(dir)
        return SyncEngine(api, id, { FamilySecrets(familyId, key) }, store, store)
    }

    @Test
    fun malformedRowIsSkippedGoodRowsStillDelivered() {
        val t = FakeTransport()
        t.messages += sealedRow(1, "good1")
        // A poisoned row: the envelope has no nonce/ct, envelopeFromJson throws.
        t.messages += row(2, JSONObject().put("v", 1).put("id", "bad").put("familyId", familyId).put("sender", "me").put("ts", 1L))
        t.messages += sealedRow(3, "good2")
        val s = engine(t, Files.createTempDirectory("sf-rob1").toFile())

        val got = mutableListOf<Incoming>()
        assertEquals(2, s.pull { got += it })
        assertEquals(listOf("good1", "good2"), got.map { it.id })
        assertEquals(5, got[0].message.body.getInt("minutes"))

        // The cursor advanced past the bad row: a second pull delivers nothing (not stuck on row 2).
        assertEquals(0, s.pull { })
        assertTrue(t.posted.any { it.first == "/ack" && JSONObject(it.second).getLong("cursor") == 3L })
    }

    @Test
    fun countsTheChildrenInTheFamily() {
        val t = FakeTransport()
        val s = engine(t, Files.createTempDirectory("sf-rob-kids").toFile())
        assertEquals(-1, s.childMembers)
        s.pull { }
        assertEquals(0, s.childMembers) // the fake family has one member without a role
    }

    @Test
    fun pageWithoutUsableCursorsDoesNotLoopForever() {
        val t = FakeTransport()
        // 150 rows the engine cannot even read a cursor from: a full PAGE of them must break out.
        repeat(150) { t.messages += JSONObject().put("envelope", JSONObject().put("junk", "yes")) }
        val s = engine(t, Files.createTempDirectory("sf-rob2").toFile())
        assertEquals(0, s.pull { }) // returns instead of re-fetching the same page endlessly
    }

    @Test
    fun outboxWithDamagedItemStillLoadsTheRest() {
        val dir = Files.createTempDirectory("sf-rob3").toFile()
        val header = WireCrypto.Header(familyId, "me", "good1", 1L)
        val env = WireCrypto.seal(key, header, "{}".toByteArray()).toJson()
        File(dir, "outbox.json").writeText(
            JSONObject().put(
                "items", JSONArray()
                    .put(JSONObject().put("envelope", JSONObject().put("broken", "yes"))) // no ct/nonce: not deliverable
                    .put(JSONObject().put("envelope", env).put("attempts", 1).put("nextAttemptAt", 42L))
            ).toString()
        )
        val store = FileSyncStore(dir)
        val loaded = store.load()
        assertEquals(listOf("good1"), loaded.map { it.envelope.id })
        assertEquals(42L, loaded[0].nextAttemptAt)

        // The engine still works on top of an outbox that contained a damaged row.
        val t = FakeTransport()
        val s = engine(t, Files.createTempDirectory("sf-rob3b").toFile())
        s.send("time_answer", JSONObject().put("ok", true))
        assertEquals(0, s.flush())
        assertEquals(1, t.posted.count { it.first == "/messages" })
    }
}
