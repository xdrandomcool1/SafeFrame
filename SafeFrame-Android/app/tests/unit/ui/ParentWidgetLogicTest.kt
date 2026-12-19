package com.childsafety.engine

import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.ChildStatus
import com.childsafety.engine.family.DaySummary
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.sync.SosMapTiles
import com.childsafety.engine.widget.DayHeadline
import com.childsafety.engine.widget.DayHeadlineKind
import com.childsafety.engine.widget.LocationStatus
import com.childsafety.engine.widget.LocationWidgetLogic
import com.childsafety.engine.widget.PlaceStay
import com.childsafety.engine.widget.PlaceStayTracker
import com.childsafety.engine.widget.RelativeAge
import com.childsafety.engine.widget.SinceKind
import com.childsafety.engine.widget.SinceLabel
import com.childsafety.engine.widget.WeekChartLogic
import com.childsafety.engine.widget.WidgetChildChoiceStore
import com.childsafety.engine.widget.WidgetChildDefault
import com.childsafety.engine.widget.WidgetChildTarget
import com.childsafety.engine.widget.WidgetChoiceBacking
import com.childsafety.engine.widget.WidgetMapPlan
import com.childsafety.engine.widget.WidgetMapPolicy
import com.childsafety.engine.widget.WidgetMapStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import kotlin.math.floor

class ParentWidgetLogicTest {

