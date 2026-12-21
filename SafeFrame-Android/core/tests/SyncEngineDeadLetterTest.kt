package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.FileSyncStore
import com.childsafety.engine.core.sync.HttpResponse
import com.childsafety.engine.core.sync.HttpTransport
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.SyncEngine
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.core.sync.toJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 4.0.8: a permanent relay 4xx must never silently destroy an SOS. SOS-critical types and 413
 * stay in the outbox and retry; other types move to a persisted dead letter store the UI can
 * surface. A successful flush also clears a previous access-loss state.
 */
class SyncEngineDeadLetterTest {

    private val familyId = "fam_dl"
    private val key = WireCrypto.randomBytes(32)
    private var now = 1_000_000L

    /** Scripted transport: every POST /messages answers with the configured status + code. */
    private class Transport : HttpTransport {
        var postStatus = 201
        var postCode = ""
        val posted = mutableListOf<String>()

        override fun execute(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResponse {
            val path = url.substringAfter("relay.test").substringBefore("?")
            if (method == "POST" && path.endsWith("/messages")) {
                posted += body!!.decodeToString()
                return if (postStatus in 200..299) HttpResponse(postStatus, "{}")
                else HttpResponse(postStatus, JSONObject().put("error", postCode).toString())
            }
            if (method == "GET" && !path.endsWith("/messages")) {
                return HttpResponse(200, JSONObject().put("members", JSONArray().put(JSONObject().put("deviceId", "me"))).toString())
            }
            if (method == "GET") return HttpResponse(200, JSONObject().put("messages", JSONArray()).toString())
            return HttpResponse(204, "{}")
        }
    }

    private fun engine(t: Transport, dir: File = Files.createTempDirectory("sf-dl").toFile()): SyncEngine {
        val id = DeviceIdentity(WireCrypto.SigningKey.generate(), WireCrypto.AgreementKey.generate())
        val store = FileSyncStore(dir)
        val api = RelayApi("https://relay.test", id, t, clock = { now })
        return SyncEngine(api, id, { FamilySecrets(familyId, key) }, store, store, store, clock = { now })
    }

    private fun sosSignalBody() = JSONObject().put("category", "SOS").put("severity", "HIGH").put("atMillis", now)

    // --- 1a: non-critical 4xx goes to dead letter, not dropped ---

    @Test
    fun nonCritical4xxMovesToDeadLetterInsteadOfDropping() {
        val t = Transport()
        val dir = Files.createTempDirectory("sf-dl-1").toFile()
        val e = engine(t, dir)
        e.send(WireMessage.TIME_REQUEST, JSONObject().put("minutes", 5))
        t.postStatus = 400; t.postCode = "malformed"

        assertEquals(0, e.flush()) // outbox is empty now
        val summary = e.deadLetterSummary()
        assertEquals(1, summary.count)
        assertEquals(1, summary.types[WireMessage.TIME_REQUEST])

        // Persisted: a fresh engine on the same dir still sees it.
        val e2 = engine(t, dir)
        assertEquals(1, e2.deadLetterSummary().count)
        assertEquals(1, e2.deadLetterSummary().types[WireMessage.TIME_REQUEST])
    }

    @Test
    fun deadLetterReasonRecordsStatusAndCode() {
        val t = Transport()
        val dir = Files.createTempDirectory("sf-dl-reason").toFile()
        val store = FileSyncStore(dir)
        val id = DeviceIdentity(WireCrypto.SigningKey.generate(), WireCrypto.AgreementKey.generate())
        val e = SyncEngine(RelayApi("https://relay.test", id, t, clock = { now }), id,
            { FamilySecrets(familyId, key) }, store, store, store, clock = { now })

        e.send(WireMessage.HEARTBEAT, JSONObject())
        t.postStatus = 403; t.postCode = "no_account" // not an access-loss code
        e.flush()

        val items = store.loadDeadLetters()
        assertEquals(1, items.size)
        assertEquals(WireMessage.HEARTBEAT, items[0].type)
        assertTrue(items[0].reason.contains("403"))
        assertTrue(items[0].reason.contains("no_account"))
    }

    // --- 1b: SOS-critical types are NEVER dropped on 4xx ---

    @Test
    fun sosIncidentIsNeverDroppedOn4xx() {
        val t = Transport()
        val e = engine(t)
        e.send(WireMessage.SOS_INCIDENT, JSONObject().put("incidentId", "inc-1"))
        t.postStatus = 400; t.postCode = "malformed"

        assertEquals(1, e.flush()) // still in the outbox, not dead-lettered
        assertEquals(0, e.deadLetterSummary().count)

        // And it keeps retrying with backoff.
        now += 120_000
        assertEquals(1, e.flush())
        assertEquals(2, t.posted.size)
    }

    @Test
    fun legacySosSignalIsNeverDroppedOn4xx() {
        val t = Transport()
        val e = engine(t)
        e.send(WireMessage.SIGNAL, sosSignalBody())
        t.postStatus = 400; t.postCode = "malformed"

        assertEquals(1, e.flush())
        assertEquals(0, e.deadLetterSummary().count)
    }

