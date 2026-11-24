package com.childsafety.engine.family

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import java.util.Calendar

data class AppUsage(val packageName: String, val label: String, val minutes: Int)

data class TodayUsage(val totalMinutes: Int, val apps: List<AppUsage>)

/** Screen time from UsageStatsManager. Reads only which app was in front and for how long. */
class UsageRepository(private val context: Context) {

    private val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    private val pm = context.packageManager

    fun hasAccess(): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun today(now: Long = System.currentTimeMillis()): TodayUsage {
        if (!hasAccess()) return TodayUsage(0, emptyList())
        val start = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val ignored = ignoredPackages()
        val perApp = HashMap<String, Long>()
        val events = usm.queryEvents(start, now)
        val event = UsageEvents.Event()
        var current: String? = null
        var since = start
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    current?.let { perApp.merge(it, event.timeStamp - since, Long::plus) }
                    current = event.packageName
                    since = event.timeStamp
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                    if (current != null && (event.eventType != UsageEvents.Event.ACTIVITY_PAUSED || event.packageName == current)) {
                        perApp.merge(current!!, event.timeStamp - since, Long::plus)
                        current = null
                    }
                }
            }
        }
        current?.let { perApp.merge(it, now - since, Long::plus) }
        val apps = perApp.filterKeys { it !in ignored }
            .map { (pkg, ms) -> AppUsage(pkg, label(pkg), (ms / 60_000L).toInt()) }
            .filter { it.minutes > 0 }
            .sortedByDescending { it.minutes }
        return TodayUsage(apps.sumOf { it.minutes }, apps)
    }

    /**
     * Minutes per day for the last [days] days, oldest first, today last (2.6.0, the parent's
     * weekly summary). Same counting as [today]; one events query over the whole window.
     */
    fun week(now: Long = System.currentTimeMillis(), days: Int = 7): List<Int> {
        if (!hasAccess()) return emptyList()
        val starts = LongArray(days + 1)
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -(days - 1))
        }
        for (i in 0 until days) { starts[i] = cal.timeInMillis; cal.add(Calendar.DAY_OF_YEAR, 1) }
        starts[days] = now
        val ignored = ignoredPackages()
        val ms = LongArray(days)
        fun credit(pkg: String, from: Long, to: Long) {
            if (pkg in ignored || to <= from) return
            for (d in 0 until days) {
                val a = maxOf(from, starts[d]); val b = minOf(to, starts[d + 1])
                if (b > a) ms[d] += b - a
            }
        }
        val events = usm.queryEvents(starts[0], now)
        val event = UsageEvents.Event()
        var current: String? = null
        var since = starts[0]
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    current?.let { credit(it, since, event.timeStamp) }
                    current = event.packageName
                    since = event.timeStamp
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                    val c = current
                    if (c != null && (event.eventType != UsageEvents.Event.ACTIVITY_PAUSED || event.packageName == c)) {
                        credit(c, since, event.timeStamp)
                        current = null
                    }
                }
            }
        }
        current?.let { credit(it, since, now) }
        return ms.map { (it / 60_000L).toInt() }
    }

    /** The app currently in front, from the last few minutes of events. */
    fun foregroundPackage(now: Long = System.currentTimeMillis()): String? {
        if (!hasAccess()) return null
        val events = usm.queryEvents(now - 5 * 60_000L, now)
        val event = UsageEvents.Event()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = event.packageName
        }
        return last
    }

    fun categoryOf(packageName: String): AppCategory? = try {
        when (pm.getApplicationInfo(packageName, 0).category) {
            ApplicationInfo.CATEGORY_GAME -> AppCategory.GAME
            ApplicationInfo.CATEGORY_SOCIAL -> AppCategory.SOCIAL
            ApplicationInfo.CATEGORY_VIDEO -> AppCategory.VIDEO
            ApplicationInfo.CATEGORY_AUDIO -> AppCategory.AUDIO
            ApplicationInfo.CATEGORY_NEWS -> AppCategory.NEWS
            ApplicationInfo.CATEGORY_IMAGE -> AppCategory.IMAGE
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> AppCategory.PRODUCTIVITY
            ApplicationInfo.CATEGORY_MAPS -> AppCategory.MAPS
            else -> null
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Apps a child can open from the launcher, for the "always allowed" picker. */
    fun launchableApps(): List<AppUsage> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != context.packageName }
            .map { AppUsage(it, label(it), 0) }
            .sortedBy { it.label.lowercase() }
    }

    /** Launcher, system UI, SafeFrame itself and the active keyboard never count or get blocked. */
    fun ignoredPackages(): Set<String> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION")
        val launchers = pm.queryIntentActivities(home, 0).map { it.activityInfo.packageName }
        return (launchers + listOf(context.packageName, "com.android.systemui", "android")).toSet()
    }

    fun label(packageName: String): String = try {
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }
}
