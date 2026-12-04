package com.childsafety.engine.sync

import android.content.Context
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.Household
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 2.18.0, parent phone: several children, one family each (docs/PAIRING_PROTOCOL.md §3
 * "Several children"). Ties the families ([FamilySync]) to the per-child documents
 * ([FamilyStore]); the screens only call this.
 */
object ParentHousehold {

    /** One child as the switcher shows it. */
    data class Child(val familyId: String, val slot: String, val name: String, val selected: Boolean)

    fun children(): List<Child> {
        val h = FamilySync.household()
        return h.familyIds.map { id ->
            val slot = h.slotOf(id)
            Child(id, slot, FamilyStore.stateOf(slot).childName, id == h.active)
        }
    }

    val isFull: Boolean get() = FamilySync.household().isFull

    /** Shows [familyId]'s child on every screen. */
    fun select(familyId: String) {
        val h = FamilySync.household()
        if (familyId in h.familyIds) FamilyStore.select(h.slotOf(familyId))
    }

    /**
     * A pairing finished (or a backup was restored). The first child is stored exactly like a
     * 2.17 pairing; another one gets its own document, starting from this phone's parent settings,
     * and becomes the selected child. The same child again only refreshes its key.
     */
    fun addChild(context: Context, secrets: FamilySecrets) {
        val h = FamilySync.household()
        when {
            h.familyIds.isEmpty() -> FamilySync.savePairing(secrets)
            secrets.familyId in h.familyIds -> {
                FamilySync.addFamily(secrets)
                select(secrets.familyId)
            }
            else -> {
                val template = FamilyStore.state.value
                FamilySync.addFamily(secrets)
                FamilyStore.createSlot(secrets.familyId, template)
                select(secrets.familyId)
                ParentAccount.backupNewFamily(context.applicationContext, secrets)
            }
        }
    }

    /**
     * Removes one child: on the relay first (the child and this phone leave that family; when
     * another parent is still in it, only this phone leaves), then here. The child's phone keeps
     * its last limits until it is unpaired there (fail closed). Throws when the relay could not be
     * reached, so nothing is forgotten locally that the relay still holds.
     */
    suspend fun removeChild(context: Context, familyId: String) = withContext(Dispatchers.IO) {
        val api = checkNotNull(FamilySync.api) { "no relay" }
        val me = FamilySync.identity.deviceId
        try {
            val members = api.family(familyId).getJSONArray("members")
            val rows = (0 until members.length()).map { members.getJSONObject(it) }
            val otherParent = rows.any { it.optString("role") == DeviceRole.PARENT.name && it.optString("deviceId") != me }
            if (!otherParent) {
                rows.filter { it.optString("role") == DeviceRole.CHILD.name }.forEach { api.removeMember(familyId, it.getString("deviceId")) }
            }
            api.removeMember(familyId, me)
        } catch (e: RelayException) {
            // 403/404: this phone is no longer in that family on the relay; forget it here too.
            if (e.status != 403 && e.status != 404) throw e
        }
        runCatching { if (ParentAccount.status.value.signedIn) api.deleteBackup(familyId) }
        FamilySync.forgetFamily(familyId)
        if (FamilySync.families.isEmpty()) ParentAccount.forgetSealingKey(context.applicationContext)
    }

    /** Storage slot of the selected child ([Household.PRIMARY_SLOT] with one child). */
    val selectedSlot: String get() = FamilyStore.selectedSlot

    /** A per-child preference key: the 2.17 name for the primary child, suffixed for the others. */
    fun key(base: String): String {
        val slot = com.childsafety.engine.family.HouseholdScope.get()?.slot ?: FamilyStore.selectedSlot
        return if (slot == Household.PRIMARY_SLOT) base else "$base@$slot"
    }
}
