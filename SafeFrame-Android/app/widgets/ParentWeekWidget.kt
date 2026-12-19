package com.childsafety.engine.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.childsafety.engine.R
import com.childsafety.engine.family.DaySummary
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.sync.FamilySync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormatSymbols
import java.util.Calendar

/**
 * 3.7.6, parent phone: the week on the home screen. 4×2: today's screen time, a 7-day bar chart
 * (Glance boxes, no bitmap) with today in terracotta, each day's limit as a thin line, a day the
 * heartbeat does not cover as an empty outlined bar (unknown is never drawn as 0), and the
 * "Mai összefoglaló" headline under it. 2×2: today plus the seven mini bars. A tap opens the day
 * summary page of "Ma" for that child. Which child: the widget's own choice, else the first one.
 */
class ParentWeekWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext
        val appWidgetId = runCatching { GlanceAppWidgetManager(app).getAppWidgetId(id) }.getOrDefault(WidgetChildChoiceStore.INVALID_ID)
        withContext(Dispatchers.IO) {
            FamilyStore.init(app)
            FamilySync.init(app)
            WidgetRefreshBus.refreshUsage(app)
        }
        provideContent {
            val storeRev by FamilyStore.revision.collectAsState()
            val paired by FamilySync.paired.collectAsState()
            val familyIds by FamilySync.familyIds.collectAsState()
            val tick by WidgetRefreshBus.tick.collectAsState()
            val data = remember(storeRev, paired, familyIds, tick) { load(app, appWidgetId) }
            GlanceTheme { Content(context, data) }
        }
    }

    private data class Data(
        val parentReady: Boolean,
        val familyId: String?,
        val name: String,
        val chart: WeekChart,
        val dayLabels: List<String>,
        val headline: String
    )

    private fun load(app: Context, appWidgetId: Int): Data {
        val now = System.currentTimeMillis()
        val s = FamilyStore.state.value
        val ready = s.onboarded && s.role == DeviceRole.PARENT && FamilySync.isPaired
        val child = ParentWidgetChildren.pick(
            ParentWidgetChildren.target(app, appWidgetId, allowAll = false, default = WidgetChildDefault.FIRST)
        )
        val st = child.state
        val chart = WeekChartLogic.build(st.child.week, st.child.lastSeenAt, now) { dayStart, isToday ->
            if (isToday) LimitPolicy.limitToday(st, now) else LimitPolicy.dailyLimitFor(st.limits, dayStart + 12 * 3_600_000L)
        }
        val locale = app.resources.configuration.locales[0]
        val symbols = DateFormatSymbols.getInstance(locale)
        val labels = chart.bars.map { bar ->
            val dow = Calendar.getInstance().apply { timeInMillis = bar.dayStart }.get(Calendar.DAY_OF_WEEK)
            symbols.shortWeekdays[dow].replaceFirstChar { it.titlecase(locale) }
        }
        val used = chart.today.minutes ?: WidgetRefreshBus.usedForParentSlot(child.slot)
        val day = DaySummary.of(st, used, st.child.coveredToday, now)
        return Data(
            parentReady = ready,
            familyId = child.familyId,
            name = st.childName.ifBlank { app.getString(R.string.child_default_name) },
            chart = chart,
            dayLabels = labels,
            headline = headline(app, day)
        )
    }

    private fun headline(context: Context, day: DaySummary): String = when (DayHeadline.kind(day)) {
        DayHeadlineKind.QUIET -> context.getString(R.string.day19_quiet_title)
        DayHeadlineKind.SIGNALS -> {
            val parts = ArrayList<String>(3)
            if (day.high > 0) parts += context.getString(R.string.today10_digest_high, day.high)
            if (day.medium > 0) parts += context.getString(R.string.today10_digest_medium, day.medium)
            if (day.low > 0) parts += context.getString(R.string.today10_digest_low, day.low)
            context.resources.getQuantityString(R.plurals.today10_digest_counts, day.signals, day.signals, parts.joinToString(", "))
        }
        DayHeadlineKind.WAITING -> context.getString(R.string.day19_waiting_line)
        DayHeadlineKind.NONE -> context.getString(R.string.today10_summary_none)
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val open = actionStartActivity(ParentWidgetLinks.intent(context, ParentWidgetLinks.DEST_DAY_SUMMARY, d.familyId))
        if (!d.parentReady) {
            Column(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp).clickable(open),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Text(context.getString(R.string.pwidget_week_label), style = TextStyle(color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold), maxLines = 2)
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.widget_parent_only), style = TextStyle(color = Muted, fontSize = 12.sp))
            }
            return
        }
        val size = LocalSize.current
        val wide = size.width >= WIDE.width
        val today = d.chart.today
        val todayText = today.minutes?.let { context.getString(R.string.pwidget_today).let { t -> "${ParentWidgetText.minutes(context, it.coerceAtLeast(0))} · $t" } }
            ?: context.getString(R.string.pwidget_today_unknown)

        Column(GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(12.dp).clickable(open)) {
            Text(
                if (wide) "${d.name} · ${context.getString(R.string.pwidget_week_title)}" else d.name,
                style = TextStyle(color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                maxLines = 1
            )
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.Bottom) {
                Text(
                    todayText,
                    style = TextStyle(color = Ink, fontSize = (if (today.minutes == null) 13 else if (wide) 18 else 16).sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1
                )
                val limit = today.limit
                if (wide && limit != null) {
                    Text(
                        context.getString(R.string.pwidget_limit_legend, ParentWidgetText.minutes(context, limit)),
                        style = TextStyle(color = Muted, fontSize = 11.sp),
                        maxLines = 1
                    )
                }
            }
            Spacer(GlanceModifier.height(6.dp))
            if (!d.chart.hasAnyData) {
                Text(context.getString(R.string.pwidget_week_no_data), style = TextStyle(color = Muted, fontSize = 12.sp), maxLines = 2)
                return@Column
            }
            // Leave room for the header, labels and the headline; the bars take what is left.
            val reserved = if (wide) 96.dp else 62.dp
            val chartH: Dp = (size.height - reserved).coerceIn(22.dp, 96.dp)
            Row(GlanceModifier.fillMaxWidth().height(chartH), verticalAlignment = Alignment.Vertical.Bottom) {
                for (bar in d.chart.bars) BarColumn(bar, chartH)
            }
            if (wide) {
                Row(GlanceModifier.fillMaxWidth()) {
                    d.dayLabels.forEachIndexed { i, label ->
                        val isToday = d.chart.bars[i].isToday
                        Text(
                            label,
                            style = TextStyle(
                                color = if (isToday) TerraInk else Muted,
                                fontSize = 9.sp,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                textAlign = TextAlign.Center
                            ),
                            modifier = GlanceModifier.defaultWeight(),
                            maxLines = 1
                        )
                    }
                }
                Spacer(GlanceModifier.height(4.dp))
                Text(d.headline, style = TextStyle(color = Ink, fontSize = 11.sp), maxLines = 1)
            }
        }
    }

    @Composable
    private fun RowScope.BarColumn(bar: WeekBar, chartH: Dp) {
        Box(
            GlanceModifier.defaultWeight().height(chartH).padding(horizontal = 2.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            val minutes = bar.minutes
            if (minutes == null) {
                // Unknown day: an empty outline, never a zero bar.
                Box(GlanceModifier.fillMaxWidth().height(chartH).background(Outline).cornerRadius(5.dp).padding(1.dp)) {
                    Box(GlanceModifier.fillMaxSize().background(Surface).cornerRadius(4.dp)) {}
                }
            } else {
                val h = (chartH * bar.fraction).coerceAtLeast(3.dp)
                val color = when {
                    bar.isToday -> Terra
                    bar.overLimit -> Amber
                    else -> Sage
                }
                Box(GlanceModifier.fillMaxWidth().height(h).background(color).cornerRadius(4.dp)) {}
            }
            val lf = bar.limitFraction
            if (lf != null) {
                Column(GlanceModifier.fillMaxSize()) {
                    val top = (chartH * (1f - lf) - 1.dp).coerceAtLeast(0.dp)
                    Spacer(GlanceModifier.height(top))
                    Box(GlanceModifier.fillMaxWidth().height(2.dp).background(LimitLine)) {}
                }
            }
        }
    }

    companion object {
        private val SMALL = DpSize(110.dp, 110.dp)
        private val WIDE = DpSize(250.dp, 110.dp)

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val Sage = c(0xFF8FA07E, 0xFF5E7556)
        private val Terra = c(0xFFC96F4F, 0xFFC97B5A)
        private val TerraInk = c(0xFFA8543A, 0xFFE09A7E)
        private val Amber = c(0xFFB9822A, 0xFFE2B56A)
        private val Outline = c(0xFFC9BFAE, 0xFF3A463D)
        private val LimitLine = c(0xCC2E3A2F, 0xCCF1EDE3)
    }
}

class ParentWeekWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ParentWeekWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        ParentWidgetPrefs.choices(context).remove(appWidgetIds)
    }
}
