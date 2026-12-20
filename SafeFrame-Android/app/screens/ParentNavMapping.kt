package com.childsafety.engine.ui

/**
 * 4.0.0: the parent tab bar is exactly **Ma · Térkép · Beállítások** (TODAY, LOCATION, SETTINGS).
 * The old top-level LIMITS tab is gone; limits, AI protection and always-allowed apps live in
 * Settings under the "Szabályok" group. The child tabs are unchanged.
 *
 * This mapping is pure on purpose: every notification, widget, launcher-shortcut and deep-link
 * destination ([AppDestination]) must stay reachable, and the unit tests pin that contract here
 * instead of in Compose code.
 */
internal enum class NavTab { TODAY, LOCATION, SETTINGS, TRANSPARENCY }

internal object ParentNavMapping {
    /** Parent phone: three tabs, location labelled "Térkép" (R.string.tab_location). */
    val parentTabs: List<NavTab> = listOf(NavTab.TODAY, NavTab.LOCATION, NavTab.SETTINGS)

    /** Child phone: unchanged. */
    val childTabs: List<NavTab> = listOf(NavTab.TODAY, NavTab.TRANSPARENCY)

    fun tabsFor(isParent: Boolean): List<NavTab> = if (isParent) parentTabs else childTabs

    /**
     * Where a deep-link destination lands.
     *
     * [Resolution.tab] is the tab to select (null: no tab change), [Resolution.consumedHere] is
     * true when the root clears the pending target itself. False means the target stays pending
     * for the screen that consumes it: "Ma" consumes SIGNALS / DAY_SUMMARY on a parent phone,
     * the child's "Ma" consumes CHILD_TIME_REQUEST / CHILD_SOS on a child phone.
     */
    data class Resolution(val tab: NavTab?, val consumedHere: Boolean)

    fun resolve(destination: AppDestination, isParent: Boolean): Resolution = when (destination) {
        AppDestination.TODAY -> Resolution(NavTab.TODAY, consumedHere = true)
        AppDestination.LOCATION ->
            if (isParent) Resolution(NavTab.LOCATION, consumedHere = true) else Resolution(null, consumedHere = true)
        AppDestination.SIGNALS, AppDestination.DAY_SUMMARY ->
            if (isParent) Resolution(NavTab.TODAY, consumedHere = false) else Resolution(null, consumedHere = true)
        AppDestination.CHILD_TIME_REQUEST, AppDestination.CHILD_SOS ->
            if (isParent) Resolution(null, consumedHere = true) else Resolution(NavTab.TODAY, consumedHere = false)
        // 4.0 SOS 2.0: incident deep links select "Ma" and stay pending for TodayScreen, which
        // routes to the incident list / detail (the incidentId rides along in the Target).
        AppDestination.SOS_INCIDENT, AppDestination.SOS_INCIDENT_LIST ->
            if (isParent) Resolution(NavTab.TODAY, consumedHere = false) else Resolution(null, consumedHere = true)
    }
}
