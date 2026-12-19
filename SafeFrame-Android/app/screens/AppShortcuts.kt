package com.childsafety.engine.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.sync.SyncNotifications

/**
 * 3.7.6: launcher shortcuts (long-press the SafeFrame icon). Pure part: which shortcuts a role
 * gets and where each one leads. A child phone never shows parent shortcuts and the other way round.
 *
 * The child's "SOS" only opens the "Ma" screen's own SOS confirmation ("Küldés" / "Mégse"): a
 * shortcut never sends an SOS by itself.
 */
object AppShortcutPlan {
    /** Extra values of [SyncNotifications.EXTRA_DESTINATION] added in 3.7.6. */
    const val DEST_CHILD_TIME_REQUEST = "child_time_request"
    const val DEST_CHILD_SOS = "child_sos"
    const val DEST_DAY_SUMMARY = "day_summary"

    enum class Shortcut(val id: String, val destination: String, val shortLabel: Int, val longLabel: Int, val icon: Int) {
        CHILD_TIME("sf_child_time", DEST_CHILD_TIME_REQUEST, R.string.sd_sc_time_short, R.string.sd_sc_time_long, R.drawable.sf_shortcut_time),
        CHILD_SOS("sf_child_sos", DEST_CHILD_SOS, R.string.sd_sc_sos_short, R.string.sd_sc_sos_long, R.drawable.sf_shortcut_sos),
        PARENT_REQUESTS("sf_parent_requests", SyncNotifications.DEST_TODAY, R.string.sd_sc_requests_short, R.string.sd_sc_requests_long, R.drawable.sf_shortcut_requests),
        PARENT_LOCATION("sf_parent_location", SyncNotifications.DEST_LOCATION, R.string.sd_sc_location_short, R.string.sd_sc_location_long, R.drawable.sf_shortcut_location),
        PARENT_SIGNALS("sf_parent_signals", SyncNotifications.DEST_SIGNALS, R.string.sd_sc_signals_short, R.string.sd_sc_signals_long, R.drawable.sf_shortcut_signals)
    }

    /** Shortcuts for a phone; none before onboarding (the role is not decided yet). */
    fun forRole(onboarded: Boolean, isParent: Boolean): List<Shortcut> = when {
        !onboarded -> emptyList()
        isParent -> listOf(Shortcut.PARENT_REQUESTS, Shortcut.PARENT_LOCATION, Shortcut.PARENT_SIGNALS)
        else -> listOf(Shortcut.CHILD_TIME, Shortcut.CHILD_SOS)
    }

    /** The destination an extra names, for every value notifications, widgets and shortcuts use. */
    fun destinationFor(extra: String?): AppDestination? = when (extra) {
        SyncNotifications.DEST_TODAY -> AppDestination.TODAY
        SyncNotifications.DEST_LOCATION -> AppDestination.LOCATION
        SyncNotifications.DEST_SIGNALS -> AppDestination.SIGNALS
        DEST_CHILD_TIME_REQUEST -> AppDestination.CHILD_TIME_REQUEST
        DEST_CHILD_SOS -> AppDestination.CHILD_SOS
        DEST_DAY_SUMMARY -> AppDestination.DAY_SUMMARY
        else -> null
    }

    /**
     * The time sheet opens only when no time request is waiting: with one open, "Ma" already says
     * it is waiting, and a second request would only stack up on the parent's phone.
     */
    fun opensTimeSheet(state: FamilyState, now: Long): Boolean =
        state.requests.none { it.kind != RequestKind.PROTECTION_PAUSE && it.isOpen(now) }

    /** What is published: the shortcut ids in order and the launcher entry they hang on. */
    fun signature(shortcuts: List<Shortcut>, launcherAlias: String?): String =
        shortcuts.joinToString(",") { it.id } + "@" + (launcherAlias ?: "-")
}

/** Publishes [AppShortcutPlan] as dynamic shortcuts. Idempotent and cheap: called from [LauncherIcon.syncWidgets]. */
object AppShortcuts {
    @Volatile
    private var published: String? = null

    fun sync(context: Context, isParent: Boolean) {
        val app = context.applicationContext
        runCatching {
            val onboarded = FamilyStore.state.value.onboarded
            val wanted = AppShortcutPlan.forRole(onboarded, isParent)
            // Dynamic shortcuts hang on an enabled launcher entry. The icon switch (LauncherIcon)
            // disables the other alias, and the system drops shortcuts of a disabled one, so they
            // are always published on whichever alias is enabled right now and again after a switch.
            val alias = enabledAlias(app)
            val signature = AppShortcutPlan.signature(wanted, alias)
            if (published == signature) return
            val current = ShortcutManagerCompat.getDynamicShortcuts(app)
            val currentSignature = current.joinToString(",") { it.id } + "@" +
                (current.firstOrNull()?.activity?.className?.substringAfterLast('.') ?: "-")
            if (currentSignature == signature || (wanted.isEmpty() && current.isEmpty())) {
                published = signature
                return
            }
            if (wanted.isEmpty() || alias == null) {
                ShortcutManagerCompat.removeAllDynamicShortcuts(app)
            } else {
                val activity = ComponentName(app, "${app.packageName}.$alias")
                val infos = wanted.mapIndexed { rank, s ->
                    ShortcutInfoCompat.Builder(app, s.id)
                        .setShortLabel(app.getString(s.shortLabel))
                        .setLongLabel(app.getString(s.longLabel))
                        .setDisabledMessage(app.getString(R.string.sd_sc_disabled))
                        .setIcon(IconCompat.createWithResource(app, s.icon))
                        .setActivity(activity)
                        .setRank(rank)
                        .setIntent(
                            Intent(app, MainActivity::class.java)
                                .setAction(ACTION_SHORTCUT)
                                .putExtra(SyncNotifications.EXTRA_DESTINATION, s.destination)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        )
                        .build()
                }
                ShortcutManagerCompat.setDynamicShortcuts(app, infos)
            }
            published = signature
        }
    }

    /** The launcher alias currently enabled ("LauncherChild" / "LauncherParent"), or null. */
    private fun enabledAlias(context: Context): String? {
        val pm = context.packageManager
        fun on(name: String, defaultOn: Boolean): Boolean =
            when (pm.getComponentEnabledSetting(ComponentName(context, "${context.packageName}.$name"))) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
                else -> defaultOn
            }
        return when {
            on("LauncherParent", defaultOn = false) -> "LauncherParent"
            on("LauncherChild", defaultOn = true) -> "LauncherChild"
            else -> null
        }
    }

    const val ACTION_SHORTCUT = "com.childsafety.engine.SHORTCUT"
}
