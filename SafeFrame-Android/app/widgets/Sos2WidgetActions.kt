package com.childsafety.engine.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * SOS 2.0 (4.0): parent responds to an active SOS incident directly from the home-screen widget
 * (SEEN / CAN_GO / CANNOT_GO / GOING) without opening the app. Goes through the same
 * [FamilyActions.sosRespond] the in-app UI uses — same role check, same wire body, same dedup.
 *
 * This never sends a new SOS and never triggers the legacy 5-second alarm: it is a response to
 * an incident the child already opened. The child's own widget never offers this callback (the
 * child cannot respond to its own incident; [SosRules.canRespond] is parent-only).
 */
class Sos2RespondCallback : ActionCallback {

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT || !FamilySync.isPaired) return
        val incidentId = parameters[INCIDENT_ID] ?: return
        val responseName = parameters[RESPONSE] ?: return
        val response = SosResponse.entries.firstOrNull { it.name == responseName } ?: return
        val familyId = parameters[FAMILY_ID]
        withContext(Dispatchers.IO) {
            ParentAlertsWidget.runInChildScope(familyId) {
                FamilyActions.sosRespond(incidentId, response)
                FamilyStore.commitNow()
            }
        }
        SafeFrameWidget.updateAllNow(app)
        withContext(Dispatchers.IO) {
            runCatching { FamilySync.flushOnly() }
        }
    }

    companion object {
        val INCIDENT_ID = ActionParameters.Key<String>("sos_incident_id")
        val RESPONSE = ActionParameters.Key<String>("sos_response")
        val FAMILY_ID = ActionParameters.Key<String>("family_id")
    }
}

/**
 * SOS 2.0 (4.0): child resolves their own active incident from the widget ("Minden rendben").
 * Goes through [FamilyActions.sosResolve] — the same call the in-app UI makes. Only the child
 * role can resolve; a parent phone tapping this is a no-op.
 *
 * Resolving does NOT send another SOS and does NOT touch the legacy alarm path.
 */
class Sos2ResolveCallback : ActionCallback {

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.CHILD || !FamilySync.isPaired) return
        val incidentId = parameters[INCIDENT_ID] ?: return
        withContext(Dispatchers.IO) {
            FamilyActions.sosResolve(incidentId)
            FamilyStore.commitNow()
        }
        SafeFrameWidget.updateAllNow(app)
        withContext(Dispatchers.IO) {
            runCatching { FamilySync.flushOnly() }
        }
    }

    companion object {
        val INCIDENT_ID = ActionParameters.Key<String>("sos_incident_id")
    }
}
