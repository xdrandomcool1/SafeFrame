package com.childsafety.engine.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DayMark
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.StreakDays
import com.childsafety.engine.family.StreakSummary
import com.childsafety.engine.family.UsageRepository
import com.childsafety.engine.sync.FamilySync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 3.7.6: "Jó napok" streak widget on the child's phone (2×2 and 4×1). How many days in a row the
 * child stayed within the limit ([LimitPolicy.streak], the home screen's definition, through
 * [StreakDays]), seven dots for the last seven days (kept / over / unknown outlined) and one kind
 * line. A calm, final state: Glance cannot animate and nothing here loops. Unknown stays unknown:
 * without usage data the number is a dash, never 0.
 */
class ChildStreakWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, STRIP))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext
        withContext(Dispatchers.IO) {
            FamilyStore.init(app)
            FamilySync.init(app)
            WidgetRefreshBus.refreshUsage(app)
            StreakWeekCache.refreshIfStale(app)
        }
        provideContent {
            val storeRev by FamilyStore.revision.collectAsState()
            val paired by FamilySync.paired.collectAsState()
            val tick by WidgetRefreshBus.tick.collectAsState()
            var weekRev by remember { mutableIntStateOf(0) }
            // An active session is reused by updateAll without provideGlance: reload the week here
            // (throttled by the cache, seven event queries at most every 15 minutes or on a new day).
            LaunchedEffect(tick) {
                val changed = withContext(Dispatchers.IO) { StreakWeekCache.refreshIfStale(app) }
                if (changed) weekRev++
            }
            val data = remember(storeRev, paired, tick, weekRev) { load() }
            GlanceTheme { Content(context, data) }
        }
    }

    private data class Data(val state: FamilyState, val paired: Boolean, val summary: StreakSummary)

    private fun load(): Data {
        val s = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val week = StreakWeekCache.weekWithToday(WidgetRefreshBus.childUsedMinutes, now)
        return Data(s, FamilySync.isPaired, StreakDays.of(s, week, now))
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val size = LocalSize.current
        val strip = size.height < SMALL.height && size.width >= STRIP.width
        Column(
            GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            val title = context.getString(R.string.cw_streak_title)
            if (!d.state.onboarded || !d.paired || d.state.role != DeviceRole.CHILD) {
                Text(title, style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium))
                Spacer(GlanceModifier.height(4.dp))
                val why = if (d.state.onboarded && d.state.role == DeviceRole.PARENT) R.string.widget_child_only else R.string.tile_unpaired
                Text(context.getString(why), style = TextStyle(color = Muted, fontSize = 12.sp))
                return@Column
            }
            val s = d.summary
            val big = s.days?.let { context.resources.getQuantityString(R.plurals.cw_streak_days_big, it, it) }
                ?: context.getString(R.string.cw_unknown_value)
            val line = when (s.line) {
                StreakSummary.Line.NO_DATA -> context.getString(R.string.cw_streak_line_no_data)
                StreakSummary.Line.NO_LIMIT -> context.getString(R.string.cw_streak_line_no_limit)
                StreakSummary.Line.FRESH_START -> context.getString(R.string.cw_streak_line_zero)
                StreakSummary.Line.ONE_DAY -> context.getString(R.string.cw_streak_line_one)
                StreakSummary.Line.DAYS -> context.resources.getQuantityString(R.plurals.cw_streak_line_many, s.days ?: 0, s.days ?: 0)
            }
            if (strip) {
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                    Column(GlanceModifier.defaultWeight()) {
                        Text(line, style = TextStyle(color = Muted, fontSize = 12.sp), maxLines = 1)
                        Text(big, style = TextStyle(color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                    }
                    Spacer(GlanceModifier.width(8.dp))
                    Dots(s.marks, 9.dp, 4.dp)
                }
                return@Column
            }
            Text(title, style = TextStyle(color = Muted, fontSize = 13.sp), maxLines = 1)
            Text(big, style = TextStyle(color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Medium), maxLines = 1)
            Spacer(GlanceModifier.height(6.dp))
            Dots(s.marks, 10.dp, 4.dp)
            Spacer(GlanceModifier.height(6.dp))
            Text(line, style = TextStyle(color = Sage, fontSize = 12.sp), maxLines = 2)
        }
    }

    /** Seven dots, oldest first: filled sage (kept), soft sand (over), outlined (unknown). */
    @Composable
    private fun Dots(marks: List<DayMark>, dot: Dp, gap: Dp) {
        Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
            // One child per day: Glance draws at most 10 children of a Row, so separate spacers
            // (7 + 6 = 13) would cut off the two newest days.
            marks.forEachIndexed { i, mark ->
                Box(GlanceModifier.padding(start = if (i > 0) gap else 0.dp)) {
                    when (mark) {
                        DayMark.KEPT -> Box(GlanceModifier.size(dot).background(Sage).cornerRadius(dot / 2)) {}
                        DayMark.OVER -> Box(GlanceModifier.size(dot).background(Over).cornerRadius(dot / 2)) {}
                        // Glance has no border: a ring is a track-coloured dot with a surface-coloured core.
                        DayMark.UNKNOWN -> Box(
                            GlanceModifier.size(dot).background(Ring).cornerRadius(dot / 2),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(GlanceModifier.size(dot - 4.dp).background(Surface).cornerRadius((dot - 4.dp) / 2)) {}
                        }
                    }
                }
            }
        }
    }

    companion object {
        private val SMALL = DpSize(110.dp, 100.dp)
        private val STRIP = DpSize(220.dp, 50.dp)

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        // The same forest / paper tokens as the other widgets (app/screens/theme/ForestColorAndFontTheme.kt).
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val Sage = c(0xFF3F5034, 0xFFA3B58F)
        /** Over the limit: a soft sand, deliberately not red (never shaming). */
        private val Over = c(0xFFC9B48E, 0xFF8C7A5C)
        private val Ring = c(0xFFC9C0AE, 0xFF4A574A)
    }
}

/**
 * The last seven days' minutes for the streak widget, oldest first, today last. Read with
 * [UsageRepository.week] (seven event queries), so at most every [REFRESH_MS] or on a new day,
 * always off the main thread. Totals only, no app names, nothing leaves the phone.
 */
internal object StreakWeekCache {
    private const val REFRESH_MS = 15 * 60_000L

    @Volatile private var week: List<Int> = emptyList()
    @Volatile private var loadedDay = 0L
    @Volatile private var loadedAt = 0L

    /** Returns true when the cached week changed. */
    @Synchronized
    fun refreshIfStale(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val day = LimitPolicy.dayKey(now)
        if (day == loadedDay && now - loadedAt < REFRESH_MS) return false
        val fresh = runCatching { UsageRepository(context.applicationContext).week(now) }.getOrDefault(emptyList())
        loadedDay = day
        loadedAt = now
        val changed = fresh != week
        week = fresh
        return changed
    }

    /** The cached week with today's entry replaced by the guard's fresher total. */
    fun weekWithToday(usedToday: Int, now: Long): List<Int> {
        val w = week
        // A week read yesterday is one day off: unknown until the next refresh, never misaligned.
        if (w.isEmpty() || loadedDay != LimitPolicy.dayKey(now)) return emptyList()
        return w.dropLast(1) + maxOf(usedToday, w.last())
    }
}

class ChildStreakWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChildStreakWidget()
}
