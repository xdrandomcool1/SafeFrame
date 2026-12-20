package com.childsafety.engine.widget

import android.content.Context
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.CheckIn
import com.childsafety.engine.family.CheckIns
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.HouseholdScope
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.family.UsageRepository
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentUsage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide reactive signal + cached usage snapshot for all Glance widgets.
 *
 * Why this exists: in Jetpack Glance 1.1.0, `GlanceAppWidget.updateAll()` does NOT re-invoke
 * `provideGlance()` while an `AppWidgetSession` is already active (up to ~45 s after the previous
 * update or tap); it only re-emits `UpdateGlanceState` inside the existing `provideContent` block.
 * Collecting [tick] together with [FamilyStore.revision] inside `provideContent` ensures every
 * tap, sync reply, cooldown tick, and parent action recomposes immediately with fresh data instead
 * of rendering a stale snapshot captured when the session started.
 */
object WidgetRefreshBus {
    private val seq = AtomicLong(0L)
    private val _tick = MutableStateFlow(0L)
    val tick: StateFlow<Long> = _tick.asStateFlow()

    @Volatile
    var childUsedMinutes: Int = 0
        private set

    @Volatile
    var parentUsedBySlot: Map<String, Int> = emptyMap()
        private set

    fun bump() {
        _tick.value = seq.incrementAndGet()
    }

    /** Refreshes cached usage totals off the main thread before redrawing widgets. */
    fun refreshUsage(context: Context, now: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        val state = FamilyStore.state.value
        if (state.role == DeviceRole.PARENT) {
            val h = FamilySync.household()
            val map = LinkedHashMap<String, Int>()
            if (h.familyIds.isEmpty()) {
                map[FamilyStore.selectedSlot] = ParentUsage.load(app)
            } else {
                for (fid in h.familyIds) {
                    val slot = h.slotOf(fid)
                    val minutes = HouseholdScope.run(HouseholdScope.Scope(fid, slot)) {
                        ParentUsage.load(app)
                    }
                    map[slot] = minutes
                }
            }
            parentUsedBySlot = map
        } else {
            val repo = UsageRepository(app)
            childUsedMinutes = if (repo.hasAccess()) repo.today(now).totalMinutes else 0
        }
    }

    fun usedForParentSlot(slot: String): Int = parentUsedBySlot[slot] ?: 0
}

/** Visual and logical phase of the child's SOS home-screen widget. */
enum class SosWidgetPhase {
    /** Calm idle SOS button; 0 taps recorded. */
    IDLE,
    /**
     * 1st tap recorded silently within [SosWidgetStateMachine.PRE_ARM_WINDOW_MS].
     * Rendered identically to [IDLE] so a single accidental pocket touch changes nothing.
     */
    PRE_ARMED,
    /** 2nd tap received: widget turns red and asks "Biztos?" before actually sending SOS. */
    CONFIRMING,
    /** SOS sent: locked in cooldown for [SosWidgetStateMachine.COOLDOWN_MS] so alerts never pile up. */
    COOLDOWN
}

/** Persisted deadlines backing [SosWidgetStateMachine]. */
data class SosWidgetTimestamps(
    val preArmedUntil: Long = 0L,
    val confirmUntil: Long = 0L,
    val cooldownUntil: Long = 0L
)

/** Resolved state of the SOS widget at a given wall-clock instant. */
data class SosWidgetState(
    val phase: SosWidgetPhase,
    val remainingMs: Long,
    val normalized: SosWidgetTimestamps
)

/** Result of a tap on the child SOS widget. */
data class SosTapResult(
    val next: SosWidgetTimestamps,
    val phase: SosWidgetPhase,
    val shouldSendSos: Boolean,
    val shouldRedraw: Boolean,
    val remainingMs: Long
)

/**
 * Pure, unit-tested state machine for [ChildSosWidget]:
 * - Tap 1 (`IDLE` → `PRE_ARMED`): nothing visible happens (`shouldRedraw = false`, expires in 5 s).
 * - Tap 2 (`PRE_ARMED` → `CONFIRMING`): turns red asking "Biztos?" (expires in 8 s or on Cancel).
 * - Tap 3 (`CONFIRMING` → `COOLDOWN`): sends SOS exactly once and locks for 60 s so SOS messages
 *   cannot pile up on the parent's phone.
 */
