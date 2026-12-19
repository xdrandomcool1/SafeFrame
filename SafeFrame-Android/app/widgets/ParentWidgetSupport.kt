package com.childsafety.engine.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import com.childsafety.engine.MainActivity
import com.childsafety.engine.core.sync.Household
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.SyncNotifications

/** One child of the parent's household as the parent widgets read it. */
data class ParentChildRef(val familyId: String?, val slot: String, val state: FamilyState)

/** Household order, selection and per-widget choice for the parent widgets (reads memory only). */
object ParentWidgetChildren {

    fun all(): List<ParentChildRef> {
        val h = FamilySync.household()
        if (h.familyIds.isEmpty()) {
            val slot = FamilyStore.selectedSlot
            return listOf(ParentChildRef(null, slot, FamilyStore.state.value))
        }
        return h.familyIds.map { fid ->
            val slot = h.slotOf(fid)
            ParentChildRef(fid, slot, FamilyStore.stateOf(slot))
        }
    }

    fun familyIds(): List<String> = FamilySync.household().familyIds

    /** The one child [target] stands for ([WidgetChildTarget.AllChildren] = the selected child). */
    fun pick(target: WidgetChildTarget): ParentChildRef {
        val children = all()
        val h = FamilySync.household()
        val wanted = when (target) {
            is WidgetChildTarget.Child -> target.familyId ?: h.familyIds.firstOrNull()
            WidgetChildTarget.FollowSelected, WidgetChildTarget.AllChildren -> h.active
        }
        return children.firstOrNull { it.familyId == wanted } ?: children.first()
    }

    fun target(context: Context, appWidgetId: Int, allowAll: Boolean, default: WidgetChildDefault): WidgetChildTarget =
        ParentWidgetPrefs.choices(context).target(appWidgetId, familyIds(), allowAll, default)
}

/** SharedPreferences behind the parent widgets: the child choice per widget and the place stays. */
object ParentWidgetPrefs {
    private const val FILE = "safeframe_parent_widgets"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private class Backing(private val p: SharedPreferences) : WidgetChoiceBacking {
        override fun get(key: String): String? = p.getString(key, null)
        override fun put(key: String, value: String) { p.edit().putString(key, value).apply() }
        override fun remove(keys: Collection<String>) {
            val e = p.edit()
            keys.forEach { e.remove(it) }
            e.apply()
        }
        override fun keys(): Set<String> = p.all.keys
    }

    fun choices(context: Context): WidgetChildChoiceStore = WidgetChildChoiceStore(Backing(prefs(context)))

    private fun stayKey(familyId: String?): String = "stay_" + Household.safeName(familyId ?: "p")

    fun stay(context: Context, familyId: String?): PlaceStay? {
        val raw = prefs(context).getString(stayKey(familyId), null) ?: return null
        val parts = raw.split('|')
        if (parts.size != 3) return null
        val fixAt = parts[2].toLongOrNull() ?: return null
        return PlaceStay(parts[0], parts[1].toLongOrNull(), fixAt)
    }

    fun saveStay(context: Context, familyId: String?, stay: PlaceStay) {
        prefs(context).edit().putString(stayKey(familyId), "${stay.key}|${stay.since ?: ""}|${stay.lastFixAt}").apply()
    }

    private fun mapKey(familyId: String?): String = "map_" + Household.safeName(familyId ?: "p")

    fun mapStamp(context: Context, familyId: String?): WidgetMapStamp? {
        val parts = prefs(context).getString(mapKey(familyId), null)?.split('|') ?: return null
        if (parts.size != 4) return null
        return WidgetMapStamp(
            parts[0].toDoubleOrNull() ?: return null,
            parts[1].toDoubleOrNull() ?: return null,
            parts[2].toLongOrNull() ?: return null,
            parts[3] == "1"
        )
    }

    fun saveMapStamp(context: Context, familyId: String?, s: WidgetMapStamp) {
        prefs(context).edit().putString(mapKey(familyId), "${s.latitude}|${s.longitude}|${s.renderedAt}|${if (s.hadTiles) 1 else 0}").apply()
    }
}

