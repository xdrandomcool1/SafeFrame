package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.FileSyncStore
import com.childsafety.engine.core.sync.HttpResponse
import com.childsafety.engine.core.sync.HttpTransport
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.core.sync.SyncEngine
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.core.sync.toJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files

/**
 * 4.0.7, from the relay log of 2026-12-19/21: a phone the relay no longer knows stops calling it
 * every few seconds, and an empty poll no longer acks the same cursor again.
 */
class SyncEngineRelayLossTest {

    private val familyId = "fam_loss"
    private val key = WireCrypto.randomBytes(32)

    private class Transport : HttpTransport {
        /** null = normal answers; otherwise every call answers this status and error code. */
        var refuse: Pair<Int, String>? = null
        val calls = mutableListOf<String>()
        val messages = mutableListOf<JSONObject>()

        override fun execute(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResponse {
            val path = url.substringAfter("relay.test").substringBefore("?")
            calls += "$method $path"
            refuse?.let { (status, code) -> return HttpResponse(status, JSONObject().put("error", code).toString()) }
            return when {
                method == "GET" && !path.endsWith("/messages") ->
                    HttpResponse(200, JSONObject().put("members", JSONArray().put(JSONObject().put("deviceId", "me"))).toString())
                method == "GET" -> {
                    val since = url.substringAfter("since=").substringBefore("&").toLong()
                    val a = JSONArray()
                    messages.filter { it.getLong("cursor") > since }.forEach { a.put(it) }
                    HttpResponse(200, JSONObject().put("messages", a).toString())
                }
                path.endsWith("/ack") -> HttpResponse(204, "{}")
                else -> HttpResponse(201, "{}")
            }
        }

        fun count(suffix: String) = calls.count { it.endsWith(suffix) }
    }

    private var now = 1_000_000L

    private fun engine(t: Transport): SyncEngine {
        val id = DeviceIdentity(WireCrypto.SigningKey.generate(), WireCrypto.AgreementKey.generate())
        val store = FileSyncStore(Files.createTempDirectory("sf-loss").toFile())
        return SyncEngine(RelayApi("https://relay.test", id, t, clock = { now }), id, { FamilySecrets(familyId, key) }, store, store, clock = { now })
    }

    private fun row(cursor: Long): JSONObject {
        val header = WireCrypto.Header(familyId, "me", "m$cursor", now)
        val env = WireCrypto.seal(key, header, WireMessage("heartbeat", JSONObject(), now).encode())
        return JSONObject().put("cursor", cursor).put("envelope", env.toJson())
    }

    private fun pullQuietly(e: SyncEngine) = runCatching { e.pull { } }

    @Test
    fun emptyPollsDoNotAckTheSameCursorAgain() {
        val t = Transport()
        t.messages += row(5)
        val e = engine(t)
        e.pull { }
        assertEquals(1, t.count("/messages/ack"))
        repeat(5) { e.pull { } } // nothing new
        assertEquals(1, t.count("/messages/ack"))
        t.messages += row(6)
        e.pull { }
        assertEquals(2, t.count("/messages/ack"))
    }

    @Test
    fun aFamilyWithoutMessagesNeverAcks() {
        val t = Transport()
        val e = engine(t)
        repeat(3) { e.pull { } }
        assertEquals(0, t.count("/messages/ack"))
    }

    @Test
    fun unknownDeviceBacksOffInsteadOfPollingEveryRound() {
        val t = Transport()
        val e = engine(t)
        t.refuse = 401 to "unknown_device"
        assertTrue(pullQuietly(e).isFailure)
        assertEquals("unknown_device", e.accessLost)
        val after = t.calls.size

        // Every 5 s for the next 55 s: no call reaches the relay, the round still reports failure.
        repeat(11) {
            now += 5_000
            val r = pullQuietly(e)
            assertTrue(r.isFailure)
            assertEquals(401, (r.exceptionOrNull() as RelayException).status)
            e.flush()
        }
        assertEquals(after, t.calls.size)

        // After the first minute one try; still gone → the pause doubles.
        now += 6_000
        assertTrue(pullQuietly(e).isFailure)
        assertEquals(after + 1, t.calls.size)
        assertEquals(now + 120_000, e.accessBlockedUntil)
    }

    @Test
    fun theBackoffStopsAtSixHours() {
        assertEquals(60_000L, SyncEngine.accessBackoffMs(1))
        assertEquals(240_000L, SyncEngine.accessBackoffMs(3))
        assertEquals(SyncEngine.MAX_ACCESS_BACKOFF_MS, SyncEngine.accessBackoffMs(30))
    }

    @Test
    fun removedFromTheFamilyKeepsTheOutboxAndRecovers() {
        val t = Transport()
        val e = engine(t)
        e.send("heartbeat", JSONObject())
        e.send("heartbeat", JSONObject())
        t.refuse = 403 to "not_member"
        assertEquals(2, e.flush()) // kept, not dropped as before
        assertEquals("not_member", e.accessLost)
        assertEquals(1, t.count("/messages")) // the second item was not even tried

        // Re-added: after the pause the next round works and clears the state.
        t.refuse = null
        now += 61_000
        e.pull { }
        assertNull(e.accessLost)
        assertFalse(e.accessBlocked())
        assertEquals(0, e.flush())
    }

    @Test
    fun otherErrorsDoNotBlock() {
        val t = Transport()
        val e = engine(t)
        t.refuse = 401 to "bad_signature"
        try {
            e.pull { }
            fail("expected a relay error")
        } catch (x: RelayException) {
            assertEquals("bad_signature", x.code)
        }
        assertNull(e.accessLost)
        assertTrue(SyncEngine.isAccessLoss(RelayException(403, "not_member")))
        assertFalse(SyncEngine.isAccessLoss(RelayException(403, "no_account")))
        assertFalse(SyncEngine.isAccessLoss(RelayException(401, "stale")))
    }
}
