package com.childsafety.engine

import com.childsafety.engine.core.sync.ChildPairing
import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.FileSyncStore
import com.childsafety.engine.core.sync.PinProof
import com.childsafety.engine.core.sync.PinRecordData
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.SyncEngine
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Manual end-to-end helper: plays the child's phone against a real parent phone (emulator).
 * SAFEFRAME_TEST_RELAY = relay URL, SAFEFRAME_TEST_INVITE_OUT = file to write the QR text to,
 * SAFEFRAME_TEST_PIN = the family PIN the parent must type (default 2580).
 * Waits for the parent to claim, confirms (as after the emoji match), then prints what arrives.
 */
class ChildSimulatorTest {

    @Test
    fun actAsChild() {
        val base = System.getenv("SAFEFRAME_TEST_RELAY")
        val out = System.getenv("SAFEFRAME_TEST_INVITE_OUT")
        assumeTrue(!base.isNullOrBlank() && !out.isNullOrBlank())

        val id = DeviceIdentity.generate()
        val api = RelayApi(base!!, id)
        api.register("ios")
        val salt = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        val pin = System.getenv("SAFEFRAME_TEST_PIN") ?: "2580"
        val pairing = ChildPairing(api, id, existing = null, pin = PinRecordData(salt, PinProof.hash(pin, salt, 100_000), 100_000))
        File(out!!).writeText(pairing.start().toUri())
        println("CHILD_INVITE_WRITTEN")

        val emoji = (0 until 90).firstNotNullOfOrNull { Thread.sleep(2000); pairing.poll() }
        assertTrue("a parent claimed", emoji != null)
        println("CHILD_EMOJI=" + emoji!!.joinToString(""))
        val family = pairing.confirm()
        println("PAIRED familyId=${family.familyId}")

        val store = FileSyncStore(Files.createTempDirectory("sf-child").toFile())
        val sync = SyncEngine(api, id, { family }, store, store)
        repeat(30) {
            Thread.sleep(2000)
            sync.pull { incoming -> println("RECEIVED ${incoming.message.type} ${incoming.message.body}") }
        }
    }
}
