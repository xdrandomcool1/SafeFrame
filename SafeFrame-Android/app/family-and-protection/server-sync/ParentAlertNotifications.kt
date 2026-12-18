package com.childsafety.engine.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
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
    /**
     * 2.10.1 / 3.7.1: the child's SOS has a channel of its own (`sos_v3`), at IMPORTANCE_HIGH with
     * our custom high-loudness alarm WAV on `USAGE_ALARM`, DND bypass, continuous vibration pattern
     * and lockscreen visibility — backing up [SosAlertPlayer]'s 5-second multi-stream alert.
     */
    const val CHANNEL_SOS = "sos_v3"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        runCatching { nm.deleteNotificationChannel("sos") }
        runCatching { nm.deleteNotificationChannel("sos_v2") }
        val sosSoundUri = Uri.parse("android.resource://${context.packageName}/${R.raw.sf_sos_alert}")
        val sosAudioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val sosChannel = NotificationChannel(
            CHANNEL_SOS,
            context.getString(R.string.sos101_channel),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            setSound(sosSoundUri, sosAudioAttrs)
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 5_000L)
            setBypassDnd(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannels(listOf(
            NotificationChannel(CHANNEL_REQUESTS, context.getString(R.string.channel_requests), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CHANNEL_SIGNALS, context.getString(R.string.channel_signals), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CHANNEL_SYSTEM, context.getString(R.string.channel_system), NotificationManager.IMPORTANCE_LOW),
            sosChannel
        ))
    }

    fun show(context: Context, effect: FamilyActions.Effect) {
        val name = FamilyStore.state.value.childName.ifBlank { context.getString(R.string.child_default_name) }
        // 2.18.0, several children: the notification says whose it is, opens that child and its
        // actions answer in that child's family (show() runs inside the sync round's scope).
        val household = FamilySync.household()
        val familyId = com.childsafety.engine.family.HouseholdScope.get()?.familyId ?: household.active
        val many = household.familyIds.size > 1
        val idBase = if (many) household.familyIds.indexOf(familyId).coerceAtLeast(0) * 10_000 else 0

        // 3.7.1: SOS posts the notification first (when allowed) and ALWAYS triggers the 5-second
        // multi-stream alarm (Alarm + Media + Notification + continuous vibration) afterwards so
        // the notification can never preempt the 5-second vibration or audio focus, and the alert
        // still sounds even when POST_NOTIFICATIONS was denied on Android 13+.
        if (effect is FamilyActions.Effect.NewSignal && effect.signal.category == SignalCategory.SOS) {
            createChannels(context)
            val location = FamilyStore.state.value.location
            val hasLocation = location != null && System.currentTimeMillis() - location.atMillis < SOS_LOCATION_MAX_AGE_MS
            val canNotify = android.os.Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (canNotify) {
                val open = PendingIntent.getActivity(
                    context, familyId?.hashCode() ?: 0,
                    Intent(context, MainActivity::class.java).apply { if (many && familyId != null) putExtra(EXTRA_FAMILY, familyId) },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                notifySos(context, NotificationManagerCompat.from(context), open, name, idBase)
            }
            SosAlertController.trigger(context, name, hasLocation, if (many) familyId else null)
            return
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33) return
        val open = PendingIntent.getActivity(
            context, familyId?.hashCode() ?: 0,
            Intent(context, MainActivity::class.java).apply { if (many && familyId != null) putExtra(EXTRA_FAMILY, familyId) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val nm = NotificationManagerCompat.from(context)
        when (effect) {
            is FamilyActions.Effect.NewRequest -> {
                val r = effect.request
                val n = if (r.isProtectionPause) {
                    val body = context.getString(R.string.notif_pause_request_body)
                    NotificationCompat.Builder(context, CHANNEL_REQUESTS)
                        .setSmallIcon(R.drawable.sf_ic_pause)
                        .setContentTitle(context.getString(R.string.notif_pause_request_title, name))
                        .setContentText(body)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setContentIntent(open)
                        .setAutoCancel(true)
                        .addAction(0, context.getString(R.string.pause_request_approve_short), action(context, r.id, ACTION_APPROVE, 0, familyId))
                        .addAction(0, context.getString(R.string.request_deny), action(context, r.id, ACTION_DENY, 0, familyId))
                        .extend(NotificationCompat.WearableExtender())
                        .build()
                } else {
                    val reason = r.reason?.let { context.getString(reasonRes(it)) }
                    val text = context.getString(R.string.notif_request_body, r.minutes) + (reason?.let { " · „$it”" } ?: "")
                    NotificationCompat.Builder(context, CHANNEL_REQUESTS)
                        .setSmallIcon(R.drawable.sf_ic_clock)
                        .setContentTitle(context.getString(R.string.notif_request_title, name))
                        .setContentText(text)
                        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setContentIntent(open)
                        .setAutoCancel(true)
                        .addAction(0, context.getString(R.string.request_approve), action(context, r.id, ACTION_APPROVE, r.minutes, familyId))
                        .addAction(0, context.getString(R.string.notif_plus15), action(context, r.id, ACTION_APPROVE, 15, familyId))
                        .addAction(0, context.getString(R.string.request_deny), action(context, r.id, ACTION_DENY, 0, familyId))
                        .extend(NotificationCompat.WearableExtender()) // the actions show on the watch too
                        .build()
                }
                nm.notify(r.id.toInt(), n)
            }
            is FamilyActions.Effect.NewSignal -> {
                val s = effect.signal
                // 2.7.0: quiet hours / only high. A muted signal still lands in the list, it just does not ring.
                val prefs = FamilyStore.state.value.notify
                val rings = prefs.rings(s.severity, com.childsafety.engine.family.LimitPolicy.minuteOfDay(System.currentTimeMillis()))
                if (!rings && prefs.onlyHigh) return
                val n = NotificationCompat.Builder(context, CHANNEL_SIGNALS)
                    .setSmallIcon(R.drawable.sf_ic_chat)
                    .setContentTitle(context.getString(R.string.notif_signal_title, context.getString(signalRes(s.category)), context.getString(severityRes(s.severity))))
                    .setContentText(context.getString(R.string.notif_signal_body))
                    .setPriority(if (s.severity == Severity.HIGH) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
                    .apply { if (many) setSubText(name) }
                    .setSilent(!rings)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify((s.atMillis % Int.MAX_VALUE).toInt(), n)
            }
            is FamilyActions.Effect.ChildBatteryLow -> {
                val n = NotificationCompat.Builder(context, CHANNEL_SYSTEM)
                    .setSmallIcon(R.drawable.ic_stat_safeframe)
                    .setContentTitle(context.getString(R.string.notif_battery_title, name))
                    .setContentText(context.getString(R.string.notif_battery_body, effect.pct))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify(7002 + idBase, n)
            }
            // 2.10.1: saved places (worked out on this phone from the position the child shares).
            // Calm and informative: the default priority, one notification even when two places
            // change at once.
            is FamilyActions.Effect.PlacesChanged -> {
                val lines = effect.entered.map { context.getString(R.string.places101_notif_arrived, name, it.name) } +
                    effect.left.map { context.getString(R.string.places101_notif_left, name, it.name) }
                if (lines.isEmpty()) return
                val n = NotificationCompat.Builder(context, CHANNEL_SIGNALS)
                    .setSmallIcon(R.drawable.ic_stat_safeframe)
                    .setContentTitle(lines.first())
                    .apply { if (lines.size > 1) setContentText(lines.drop(1).joinToString(" · ")) }
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify(7103 + idBase, n)
            }
            is FamilyActions.Effect.Answered -> {
                val body = when {
                    effect.kind == com.childsafety.engine.family.RequestKind.PROTECTION_PAUSE && effect.approved ->
                        context.getString(R.string.notif_pause_answer_yes)
                    effect.kind == com.childsafety.engine.family.RequestKind.PROTECTION_PAUSE ->
                        context.getString(R.string.child_pause_request_denied)
                    effect.approved -> context.getString(R.string.notif_answer_yes, effect.minutes)
                    else -> context.getString(R.string.child_request_denied)
                }
                val n = NotificationCompat.Builder(context, CHANNEL_SYSTEM)
                    .setSmallIcon(R.drawable.sf_ic_check)
                    .setContentTitle("SafeFrame")
                    .setContentText(body)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                nm.notify(7001, n)
            }
            else -> Unit
        }
    }

    /**
     * 2.10.1: the child pressed SOS. Its own channel at IMPORTANCE_HIGH, the loudest priority and
     * [NotificationCompat.CATEGORY_ALARM], so it comes through even when "Jelzések" is set to
     * silent or the phone is in a quiet period. The text stays calm; whether a fresh position is
     * already on this phone decides which of the two lines it says, so it never promises a map
     * that has nothing on it.
     */
    private fun notifySos(context: Context, nm: NotificationManagerCompat, open: PendingIntent, name: String, idBase: Int) {
        val location = FamilyStore.state.value.location
        val hasLocation = location != null && System.currentTimeMillis() - location.atMillis < SOS_LOCATION_MAX_AGE_MS
        val n = NotificationCompat.Builder(context, CHANNEL_SOS)
            .setSmallIcon(R.drawable.sf_ic_phone)
            .setContentTitle(context.getString(R.string.sos101_notif_title, name))
            .setContentText(context.getString(if (hasLocation) R.string.sos101_notif_body_location else R.string.sos101_notif_body))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(false)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(SOS_NOTIFICATION_ID + idBase, n)
    }

    private const val SOS_NOTIFICATION_ID = 7101

    /** A position older than this is not offered as "on the map" in the SOS notification. */
    private const val SOS_LOCATION_MAX_AGE_MS = 30 * 60_000L

    private fun action(context: Context, id: Long, action: String, minutes: Int, familyId: String?): PendingIntent {
        val intent = Intent(context, RequestActionReceiver::class.java)
            .setAction(action).putExtra(EXTRA_ID, id).putExtra(EXTRA_MINUTES, minutes)
            .apply { if (familyId != null) putExtra(EXTRA_FAMILY, familyId) }
        return PendingIntent.getBroadcast(context, (id + minutes + action.hashCode()).toInt(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun reasonRes(r: RequestReason) = when (r) {
        RequestReason.HOMEWORK -> R.string.reason_homework
        RequestReason.FINISH_GAME -> R.string.reason_finish_game
        RequestReason.TALKING -> R.string.reason_talking
        RequestReason.MUSIC_SPORT -> R.string.reason_music_sport
        RequestReason.READING -> R.string.reason_reading
        RequestReason.FAMILY -> R.string.reason_family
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
        // 2.10.1: the child's SOS, for a notification that goes out the generic way.
        SignalCategory.SOS -> R.string.sos101_signal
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
    /** 2.18.0: whose family a notification belongs to (several children). */
    const val EXTRA_FAMILY = "sf_family"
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
                "minutes" to intent.getIntExtra(SyncNotifications.EXTRA_MINUTES, 0),
                "family" to intent.getStringExtra(SyncNotifications.EXTRA_FAMILY)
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
        val answer = { FamilyActions.answer(inputData.getLong("id", 0L), inputData.getBoolean("approve", false), minutes.takeIf { it > 0 }) }
        // 2.18.0: answer in the family of the child who asked, whichever child the app shows.
        val familyId = inputData.getString("family")
        val household = FamilySync.household()
        if (familyId != null && familyId in household.familyIds) {
            com.childsafety.engine.family.HouseholdScope.run(com.childsafety.engine.family.HouseholdScope.Scope(familyId, household.slotOf(familyId))) { answer() }
        } else {
            answer()
        }
        return Result.success()
    }
}