object SosWidgetStateMachine {
    const val PRE_ARM_WINDOW_MS = 5_000L
    const val CONFIRM_WINDOW_MS = 8_000L
    /** 5 s lock after sending SOS so accidental repeats are prevented without long waiting. */
    const val COOLDOWN_MS = 5_000L

    fun resolve(ts: SosWidgetTimestamps, now: Long): SosWidgetState = when {
        now < ts.cooldownUntil -> SosWidgetState(
            phase = SosWidgetPhase.COOLDOWN,
            remainingMs = ts.cooldownUntil - now,
            normalized = SosWidgetTimestamps(cooldownUntil = ts.cooldownUntil)
        )
        now < ts.confirmUntil -> SosWidgetState(
            phase = SosWidgetPhase.CONFIRMING,
            remainingMs = ts.confirmUntil - now,
            normalized = SosWidgetTimestamps(confirmUntil = ts.confirmUntil)
        )
        now < ts.preArmedUntil -> SosWidgetState(
            phase = SosWidgetPhase.PRE_ARMED,
            remainingMs = ts.preArmedUntil - now,
            normalized = SosWidgetTimestamps(preArmedUntil = ts.preArmedUntil)
        )
        else -> SosWidgetState(
            phase = SosWidgetPhase.IDLE,
            remainingMs = 0L,
            normalized = SosWidgetTimestamps()
        )
    }

    fun onTap(ts: SosWidgetTimestamps, now: Long): SosTapResult {
        val current = resolve(ts, now)
        return when (current.phase) {
            SosWidgetPhase.COOLDOWN -> SosTapResult(
                next = current.normalized,
                phase = SosWidgetPhase.COOLDOWN,
                shouldSendSos = false,
                shouldRedraw = true,
                remainingMs = current.remainingMs
            )
            SosWidgetPhase.IDLE -> SosTapResult(
                next = SosWidgetTimestamps(preArmedUntil = now + PRE_ARM_WINDOW_MS),
                phase = SosWidgetPhase.PRE_ARMED,
                shouldSendSos = false,
                shouldRedraw = false,
                remainingMs = PRE_ARM_WINDOW_MS
            )
            SosWidgetPhase.PRE_ARMED -> SosTapResult(
                next = SosWidgetTimestamps(confirmUntil = now + CONFIRM_WINDOW_MS),
                phase = SosWidgetPhase.CONFIRMING,
                shouldSendSos = false,
                shouldRedraw = true,
                remainingMs = CONFIRM_WINDOW_MS
            )
            SosWidgetPhase.CONFIRMING -> SosTapResult(
                next = SosWidgetTimestamps(cooldownUntil = now + COOLDOWN_MS),
                phase = SosWidgetPhase.COOLDOWN,
                shouldSendSos = true,
                shouldRedraw = true,
                remainingMs = COOLDOWN_MS
            )
        }
    }

    fun onCancel(ts: SosWidgetTimestamps, now: Long): SosWidgetTimestamps =
        if (now < ts.cooldownUntil) SosWidgetTimestamps(cooldownUntil = ts.cooldownUntil)
        else SosWidgetTimestamps()

    fun cooldownSecondsLeft(remainingMs: Long): Int =
        if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1_000L).toInt().coerceAtLeast(1)
}

/** Snapshot of one child in a parent household, used to assemble the parent widget feed. */
data class ParentWidgetChildSnapshot(
    val familyId: String?,
    val slot: String,
    val name: String,
    val state: FamilyState,
    val usedMinutes: Int
)

/** One open child request (extra time OR protection pause) actionable directly in the parent widget. */
data class ParentWidgetRequestItem(
    val familyId: String?,
    val childName: String,
    val request: TimeRequest
)

/** One child whose AI screen protection is off or stopped, actionable directly in the parent widget. */
data class ParentWidgetProtectionIssue(
    val familyId: String?,
    val childName: String,
    /** True when the parent switched protection off (e.g. after a break); false when it stopped unexpectedly. */
    val isOff: Boolean
)

