package com.childsafety.engine

import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.FileSyncStore
import com.childsafety.engine.core.sync.PairingInvite
import com.childsafety.engine.core.sync.ParentPairing
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.SyncEngine
import com.childsafety.engine.core.sync.WireMessage
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/**
 * Manual end-to-end helper: plays the parent phone against a real child phone (emulator).
 * SAFEFRAME_TEST_RELAY = relay URL, SAFEFRAME_TEST_INVITE = the child's QR text. Prints the emoji,
 * waits for the child to confirm, then approves the first time request with 20 minutes, and
 * optionally keeps listening for SAFEFRAME_TEST_LISTEN_S seconds.
 */
class ParentSimulatorTest {

    @Test
    fun actAsParent() {
        val base = System.getenv("SAFEFRAME_TEST_RELAY")
        val inviteText = System.getenv("SAFEFRAME_TEST_INVITE")
        assumeTrue(!base.isNullOrBlank() && !inviteText.isNullOrBlank())

        val id = DeviceIdentity.generate()
        val api = RelayApi(base!!, id)
        api.register("ios")
        val pairing = ParentPairing(api, id, existing = null)
        // SAFEFRAME_TEST_PIN: the family PIN set on the child's phone (default 2580).
        val emoji = pairing.claim(PairingInvite.parse(inviteText!!)!!, System.getenv("SAFEFRAME_TEST_PIN") ?: "2580")
        println("PARENT_EMOJI=" + emoji.joinToString(""))

        val family = (0 until 90).firstNotNullOfOrNull { Thread.sleep(2000); pairing.finish() }
        assertTrue("child confirmed", family != null)
        println("PAIRED familyId=${family!!.familyId}")

        val store = FileSyncStore(Files.createTempDirectory("sf-parent").toFile())
        val sync = SyncEngine(api, id, { family }, store, store)
        var answered = false
        repeat(90) {
            if (answered) return@repeat
            Thread.sleep(2000)
            sync.pull { incoming ->
                println("RECEIVED ${incoming.message.type} ${incoming.message.body}")
                if (incoming.message.type == WireMessage.TIME_REQUEST && !answered) {
                    val rid = incoming.message.body.getLong("id")
                    sync.send(WireMessage.TIME_ANSWER, JSONObject().put("requestId", rid).put("approved", true).put("grantedMinutes", 20))
                    sync.flush()
                    println("ANSWERED request $rid with +20")
                    answered = true
                }
            }
        }
        assertTrue("a time request arrived and was answered", answered)

        // SAFEFRAME_TEST_LISTEN_S: keep listening (e.g. for the child's "location" messages).
        val listen = System.getenv("SAFEFRAME_TEST_LISTEN_S")?.toIntOrNull() ?: 0
        repeat(listen / 2) {
            Thread.sleep(2000)
            sync.pull { incoming -> println("RECEIVED ${incoming.message.type} ${incoming.message.body}") }
        }
    }
}
