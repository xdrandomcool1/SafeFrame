package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.crypto.WireCrypto.b64u
import com.childsafety.engine.core.crypto.WireCrypto.unb64u
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** docs/test-vectors/envelope.json: the TS backend and SafeFrameKit check the same bytes. */
class EnvelopeContractTest {

    private val v: JSONObject by lazy {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/envelope.json") }
            .first { it.exists() }
        JSONObject(file.readText(Charsets.UTF_8))
    }

    private fun JSONObject.envelope() = WireCrypto.Envelope(
        v = getInt("v"), id = getString("id"), familyId = getString("familyId"), sender = getString("sender"),
        ts = getLong("ts"), nonce = getString("nonce"), ct = getString("ct")
    )

    @Test
    fun deviceIdAndSigningKey() {
        val id = v.getJSONObject("identity")
        val key = WireCrypto.SigningKey(unb64u(id.getString("ed25519Seed")))
        assertEquals(id.getString("ed25519Public"), b64u(key.publicKey))
        assertEquals(id.getString("deviceId"), WireCrypto.deviceId(key.publicKey))
    }

    @Test
    fun pairingAgreementAndSas() {
        val p = v.getJSONObject("pairing")
        val child = WireCrypto.AgreementKey(unb64u(p.getString("childX25519Private")))
        val parent = WireCrypto.AgreementKey(unb64u(p.getString("parentX25519Private")))
        assertEquals(p.getString("childX25519Public"), b64u(child.publicKey))
        assertEquals(p.getString("parentX25519Public"), b64u(parent.publicKey))

        val shared = child.sharedSecret(parent.publicKey)
        assertArrayEquals(shared, parent.sharedSecret(child.publicKey))
        assertEquals(p.getString("sharedSecret"), b64u(shared))

        val sid = p.getString("sid")
        assertEquals(p.getString("pairKey"), b64u(WireCrypto.pairKey(shared, sid)))
        val sas = WireCrypto.sasIndices(shared, sid)
        val expected = p.getJSONArray("sasIndices").let { a -> (0 until a.length()).map(a::getInt) }
        assertEquals(expected, sas)
        assertEquals(p.getString("sasEmoji"), sas.joinToString("") { WireCrypto.SAS_EMOJI[it] })
    }

    @Test
    fun sealIsByteIdenticalAndOpens() {
        val e = v.getJSONObject("envelope")
        val h = e.getJSONObject("header")
        val key = unb64u(e.getString("familyKey"))
        val header = WireCrypto.Header(h.getString("familyId"), h.getString("sender"), h.getString("id"), h.getLong("ts"))
        val sealed = WireCrypto.seal(key, header, e.getString("plaintext").toByteArray(Charsets.UTF_8), unb64u(e.getString("nonce")))
        val expected = e.getJSONObject("expected").envelope()
        assertEquals(expected, sealed)
        assertEquals(e.getString("plaintext"), String(WireCrypto.open(key, expected), Charsets.UTF_8))
    }

    @Test
    fun tamperedHeaderFailsToOpen() {
        val e = v.getJSONObject("envelope")
        val key = unb64u(e.getString("familyKey"))
        val expected = e.getJSONObject("expected").envelope()
        assertTrue(runCatching { WireCrypto.open(key, expected.copy(ts = expected.ts + 1)) }.isFailure)
        assertTrue(runCatching { WireCrypto.open(key, expected.copy(sender = "AAAAAAAAAAAAAAAAAAAAAA")) }.isFailure)
    }

    @Test
    fun wrappedFamilyKeyOpensWithPairKey() {
        val w = v.getJSONObject("wrappedFamilyKey")
        val familyKey = WireCrypto.open(unb64u(w.getString("pairKey")), w.getJSONObject("expected").envelope())
        assertEquals(v.getJSONObject("envelope").getString("familyKey"), b64u(familyKey))
    }

    @Test
    fun canonicalRequestAndDeterministicSignature() {
        val r = v.getJSONObject("signedRequest")
        val canonical = WireCrypto.canonicalRequest(
            r.getString("method"), r.getString("path"), r.getString("timestamp"), r.getString("nonce"),
            r.getString("body").toByteArray(Charsets.UTF_8)
        )
        assertEquals(r.getString("canonical"), canonical)
        val id = v.getJSONObject("identity")
        val key = WireCrypto.SigningKey(unb64u(id.getString("ed25519Seed")))
        val sig = key.sign(canonical.toByteArray(Charsets.UTF_8))
        assertEquals(r.getString("signature"), b64u(sig))
        assertTrue(WireCrypto.verify(key.publicKey, canonical.toByteArray(Charsets.UTF_8), sig))
        assertFalse(WireCrypto.verify(key.publicKey, (canonical + "x").toByteArray(Charsets.UTF_8), sig))
    }
}
