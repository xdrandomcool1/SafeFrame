package com.childsafety.engine

import com.childsafety.engine.core.sync.PlatformWireContract
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.DispatcherRequest
import com.childsafety.engine.family.DispatcherRules
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * §11b dispatcher_request: apps before 4.3.0 still send it, so a parent phone still reads it. Checked
 * against docs/test-vectors/dispatcher.json. DEMO ONLY: the dispatcher is simulated.
 */
class DispatcherRequestTest {

    private fun vectors(name: String): JSONObject {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/$name") }
            .first { it.exists() }
        return JSONObject(file.readText(Charsets.UTF_8))
    }

    private val v by lazy { vectors("dispatcher.json") }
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
}