/** Deep links from the parent widgets into the app (MainActivity → PendingNavigation). */
object ParentWidgetLinks {
    /** Opens the "Mai összefoglaló" page of "Ma" (AppDestination.DAY_SUMMARY). */
    const val DEST_DAY_SUMMARY = com.childsafety.engine.ui.AppShortcutPlan.DEST_DAY_SUMMARY

    fun intent(context: Context, destination: String, familyId: String?): Intent =
        Intent(context, MainActivity::class.java).apply {
            // A distinct action per destination and child, so the PendingIntents never merge.
            action = "com.childsafety.engine.PWIDGET_${destination}_${familyId ?: "p"}"
            if (familyId != null) putExtra(SyncNotifications.EXTRA_FAMILY, familyId)
            putExtra(SyncNotifications.EXTRA_DESTINATION, destination)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
}

/**
 * Work done before every parent-widget redraw ([SafeFrameWidget.updateAllNow], IO thread):
 * advances each child's [PlaceStay], forgets choices of widgets that are gone, and lets the map of
 * the wide location widget follow a real move (off this thread, see [ParentLocationMap]).
 */
object ParentWidgetRefresh {

    fun beforeRedraw(context: Context) {
        val app = context.applicationContext
        runCatching { updateStays(app) }
        runCatching { pruneChoices(app) }
        runCatching { ParentLocationMap.preload(app) }
        runCatching { ParentLocationMap.refreshAsync(app) }
    }

    fun updateStays(app: Context) {
        for (child in ParentWidgetChildren.all()) {
            val loc = child.state.location ?: continue
            val prev = ParentWidgetPrefs.stay(app, child.familyId)
            val next = PlaceStayTracker.update(prev, child.state.insidePlaces, loc.atMillis) ?: continue
            if (next != prev) ParentWidgetPrefs.saveStay(app, child.familyId, next)
        }
    }

    private fun pruneChoices(app: Context) {
        val mgr = AppWidgetManager.getInstance(app) ?: return
        val live = HashSet<Int>()
        for (cls in CONFIGURABLE_RECEIVERS) {
            mgr.getAppWidgetIds(ComponentName(app, cls)).forEach { live += it }
        }
        ParentWidgetPrefs.choices(app).retainOnly(live)
    }

    /** Widget ids of a receiver class (empty when none is on the home screen). */
    fun widgetIds(app: Context, receiver: Class<*>): IntArray =
        runCatching { AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, receiver)) }.getOrNull() ?: IntArray(0)

    val CONFIGURABLE_RECEIVERS: List<Class<*>> = listOf(
        ParentLocationWidgetReceiver::class.java,
        ParentWeekWidgetReceiver::class.java,
        ParentAlertsWidgetReceiver::class.java,
        SafeFrameWidgetReceiver::class.java
    )
}

/** Words for the parent widgets' times and durations. */
internal object ParentWidgetText {

    fun age(context: Context, age: RelativeAge): String = when (age) {
        RelativeAge.JustNow -> context.getString(com.childsafety.engine.R.string.pwidget_age_now)
        is RelativeAge.Minutes -> context.getString(com.childsafety.engine.R.string.pwidget_age_min, age.n)
        is RelativeAge.Hours -> context.getString(com.childsafety.engine.R.string.pwidget_age_hour, age.n)
        is RelativeAge.Days -> context.getString(com.childsafety.engine.R.string.pwidget_age_day, age.n)
    }

    fun since(context: Context, since: Long, now: Long): String {
        val clock = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(since))
        return when (SinceLabel.kind(since, now)) {
            SinceKind.TODAY -> context.getString(com.childsafety.engine.R.string.pwidget_since_today, clock)
            SinceKind.YESTERDAY -> context.getString(com.childsafety.engine.R.string.pwidget_since_yesterday, clock)
            SinceKind.EARLIER -> {
                val locale = context.resources.configuration.locales[0]
                val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd")
                context.getString(com.childsafety.engine.R.string.pwidget_since_earlier, java.text.SimpleDateFormat(pattern, locale).format(java.util.Date(since)))
            }
        }
    }

    fun minutes(context: Context, minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> context.getString(com.childsafety.engine.R.string.duration_m, m)
            m == 0 -> context.getString(com.childsafety.engine.R.string.duration_h, h)
            else -> context.getString(com.childsafety.engine.R.string.duration_hm, h, m)
        }
    }
}
