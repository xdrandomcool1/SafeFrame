package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.DispatcherInvite
import com.childsafety.engine.core.sync.DispatcherJoin
import com.childsafety.engine.core.sync.PlatformWireContract
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.DispatcherRequest
import com.childsafety.engine.family.DispatcherRules
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * §11b dispatcher_request (the child's quiet request) and the §11a invite crypto, checked against
 * docs/test-vectors/dispatcher.json and dispatcher-invite.json. SafeFrameParentKit checks the same
 * vectors. DEMO ONLY: the dispatcher is simulated.
 */
class DispatcherRequestAndInviteTest {

    private fun vectors(name: String): JSONObject {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/$name") }
            .first { it.exists() }
        return JSONObject(file.readText(Charsets.UTF_8))
    }

    private val v by lazy { vectors("dispatcher.json") }
    private val inv by lazy { vectors("dispatcher-invite.json") }
    private val now = 1_766_000_000_000L
    private val child = "child-device-0001"

    private fun parse(b: JSONObject, sender: String = child) = DispatcherRules.parseRequest(
        b.optString("id").ifBlank { null },
        if (b.has("active")) b.optBoolean("active") else null,
        b.optLong("at"),
        b.optDouble("lat", Double.NaN), b.optDouble("lon", Double.NaN),
        sender, now
    )

    @Test fun senderRoleMatrixFromVectors() {
        val cases = v.getJSONObject("senderRoleEnforcement").getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val role = if (c.isNull("role")) null else c.getString("role")
            assertEquals("${c.getString("type")} / $role", c.getBoolean("expect"),
                DispatcherRules.senderRoleAllowed(c.getString("type"), role))
        }
    }

    @Test fun requestBodiesParse() {
        val r = v.getJSONObject("dispatcherRequest")
        val open = parse(r.getJSONObject("open"))!!
        assertEquals("b2c3d4e5-f6a7-8901-bcde-f12345678901", open.first)
        assertEquals(47.4979, open.second!!.lat!!, 1e-9)
        assertEquals(child, open.second!!.createdBy)
        val close = parse(r.getJSONObject("close"))!!
        assertNull(close.second)
        val bare = parse(r.getJSONObject("openWithoutPosition"))!!.second!!
        assertNull(bare.lat)
        val dropped = parse(r.getJSONObject("positionDropped"))!!.second!!
        assertNull(dropped.lat)
        assertNull(dropped.lon)
        val bad = r.getJSONArray("invalid")
        for (i in 0 until bad.length()) assertNull(bad.getJSONObject(i).toString(), parse(bad.getJSONObject(i)))
    }

    @Test fun onlyTheCreatorClosesAndRepeatsAreIgnored() {
        val req = DispatcherRequest("b2c3d4e5-f6a7-8901-bcde-f12345678901", child, now)
        val list = DispatcherRules.applyRequestOpen(emptyList(), req, now)!!
        assertNull(DispatcherRules.applyRequestOpen(list, req, now))
        assertNull(DispatcherRules.applyRequestClose(list, req.id, "someone-else", now + 1))
        val closed = DispatcherRules.applyRequestClose(list, req.id, child, now + 1)!!
        assertFalse(closed.single().isActive)
        assertNull(DispatcherRules.applyRequestClose(closed, req.id, child, now + 2))
        assertEquals(req.id, DispatcherRules.activeRequestOf(list, child)!!.id)
        assertNull(DispatcherRules.activeRequestOf(closed, child))
        // Closed requests leave after a day.
        assertTrue(DispatcherRules.pruneRequests(closed, now + DispatcherRules.REQUEST_RETENTION_MS + 2).isEmpty())
    }

    @Test fun wireContractKnowsTheRequest() {
        val body = v.getJSONObject("dispatcherRequest").getJSONObject("open")
        assertTrue(PlatformWireContract.validateBody(WireMessage.DISPATCHER_REQUEST, body).isEmpty())
        assertFalse(PlatformWireContract.validateBody(WireMessage.DISPATCHER_REQUEST, JSONObject().put("id", "x")).isEmpty())
    }

    // --- §11a invite (dispatcher-invite.json) ---

    @Test fun inviteLinkParsesAndRefusesInsecureOrExpired() {
        val i = inv.getJSONObject("invite")
        val link = i.getString("link")
        val ok = DispatcherInvite.parse(link, i.getLong("expiresAt") - 1, allowLocalHttp = false)
        assertTrue(ok is DispatcherInvite.Parsed.Ok)
        val parsed = (ok as DispatcherInvite.Parsed.Ok).invite
        assertEquals(i.getString("baseUrl"), parsed.baseUrl)
        assertEquals(i.getString("dispatcherDeviceId"), parsed.dispatcherDeviceId)
        assertEquals(i.getString("inviteId"), parsed.inviteId)
        assertEquals(i.getString("inviteSecret"), parsed.inviteSecret)
        assertTrue(DispatcherInvite.looksLikeInvite(link))

        val expired = DispatcherInvite.parse(link, i.getLong("expiresAt"), allowLocalHttp = false)
        assertEquals(DispatcherInvite.Parsed.Failed(DispatcherInvite.ParseError.Expired), expired)

        val httpU = WireCrypto.b64u("http://localhost:8080".toByteArray())
        val local = link.replace(Regex("u=[^&]+"), "u=$httpU")
        assertEquals(DispatcherInvite.Parsed.Failed(DispatcherInvite.ParseError.InsecureBaseUrl),
            DispatcherInvite.parse(local, 0, allowLocalHttp = false))
        assertTrue(DispatcherInvite.parse(local, 0, allowLocalHttp = true) is DispatcherInvite.Parsed.Ok)
        val remoteHttp = link.replace(Regex("u=[^&]+"), "u=" + WireCrypto.b64u("http://evil.example".toByteArray()))
        assertEquals(DispatcherInvite.Parsed.Failed(DispatcherInvite.ParseError.InsecureBaseUrl),
            DispatcherInvite.parse(remoteHttp, 0, allowLocalHttp = true))
        assertEquals(DispatcherInvite.Parsed.Failed(DispatcherInvite.ParseError.NotDispatcherLink),
            DispatcherInvite.parse("safeframe://pair?x=1", 0, allowLocalHttp = false))
    }

    @Test fun keyWrapAndJoinBodyMatchTheVectors() {
        val parent = WireCrypto.AgreementKey(WireCrypto.unb64u(inv.getJSONObject("parent").getString("x25519Private")))
        assertEquals(inv.getJSONObject("parent").getString("x25519Public"), WireCrypto.b64u(parent.publicKey))
        val i = inv.getJSONObject("invite")
        val shared = parent.sharedSecret(WireCrypto.unb64u(i.getString("dispatcherX25519Public")))
        assertEquals(inv.getString("sharedSecret"), WireCrypto.b64u(shared))
        val key = DispatcherJoin.dispatcherKey(parent, i.getString("dispatcherX25519Public"), i.getString("inviteId"))
        assertEquals(inv.getString("dispatcherKey"), WireCrypto.b64u(key))

        val w = inv.getJSONObject("wrappedFamilyKey")
        val wrapped = DispatcherJoin.wrapFamilyKey(
            key, WireCrypto.unb64u(inv.getString("familyKey")), i.getString("inviteId"),
            w.getString("sender"), w.getLong("ts"), WireCrypto.unb64u(inv.getString("wrapNonce"))
        )
        assertEquals(w.getString("ct"), wrapped.ct)
        assertEquals("dispatcher", wrapped.familyId)

        val invite = (DispatcherInvite.parse(i.getString("link"), 0, false) as DispatcherInvite.Parsed.Ok).invite
        val jb = inv.getJSONObject("joinBody")
        val body = DispatcherJoin.joinBody(invite, jb.getString("familyId"), jb.getString("parentDeviceId"),
            jb.getString("parentX25519"), "  Anna ", wrapped)
        for (k in listOf("inviteId", "inviteSecret", "familyId", "parentDeviceId", "parentX25519", "childName")) {
            assertEquals(k, jb.getString(k), body.getString(k))
        }
        assertEquals(jb.getJSONObject("wrappedFamilyKey").getString("ct"), body.getJSONObject("wrappedFamilyKey").getString("ct"))
        assertEquals("A gyerek", DispatcherJoin.cleanChildName("   "))
        assertNotNull(body.getJSONObject("wrappedFamilyKey").optString("nonce"))
    }
}