    /** 2026-12-16 (Wednesday) 15:00 local time. */
    private val now: Long = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.DECEMBER, 16, 15, 0, 0)
    }.timeInMillis
    private val min = 60_000L
    private val hour = 60 * min

    private class MapBacking : WidgetChoiceBacking {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(keys: Collection<String>) { keys.forEach { map.remove(it) } }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    // --- per-widget child choice ---

    @Test
    fun choiceStoreStoresClearsAndRemovesPerWidget() {
        val b = MapBacking()
        val store = WidgetChildChoiceStore(b)
        store.set(11, "famB")
        store.set(12, WidgetChildChoiceStore.ALL)
        store.set(WidgetChildChoiceStore.INVALID_ID, "famA")
        assertEquals("famB", store.stored(11))
        assertEquals(WidgetChildChoiceStore.ALL, store.stored(12))
        assertNull("the invalid id is never stored", store.stored(WidgetChildChoiceStore.INVALID_ID))
        store.set(11, null)
        assertNull("null clears the choice", store.stored(11))
        store.set(13, "famA")
        store.remove(intArrayOf(12, 99))
        assertNull(store.stored(12))
        assertEquals("famA", store.stored(13))
        b.put("unrelated", "x")
        store.set(14, "famB")
        store.retainOnly(setOf(14))
        assertNull("a widget that is gone loses its choice", store.stored(13))
        assertEquals("famB", store.stored(14))
        assertEquals("other preferences are untouched", "x", b.get("unrelated"))
    }

    @Test
    fun choiceResolvesStoredChildAndFallsBackForARemovedChild() {
        val ids = listOf("famA", "famB")
        assertEquals(WidgetChildTarget.Child("famB"), WidgetChildChoiceStore.resolve("famB", ids, allowAll = true, WidgetChildDefault.ALL))
        assertEquals(WidgetChildTarget.AllChildren, WidgetChildChoiceStore.resolve("*", ids, allowAll = true, WidgetChildDefault.ALL))
        // "Mindegyik" is only offered by the feed widget; elsewhere it falls back to the default.
        assertEquals(WidgetChildTarget.Child("famA"), WidgetChildChoiceStore.resolve("*", ids, allowAll = false, WidgetChildDefault.FIRST))
        // Removed child → default.
        assertEquals(WidgetChildTarget.AllChildren, WidgetChildChoiceStore.resolve("gone", ids, allowAll = true, WidgetChildDefault.ALL))
        assertEquals(WidgetChildTarget.Child("famA"), WidgetChildChoiceStore.resolve("gone", ids, allowAll = false, WidgetChildDefault.FIRST))
        assertEquals(WidgetChildTarget.FollowSelected, WidgetChildChoiceStore.resolve("gone", ids, allowAll = false, WidgetChildDefault.SELECTED))
        // Nothing stored: the 3.7.5 behaviour.
        assertEquals(WidgetChildTarget.AllChildren, WidgetChildChoiceStore.resolve(null, ids, allowAll = true, WidgetChildDefault.ALL))
        assertEquals(WidgetChildTarget.FollowSelected, WidgetChildChoiceStore.resolve(null, ids, allowAll = false, WidgetChildDefault.SELECTED))
        assertEquals(WidgetChildTarget.Child(null), WidgetChildChoiceStore.resolve(null, emptyList(), allowAll = false, WidgetChildDefault.FIRST))
    }

    // --- relative time ---

    @Test
    fun relativeAgeBuckets() {
        assertEquals(RelativeAge.JustNow, RelativeAge.of(now - 30_000L, now))
        assertEquals("clock skew reads as now", RelativeAge.JustNow, RelativeAge.of(now + 5 * min, now))
        assertEquals(RelativeAge.Minutes(3), RelativeAge.of(now - 3 * min - 10_000L, now))
        assertEquals(RelativeAge.Minutes(59), RelativeAge.of(now - 59 * min, now))
        assertEquals(RelativeAge.Hours(2), RelativeAge.of(now - 2 * hour - 5 * min, now))
        assertEquals(RelativeAge.Days(1), RelativeAge.of(now - 25 * hour, now))
    }

    @Test
    fun sinceKindByCalendarDay() {
        assertEquals(SinceKind.TODAY, SinceLabel.kind(now - 7 * hour, now)) // 08:00 today
        assertEquals(SinceKind.YESTERDAY, SinceLabel.kind(now - 16 * hour, now)) // 23:00 yesterday
        assertEquals(SinceKind.EARLIER, SinceLabel.kind(now - 3 * 24 * hour, now))
    }

    // --- place stay ---

    @Test
    fun placeStayStartsUnknownAndRecordsChanges() {
        val first = PlaceStayTracker.update(null, setOf("school"), now - 2 * hour)!!
        assertNull("already there when we started watching: unknown, not guessed", first.since)
        val same = PlaceStayTracker.update(first, setOf("school"), now - hour)!!
        assertNull(same.since)
        assertEquals(now - hour, same.lastFixAt)
        val left = PlaceStayTracker.update(same, emptySet(), now - 30 * min)!!
        assertEquals("", left.key)
        assertEquals(now - 30 * min, left.since)
        val home = PlaceStayTracker.update(left, setOf("home"), now - 10 * min)!!
        assertEquals(now - 10 * min, home.since)
        val stillHome = PlaceStayTracker.update(home, setOf("home"), now - 5 * min)!!
        assertEquals("staying keeps the arrival time", now - 10 * min, stillHome.since)
        assertEquals("an older fix arriving late changes nothing", stillHome, PlaceStayTracker.update(stillHome, setOf("school"), now - 20 * min))
        assertEquals("no fix time, no change", stillHome, PlaceStayTracker.update(stillHome, emptySet(), 0L))
        assertEquals("a,b", PlaceStayTracker.keyOf(setOf("b", "a")))
    }

    // --- location widget ---

    private val school = Place("school", "Iskola", 47.50, 19.05)
    private val home = Place("home", "Otthon", 47.52, 19.20)

    private fun parentState(loc: ChildLocation?, inside: Set<String> = emptySet(), battery: Int? = 78, charging: Boolean? = false) =
        FamilyState(
            onboarded = true,
            role = DeviceRole.PARENT,
            childName = "Anna",
            location = loc,
            places = listOf(school, home),
            insidePlaces = inside,
            child = ChildStatus(lastSeenAt = now - min, batteryPct = battery, charging = charging)
        )

    private fun fix(at: Long, speedMs: Double = 0.0) = ChildLocation(47.50, 19.05, 20.0, speedMs, at)

    @Test
    fun locationWithoutAPositionSaysSoAndKeepsTheBattery() {
        val m = LocationWidgetLogic.build(parentState(null), null, now)
        assertEquals(LocationStatus.NONE, m.status)
        assertNull(m.updatedAt)
        assertNull(m.age)
        assertFalse(m.stale)
        assertEquals(78, m.batteryPct)
    }

    @Test
    fun locationInsideASavedPlaceShowsItsNameAndSince() {
        val stay = PlaceStay("school", since = now - 2 * hour, lastFixAt = now - 3 * min)
        val m = LocationWidgetLogic.build(parentState(fix(now - 3 * min), setOf("school")), stay, now)
        assertEquals(LocationStatus.AT_PLACE, m.status)
        assertEquals("Iskola", m.placeName)
        assertEquals(now - 2 * hour, m.since)
        assertEquals(RelativeAge.Minutes(3), m.age)
        assertFalse(m.stale)
    }

    @Test
    fun locationSinceIsDroppedWhenTheStayDescribesAnotherSet() {
        val stay = PlaceStay("home", since = now - 2 * hour, lastFixAt = now - 3 * min)
        val m = LocationWidgetLogic.build(parentState(fix(now - 3 * min), setOf("school")), stay, now)
        assertNull(m.since)
    }

    @Test
    fun movingOutsidePlacesIsOnTheWayStillIsElsewhere() {
        val moving = LocationWidgetLogic.build(parentState(fix(now - min, speedMs = 1.5)), null, now)
        assertEquals(LocationStatus.ON_THE_WAY, moving.status)
        val still = LocationWidgetLogic.build(parentState(fix(now - min, speedMs = 0.0)), null, now)
        assertEquals(LocationStatus.ELSEWHERE, still.status)
        val unknownSpeed = LocationWidgetLogic.build(parentState(fix(now - min, speedMs = -1.0)), null, now)
        assertEquals(LocationStatus.ELSEWHERE, unknownSpeed.status)
    }

    @Test
    fun anOldFixIsStaleAndNeverOnTheWay() {
        val m = LocationWidgetLogic.build(parentState(fix(now - 31 * min, speedMs = 10.0)), null, now)
        assertTrue(m.stale)
        assertEquals(LocationStatus.ELSEWHERE, m.status)
        val inPlace = LocationWidgetLogic.build(parentState(fix(now - 3 * hour), setOf("home")), null, now)
        assertTrue(inPlace.stale)
        assertEquals(LocationStatus.AT_PLACE, inPlace.status)
        assertEquals("Otthon", inPlace.placeName)
        assertEquals(RelativeAge.Hours(3), inPlace.age)
        assertFalse(LocationWidgetLogic.build(parentState(fix(now - 29 * min)), null, now).stale)
    }

    @Test
    fun batteryLowOnlyWhenNotChargingAndUnknownStaysNull() {
        assertTrue(LocationWidgetLogic.build(parentState(fix(now), battery = 12, charging = false), null, now).batteryLow)
        assertFalse(LocationWidgetLogic.build(parentState(fix(now), battery = 12, charging = true), null, now).batteryLow)
        val unknown = LocationWidgetLogic.build(parentState(fix(now), battery = null, charging = null), null, now)
        assertNull(unknown.batteryPct)
        assertFalse(unknown.batteryLow)
    }

    // --- week chart ---

    private fun noLimit(@Suppress("UNUSED_PARAMETER") d: Long, @Suppress("UNUSED_PARAMETER") t: Boolean) = 0

    @Test
    fun fullWeekEndsTodayWithTodayHighlighted() {
        val week = listOf(10, 20, 30, 40, 50, 60, 90)
        val c = WeekChartLogic.build(week, lastSeenAt = now - min, now = now, limitFor = ::noLimit)
        assertEquals(7, c.bars.size)
        assertEquals(week, c.bars.map { it.minutes })
        assertTrue(c.today.isToday)
        assertEquals(1, c.bars.count { it.isToday })
        assertEquals(DaySummary.startOfDay(now), c.today.dayStart)
        assertEquals(90, c.scaleMinutes)
        assertEquals(1f, c.today.fraction, 0.0001f)
        assertNull(c.today.limit)
        assertNull(c.today.limitFraction)
    }

    @Test
    fun shortWeekLeavesUnknownDaysNullNotZero() {
        val c = WeekChartLogic.build(listOf(0, 45), lastSeenAt = now, now = now, limitFor = ::noLimit)
        assertEquals(listOf(null, null, null, null, null, 0, 45), c.bars.map { it.minutes })
        assertEquals("unknown days draw no bar", 0f, c.bars[0].fraction, 0f)
        assertEquals("a real zero is a known zero", 0, c.bars[5].minutes)
        assertEquals("never scaled below an hour", 60, c.scaleMinutes)
        assertTrue(c.hasAnyData)
        assertFalse(WeekChartLogic.build(emptyList(), now, now, ::noLimit).hasAnyData)
    }

    @Test
    fun aHeartbeatFromYesterdayShiftsTheWeekAndLeavesTodayUnknown() {
        val yesterday = now - 20 * hour // 19:00 yesterday
        val week = listOf(1, 2, 3, 4, 5, 6, 7)
        val c = WeekChartLogic.build(week, lastSeenAt = yesterday, now = now, limitFor = ::noLimit)
        assertNull("today is not reported yet", c.today.minutes)
        assertEquals(listOf(2, 3, 4, 5, 6, 7, null), c.bars.map { it.minutes })
        val twoDays = WeekChartLogic.build(week, lastSeenAt = now - 2 * 24 * hour, now = now, limitFor = ::noLimit)
        assertEquals(listOf(3, 4, 5, 6, 7, null, null), twoDays.bars.map { it.minutes })
    }

    @Test
    fun limitsMarkTheChartAndOverLimitDays() {
        val c = WeekChartLogic.build(listOf(100, 130, 60, 0, 120, 150, 90), lastSeenAt = now, now = now) { _, isToday ->
            if (isToday) 135 else 120
        }
        assertEquals(150, c.scaleMinutes)
        assertEquals(listOf(false, true, false, false, false, true, false), c.bars.map { it.overLimit })
        assertEquals(120f / 150f, c.bars[0].limitFraction!!, 0.0001f)
        assertEquals("today's limit includes the bonus", 135, c.today.limit)
        assertEquals(0.6f, c.today.fraction, 0.0001f)
    }

    @Test
    fun unknownHeartbeatTimeTreatsTheLastEntryAsToday() {
        val c = WeekChartLogic.build(listOf(5, 6), lastSeenAt = 0L, now = now, limitFor = ::noLimit)
        assertEquals(6, c.today.minutes)
    }

    // --- day headline ---

    @Test
    fun headlinePicksLikeTheDayCard() {
        val quiet = FamilyState(role = DeviceRole.PARENT)
        assertEquals(DayHeadlineKind.QUIET, DayHeadline.kind(DaySummary.of(quiet, 0, 0, now)))
        val signals = quiet.copy(signals = listOf(SafetySignal(SignalCategory.BULLYING, Severity.HIGH, now - hour)))
        assertEquals(DayHeadlineKind.SIGNALS, DayHeadline.kind(DaySummary.of(signals, 0, 0, now)))
        val waiting = quiet.copy(requests = listOf(TimeRequest(1L, 15, now - min)))
        assertEquals(DayHeadlineKind.WAITING, DayHeadline.kind(DaySummary.of(waiting, 0, 0, now)))
        val answered = quiet.copy(requests = listOf(TimeRequest(2L, 15, now - min, status = RequestStatus.DENIED)))
        assertEquals(DayHeadlineKind.NONE, DayHeadline.kind(DaySummary.of(answered, 0, 0, now)))
    }

    // --- map plan and policy ---

    @Test
    fun mapPlanNeverNeedsMoreThanTheSosTileCapAndCentresThePosition() {
        val spots = listOf(47.4979 to 19.0402, 47.5000 to 19.0000, 0.0 to 0.0, -33.8688 to 151.2093, 64.1466 to -21.9426)
        for ((lat, lon) in spots) {
            val tiles = WidgetMapPlan.tiles(lat, lon)
            assertTrue("at most 6 tiles at $lat,$lon: ${tiles.size}", tiles.size in 1..WidgetMapPlan.MAX_TILES)
            val c = SosMapTiles.latLonToTile(lat, lon, SosMapTiles.ZOOM)
            val home = tiles.first { it.x == SosMapTiles.wrapTileX(floor(c.x).toInt()) && it.y == floor(c.y).toInt() }
            val px = SosMapTiles.TILE_PX
            val centreX = home.left + ((c.x - floor(c.x)) * px).toFloat()
            val centreY = home.top + ((c.y - floor(c.y)) * px).toFloat()
            assertEquals(WidgetMapPlan.WIDTH / 2f, centreX, 0.01f)
            assertEquals(WidgetMapPlan.HEIGHT / 2f, centreY, 0.01f)
            // Every pixel is covered: the tiles' union spans the whole bitmap.
            assertTrue(tiles.minOf { it.left } <= 0f && tiles.maxOf { it.left } + px >= WidgetMapPlan.WIDTH)
            assertTrue(tiles.minOf { it.top } <= 0f && tiles.maxOf { it.top } + px >= WidgetMapPlan.HEIGHT)
        }
    }

    @Test
    fun mapRendersOnlyAfterARealMoveAndAtMostEveryTenMinutes() {
        val here = ChildLocation(47.4979, 19.0402, 15.0, 0.0, now)
        assertTrue("first map", WidgetMapPolicy.needsRender(null, here, now))
        assertFalse("no position, no map", WidgetMapPolicy.needsRender(null, null, now))
        val stamp = WidgetMapStamp(47.4979, 19.0402, now - 60 * min, hadTiles = true)
        assertFalse("staying put costs nothing", WidgetMapPolicy.needsRender(stamp, here, now))
        val far = here.copy(latitude = 47.5079) // ~1.1 km north
        assertTrue(WidgetMapPolicy.needsRender(stamp, far, now))
        assertFalse("not twice within 10 minutes", WidgetMapPolicy.needsRender(stamp.copy(renderedAt = now - 5 * min), far, now))
        val failed = stamp.copy(renderedAt = now - 20 * min, hadTiles = false)
        assertFalse(WidgetMapPolicy.needsRender(failed, here, now))
        assertTrue("a map without tiles retries after 30 minutes", WidgetMapPolicy.needsRender(failed.copy(renderedAt = now - 31 * min), here, now))
        assertTrue(WidgetMapPolicy.shows(47.4979, 19.0402, here.copy(latitude = 47.4985))) // ~70 m
        assertFalse("a map of a place the child left is hidden", WidgetMapPolicy.shows(47.4979, 19.0402, far))
    }
}
