package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto.b64u
import com.childsafety.engine.core.crypto.WireCrypto.unb64u
import com.childsafety.engine.core.sync.ChildPairing
import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.HttpResponse
import com.childsafety.engine.core.sync.HttpTransport
import com.childsafety.engine.core.sync.PairingInvite
import com.childsafety.engine.core.sync.PairingProblem
import com.childsafety.engine.core.sync.ParentPairing
import com.childsafety.engine.core.sync.PinProof
import com.childsafety.engine.core.sync.PinRecordData
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.RelayException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * The family PIN at pairing (docs/PAIRING_PROTOCOL.md §3a): shared vectors, and the client rules
 * that keep the PIN check from being skipped by an old relay, an old child app or a relay that lies.
 * A scripted transport plays the relay, so the tests need no server.
 */
class PairingPinTest {

    private val v: JSONObject by lazy {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/pin.json") }
            .first { it.exists() }
        JSONObject(file.readText(Charsets.UTF_8))
    }

    @Test
    fun proofMatchesTheSharedVector() {
        val hash = PinProof.hash(v.getString("pin"), unb64u(v.getString("salt")), v.getInt("iterations"))
        assertEquals(v.getString("hash"), b64u(hash))
        val key = unb64u(v.getString("pinKey"))
        assertEquals(v.getString("verifier"), b64u(PinProof.verifier(key, hash)))
        assertEquals(v.getString("confirm"), b64u(PinProof.confirm(key, v.getString("sid"), v.getString("parentX25519"), hash)))
        val wrong = PinProof.hash(v.getString("wrongPin"), unb64u(v.getString("salt")), v.getInt("iterations"))
        assertEquals(v.getString("wrongVerifier"), b64u(PinProof.verifier(key, wrong)))
    }

    @Test
    fun inviteCarriesThePinKeyAndOldInvitesStillParse() {
        val invite = PairingInvite.parse(v.getString("invite"))!!
        assertEquals(v.getString("pinKey"), invite.pinKey)
        assertEquals(invite, PairingInvite.parse(invite.toUri()))
        val old = PairingInvite.parse(v.getString("invite").substringBefore("&p="))!!
        assertNull(old.pinKey) // a 2.14.x child's QR: parsed, then refused by ParentPairing.prepare
        assertNull(PairingInvite.parse(v.getString("invite").replace("&p=yL-2raSbkomAd25lXFNKQQ", "&p=short")))
    }

    // --- scripted relay ---

    private class Script : HttpTransport {
        val routes = mutableMapOf<String, (JSONObject) -> HttpResponse>()
        val bodies = mutableMapOf<String, JSONObject>()
        override fun execute(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResponse {
            val path = url.removePrefix("https://relay.test")
            val key = "$method $path"
            val json = body?.let { JSONObject(String(it)) } ?: JSONObject()
            bodies[key] = json
            return routes[key]?.invoke(json) ?: HttpResponse(404, """{"error":"not_found"}""")
        }
    }

    private val salt = ByteArray(32) { it.toByte() }
    private val record = PinRecordData(salt, PinProof.hash("2580", salt, 10_000), 10_000)

    @Test
    fun childRefusesARelayThatDoesNotEnforceThePin() {
        val t = Script()
        // A 1.10.0 relay: ignores the body, answers without pinCheck.
        t.routes["POST /pairing"] = { HttpResponse(201, """{"sid":"s1","code":"123456","expiresAt":1}""") }
        val id = DeviceIdentity.generate()
        val child = ChildPairing(RelayApi("https://relay.test", id, t), id, null, record)
        val e = runCatching { child.start() }.exceptionOrNull()
        assertEquals(PairingProblem.Reason.RELAY_TOO_OLD, (e as PairingProblem).reason)
        // It sent the check, never the PIN or the hash.
        val sent = t.bodies.getValue("POST /pairing").getJSONObject("pin")
        assertEquals(b64u(salt), sent.getString("salt"))
        assertTrue(!sent.toString().contains(b64u(record.hash)))
    }

