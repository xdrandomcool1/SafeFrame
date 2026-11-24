package com.childsafety.engine.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory

/**
 * "Kérések", "Jelzések" and "Rendszer" channels. A request arrives as a heads-up notification with
 * "Mehet", "+15" and "Most nem" (Figma 10:241); the text is written here, after decryption.
 */
object SyncNotifications {
    const val CHANNEL_REQUESTS = "requests"
    const val CHANNEL_SIGNALS = "signals"
    const val CHANNEL_SYSTEM = "system"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(listOf(
            NotificationChannel(CHANNEL_REQUESTS, context.getString(R.string.channel_requests), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CHANNEL_SIGNALS, context.getString(R.string.channel_signals), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CHANNEL_SYSTEM, context.getString(R.string.channel_system), NotificationManager.IMPORTANCE_LOW)
        ))
    }

    fun show(context: Context, effect: FamilyActions.Effect) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33) return
        val name = FamilyStore.state.value.childName.ifBlank { context.getString(R.string.child_default_name) }
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val nm = NotificationManagerCompat.from(context)
        when (effect) {
            is FamilyActions.Effect.NewRequest -> {
                val r = effect.request
                val reason = r.reason?.let { context.getString(reasonRes(it)) }
                val text = context.getString(R.string.notif_request_body, r.minutes) + (reason?.let { " · „$it”" } ?: "")
                val n = NotificationCompat.Builder(context, CHANNEL_REQUESTS)
                    .setSmallIcon(R.drawable.sf_ic_clock)
                    .setContentTitle(context.getString(R.string.notif_request_title, name))
                    .setContentText(text)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .addAction(0, context.getString(R.string.request_approve), action(context, r.id, ACTION_APPROVE, r.minutes))
                    .addAction(0, context.getString(R.string.notif_plus15), action(context, r.id, ACTION_APPROVE, 15))
                    .addAction(0, context.getString(R.string.request_deny), action(context, r.id, ACTION_DENY, 0))
                    .extend(NotificationCompat.WearableExtender()) // the actions show on the watch too
                    .build()
                nm.notify(r.id.toInt(), n)
            }
            is FamilyActions.Effect.NewSignal -> {
                val s = effect.signal
                val n = NotificationCompat.Builder(context, CHANNEL_SIGNALS)
                    .setSmallIcon(R.drawable.sf_ic_chat)
                    .setContentTitle(context.getString(R.string.notif_signal_title, context.getString(signalRes(s.category)), context.getString(severityRes(s.severity))))
                    .setContentText(context.getString(R.string.notif_signal_body))
                    .setPriority(if (s.severity == Severity.HIGH) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify((s.atMillis % Int.MAX_VALUE).toInt(), n)
            }
            is FamilyActions.Effect.Answered -> {
                val n = NotificationCompat.Builder(context, CHANNEL_SYSTEM)
                    .setSmallIcon(R.drawable.sf_ic_check)
                    .setContentTitle("SafeFrame")
                    .setContentText(
                        if (effect.approved) context.getString(R.string.notif_answer_yes, effect.minutes)
                        else context.getString(R.string.child_request_denied)
                    )
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify(7001, n)
            }
            is FamilyActions.Effect.Sos -> {
                val n = NotificationCompat.Builder(context, CHANNEL_SIGNALS)
                    .setSmallIcon(R.drawable.sf_ic_chat)
                    .setContentTitle(context.getString(R.string.notif_sos_title, name))
                    .setContentText(
                        if (effect.location != null) context.getString(R.string.notif_sos_body_location)
                        else context.getString(R.string.notif_sos_body)
                    )
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .extend(NotificationCompat.WearableExtender())
                    .build()
                nm.notify(7101, n)
            }
            is FamilyActions.Effect.LowBattery -> {
                val n = NotificationCompat.Builder(context, CHANNEL_SYSTEM)
                    .setSmallIcon(R.drawable.ic_stat_safeframe)
                    .setContentTitle(context.getString(R.string.notif_battery_title, name, effect.pct))
                    .setContentText(context.getString(R.string.notif_battery_body))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify(7102, n)
            }
            is FamilyActions.Effect.PlacesChanged -> {
                val lines = effect.entered.map { context.getString(R.string.notif_place_arrived, name, it.name) } +
                    effect.left.map { context.getString(R.string.notif_place_left, name, it.name) }
                val n = NotificationCompat.Builder(context, CHANNEL_SIGNALS)
                    .setSmallIcon(R.drawable.ic_stat_safeframe)
                    .setContentTitle(lines.first())
                    .apply { if (lines.size > 1) setContentText(lines.drop(1).joinToString(" · ")) }
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify(7103, n)
            }
            else -> Unit
        }
    }

    /** Parent phone, Sunday evening (2.6.0): the week in one notification. Category and count only. */
    fun showWeekly(context: Context, summary: com.childsafety.engine.family.WeeklySummary) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33) return
        val name = FamilyStore.state.value.childName.ifBlank { context.getString(R.string.child_default_name) }
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val signals = summary.signals.values.sum()
        val text = context.getString(
            R.string.notif_week_body, summary.averageMinutes / 60, summary.averageMinutes % 60, summary.coveredImages, signals
        )
        val n = NotificationCompat.Builder(context, CHANNEL_SYSTEM)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(context.getString(R.string.notif_week_title, name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(7104, n)
    }

    private fun action(context: Context, id: Long, action: String, minutes: Int): PendingIntent {
        val intent = Intent(context, RequestActionReceiver::class.java)
            .setAction(action).putExtra(EXTRA_ID, id).putExtra(EXTRA_MINUTES, minutes)
        return PendingIntent.getBroadcast(context, (id + minutes + action.hashCode()).toInt(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun reasonRes(r: RequestReason) = when (r) {
        RequestReason.HOMEWORK -> R.string.reason_homework
        RequestReason.FINISH_GAME -> R.string.reason_finish_game
        RequestReason.TALKING -> R.string.reason_talking
        RequestReason.MUSIC_SPORT -> R.string.reason_music_sport
        RequestReason.READING -> R.string.reason_reading
        RequestReason.CHORES -> R.string.reason_chores
    }

    fun signalRes(c: SignalCategory) = when (c) {
        SignalCategory.BULLYING -> R.string.signal_bullying
        SignalCategory.GROOMING -> R.string.signal_grooming
        SignalCategory.PERSONAL_DATA -> R.string.signal_personal_data
        SignalCategory.SELF_HARM -> R.string.signal_self_harm
        SignalCategory.EXPLICIT_IMAGE -> R.string.signal_explicit_image
        SignalCategory.LIMIT_REACHED -> R.string.signal_limit_reached
        SignalCategory.PROTECTION_OFF -> R.string.signal_protection_off
        SignalCategory.SCREEN_PROTECTION_OFF -> R.string.signal_screen_protection_off
        SignalCategory.SOS -> R.string.signal_sos
    }

    fun severityRes(s: Severity) = when (s) {
        Severity.HIGH -> R.string.severity_short_high
        Severity.MEDIUM -> R.string.severity_short_medium
        Severity.LOW -> R.string.severity_short_low
    }

    const val ACTION_APPROVE = "com.childsafety.engine.APPROVE"
    const val ACTION_DENY = "com.childsafety.engine.DENY"
    const val EXTRA_ID = "id"
    const val EXTRA_MINUTES = "minutes"
}

/** Lock-screen / watch actions → WorkManager (survives the receiver's short lifetime). */
class RequestActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(SyncNotifications.EXTRA_ID, 0L)
        if (id == 0L) return
        NotificationManagerCompat.from(context).cancel(id.toInt())
        val work = OneTimeWorkRequestBuilder<AnswerWorker>()
            .setInputData(workDataOf(
                "id" to id,
                "approve" to (intent.action == SyncNotifications.ACTION_APPROVE),
                "minutes" to intent.getIntExtra(SyncNotifications.EXTRA_MINUTES, 0)
            ))
            .build()
        WorkManager.getInstance(context).enqueue(work)
    }
}

class AnswerWorker(context: Context, params: androidx.work.WorkerParameters) : androidx.work.Worker(context, params) {
    override fun doWork(): Result {
        FamilyStore.init(applicationContext)
        FamilySync.init(applicationContext)
        val minutes = inputData.getInt("minutes", 0)
        FamilyActions.answer(inputData.getLong("id", 0L), inputData.getBoolean("approve", false), minutes.takeIf { it > 0 })
        return Result.success()
    }
}
