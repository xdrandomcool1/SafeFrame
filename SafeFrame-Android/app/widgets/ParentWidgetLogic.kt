package com.childsafety.engine.widget

import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.DaySummary
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.Geofence
import com.childsafety.engine.sync.SosMapTiles
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor

/*
 * Pure decision logic of the parent-phone widgets (location, week, per-widget child choice, the
 * location widget's map plan). No Android types, so every rule is unit-tested in
 * app/tests/unit/ui/ParentWidgetLogicTest.kt; the Glance widgets only draw what these return.
 */

// --- Per-widget child choice ---------------------------------------------------------------

/** Which child a parent widget shows. */
sealed interface WidgetChildTarget {
    /** Every child of the household (only the requests and alerts widget offers it). */
    data object AllChildren : WidgetChildTarget

    /** The child selected in the app (the 3.7.5 behaviour of SafeFrameWidget's parent mode). */
    data object FollowSelected : WidgetChildTarget

    /** One child; [familyId] is null on a parent phone without any pairing yet. */
    data class Child(val familyId: String?) : WidgetChildTarget
}

/** What a widget shows while nothing (or a removed child) is stored for it. */
enum class WidgetChildDefault { ALL, FIRST, SELECTED }

/** Minimal key/value backing so [WidgetChildChoiceStore] runs on a HashMap in tests. */
interface WidgetChoiceBacking {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(keys: Collection<String>)
    fun keys(): Set<String>
}

/**
 * `appWidgetId → familyId` (or [ALL]) for the parent widgets. One key per widget, removed in the
 * receivers' `onDeleted`. A stored child that is no longer in the household falls back to the
 * widget's default, so removing a child never leaves a widget pointing at nothing.
 */
class WidgetChildChoiceStore(private val backing: WidgetChoiceBacking) {

    fun stored(appWidgetId: Int): String? = backing.get(key(appWidgetId))

    /** [familyId] = a child's family id or [ALL]; null clears the choice (back to the default). */
    fun set(appWidgetId: Int, familyId: String?) {
        if (appWidgetId == INVALID_ID) return
        if (familyId.isNullOrBlank()) backing.remove(listOf(key(appWidgetId)))
        else backing.put(key(appWidgetId), familyId)
    }

    fun remove(appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        backing.remove(appWidgetIds.map { key(it) })
    }

    /** Drops choices of widgets that no longer exist (a launcher that never sent `onDeleted`). */
    fun retainOnly(liveIds: Set<Int>) {
        val stale = backing.keys().filter { it.startsWith(PREFIX) && it.removePrefix(PREFIX).toIntOrNull() !in liveIds }
        if (stale.isNotEmpty()) backing.remove(stale)
    }

    fun target(appWidgetId: Int, familyIds: List<String>, allowAll: Boolean, default: WidgetChildDefault): WidgetChildTarget =
        resolve(stored(appWidgetId), familyIds, allowAll, default)

    companion object {
        const val ALL = "*"
        const val INVALID_ID = 0
        private const val PREFIX = "w_"

        fun key(appWidgetId: Int): String = "$PREFIX$appWidgetId"

        fun resolve(stored: String?, familyIds: List<String>, allowAll: Boolean, default: WidgetChildDefault): WidgetChildTarget {
            if (stored == ALL && allowAll) return WidgetChildTarget.AllChildren
            if (stored != null && stored != ALL && stored in familyIds) return WidgetChildTarget.Child(stored)
            return when (default) {
                WidgetChildDefault.ALL -> if (allowAll) WidgetChildTarget.AllChildren else WidgetChildTarget.Child(familyIds.firstOrNull())
                WidgetChildDefault.FIRST -> WidgetChildTarget.Child(familyIds.firstOrNull())
                WidgetChildDefault.SELECTED -> WidgetChildTarget.FollowSelected
            }
        }
    }
}

// --- Relative time ------------------------------------------------------------------------

/** "most", "3 perce", "2 órája", "1 napja". */
sealed interface RelativeAge {
    data object JustNow : RelativeAge
    data class Minutes(val n: Int) : RelativeAge
    data class Hours(val n: Int) : RelativeAge
    data class Days(val n: Int) : RelativeAge