    @Test
    fun childChecksTheParentsProofItself() {
        val t = Script()
        t.routes["POST /pairing"] = { HttpResponse(201, """{"sid":"s1","code":"123456","expiresAt":1,"pinCheck":true}""") }
        val id = DeviceIdentity.generate()
        val parent = DeviceIdentity.generate()
        val child = ChildPairing(RelayApi("https://relay.test", id, t), id, null, record)
        val invite = child.start()
        val key = unb64u(invite.pinKey!!)
        val parentJson = """{"deviceId":"${parent.deviceId}","x25519Public":"${parent.x25519Public}","ed25519Public":"${parent.ed25519Public}"}"""
        fun state(confirm: String?) {
            t.routes["GET /pairing/s1"] = {
                HttpResponse(200, """{"status":"claimed","pinCheck":true,"parent":$parentJson,"pinConfirm":${confirm?.let { "\"$it\"" } ?: "null"}}""")
            }
        }
        // A relay that skipped (or lost) the check: no confirmation.
        state(null)
        assertProblem(PairingProblem.Reason.PIN_NOT_VERIFIED) { child.poll() }
        // A confirmation made with a wrong PIN, or for another parent key.
        state(b64u(PinProof.confirm(key, "s1", parent.x25519Public, PinProof.hash("1111", salt, 10_000))))
        assertProblem(PairingProblem.Reason.PIN_NOT_VERIFIED) { child.poll() }
        state(b64u(PinProof.confirm(key, "s1", DeviceIdentity.generate().x25519Public, record.hash)))
        assertProblem(PairingProblem.Reason.PIN_NOT_VERIFIED) { child.poll() }
        // The real one.
        state(b64u(PinProof.confirm(key, "s1", parent.x25519Public, record.hash)))
        assertEquals(4, child.poll()!!.size)
    }

    @Test
    fun parentRefusesOldChildAppsAndOldRelays() {
        val t = Script()
        val id = DeviceIdentity.generate()
        val parent = ParentPairing(RelayApi("https://relay.test", id, t), id, null)
        val child = DeviceIdentity.generate()
        val noPin = PairingInvite("s1", child.x25519Public, "123456", null)
        assertProblem(PairingProblem.Reason.CHILD_APP_TOO_OLD) { parent.prepare(noPin) }

        val invite = PairingInvite("s1", child.x25519Public, "123456", b64u(ByteArray(16) { 7 }))
        // 1.10.0: the pin-params route does not exist.
        assertProblem(PairingProblem.Reason.RELAY_TOO_OLD) { parent.prepare(invite) }

        t.routes["POST /pairing/s1/pin-params"] = {
            HttpResponse(200, """{"salt":"${b64u(salt)}","iter":10000,"attemptsLeft":5,"childHasFamily":false}""")
        }
        assertEquals(5, parent.prepare(invite).attemptsLeft)
        // A relay that accepted the claim but does not say it checked the PIN.
        t.routes["POST /pairing/s1/claim"] = {
            HttpResponse(200, """{"familyId":"f1","childSuppliesKey":false,"child":{"x25519Public":"${child.x25519Public}"}}""")
        }
        assertProblem(PairingProblem.Reason.RELAY_TOO_OLD) { parent.claim(invite, "2580") }
        // The relay's wrong-PIN answer reaches the screen with the attempts left.
        t.routes["POST /pairing/s1/claim"] = { HttpResponse(403, """{"error":"wrong_pin","attemptsLeft":3}""") }
        val wrong = runCatching { parent.claim(invite, "1111") }.exceptionOrNull() as RelayException
        assertEquals("wrong_pin", wrong.code)
        assertEquals(3, wrong.attemptsLeft)
        t.routes["POST /pairing/s1/claim"] = { HttpResponse(429, """{"error":"pin_locked","attemptsLeft":0,"retryAfter":900}""") }
        val locked = runCatching { parent.claim(invite, "1111") }.exceptionOrNull() as RelayException
        assertEquals(900L, locked.retryAfterSeconds)
    }

    @Test
    fun parentSendsAProofTheRelayAndTheChildAccept() {
        val t = Script()
        val id = DeviceIdentity.generate()
        val child = DeviceIdentity.generate()
        val key = ByteArray(16) { 9 }
        val invite = PairingInvite("s1", child.x25519Public, "123456", b64u(key))
        t.routes["POST /pairing/s1/pin-params"] = {
            HttpResponse(200, """{"salt":"${b64u(salt)}","iter":10000,"attemptsLeft":5,"childHasFamily":true}""")
        }
        val verifier = PinProof.verifier(key, record.hash)
        t.routes["POST /pairing/s1/claim"] = { body ->
            // The relay's check: constant-time compare with the child's verifier.
            if (!PinProof.same(verifier, unb64u(body.getString("pinProof")))) HttpResponse(403, """{"error":"wrong_pin","attemptsLeft":4}""")
            else HttpResponse(200, """{"familyId":"f1","childSuppliesKey":true,"pinVerified":true,"child":{"x25519Public":"${child.x25519Public}"}}""")
        }
        val parent = ParentPairing(RelayApi("https://relay.test", id, t), id, null)
        assertEquals(4, parent.claim(invite, "2580").size)
        val sent = t.bodies.getValue("POST /pairing/s1/claim")
        // The child already has a family: no key of ours, and the PIN never travels.
        assertTrue(!sent.has("wrappedFamilyKey"))
        assertTrue(!sent.toString().contains("2580"))
        assertEquals(b64u(PinProof.confirm(key, "s1", id.x25519Public, record.hash)), sent.getString("pinConfirm"))
        assertNotNull(sent.getString("pinProof"))
    }

