package com.childsafety.engine.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.childsafety.engine.family.DeviceRole

/** Shows the child's or the parent's launcher icon (two activity-aliases, one enabled). */
object LauncherIcon {
    fun apply(context: Context, role: DeviceRole) {
        val pm = context.packageManager
        val parent = role == DeviceRole.PARENT
        set(pm, ComponentName(context, "${context.packageName}.LauncherParent"), parent, defaultOn = false)
        set(pm, ComponentName(context, "${context.packageName}.LauncherChild"), !parent, defaultOn = true)
        syncWidgets(context, parent)
    }

    /**
     * 3.7.3: Role-exclusive home-screen widgets:
     * - ParentAlertsWidget is disabled in the manifest by default and enabled strictly on
     *   onboarded parent phones so it never appears in a child phone's widget picker.
     * - ChildSosWidget and ChildTimeRequestWidget are enabled by default and disabled on
     *   onboarded parent phones so they never appear in a parent phone's widget picker.
     */
    fun syncWidgets(context: Context, isParent: Boolean) {
        val pm = context.packageManager
        set(
            pm,
            ComponentName(context, "com.childsafety.engine.widget.ParentAlertsWidgetReceiver"),
            isParent,
            defaultOn = false
        )
        // 3.7.6: the location and week widgets are parent-only too.
        set(
            pm,
            ComponentName(context, "com.childsafety.engine.widget.ParentLocationWidgetReceiver"),
            isParent,
            defaultOn = false
        )
        set(
            pm,
            ComponentName(context, "com.childsafety.engine.widget.ParentWeekWidgetReceiver"),
            isParent,
            defaultOn = false
        )
        set(
            pm,
            ComponentName(context, "com.childsafety.engine.widget.ChildSosWidgetReceiver"),
            !isParent,
            defaultOn = true
        )
        set(
            pm,
            ComponentName(context, "com.childsafety.engine.widget.ChildTimeRequestWidgetReceiver"),
            !isParent,
            defaultOn = true
        )
        // 3.7.6: the child's "Jó napok" streak and rest-time countdown widgets, child phones only.
        set(
            pm,
            ComponentName(context, "com.childsafety.engine.widget.ChildStreakWidgetReceiver"),
            !isParent,
            defaultOn = true
        )
        set(
            pm,
            ComponentName(context, "com.childsafety.engine.widget.ChildBedtimeWidgetReceiver"),
            !isParent,
            defaultOn = true
        )
        // 3.7.6: "Megérkeztem" / "Elindultam", child phones only.
        set(
            pm,
            ComponentName(context, "com.childsafety.engine.widget.ChildCheckInWidgetReceiver"),
            !isParent,
            defaultOn = true
        )
        // 3.7.6: launcher shortcuts follow the role (and the enabled icon alias); the parent's
        // quiet-hours morning summary and evening digest are (re-)armed once per process.
        com.childsafety.engine.ui.AppShortcuts.sync(context, isParent)
        if (isParent) com.childsafety.engine.sync.ParentDigests.ensureScheduled(context)
    }

    private fun set(pm: PackageManager, component: ComponentName, enabled: Boolean, defaultOn: Boolean) {
        val wanted = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        // The default state is what the manifest says; only touch it when it really changes.
        val current = pm.getComponentEnabledSetting(component)
        val effectiveOn = when (current) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            else -> defaultOn
        }
        if (effectiveOn != enabled) runCatching { pm.setComponentEnabledSetting(component, wanted, PackageManager.DONT_KILL_APP) }
    }
}