    companion object {
        fun of(at: Long, now: Long): RelativeAge {
            val d = now - at
            return when {
                d < 60_000L -> JustNow // also a timestamp slightly in the future (clock skew)
                d < 3_600_000L -> Minutes((d / 60_000L).toInt())
                d < 24 * 3_600_000L -> Hours((d / 3_600_000L).toInt())
                else -> Days((d / (24 * 3_600_000L)).toInt())
            }
        }
    }
}

/** How "since when" reads: a clock time today, yesterday's clock time, or a date. */
enum class SinceKind { TODAY, YESTERDAY, EARLIER }

object SinceLabel {
    fun kind(since: Long, now: Long): SinceKind {
        val today = DaySummary.startOfDay(now)
        return when {
            since >= today -> SinceKind.TODAY
            since >= addDays(today, -1) -> SinceKind.YESTERDAY
            else -> SinceKind.EARLIER
        }
    }
}

/** Local midnight [days] calendar days from [midnight] (DST-safe, unlike adding 24 h). */
internal fun addDays(midnight: Long, days: Int): Long = Calendar.getInstance().apply {
    timeInMillis = midnight
    add(Calendar.DAY_OF_YEAR, days)
}.timeInMillis

// --- Location widget ----------------------------------------------------------------------

/**
 * How long the child has been where it is. [key] is the sorted set of places it is inside ("" =
 * outside every saved place); [since] is the first fix that showed that set, null when this phone
 * started watching while the child was already there (unknown, never guessed).
 */
data class PlaceStay(val key: String, val since: Long?, val lastFixAt: Long)

object PlaceStayTracker {
    fun keyOf(inside: Set<String>): String = inside.sorted().joinToString(",")

    fun update(prev: PlaceStay?, inside: Set<String>, fixAt: Long): PlaceStay? {
        if (fixAt <= 0L) return prev
        val key = keyOf(inside)
        if (prev == null) return PlaceStay(key, since = null, lastFixAt = fixAt)
        if (fixAt < prev.lastFixAt) return prev // an older fix arriving late changes nothing
        if (prev.key == key) return prev.copy(lastFixAt = fixAt)
        return PlaceStay(key, since = fixAt, lastFixAt = fixAt)
    }
}

enum class LocationStatus {
    /** No position shared yet. */
    NONE,
    /** Inside a saved place ([LocationWidgetModel.placeName]). */
    AT_PLACE,
    /** Moving (walking, cycling, in a vehicle) on a fresh fix. */
    ON_THE_WAY,
    /** Not inside any saved place, not moving, or the fix is old. */
    ELSEWHERE
}

data class LocationWidgetModel(
    val status: LocationStatus,
    val placeName: String?,
    /** Since when the child is at the place / away from every place; null = unknown. */
    val since: Long?,
    /** Time of the last fix; null without a position. */
    val updatedAt: Long?,
    val age: RelativeAge?,
    /** Last fix older than [LocationWidgetLogic.STALE_MS]: drawn dimmed with its age. */
    val stale: Boolean,
    val batteryPct: Int?,
    val charging: Boolean?,
    val batteryLow: Boolean
)

object LocationWidgetLogic {
    const val STALE_MS = 30 * 60_000L

    fun build(state: FamilyState, stay: PlaceStay?, now: Long): LocationWidgetModel {
        val loc = state.location?.takeIf { it.isValid }
        val battery = state.child.batteryPct?.takeIf { it in 0..100 }
        val charging = state.child.charging
        val low = battery != null && battery <= com.childsafety.engine.family.ChildStatus.LOW_BATTERY_PCT && charging != true
        if (loc == null) {
            return LocationWidgetModel(LocationStatus.NONE, null, null, null, null, false, battery, charging, low)
        }
        val stale = now - loc.atMillis > STALE_MS
        val place = state.places.firstOrNull { it.id in state.insidePlaces }
        val status = when {
            place != null -> LocationStatus.AT_PLACE
            !stale && loc.motion in MOVING -> LocationStatus.ON_THE_WAY
            else -> LocationStatus.ELSEWHERE
        }
        // The stay only counts when it describes the set shown now (a place removed since then
        // changes the set; then "since" is unknown rather than wrong).
        val since = stay?.takeIf { it.key == PlaceStayTracker.keyOf(state.insidePlaces) }?.since
            ?.takeIf { it <= loc.atMillis }
        return LocationWidgetModel(
            status = status,
            placeName = place?.name?.takeIf { it.isNotBlank() },
            since = since,
            updatedAt = loc.atMillis,
            age = RelativeAge.of(loc.atMillis, now),
            stale = stale,
            batteryPct = battery,
            charging = charging,
            batteryLow = low
        )
    }

