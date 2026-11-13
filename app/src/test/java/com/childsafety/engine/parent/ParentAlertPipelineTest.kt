package com.childsafety.engine.parent

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ParentAlertPipelineTest {

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private fun link(url: String = server.url("/").toString().trimEnd('/')) =
        ParentLink(url, "dev-1", "tok-123", "Bence", revoked = false)

    private fun alert(severity: Int = 3, at: Long = 1_700_000_000) = PendingAlert(
        kind = "text", category = "SELF_HARM", severity = severity, label = "Halálvágy",
        matchedText = "meg akarok halni", context = "már nem bírom, meg akarok halni",
        appPackage = "com.whatsapp", occurredAt = at
    )

    @Test
    fun queueIsDurableOrderedAndBounded() {
        val dir = tmp.newFolder("q")
        val q = AlertQueue(dir, maxItems = 3)
        val a1 = alert(at = 10); val a2 = alert(at = 20, severity = 1); val a3 = alert(at = 30)
        q.enqueue(a2, null)
        q.enqueue(a1, byteArrayOf(1, 2, 3))
        q.enqueue(a3, null)

        // A fresh instance (= after process death) sees the same queue, oldest first.
        val items = AlertQueue(dir, maxItems = 3).list()
        assertEquals(listOf(a1.id, a2.id, a3.id), items.map { it.alert.id })
        assertEquals(a1, items[0].alert)
        assertTrue(items[0].screenshot!!.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        assertNull(items[1].screenshot)

        // Over capacity: the least severe alert is dropped first.
        q.enqueue(alert(at = 40), null)
        assertEquals(3, q.size())
        assertTrue(q.list().none { it.alert.id == a2.id })

        // Corrupt / half-written entries are ignored and cleaned up.
        File(dir, "broken.json").writeText("{not json")
        File(dir, "x.json.tmp").writeText("partial")
        assertEquals(3, q.list().size)

        q.remove(a1.id)
        assertTrue(dir.listFiles()!!.none { it.name.startsWith(a1.id) })
    }

    @Test
    fun uploadSendsMultipartWithBearerToken() {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"ok":true,"duplicate":false}"""))
        val shot = tmp.newFile("s.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1)) }

        val r = ParentApiClient().uploadAlert(link(), alert(), shot)
        assertEquals(ApiResult.Ok(true), r)

        val req = server.takeRequest()
        assertEquals("/api/v1/device/alerts", req.path)
        assertEquals("Bearer tok-123", req.getHeader("Authorization"))
        val body = req.body.readUtf8()
        assertTrue(body.contains("name=\"alert\""))
        assertTrue(body.contains("name=\"screenshot\"; filename=\"screenshot.jpg\""))
        assertTrue(body.contains("\"matched_text\":\"meg akarok halni\""))
    }

    @Test
    fun httpStatusesMapToRetryPolicy() {
        val api = ParentApiClient()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"duplicate":true}"""))
        assertEquals(ApiResult.Ok(false), api.uploadAlert(link(), alert(), null))
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(ApiResult.Unauthorized, api.uploadAlert(link(), alert(), null))
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(api.uploadAlert(link(), alert(), null) is ApiResult.Retry)
        server.enqueue(MockResponse().setResponseCode(429))
        assertTrue(api.uploadAlert(link(), alert(), null) is ApiResult.Retry)
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"detail":"bad"}"""))
        assertEquals(ApiResult.Rejected(422, "bad"), api.uploadAlert(link(), alert(), null))
        // Unreachable server -> retry later.
        assertTrue(api.uploadAlert(link("http://127.0.0.1:1"), alert(), null) is ApiResult.Retry)
    }

    @Test
    fun pairAndHeartbeatPayloads() {
        server.enqueue(MockResponse().setResponseCode(201)
            .setBody("""{"device_id":"d1","device_token":"t1","child_name":"Anna"}"""))
        val base = server.url("/").toString().trimEnd('/')
        val pr = ParentApiClient().pair(base, "1234-5678", "Samsung A33", "0.2.0")
        assertEquals(ApiResult.Ok(PairResponse("d1", "t1", "Anna")), pr)
        val pairBody = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("android", pairBody.getString("platform"))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        ParentApiClient().heartbeat(link(), DeviceStatusReport("0.2.0", true, false, true, true, 2))
        val hb = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(false, hb.getBoolean("keyboard_selected"))
        assertEquals(2, hb.getInt("pending_alerts"))
    }

    @Test
    fun serverUrlValidation() {
        assertEquals("https://szulo.xdrandom.me", ParentApiClient.normalizeServerUrl(" szulo.xdrandom.me/ "))
        assertEquals("http://192.168.1.231:8010", ParentApiClient.normalizeServerUrl("http://192.168.1.231:8010"))
        assertEquals("http://10.0.2.2:8010", ParentApiClient.normalizeServerUrl("http://10.0.2.2:8010"))
        for (bad in listOf("http://example.com", "ftp://x.hu", "", "https://")) {
            try {
                ParentApiClient.normalizeServerUrl(bad)
                throw AssertionError("accepted $bad")
            } catch (expected: IllegalArgumentException) { }
        }
    }

    /**
     * Live contract test against the real Python server. Runs only when SF_CONTRACT_SERVER is set,
     * e.g. SF_CONTRACT_SERVER=http://127.0.0.1:8010|<pairing code>.
     */
    @Test
    fun liveServerContract() {
        val cfg = System.getProperty("sf.contract.server")
        assumeTrue("SF_CONTRACT_SERVER not set", !cfg.isNullOrBlank())
        val (url, code) = cfg!!.split("|")
        val api = ParentApiClient()
        val pair = api.pair(url, code, "JVM contract test", "0.2.0") as ApiResult.Ok
        val l = ParentLink(url, pair.value.deviceId, pair.value.deviceToken, pair.value.childName, false)
        val shot = tmp.newFile("c.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)) }
        val a = alert(at = System.currentTimeMillis() / 1000)
        assertEquals(ApiResult.Ok(true), api.uploadAlert(l, a, shot))
        assertEquals(ApiResult.Ok(false), api.uploadAlert(l, a, shot))
        assertEquals(ApiResult.Ok(Unit), api.heartbeat(l, DeviceStatusReport("0.2.0", true, true, true, false, 0)))
        val visual = PendingAlert(kind = "visual", category = "VISUAL_NUDITY", severity = 2, label = "Meztelen kép")
        assertEquals(ApiResult.Ok(true), api.uploadAlert(l, visual, null))
        val test = PendingAlert(kind = "test", category = "TEST", severity = 1, label = "Teszt")
        assertEquals(ApiResult.Ok(true), api.uploadAlert(l, test, null))
    }
}
