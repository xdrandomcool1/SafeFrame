package com.childsafety.engine.wear

import android.content.Context
import android.text.format.DateFormat
import com.childsafety.engine.R
import com.childsafety.engine.capture.MediaProjectionService
import com.childsafety.engine.core.watch.WatchAction
import com.childsafety.engine.core.watch.WatchPaths
import com.childsafety.engine.core.watch.WatchProtection
import com.childsafety.engine.core.watch.WatchSnapshot
import com.childsafety.engine.family.BedtimeCountdown
import com.childsafety.engine.family.BedtimeView
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.EveningDigest
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.UsageRepository
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentUsage
import com.childsafety.engine.sync.SyncNotifications
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.util.Date

/**
 * Publishes what the SafeFrame watch app shows (Wear Data Layer). Only local state goes to the
 * watch; it has no network access of its own. Harmless without a watch or Play services.
 */
object WatchBridge {

    fun push(context: Context) {
        val app = context.applicationContext
        runCatching {
            val json = snapshot(app).toJson()
            val request = PutDataMapRequest.create(WatchPaths.STATE).apply {
                dataMap.putString("json", json)
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(request)
        }
    }

    fun snapshot(app: Context): WatchSnapshot {
        FamilyStore.init(app)
        FamilySync.init(app)
        val s = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val isParent = s.role == DeviceRole.PARENT
        val measured: Int? = if (isParent) {
            EveningDigest.usedIfFresh(ParentUsage.load(app), ParentUsage.savedAt(app), now)
        } else {
            UsageRepository(app).let { if (it.hasAccess()) it.today(now).totalMinutes else null }
        }
        val used = measured ?: 0
        val open = s.requests.filter { it.isOpen(now) }
        val pending = open.firstOrNull()
        val rest = BedtimeCountdown.of(s, now)
        val running = if (isParent) s.childProtectionRunning else MediaProjectionService.isRunningFlow.value
        val signal = s.signals.firstOrNull()?.takeIf { isParent && now - it.atMillis < 24 * 3_600_000L }
        return WatchSnapshot(
            isParent = isParent,
            paired = FamilySync.isPaired,
            childName = s.childName.ifBlank { app.getString(R.string.child_default_name) },
            usedMinutes = used,
            limitMinutes = LimitPolicy.limitToday(s, now),
            leftMinutes = LimitPolicy.minutesLeft(s, used, now),
            pendingId = pending?.id,
            pendingMinutes = pending?.takeIf { !it.isProtectionPause }?.minutes,
            pendingReason = pending?.reason?.let { app.getString(SyncNotifications.reasonRes(it)) },
            pendingProtectionPause = pending?.isProtectionPause == true,
            paused = s.pauseUntil > now,
            // Same 16-hour bound as LimitPolicy.isDowntime: a pressed-early bedtime does not
            // stay "active" on the watch forever after the phone has dropped it.
            bedtime = s.bedtimeFrom in 1..now && now - s.bedtimeFrom < 16 * 3_600_000L,
            signalTitle = signal?.let { app.getString(SyncNotifications.signalRes(it.category)) + " · " + app.getString(SyncNotifications.severityRes(it.severity)) },
            signalTime = signal?.let { DateFormat.getTimeFormat(app).format(Date(it.atMillis)) },
            signalHigh = signal?.severity == Severity.HIGH,
            updatedAt = now,
            usedKnown = measured != null,
            protection = when {
                !s.protection.enabled -> WatchProtection.OFF
                running == null -> null
                running -> WatchProtection.RUNNING
                else -> WatchProtection.STOPPED
            },
            restMinute = rest.clockMinute,
            resting = rest.kind == BedtimeView.Kind.ACTIVE,
            openRequests = open.size
        )
    }

    /** Applies a watch action with the same role rules as the phone UI. */
    fun handle(app: Context, action: WatchAction) {
        FamilyStore.init(app)
        FamilySync.init(app)
        val role = FamilyStore.state.value.role
        if (!FamilySync.isPaired) return
        when (action) {
            is WatchAction.Answer -> if (role == DeviceRole.PARENT) FamilyActions.answer(action.requestId, action.approve, action.minutes)
            is WatchAction.Quick -> if (role == DeviceRole.PARENT) {
                FamilyActions.Quick.entries.firstOrNull { it.wire == action.action }?.let { FamilyActions.quick(it) }
            }
            is WatchAction.Request -> if (role == DeviceRole.CHILD) FamilyActions.requestMoreTime(action.minutes, null)
        }
        push(app)
    }
}

class WatchActionService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WatchPaths.ACTION) return
        WatchAction.parse(String(event.data, Charsets.UTF_8))?.let { WatchBridge.handle(applicationContext, it) }
    }
}