    private val MOVING = setOf(ChildLocation.Motion.WALKING, ChildLocation.Motion.CYCLING, ChildLocation.Motion.VEHICLE)
}

// --- Week widget --------------------------------------------------------------------------

data class WeekBar(
    /** Local midnight of the day. */
    val dayStart: Long,
    /** Minutes used; null = this phone does not know (never drawn as 0). */
    val minutes: Int?,
    /** The day's limit; null = no limit. */
    val limit: Int?,
    /** Bar height share of the chart, 0..1; 0 for an unknown day. */
    val fraction: Float,
    /** Height share of the limit marker, null without a limit. */
    val limitFraction: Float?,
    val isToday: Boolean,
    val overLimit: Boolean
)

data class WeekChart(val bars: List<WeekBar>, val scaleMinutes: Int) {
    val today: WeekBar get() = bars.last()
    val hasAnyData: Boolean get() = bars.any { it.minutes != null }
}

object WeekChartLogic {
    const val DAYS = 7
    /** The chart never scales below one hour, so a 5-minute day is not a full bar. */
    const val MIN_SCALE_MINUTES = 60

    /**
     * [week] is the heartbeat's minutes per day, oldest first, the last entry being the day of
     * [lastSeenAt] (0 = unknown, then the last entry is taken as today). Columns are the last
     * seven calendar days ending today; a day the heartbeat does not cover is null, so a child
     * phone silent since yesterday shows today as unknown, not as zero.
     */
    fun build(week: List<Int>, lastSeenAt: Long, now: Long, limitFor: (dayStart: Long, isToday: Boolean) -> Int): WeekChart {
        val today = DaySummary.startOfDay(now)
        val reportDay = if (lastSeenAt > 0L) DaySummary.startOfDay(lastSeenAt) else today
        val lag = daysBetween(reportDay, today).coerceAtLeast(0)
        val raw = ArrayList<Triple<Long, Int?, Int?>>(DAYS)
        for (col in 0 until DAYS) {
            val back = DAYS - 1 - col // 6 … 0 days before today
            val dayStart = addDays(today, -back)
            val idx = week.size - 1 - (back - lag)
            val minutes = if (back >= lag && idx in week.indices) week[idx].coerceAtLeast(0) else null
            val limit = limitFor(dayStart, back == 0).takeIf { it > 0 }
            raw += Triple(dayStart, minutes, limit)
        }
        val scale = maxOf(
            MIN_SCALE_MINUTES,
            raw.maxOf { it.second ?: 0 },
            raw.maxOf { it.third ?: 0 }
        )
        val bars = raw.mapIndexed { col, (dayStart, minutes, limit) ->
            WeekBar(
                dayStart = dayStart,
                minutes = minutes,
                limit = limit,
                fraction = minutes?.let { (it.toFloat() / scale).coerceIn(0f, 1f) } ?: 0f,
                limitFraction = limit?.let { (it.toFloat() / scale).coerceIn(0f, 1f) },
                isToday = col == DAYS - 1,
                overLimit = minutes != null && limit != null && minutes > limit
            )
        }
        return WeekChart(bars, scale)
    }

    /** Whole calendar days from [fromMidnight] to [toMidnight]. */
    internal fun daysBetween(fromMidnight: Long, toMidnight: Long): Int {
        if (toMidnight <= fromMidnight) return 0
        var n = 0
        var d = fromMidnight
        while (d < toMidnight && n < 400) {
            d = addDays(d, 1)
            n++
        }
        return n
    }
}

