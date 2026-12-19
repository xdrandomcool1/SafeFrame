package com.childsafety.engine.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DaySummary
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.EveningDigest
import com.childsafety.engine.family.EveningDigestLine
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.HeldItem
import com.childsafety.engine.family.HeldKind
import com.childsafety.engine.family.HouseholdScope
import com.childsafety.engine.family.QuietHold
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.ui.AppShortcutPlan
import com.childsafety.engine.ui.parent.DigestStore
import java.util.concurrent.TimeUnit

/**
 * 3.7.6, parent phone: the delivery side of [QuietHold] and [EveningDigest] (pure logic in core).
 *
 * - Quiet hours: a non-urgent signal inside 22:00–07:00 is not notified; it is recorded (category,
 *   child, time — no content) and one silent summary comes when the window ends. SOS, HIGH and
 *   protection-off never wait ([QuietHold.holdsSignal]). The signal itself is in the list as before.
 * - Evening digest ("Napi összefoglaló", [DigestStore]): one silent notification at 20:00 with a
 *   line per child; unknown numbers are left out, never shown as 0.
 *
 * Both run as unique one-time WorkManager jobs (WorkManager keeps them across reboots), re-armed
 * after each run and from [ensureScheduled] (called with the widget/shortcut sync).
 */
object ParentDigests {
    private const val PREFS = "sf_quiet_held"
    private const val KEY_QUEUE = "queue"
    private const val KEY_EVENING_AT = "evening_posted_at"
    private const val CHANNEL = "sf_digest"
    private const val WORK_NIGHT = "sf_quiet_flush"
    private const val WORK_EVENING = "sf_evening_digest"
    private const val NOTIFY_NIGHT = 4301
    private const val NOTIFY_EVENING = 4302
    private val lock = Any()

    @Volatile
    private var armedThisProcess = false

    /** Records a held signal and arms the morning flush. */
    fun hold(context: Context, category: SignalCategory, child: String, atMillis: Long) =
        hold(context, HeldItem(HeldKind.SIGNAL, category, child, atMillis))

    /** Records a check-in that arrived in quiet hours ([QuietHold.holdsCheckIn]). */
    fun holdCheckIn(context: Context, child: String, atMillis: Long) =
        hold(context, HeldItem(HeldKind.CHECKIN, null, child, atMillis))

    private fun hold(context: Context, item: HeldItem) {
        val app = context.applicationContext
        synchronized(lock) {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val queue = QuietHold.decode(prefs.getString(KEY_QUEUE, null))
            val next = QuietHold.add(queue, item)
            prefs.edit().putString(KEY_QUEUE, QuietHold.encode(next)).commit()
        }
        armNight(app)
    }

