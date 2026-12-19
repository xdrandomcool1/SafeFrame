package com.childsafety.engine

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.AnswerNote
import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.CheckIn
import com.childsafety.engine.family.CheckInKind
import com.childsafety.engine.family.CheckIns
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.widget.ParentWidgetChildSnapshot
import com.childsafety.engine.widget.ParentWidgetFeedBuilder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** 3.7.6: answer notes and check-ins. Shared vectors: docs/test-vectors/remote-control.json. */
class CheckInAndAnswerNoteTest {

    private val now = 1_766_000_000_000L
    private val vectors: JSONObject by lazy {
        val f = generateSequence(File("").absoluteFile) { it.parentFile }.take(6)
            .map { File(it, "docs/test-vectors/remote-control.json") }.first { it.exists() }
        JSONObject(f.readText())
    }

    private var n = 0
    private fun msg(type: String, body: JSONObject) = Incoming("m${n++}", "peer", WireMessage(type, body, 0))
    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else getString(k)

    @Before fun reset() = FamilyStore.wipe()

    private fun role(r: DeviceRole) = FamilyStore.update { it.copy(onboarded = true, role = r) }

    @Test fun notesMatchVectors() {
        val v = vectors.getJSONObject("answerNote")
        val clean = v.getJSONArray("clean")
        for (i in 0 until clean.length()) {
            val c = clean.getJSONObject(i)
            assertEquals(c.toString(), c.str("expect"), AnswerNote.clean(c.str("raw")))
        }
        assertTrue(v.getJSONObject("timeAnswer").similar(FamilyActions.timeAnswerJson(1764763200000, false, 15, "  Holnap több lesz ")))
        assertTrue(v.getJSONObject("pauseAnswer").similar(FamilyActions.pauseAnswerJson(1764763200001, false, "Beszéljük meg")))
        assertTrue(v.getJSONObject("timeAnswerWithoutNote").similar(FamilyActions.timeAnswerJson(1764763200000, false, 15, " ")))
    }