/** One safety alert (SOS, bullying, explicit image, protection off, etc.) shown in the parent widget. */
data class ParentWidgetAlertItem(
    val familyId: String?,
    val childName: String,
    val signal: SafetySignal,
    val isUnread: Boolean
)

/** Aggregated, scrollable feed of everything a parent can see and handle from the home-screen widget. */
data class ParentWidgetCheckInItem(val familyId: String?, val childName: String, val checkIn: CheckIn)

data class ParentWidgetFeed(
    val sosAlarmPlaying: Boolean,
    val openRequests: List<ParentWidgetRequestItem>,
    val protectionIssues: List<ParentWidgetProtectionIssue>,
    val alerts: List<ParentWidgetAlertItem>,
    val totalUnreadAlerts: Int,
    val multiChild: Boolean,
    /** 3.7.6: "Megérkeztem" / "Elindultam" of the last [ParentWidgetFeedBuilder.CHECKIN_WINDOW_MS], newest first. */
    val checkIns: List<ParentWidgetCheckInItem> = emptyList(),
    /** 4.0 (SOS 2.0): active shared SOS incidents across all children, newest first. */
    val sosIncidents: List<Sos2WidgetIncidentItem> = emptyList()
) {
    val totalOpenRequests: Int get() = openRequests.size
    val totalActiveSosIncidents: Int get() = sosIncidents.count { it.isActive }
    val isEmpty: Boolean get() = !sosAlarmPlaying && openRequests.isEmpty() && protectionIssues.isEmpty() && alerts.isEmpty() && checkIns.isEmpty() && sosIncidents.isEmpty()
}

/** Pure, unit-tested builder for [ParentAlertsWidget]'s unified requests + protection + alerts feed. */
object ParentWidgetFeedBuilder {
    const val MAX_ALERTS = 15
    const val MAX_CHECKINS = 3
    const val CHECKIN_WINDOW_MS = 12 * 60 * 60_000L

    fun build(
        children: List<ParentWidgetChildSnapshot>,
        now: Long,
        sosAlarmPlaying: Boolean,
        defaultChildName: String
    ): ParentWidgetFeed {
        val requests = ArrayList<ParentWidgetRequestItem>()
        val issues = ArrayList<ParentWidgetProtectionIssue>()
        val alerts = ArrayList<ParentWidgetAlertItem>()
        val checkIns = ArrayList<ParentWidgetCheckInItem>()
        var unreadTotal = 0

        for (child in children) {
            val displayName = child.name.ifBlank { defaultChildName }
            val s = child.state
            for (req in s.requests) {
                if (req.isOpen(now)) {
                    requests += ParentWidgetRequestItem(child.familyId, displayName, req)
                }
            }
            if (!s.protection.enabled) {
                issues += ParentWidgetProtectionIssue(child.familyId, displayName, isOff = true)
            } else if (s.childProtectionRunning == false) {
                issues += ParentWidgetProtectionIssue(child.familyId, displayName, isOff = false)
            }
            CheckIns.recent(s.checkIns, now, CHECKIN_WINDOW_MS).forEach { checkIns += ParentWidgetCheckInItem(child.familyId, displayName, it) }
            for (sig in s.signals) {
                val unread = sig.atMillis > s.signalsSeenAt
                if (unread) unreadTotal++
                alerts += ParentWidgetAlertItem(child.familyId, displayName, sig, unread)
            }
        }

        requests.sortByDescending { it.request.requestedAt }
        checkIns.sortByDescending { it.checkIn.atMillis }
        alerts.sortByDescending { it.signal.atMillis }

        // 4.0 (SOS 2.0): active shared incidents across every child, newest first.
        val sosView = Sos2WidgetStateMapper.parentView(children, defaultChildName)

        return ParentWidgetFeed(
            sosAlarmPlaying = sosAlarmPlaying,
            openRequests = requests,
            protectionIssues = issues,
            alerts = alerts.take(MAX_ALERTS),
            totalUnreadAlerts = unreadTotal,
            multiChild = children.size > 1,
            checkIns = checkIns.take(MAX_CHECKINS),
            sosIncidents = sosView.activeIncidents
        )
    }
}