    /** Idempotent: arms the morning flush when something is held, the evening digest when enabled. */
    fun ensureScheduled(context: Context) {
        val app = context.applicationContext
        if (armedThisProcess) return
        armedThisProcess = true
        runCatching {
            val queue = QuietHold.decode(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_QUEUE, null))
            if (!queue.isEmpty) armNight(app)
            if (DigestStore.isEnabled(app)) armEvening(app, ExistingWorkPolicy.KEEP) else cancelEvening(app)
        }
    }

    /** The settings toggle: arm or cancel the evening digest now. */
    fun onDigestToggled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        if (enabled) armEvening(app, ExistingWorkPolicy.REPLACE) else cancelEvening(app)
    }

    private fun armNight(app: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val delay = (QuietHold.nextQuietEnd(System.currentTimeMillis()) - System.currentTimeMillis()).coerceAtLeast(0L)
        WorkManager.getInstance(app).enqueueUniqueWork(
            WORK_NIGHT, policy,
            OneTimeWorkRequestBuilder<QuietFlushWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        )
    }

    private fun armEvening(app: Context, policy: ExistingWorkPolicy) {
        val now = System.currentTimeMillis()
        val delay = (EveningDigest.nextRun(now) - now).coerceAtLeast(0L)
        WorkManager.getInstance(app).enqueueUniqueWork(
            WORK_EVENING, policy,
            OneTimeWorkRequestBuilder<EveningDigestWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        )
    }

    private fun cancelEvening(app: Context) {
        WorkManager.getInstance(app).cancelUniqueWork(WORK_EVENING)
    }

    /** The morning job: posts the summary when quiet hours no longer hold the queue, then clears it. */
    internal fun flushNight(app: Context) {
        FamilyStore.init(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val summary = synchronized(lock) {
            val queue = QuietHold.decode(prefs.getString(KEY_QUEUE, null))
            val quiet = FamilyStore.state.value.notify.quietHours
            val minute = com.childsafety.engine.family.LimitPolicy.minuteOfDay(System.currentTimeMillis())
            if (!QuietHold.shouldFlush(quiet, minute, queue)) {
                // Still inside the window (an early run): wait for 07:00. REPLACE, because KEEP would
                // keep this very job, which is running right now, and never arm the next one.
                if (!queue.isEmpty) armNight(app, ExistingWorkPolicy.REPLACE)
                return
            }
            prefs.edit().remove(KEY_QUEUE).commit()
            QuietHold.summarize(queue)
        } ?: return
        val r = app.resources
        val parts = buildList {
            if (summary.signals > 0) add(r.getQuantityString(R.plurals.sd_night_signals, summary.signals, summary.signals))
            if (summary.requests > 0) add(r.getQuantityString(R.plurals.sd_night_requests, summary.requests, summary.requests))
            if (summary.checkIns > 0) add(r.getQuantityString(R.plurals.checkin_night, summary.checkIns, summary.checkIns))
        }.joinToString(", ")
        if (parts.isEmpty()) return
        val title = if (summary.children.isEmpty()) app.getString(R.string.sd_night_title, parts)
        else app.getString(R.string.sd_night_title_children, parts, summary.children.joinToString(", "))
        // Only check-ins overnight: the signals page has nothing about them, so "Ma" opens.
        val onlyCheckIns = summary.signals == 0 && summary.requests == 0
        post(
            app, NOTIFY_NIGHT, title,
            app.getString(if (onlyCheckIns) R.string.checkin_night_body else R.string.sd_night_body),
            if (onlyCheckIns) SyncNotifications.DEST_TODAY else SyncNotifications.DEST_SIGNALS
        )
    }

    /** The evening job: one line per child, then re-armed for tomorrow. */
    internal fun postEvening(app: Context) {
        FamilyStore.init(app)
        FamilySync.init(app)
        if (!DigestStore.isEnabled(app)) return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (FamilyStore.state.value.role != DeviceRole.PARENT || !FamilyStore.state.value.onboarded) return
        if (EveningDigest.due(now, prefs.getLong(KEY_EVENING_AT, 0L))) {
            val lines = childLines(app, now).map { text(app, it) }
            if (lines.isNotEmpty()) {
                post(
                    app, NOTIFY_EVENING, app.getString(R.string.sd_evening_title), lines.joinToString("\n"),
                    AppShortcutPlan.DEST_DAY_SUMMARY
                )
                prefs.edit().putLong(KEY_EVENING_AT, now).apply()
            }
        }
        armEvening(app, ExistingWorkPolicy.REPLACE)
    }

    private fun childLines(app: Context, now: Long): List<EveningDigestLine> {
        val household = FamilySync.household()
        fun lineFor(state: FamilyState): EveningDigestLine {
            val meta = app.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE)
            val usedKey = ParentHousehold.key("child_used")
            val used = if (meta.contains(usedKey)) meta.getInt(usedKey, 0) else null
            val savedAt = meta.getLong(ParentHousehold.key("child_used_at"), 0L).takeIf { it > 0L }
            val day = DaySummary.of(state, used ?: 0, state.child.coveredToday, now)
            val name = state.childName.ifBlank { app.getString(R.string.child_default_name) }
            return EveningDigest.line(name, day, used, savedAt, now)
        }
        if (household.familyIds.isEmpty()) return listOf(lineFor(FamilyStore.state.value))
        return household.familyIds.map { fid ->
            val slot = household.slotOf(fid)
            HouseholdScope.run(HouseholdScope.Scope(fid, slot)) { lineFor(FamilyStore.stateOf(slot)) }
        }
    }

    private fun text(app: Context, l: EveningDigestLine): String {
        val r = app.resources
        val parts = buildList {
            l.usedMinutes?.let { add(duration(app, it)) }
            if (l.signals > 0) add(r.getQuantityString(R.plurals.sd_night_signals, l.signals, l.signals))
            if (l.requests > 0) add(r.getQuantityString(R.plurals.sd_night_requests, l.requests, l.requests))
            if (l.nothingHappened) add(app.getString(R.string.sd_evening_quiet))
        }
        return app.getString(R.string.sd_evening_line, l.child, parts.joinToString(", "))
    }

    private fun duration(app: Context, minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> app.getString(R.string.duration_m, m)
            m == 0 -> app.getString(R.string.duration_h, h)
            else -> app.getString(R.string.duration_hm, h, m)
        }
    }

    private fun post(app: Context, id: Int, title: String, body: String, destination: String) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, app.getString(R.string.sd_channel_digest), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            app, id,
            Intent(app, MainActivity::class.java).putExtra(SyncNotifications.EXTRA_DESTINATION, destination)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        NotificationManagerCompat.from(app).notify(
            id,
            NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.sf_ic_chat)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }
}

class QuietFlushWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        runCatching { ParentDigests.flushNight(applicationContext) }
        return Result.success()
    }
}

class EveningDigestWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        runCatching { ParentDigests.postEvening(applicationContext) }
        return Result.success()
    }
}
