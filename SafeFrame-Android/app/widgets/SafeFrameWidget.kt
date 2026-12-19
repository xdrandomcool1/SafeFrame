package com.childsafety.engine.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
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
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.TimeLeftTone
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Home-screen widget (Figma Android 13:3): 2×2 time left, 4×1 strip, 4×2 with pending requests
 * (interactive inline approve/deny on parent phones without opening the app) and quick actions.
 * Reactively observes [FamilyStore.revision] and [WidgetRefreshBus.tick] inside `provideContent`
 * so active Glance sessions never display stale snapshots.
 */
class SafeFrameWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, STRIP, MEDIUM))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext
        // 3.7.6: the parent mode may show the child chosen for this widget (ParentWidgetConfigActivity).
        val appWidgetId = runCatching { GlanceAppWidgetManager(app).getAppWidgetId(id) }.getOrDefault(WidgetChildChoiceStore.INVALID_ID)
        withContext(Dispatchers.IO) {
            FamilyStore.init(app)
            FamilySync.init(app)
            WidgetRefreshBus.refreshUsage(app)
        }
        provideContent {
            val storeRev by FamilyStore.revision.collectAsState()
            val paired by FamilySync.paired.collectAsState()
            val tick by WidgetRefreshBus.tick.collectAsState()
            val data = remember(storeRev, paired, tick) { loadFromMemory(app, appWidgetId) }
            GlanceTheme { Content(context, data) }
        }
    }

    private data class Data(
        val state: FamilyState,
        val used: Int,
        val left: Int?,
        val limit: Int,
        val paired: Boolean,
        val parentRequests: List<ParentWidgetRequestItem>,
        val now: Long,
        /** 3.7.6, parent mode: the child chosen for this widget; null = the selected child. */
        val familyId: String? = null
    )

    private fun loadFromMemory(app: Context, appWidgetId: Int): Data {
        val selected = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val isParent = selected.role == DeviceRole.PARENT
        // 3.7.6: a widget set to one child shows that child; without a choice, the selected one.
        val chosen = if (isParent) {
            (ParentWidgetChildren.target(app, appWidgetId, allowAll = false, default = WidgetChildDefault.SELECTED) as? WidgetChildTarget.Child)
                ?.let { t -> ParentWidgetChildren.all().firstOrNull { it.familyId != null && it.familyId == t.familyId } }
        } else null
        val s = chosen?.state ?: selected
        val used = if (isParent) WidgetRefreshBus.usedForParentSlot(chosen?.slot ?: FamilyStore.selectedSlot)
        else WidgetRefreshBus.childUsedMinutes
        val parentRequests = if (isParent) {
            val h = FamilySync.household()
            val defaultName = app.getString(R.string.child_default_name)
            val children = if (h.familyIds.isEmpty()) {
                listOf(ParentWidgetChildSnapshot(null, FamilyStore.selectedSlot, s.childName, s, used))
            } else {
                h.familyIds.map { fid ->
                    val slot = h.slotOf(fid)
                    val st = FamilyStore.stateOf(slot)
                    ParentWidgetChildSnapshot(fid, slot, st.childName, st, WidgetRefreshBus.usedForParentSlot(slot))
                }
            }
            val all = ParentWidgetFeedBuilder.build(children, now, sosAlarmPlaying = false, defaultChildName = defaultName).openRequests
            if (chosen != null) all.filter { it.familyId == chosen.familyId } else all
        } else {
            emptyList()
        }
        return Data(s, used, LimitPolicy.minutesLeft(s, used, now), LimitPolicy.limitToday(s, now), FamilySync.isPaired, parentRequests, now, chosen?.familyId)
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val size = LocalSize.current
        val name = d.state.childName.ifBlank { context.getString(R.string.child_default_name) }
        val isParent = d.state.role == DeviceRole.PARENT
        Column(
            GlanceModifier.fillMaxSize().background(Midnight).cornerRadius(20.dp).padding(16.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            if (!d.state.onboarded || (isParent && !d.paired)) {
                Text(context.getString(R.string.app_name), style = TextStyle(color = White, fontSize = 16.sp, fontWeight = FontWeight.Medium))
                Text(context.getString(R.string.tile_unpaired), style = TextStyle(color = Secondary, fontSize = 13.sp))
                return@Column
            }
            val big = fmt(context, d.left ?: d.used)
            val caption = when {
                d.state.pauseUntil > d.now -> context.getString(R.string.tile_pause)
                d.left == null -> context.getString(R.string.widget_used_today)
                d.left == 0 -> context.getString(R.string.guard_time_up)
                else -> context.getString(R.string.widget_left_today)
            }
            // 3.7.6: the child's time left turns sand under 15 minutes and terracotta under 5.
            val childTone = if (isParent) null else childToneColor(TimeLeftTone.of(d.left))
            if (size.height < MEDIUM.height && size.width >= STRIP.width) {
                // 4×1 strip: name · time left · bar
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                    Column(GlanceModifier.defaultWeight()) {
                        Text(if (isParent) name else caption, style = TextStyle(color = Secondary, fontSize = 13.sp))
                        Text(big, style = TextStyle(color = childTone?.text ?: White, fontSize = 22.sp, fontWeight = FontWeight.Medium))
                    }
                    if (isParent) QuickButton(context.getString(R.string.tile_plus15), FamilyActions.Quick.PLUS_15, d.familyId)
                }
                Bar(d)
                return@Column
            }
            Text(if (isParent) name else context.getString(R.string.app_name), style = TextStyle(color = Secondary, fontSize = 13.sp))
            Text(big, style = TextStyle(color = childTone?.text ?: White, fontSize = 30.sp, fontWeight = FontWeight.Medium))
            Text(caption, style = TextStyle(color = childTone?.accent ?: Mint, fontSize = 13.sp))
            Spacer(GlanceModifier.height(8.dp))
            Bar(d)
            if (size.width >= MEDIUM.width && size.height >= MEDIUM.height) {
                Spacer(GlanceModifier.height(10.dp))
                if (isParent) {
                    val topReq = d.parentRequests.firstOrNull()
                    if (topReq != null) {
                        val req = topReq.request
                        val line = if (req.isProtectionPause) {
                            context.getString(R.string.widget_pause_request_parent, topReq.childName)
                        } else {
                            context.getString(R.string.notif_request_title, topReq.childName) + " · +" + req.minutes
                        }
                        Text(line, style = TextStyle(color = White, fontSize = 13.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                        if (req.isProtectionPause) {
                            Text(
                                context.getString(R.string.pause_request_turns_off_protection),
                                style = TextStyle(color = Sunset, fontSize = 11.sp),
                                maxLines = 1
                            )
                        } else if (d.parentRequests.size > 1) {
                            Text(
                                context.getString(R.string.widget_parent_more_requests, d.parentRequests.size - 1),
                                style = TextStyle(color = Sunset, fontSize = 11.sp),
                                maxLines = 1
                            )
                        }
                        Spacer(GlanceModifier.height(6.dp))
                        Row(GlanceModifier.fillMaxWidth()) {
                            val approveLabel = if (req.isProtectionPause) {
                                context.getString(R.string.pause_request_approve_short)
                            } else {
                                context.getString(R.string.request_approve)
                            }
                            Box(
                                GlanceModifier.defaultWeight().background(ApproveBg).cornerRadius(12.dp).padding(vertical = 8.dp)
                                    .clickable(
                                        actionRunCallback<ParentAnswerRequestCallback>(
                                            ParentAlertsWidget.answerParams(
                                                topReq.familyId,
                                                req.id,
                                                approve = true,
                                                minutes = if (req.isProtectionPause) 0 else req.minutes
                                            )
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(approveLabel, style = TextStyle(color = BtnInk, fontSize = 13.sp, fontWeight = FontWeight.Bold))
                            }
                            Spacer(GlanceModifier.width(8.dp))
                            Box(
                                GlanceModifier.background(Glass).cornerRadius(12.dp).padding(horizontal = 14.dp, vertical = 8.dp)
                                    .clickable(
                                        actionRunCallback<ParentAnswerRequestCallback>(
                                            ParentAlertsWidget.answerParams(topReq.familyId, req.id, approve = false, minutes = 0)
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(context.getString(R.string.widget_parent_deny_short), style = TextStyle(color = Secondary, fontSize = 13.sp, fontWeight = FontWeight.Medium))
                            }
                        }
                    } else {
                        Row {
                            QuickButton(context.getString(R.string.tile_plus15), FamilyActions.Quick.PLUS_15, d.familyId)
                            Spacer(GlanceModifier.width(8.dp))
                            if (d.state.pauseUntil > d.now) QuickButton(context.getString(R.string.widget_pause_end), FamilyActions.Quick.PAUSE_END, d.familyId)
                            else QuickButton(context.getString(R.string.tile_pause), FamilyActions.Quick.PAUSE_NOW, d.familyId)
                        }
                    }
                } else {
                    val pending = d.state.requests.firstOrNull { it.isOpen(d.now) }
                    if (pending != null) {
                        val line = if (pending.isProtectionPause) context.getString(R.string.widget_pause_request_pending)
                        else context.getString(R.string.widget_request_pending, pending.minutes)
                        Text(line, style = TextStyle(color = White, fontSize = 13.sp))
                    }
                }
            }
        }
    }

    @Composable
    private fun Bar(d: Data) {
        if (d.left == null || d.limit <= 0) return
        val color = if (d.state.role == DeviceRole.PARENT) {
            if (d.left == 0) Sunset else Mint
        } else {
            childToneColor(TimeLeftTone.of(d.left)).accent
        }
        LinearProgressIndicator(
            progress = (d.used.toFloat() / d.limit).coerceIn(0f, 1f),
            modifier = GlanceModifier.fillMaxWidth().height(6.dp),
            color = color,
            backgroundColor = Track
        )
    }

    /** 3.7.6: child mode only. [text] for the big number, [accent] for the caption and the bar. */
    private class ToneColors(val text: androidx.glance.unit.ColorProvider, val accent: androidx.glance.unit.ColorProvider)

    private fun childToneColor(tone: TimeLeftTone): ToneColors = when (tone) {
        TimeLeftTone.NORMAL -> ToneColors(White, Mint)
        TimeLeftTone.LOW -> ToneColors(Sunset, Sunset)
        TimeLeftTone.CRITICAL -> ToneColors(Terra, Terra)
    }

    @Composable
    private fun QuickButton(text: String, action: FamilyActions.Quick, familyId: String? = null) {
        Box(
            GlanceModifier.background(Glass).cornerRadius(12.dp).padding(horizontal = 12.dp, vertical = 8.dp)
                .clickable(
                    actionRunCallback<QuickActionCallback>(
                        actionParametersOf(QuickActionCallback.KEY to action.name, QuickActionCallback.FAMILY_ID to (familyId ?: ""))
                    )
                )
        ) {
            Text(text, style = TextStyle(color = White, fontSize = 13.sp, fontWeight = FontWeight.Medium))
        }
    }

    private fun fmt(context: Context, minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> context.getString(R.string.duration_m, m)
            m == 0 -> context.getString(R.string.duration_h, h)
            else -> context.getString(R.string.duration_hm, h, m)
        }
    }

    companion object {
        private val SMALL = DpSize(110.dp, 110.dp)
        private val STRIP = DpSize(250.dp, 50.dp)
        private val MEDIUM = DpSize(250.dp, 110.dp)

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        // Same tokens as app/screens/theme/ForestColorAndFontTheme.kt, light by day and dark by night.
        // 2.16: the site's palette (paper by day, forest by night); the names are kept for the callers.
        private val Midnight = c(0xFFF8F6EE, 0xFF0E1310)
        private val Glass = c(0xFFEFE8DA, 0xFF222C25)
        private val ApproveBg = c(0xFF3F5034, 0xFF3A5A40)
        private val BtnInk = c(0xFFF8F6EE, 0xFFF1EDE3)
        private val Track = c(0xFFE3DACA, 0xFF2B372F)
        private val White = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val Secondary = c(0xFF4A574A, 0xFFBDBAB0)
        private val Mint = c(0xFF3F5034, 0xFFA3B58F)
        private val Sunset = c(0xFF8A5A12, 0xFFE2B56A)
        /** 3.7.6: terracotta for the child's last 5 minutes (SfPalette.TerraButton by day, Terra by night). */
        private val Terra = c(0xFFA8543A, 0xFFC96F4F)

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val updateLock = Mutex()
        private var pending: Job? = null

        /**
         * 3.7.3 / 3.7.5: Refreshes usage cache, bumps [WidgetRefreshBus] so any active Glance
         * session recomposes immediately with fresh state, redraws closed sessions via `updateAll`,
         * and pushes to Wear OS. Serialized by [updateLock] to prevent concurrent redraw races.
         */
        suspend fun updateAllNow(context: Context) {
            val app = context.applicationContext
            pending?.cancel()
            updateLock.withLock {
                withContext(Dispatchers.IO) {
                    FamilyStore.init(app)
                    FamilySync.init(app)
                    WidgetRefreshBus.refreshUsage(app)
                }
                WidgetRefreshBus.bump()
                val s = FamilyStore.state.value
                val isParent = s.onboarded && s.role == DeviceRole.PARENT
                com.childsafety.engine.ui.LauncherIcon.syncWidgets(app, isParent)
                runCatching { SafeFrameWidget().updateAll(app) }
                if (isParent) {
                    runCatching { ParentAlertsWidget().updateAll(app) }
                    // 3.7.6: location + week widgets (place stays, map) refresh with the others.
                    withContext(Dispatchers.IO) { ParentWidgetRefresh.beforeRedraw(app) }
                    runCatching { ParentLocationWidget().updateAll(app) }
                    runCatching { ParentWeekWidget().updateAll(app) }
                } else {
                    runCatching { ChildSosWidget().updateAll(app) }
                    runCatching { ChildTimeRequestWidget().updateAll(app) }
                    runCatching { ChildStreakWidget().updateAll(app) }
                    runCatching { ChildBedtimeWidget().updateAll(app) }
                    runCatching { ChildCheckInWidget().updateAll(app) }
                }
                com.childsafety.engine.wear.WatchBridge.push(app)
            }
        }

        /** Coalesces bursts (e.g. rapid UI pauses) into one redraw of all widgets and the watch. */
        fun requestUpdate(context: Context) {
            val app = context.applicationContext
            pending?.cancel()
            pending = scope.launch {
                delay(350)
                updateAllNow(app)
            }
        }
    }
}

/** "+15" / "Szünet" on the parent's widget: the same encrypted quick_action as the tiles. */
class QuickActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT || !FamilySync.isPaired) return
        val action = FamilyActions.Quick.entries.firstOrNull { it.name == parameters[KEY] } ?: return
        withContext(Dispatchers.IO) {
            // 3.7.6: a widget set to one child acts on that child (empty / absent = the selected one).
            ParentAlertsWidget.runInChildScope(parameters[FAMILY_ID]) {
                FamilyActions.quick(action)
                FamilyStore.commitNow()
            }
        }
        SafeFrameWidget.updateAllNow(app)
        withContext(Dispatchers.IO) {
            runCatching { FamilySync.flushOnly() }
        }
    }

    companion object {
        val KEY = ActionParameters.Key<String>("action")
        val FAMILY_ID = ActionParameters.Key<String>("family_id")
    }
}

class SafeFrameWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SafeFrameWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        ParentWidgetPrefs.choices(context).remove(appWidgetIds)
    }
}
