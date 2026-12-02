package com.childsafety.engine

import com.childsafety.engine.core.sync.ChildPairing
import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.FileSyncStore
import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.PairingInvite
import com.childsafety.engine.core.sync.ParentPairing
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.SyncEngine
import com.childsafety.engine.core.sync.WireMessage
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/**
 * Child ↔ parent through a real relay (SafeFrame-Backend `npm run dev`). Set SAFEFRAME_TEST_RELAY,
 * e.g. http://127.0.0.1:8787; skipped otherwise.
 */
class LiveRelayTest {

    @Test
    fun pairAndExchangeRequestAndAnswer() {
        val base = System.getenv("SAFEFRAME_TEST_RELAY")
        assumeTrue("SAFEFRAME_TEST_RELAY not set", !base.isNullOrBlank())

        val childId = DeviceIdentity.generate()
        val parentId = DeviceIdentity.generate()
        val childApi = RelayApi(base!!, childId)
        val parentApi = RelayApi(base, parentId)
        childApi.register()
        parentApi.register("ios")

        val salt = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        val record = com.childsafety.engine.core.sync.PinRecordData(salt, com.childsafety.engine.core.sync.PinProof.hash("2580", salt, 10_000), 10_000)
        val child = ChildPairing(childApi, childId, existing = null, pin = record)
        val parent = ParentPairing(parentApi, parentId, existing = null)
        val invite = child.start()
        val scanned = PairingInvite.parse(invite.toUri())!!
        // 1.11.0: a wrong family PIN is refused with the attempts left; the right one pairs.
        val wrong = runCatching { parent.claim(scanned, "1111") }.exceptionOrNull() as com.childsafety.engine.core.sync.RelayException
        assertEquals("wrong_pin", wrong.code)
        assertEquals(4, wrong.attemptsLeft)
        val parentEmoji = parent.claim(scanned, "2580")
        val childEmoji = child.poll()
        assertEquals("both phones show the same four emoji", parentEmoji, childEmoji)
        val childFamily = child.confirm()
        val parentFamily = parent.finish()!!
        assertEquals(childFamily.familyId, parentFamily.familyId)
        assertArrayEquals(childFamily.familyKey, parentFamily.familyKey)

        val dir = Files.createTempDirectory("sf-live").toFile()
        val childStore = FileSyncStore(dir.resolve("child"))
        val parentStore = FileSyncStore(dir.resolve("parent"))
        val childSync = SyncEngine(childApi, childId, { childFamily }, childStore, childStore)
        val parentSync = SyncEngine(parentApi, parentId, { parentFamily }, parentStore, parentStore)

        childSync.send(WireMessage.TIME_REQUEST, JSONObject().put("id", 1L).put("minutes", 25).put("reason", "FINISH_GAME"))
        assertEquals(0, childSync.flush())
        val atParent = mutableListOf<Incoming>()
        parentSync.pull { atParent += it }
        assertEquals(WireMessage.TIME_REQUEST, atParent.single().message.type)
        assertEquals(25, atParent.single().message.body.getInt("minutes"))

        parentSync.send(WireMessage.TIME_ANSWER, JSONObject().put("requestId", 1L).put("approved", true).put("grantedMinutes", 20))
        parentSync.flush()
        val atChild = mutableListOf<Incoming>()
        childSync.pull { atChild += it }
        assertEquals(20, atChild.single().message.body.getInt("grantedMinutes"))

        // Nothing is delivered twice (cursor + ack + seen ids).
        assertEquals(0, childSync.pull { })

        childApi.eraseDevice()
        parentApi.eraseDevice()
    }
}