    @Test
    fun aSecondChildGetsItsOwnFamilyAndAnOldRelayIsRefused() {
        val t = Script()
        val id = DeviceIdentity.generate()
        val child = DeviceIdentity.generate()
        val pinKey = ByteArray(16) { 9 }
        val invite = PairingInvite("s1", child.x25519Public, "123456", b64u(pinKey))
        val anna = com.childsafety.engine.core.sync.FamilySecrets("f_anna", ByteArray(32) { 1 })
        val verifier = PinProof.verifier(pinKey, record.hash)
        t.routes["POST /pairing/s1/claim"] = { body ->
            if (!PinProof.same(verifier, unb64u(body.getString("pinProof")))) HttpResponse(403, """{"error":"wrong_pin","attemptsLeft":4}""")
            else HttpResponse(200, """{"familyId":"f_bence","childSuppliesKey":false,"pinVerified":true,"child":{"x25519Public":"${child.x25519Public}"}}""")
        }
        // A 1.13 relay does not answer separateFamilies: it would put Bence next to Anna.
        t.routes["POST /pairing/s1/pin-params"] = {
            HttpResponse(200, """{"salt":"${b64u(salt)}","iter":10000,"attemptsLeft":5,"childHasFamily":false}""")
        }
        val old = ParentPairing(RelayApi("https://relay.test", id, t), id, anna, newFamily = true)
        assertProblem(PairingProblem.Reason.RELAY_TOO_OLD_FOR_CHILDREN) { old.prepare(invite) }
        // The very first child on an old relay still pairs (there is no sibling to mix with).
        assertEquals(5, ParentPairing(RelayApi("https://relay.test", id, t), id, null, newFamily = true).prepare(invite).attemptsLeft)

        t.routes["POST /pairing/s1/pin-params"] = {
            HttpResponse(200, """{"salt":"${b64u(salt)}","iter":10000,"attemptsLeft":5,"childHasFamily":false,"separateFamilies":true}""")
        }
        val parent = ParentPairing(RelayApi("https://relay.test", id, t), id, anna, newFamily = true)
        assertEquals(4, parent.claim(invite, "2580").size)
        val sent = t.bodies.getValue("POST /pairing/s1/claim")
        assertTrue(sent.getBoolean("newFamily"))
        // A fresh key for Bence's family, never Anna's.
        val pairKey = com.childsafety.engine.core.sync.Pairing.secrets(id.agreement, child.x25519Public, "s1").pairKey
        val wrapped = com.childsafety.engine.core.sync.Pairing.unwrap(pairKey, sent.getString("wrappedFamilyKey"))
        assertTrue(!wrapped.contentEquals(anna.familyKey))
        t.routes["GET /pairing/s1"] = { HttpResponse(200, """{"status":"confirmed"}""") }
        val done = parent.finish()!!
        assertEquals("f_bence", done.familyId)
        assertTrue(done.familyKey.contentEquals(wrapped))

        // A relay that answers with the sibling's family anyway is refused too.
        t.routes["POST /pairing/s1/claim"] = {
            HttpResponse(200, """{"familyId":"f_anna","childSuppliesKey":false,"pinVerified":true,"child":{"x25519Public":"${child.x25519Public}"}}""")
        }
        val again = ParentPairing(RelayApi("https://relay.test", id, t), id, anna, newFamily = true)
        assertProblem(PairingProblem.Reason.RELAY_TOO_OLD_FOR_CHILDREN) { again.claim(invite, "2580") }
    }

    private fun assertProblem(reason: PairingProblem.Reason, block: () -> Unit) {
        try {
            block()
            fail("expected $reason")
        } catch (e: PairingProblem) {
            assertEquals(reason, e.reason)
        }
    }
}
