package com.childsafety.engine.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.HouseholdScope
import com.childsafety.engine.family.SosResponse

/**
 * 4.0 (SOS 2.0): inline notification actions on the parent's SOS incident notification —
 * SEEN / CAN_GO / CANNOT_GO / GOING — answered without opening the app, from the lock screen or
 * the watch. Mirrors [RequestActionReceiver]: the receiver only validates and hands off to
 * [Sos2ActionWorker] via WorkManager, which survives the receiver's short lifetime and runs the
 * answer inside the correct [HouseholdScope] (several children, 2.18.0).
 *
 * The incident id travels as a string extra; the family id as [SyncNotifications.EXTRA_FAMILY].
 * An unknown or already-resolved incident is a no-op (the wire apply rules deduplicate anyway).
 */
class Sos2ActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val response = Sos2ActionRules.responseForAction(action) ?: return
        val incidentId = intent.getStringExtra(EXTRA_INCIDENT_ID) ?: return
        if (incidentId.isBlank()) return
        val familyId = intent.getStringExtra(SyncNotifications.EXTRA_FAMILY)
        // Dismiss the notification the action came from; the sync round posts the updated state.
        val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        if (notifId != 0) NotificationManagerCompat.from(context).cancel(notifId)
        val work = OneTimeWorkRequestBuilder<Sos2ActionWorker>()
            .setInputData(workDataOf(
                "incidentId" to incidentId,
                "response" to response.name,
                "family" to familyId
            ))
            .build()
        WorkManager.getInstance(context).enqueue(work)
    }

    companion object {
        const val ACTION_SEEN = "com.childsafety.engine.SOS2_SEEN"
        const val ACTION_CAN_GO = "com.childsafety.engine.SOS2_CAN_GO"
        const val ACTION_CANNOT_GO = "com.childsafety.engine.SOS2_CANNOT_GO"
        const val ACTION_GOING = "com.childsafety.engine.SOS2_GOING"
        const val EXTRA_INCIDENT_ID = "sf_sos2_incident"
        const val EXTRA_NOTIFICATION_ID = "sf_sos2_notif_id"
    }
}

/** Runs one inline SOS response inside the right family's [HouseholdScope]. */
class Sos2ActionWorker(context: Context, params: androidx.work.WorkerParameters) : androidx.work.Worker(context, params) {

    override fun doWork(): Result {
        FamilyStore.init(applicationContext)
        FamilySync.init(applicationContext)
        val incidentId = inputData.getString("incidentId") ?: return Result.success()
        val response = SosResponse.entries.firstOrNull { it.name == inputData.getString("response") }
            ?: return Result.success()
        val familyId = inputData.getString("family")
        val household = FamilySync.household()
        // Review finding D: fail closed on wrong/ambiguous family. Never send a response into
        // the wrong child's family.
        // - familyId provided but unknown (unpaired/removed since the notification was posted):
        //   no-op. The incident may not even exist in any current family.
        // - familyId missing with several families: no-op (ambiguous — which child?).
        // - familyId missing with exactly one family: safe to send there (single-child household;
        //   the notification was posted without EXTRA_FAMILY because many == false).
        val targetFamily = when {
            familyId != null -> {
                if (familyId !in household.familyIds) return Result.success() // unknown family: fail closed
                familyId
            }
            household.familyIds.size == 1 -> household.familyIds.first()
            else -> return Result.success() // ambiguous: several families, no family extra
        }
        val send = {
            FamilyActions.sosRespond(incidentId, response)
            // Flush at once: an SOS answer is time-critical, it must not wait for the next round.
            FamilySync.syncNow()
        }
        HouseholdScope.run(HouseholdScope.Scope(targetFamily, household.slotOf(targetFamily))) { send() }
        kotlinx.coroutines.runBlocking {
            com.childsafety.engine.widget.SafeFrameWidget.updateAllNow(applicationContext)
        }
        return Result.success()
    }
}

/**
 * Pure mapping from notification action strings to [SosResponse], Android-free for unit tests.
 * Unknown actions map to null (ignored, never guessed).
 */
object Sos2ActionRules {

    fun responseForAction(action: String?): SosResponse? = when (action) {
        Sos2ActionReceiver.ACTION_SEEN -> SosResponse.SEEN
        Sos2ActionReceiver.ACTION_CAN_GO -> SosResponse.CAN_GO
        Sos2ActionReceiver.ACTION_CANNOT_GO -> SosResponse.CANNOT_GO
        Sos2ActionReceiver.ACTION_GOING -> SosResponse.GOING
        else -> null
    }

    /** The action string for a response, for building the notification. */
    fun actionForResponse(response: SosResponse): String = when (response) {
        SosResponse.SEEN -> Sos2ActionReceiver.ACTION_SEEN
        SosResponse.CAN_GO -> Sos2ActionReceiver.ACTION_CAN_GO
        SosResponse.CANNOT_GO -> Sos2ActionReceiver.ACTION_CANNOT_GO
        SosResponse.GOING -> Sos2ActionReceiver.ACTION_GOING
    }
}