    @Test
    fun nonSosSignalGoesToDeadLetter() {
        val t = Transport()
        val e = engine(t)
        e.send(WireMessage.SIGNAL, JSONObject().put("category", "BULLYING").put("severity", "MEDIUM"))
        t.postStatus = 400; t.postCode = "malformed"

        assertEquals(0, e.flush()) // removed from outbox
        assertEquals(1, e.deadLetterSummary().count)
        assertEquals(1, e.deadLetterSummary().types[WireMessage.SIGNAL])
    }

    @Test
    fun allSos2TypesAreCritical() {
        for (type in SyncEngine.SOS_CRITICAL_TYPES) {
            val t = Transport()
            val e = engine(t)
            e.send(type, JSONObject().put("incidentId", "inc-x"))
            t.postStatus = 400; t.postCode = "malformed"
            assertEquals("$type must stay in the outbox", 1, e.flush())
            assertEquals("$type must not be dead-lettered", 0, e.deadLetterSummary().count)
        }
    }

    // --- 1d: 413 too_large retries instead of dropping ---

    @Test
    fun tooLarge413IsRetriedNotDropped() {
        val t = Transport()
        val e = engine(t)
        e.send(WireMessage.APP_LIST, JSONObject().put("apps", JSONArray()))
        t.postStatus = 413; t.postCode = "too_large"

        assertEquals(1, e.flush()) // kept in outbox
        assertEquals(0, e.deadLetterSummary().count)

        // Relay limit raised: the next attempt succeeds.
        t.postStatus = 201
        now += 120_000
        assertEquals(0, e.flush())
        assertEquals(2, t.posted.size)
    }

    // --- 1c: UI summary + retry/clear ---

    @Test
    fun deadLetterSummaryGroupsByType() {
        val t = Transport()
        val e = engine(t)
        e.send(WireMessage.TIME_REQUEST, JSONObject())
        e.send(WireMessage.TIME_REQUEST, JSONObject())
        e.send(WireMessage.HEARTBEAT, JSONObject())
        t.postStatus = 400; t.postCode = "malformed"
        e.flush()

        val s = e.deadLetterSummary()
        assertEquals(3, s.count)
        assertEquals(2, s.types[WireMessage.TIME_REQUEST])
        assertEquals(1, s.types[WireMessage.HEARTBEAT])
    }

    @Test
    fun retryDeadLettersMovesThemBackToOutbox() {
        val t = Transport()
        val e = engine(t)
        e.send(WireMessage.TIME_REQUEST, JSONObject())
        t.postStatus = 400; t.postCode = "malformed"
        e.flush()
        assertEquals(1, e.deadLetterSummary().count)

        t.postStatus = 201 // relay fixed
        assertEquals(1, e.retryDeadLetters())
        assertEquals(0, e.deadLetterSummary().count)
        assertEquals(0, e.flush()) // delivered
        assertEquals(2, t.posted.size) // first failed attempt + retry success
    }

    @Test
    fun clearDeadLettersEmptiesTheStore() {
        val t = Transport()
        val e = engine(t)
        e.send(WireMessage.HEARTBEAT, JSONObject())
        t.postStatus = 400; t.postCode = "malformed"
        e.flush()
        assertEquals(1, e.deadLetterSummary().count)
        e.clearDeadLetters()
        assertEquals(0, e.deadLetterSummary().count)
    }

    // --- 2: successful flush clears access loss ---

    @Test
    fun successfulFlushClearsAccessLoss() {
        val t = Transport()
        val e = engine(t)
        e.send(WireMessage.HEARTBEAT, JSONObject())

        // First: access loss on flush.
        t.postStatus = 401; t.postCode = "unknown_device"
        e.flush()
        assertEquals("unknown_device", e.accessLost)

        // Relay re-adds the phone; after the block expires a successful flush clears the state.
        t.postStatus = 201; t.postCode = ""
        now += 61_000 // past the first 1-minute access backoff
        assertEquals(0, e.flush())
        assertNull(e.accessLost)
    }

    // --- 3: backoff caps ---

    @Test
    fun messageBackoffIsCappedAtFiveMinutes() {
        val t = Transport()
        val e = engine(t)
        assertTrue(e.backoffMs(1) <= 1_250L)          // 1 s + up to 25 % jitter
        assertTrue(e.backoffMs(5) <= 20_000L)          // 16 s + jitter
        assertTrue(e.backoffMs(100) <= SyncEngine.MAX_BACKOFF_MS + SyncEngine.MAX_BACKOFF_MS / 4)
        assertEquals(SyncEngine.MAX_ACCESS_BACKOFF_MS, SyncEngine.accessBackoffMs(30))
    }

    // --- backward compat: old outbox.json without dead letter file still loads ---

    @Test
    fun oldOutboxWithoutDeadLetterFileStillWorks() {
        val dir = Files.createTempDirectory("sf-dl-compat").toFile()
        // Write an outbox.json in the old format (no dead_letter.json exists).
        val header = WireCrypto.Header(familyId, "me", "old-1", 1L)
        val env = WireCrypto.seal(key, header, WireMessage(WireMessage.HEARTBEAT, JSONObject(), 1L).encode())
        File(dir, "outbox.json").writeText(
            JSONObject().put("items", JSONArray().put(
                JSONObject().put("envelope", env.toJson()).put("attempts", 0).put("nextAttemptAt", 0L)
            )).toString()
        )
        val store = FileSyncStore(dir)
        assertEquals(1, store.load().size)
        assertEquals(0, store.loadDeadLetters().size) // no dead letter file = empty, not a crash
    }
}