    @Test fun checkInsMatchVectors() {
        val v = vectors.getJSONObject("checkin")
        val cases = v.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val b = c.getJSONObject("wire")
            val got = CheckIns.fromWire(b.optLong("id"), b.opt("kind") as? String, b.optLong("atMillis"), b.opt("place") as? String, v.getLong("now"))
            val want = c.optJSONObject("expect")?.let {
                CheckIn(it.getLong("id"), CheckInKind.valueOf(it.getString("kind")), it.getLong("atMillis"), it.str("place"))
            }
            assertEquals(c.toString(), want, got)
        }
    }

    @Test fun childKeepsTheParentsNoteAndAnOlderAnswerHasNone() {
        role(DeviceRole.CHILD)
        FamilyStore.update {
            it.copy(requests = listOf(TimeRequest(id = 2, minutes = 20, requestedAt = now), TimeRequest(id = 1, minutes = 20, requestedAt = now)))
        }
        val e = FamilyActions.handle(msg(WireMessage.TIME_ANSWER, FamilyActions.timeAnswerJson(2, false, 20, "Előbb a házi")), now = now)
        assertEquals("Előbb a házi", (e as FamilyActions.Effect.Answered).note)
        val r = FamilyStore.state.value.requests.first { it.id == 2L }
        assertEquals(RequestStatus.DENIED, r.status)
        assertEquals("Előbb a házi", r.parentNote)
        FamilyActions.handle(msg(WireMessage.TIME_ANSWER, FamilyActions.timeAnswerJson(1, true, 20)), now = now)
        assertNull(FamilyStore.state.value.requests.first { it.id == 1L }.parentNote)
    }

    @Test fun parentStoresACheckInOnceWithThePlaceItKnows() {
        role(DeviceRole.PARENT)
        FamilyStore.update { it.copy(places = listOf(Place("p1", "Iskola", 47.5, 19.0, 150.0)), insidePlaces = setOf("p1")) }
        val body = JSONObject().put("id", now).put("kind", "ARRIVED").put("atMillis", now)
        val e = FamilyActions.handle(msg(WireMessage.CHECKIN, body), now = now)
        assertEquals("Iskola", (e as FamilyActions.Effect.NewCheckIn).checkIn.place)
        assertEquals("a retried envelope never notifies twice", FamilyActions.Effect.None, FamilyActions.handle(msg(WireMessage.CHECKIN, body), now = now))
        assertEquals(1, FamilyStore.state.value.checkIns.size)
        repeat(30) { i ->
            FamilyActions.handle(msg(WireMessage.CHECKIN, JSONObject().put("id", now + 1 + i).put("kind", "DEPARTED").put("atMillis", now + 1 + i)), now = now + 100)
        }
        assertEquals(CheckIns.MAX_KEPT, FamilyStore.state.value.checkIns.size)
        assertEquals(now + 30, FamilyStore.state.value.checkIns.first().id)
    }

    @Test fun aChildPhoneIgnoresIncomingCheckIns() {
        role(DeviceRole.CHILD)
        FamilyActions.handle(msg(WireMessage.CHECKIN, JSONObject().put("id", 5L).put("kind", "ARRIVED").put("atMillis", now)), now = now)
        assertTrue(FamilyStore.state.value.checkIns.isEmpty())
    }

    @Test fun childSendsAtMostOnePerMinuteWithoutAPlace() {
        role(DeviceRole.CHILD)
        val first = FamilyActions.recordCheckIn(CheckInKind.ARRIVED, now)
        assertNotNull(first)
        assertNull(FamilyActions.recordCheckIn(CheckInKind.DEPARTED, now + 59_999))
        assertNotNull(FamilyActions.recordCheckIn(CheckInKind.DEPARTED, now + 60_000))
        assertFalse(FamilyActions.checkInJson(first!!).has("place"))
        assertEquals(1L, CheckIns.waitMs(now, now + 59_999))
        assertTrue("a clock set back never blocks for good", CheckIns.canSend(now, now - 1))
        FamilyStore.wipe()
        role(DeviceRole.PARENT)
        assertNull(FamilyActions.recordCheckIn(CheckInKind.ARRIVED, now))
    }

    @Test fun featureAnnouncedByOneParentSurvivesAnOlderSecondParent() {
        val old = setOf(Caps.CHILD_SETTINGS, Caps.ALLOWED_APPS, Caps.APPLIED_REPORT)
        assertFalse(Caps.parentTakesCheckIns(old))
        assertTrue(Caps.parentTakesCheckIns(Caps.mergeParentHello(Caps.ALL, old)))
        assertFalse(Caps.parentTakesCheckIns(Caps.mergeParentHello(emptySet(), old)))
    }

    @Test fun noteIsCutBetweenCharacters() {
        val accents = "e\u0301".repeat(100) // é as two code points
        val cut = AnswerNote.clean(accents)!!
        assertEquals(AnswerNote.MAX_CHARS, AnswerNote.length(cut))
        assertTrue(cut.endsWith("\u0301"))
    }

    @Test fun movieReasonTravelsAndAnUnknownReasonIsDropped() {
        role(DeviceRole.PARENT)
        fun request(id: Long, reason: String) =
            FamilyActions.handle(msg(WireMessage.TIME_REQUEST, JSONObject().put("id", id).put("minutes", 45).put("requestedAt", now).put("reason", reason)), now = now)
        request(1, "MOVIE")
        assertEquals(RequestReason.MOVIE, FamilyStore.state.value.requests.first { it.id == 1L }.reason)
        request(2, "SOMETHING_NEWER")
        assertNull(FamilyStore.state.value.requests.first { it.id == 2L }.reason)
    }

    @Test fun parentFeedShowsTheNewestRecentCheckInsOfEveryChild() {
        fun child(id: String, name: String, vararg c: CheckIn) =
            ParentWidgetChildSnapshot(id, id, name, FamilyState(childName = name, checkIns = c.toList()), 0)
        val h = 3_600_000L
        val feed = ParentWidgetFeedBuilder.build(
            listOf(
                child("a", "Bence", CheckIn(1, CheckInKind.ARRIVED, now - h), CheckIn(2, CheckInKind.DEPARTED, now - 3 * h), CheckIn(3, CheckInKind.ARRIVED, now - 13 * h)),
                child("b", "Lili", CheckIn(4, CheckInKind.ARRIVED, now - 2 * h), CheckIn(5, CheckInKind.ARRIVED, now - 4 * h))
            ),
            now, sosAlarmPlaying = false, defaultChildName = "Gyerek"
        )
        assertEquals(listOf(1L, 4L, 2L), feed.checkIns.map { it.checkIn.id })
        assertFalse(feed.isEmpty)
    }
}