/** The one line under the week chart, chosen exactly like the "Mai összefoglaló" card. */
enum class DayHeadlineKind { QUIET, SIGNALS, WAITING, NONE }

object DayHeadline {
    fun kind(day: DaySummary): DayHeadlineKind = when {
        day.quiet -> DayHeadlineKind.QUIET
        day.signals > 0 -> DayHeadlineKind.SIGNALS
        day.waiting > 0 -> DayHeadlineKind.WAITING
        else -> DayHeadlineKind.NONE
    }
}

// --- The location widget's map --------------------------------------------------------------

/**
 * Which OpenStreetMap tiles a `width × height` map centred on a position needs, and where each one
 * goes. Same zoom and tile size as the SOS map ([SosMapTiles]), so both share one tile cache.
 */
object WidgetMapPlan {
    const val WIDTH = 512
    const val HEIGHT = 256
    /** 512 × 256 never needs more than 3 × 2 tiles: the SOS map's own cap per render. */
    const val MAX_TILES = 6

    data class Tile(val x: Int, val y: Int, val left: Float, val top: Float)

    fun tiles(lat: Double, lon: Double, zoom: Int = SosMapTiles.ZOOM, width: Int = WIDTH, height: Int = HEIGHT): List<Tile> {
        val c = SosMapTiles.latLonToTile(lat, lon, zoom)
        val px = SosMapTiles.TILE_PX.toDouble()
        val left = c.x * px - width / 2.0
        val top = c.y * px - height / 2.0
        val x0 = floor(left / px).toInt()
        val x1 = floor((left + width - 1) / px).toInt()
        val y0 = floor(top / px).toInt()
        val y1 = floor((top + height - 1) / px).toInt()
        val maxTile = (1 shl zoom) - 1
        val out = ArrayList<Tile>(MAX_TILES)
        for (ty in y0..y1) {
            if (ty !in 0..maxTile) continue
            for (tx in x0..x1) {
                out += Tile(
                    x = SosMapTiles.wrapTileX(tx, zoom),
                    y = ty,
                    left = (tx * px - left).toFloat(),
                    top = (ty * px - top).toFloat()
                )
            }
        }
        return out
    }

    /** Pixels per metre at [lat] on [zoom] (for the accuracy circle). */
    fun pxPerMetre(lat: Double, zoom: Int = SosMapTiles.ZOOM): Double =
        (1 shl zoom) / (156_543.03392 * cos(lat * PI / 180.0))
}

/** What the last rendered map showed. */
data class WidgetMapStamp(val latitude: Double, val longitude: Double, val renderedAt: Long, val hadTiles: Boolean)

/**
 * When the location widget's map may be drawn again. The map only follows a real move, and tiles
 * are asked from OpenStreetMap at most once per [MIN_INTERVAL_MS] per child (a map without tiles
 * retries after [RETRY_NO_TILES_MS]); every tile is cached on the phone, so a child that stays
 * put costs no request at all.
 */
object WidgetMapPolicy {
    const val MOVE_M = 80.0
    const val MIN_INTERVAL_MS = 10 * 60_000L
    const val RETRY_NO_TILES_MS = 30 * 60_000L
    /** A map is shown only while the last fix is this close to the point it was drawn for. */
    const val SHOW_MAX_M = 150.0

    fun shows(mapLat: Double, mapLon: Double, loc: ChildLocation): Boolean =
        loc.isValid && Geofence.distanceM(mapLat, mapLon, loc.latitude, loc.longitude) <= SHOW_MAX_M

    fun needsRender(prev: WidgetMapStamp?, loc: ChildLocation?, now: Long): Boolean {
        if (loc == null || !loc.isValid) return false
        if (prev == null) return true
        val since = now - prev.renderedAt
        if (since < 0) return false
        val moved = Geofence.distanceM(prev.latitude, prev.longitude, loc.latitude, loc.longitude)
        if (moved >= MOVE_M) return since >= MIN_INTERVAL_MS
        return !prev.hadTiles && since >= RETRY_NO_TILES_MS
    }
}
