package com.childsafety.engine

import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.HttpResponse
import com.childsafety.engine.core.sync.HttpTransport
import com.childsafety.engine.core.sync.RelayApi
import org.junit.Assert.assertEquals
import org.junit.Test

/** A phone whose clock is off re-signs with the server's time instead of failing every call. */
class RelayClockTest {

    @Test
    fun staleAnswerSetsOffsetAndRetriesOnce() {
        val serverNow = 1_800_000_000_000L
        val phoneNow = serverNow - 3 * 3_600_000L // three hours behind
        val seen = mutableListOf<Long>()
        val transport = HttpTransport { _, _, headers, _ ->
            val ts = headers.getValue("x-sf-timestamp").toLong()
            seen += ts
            if (kotlin.math.abs(ts - serverNow) > 5 * 60_000L) {
                HttpResponse(401, """{"error":"stale","serverTime":$serverNow}""")
            } else {
                HttpResponse(200, """{"ok":true}""")
            }
        }
        val api = RelayApi("https://relay.test", DeviceIdentity.generate(), transport) { phoneNow }

        val result = api.call("GET", "/families/f/messages?since=0&limit=100")

        assertEquals(true, result.getBoolean("ok"))
        assertEquals(2, seen.size)
        assertEquals(serverNow - phoneNow, api.clockOffsetMs)
        assertEquals(serverNow, seen[1])

        // Later calls use the learnt offset straight away.
        api.call("GET", "/families/f")
        assertEquals(3, seen.size)
    }
}
