package com.childsafety.engine.ui

import com.childsafety.engine.sync.SyncNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0.0: the parent tab bar is exactly Ma · Térkép · Beállítások, and every notification, widget,
 * launcher-shortcut and deep-link destination stays reachable with the LIMITS tab gone.
 */
class ParentNavMappingTest {

    @Test fun parentHasExactlyThreeTabs() {
        assertEquals(listOf(NavTab.TODAY, NavTab.LOCATION, NavTab.SETTINGS), ParentNavMapping.parentTabs)
        assertEquals(3, ParentNavMapping.parentTabs.size)
    }

    @Test fun childTabsAreUnchanged() {
        assertEquals(listOf(NavTab.TODAY, NavTab.TRANSPARENCY), ParentNavMapping.childTabs)
    }

    @Test fun parentDestinationsResolveToReachableTabs() {
        // TODAY and LOCATION select their tab and are consumed by the root.
        assertEquals(ParentNavMapping.Resolution(NavTab.TODAY, true), ParentNavMapping.resolve(AppDestination.TODAY, isParent = true))
        assertEquals(ParentNavMapping.Resolution(NavTab.LOCATION, true), ParentNavMapping.resolve(AppDestination.LOCATION, isParent = true))
        // SIGNALS and DAY_SUMMARY select "Ma" but stay pending for TodayScreen to consume.
        val signals = ParentNavMapping.resolve(AppDestination.SIGNALS, isParent = true)
        assertEquals(NavTab.TODAY, signals.tab)
        assertFalse(signals.consumedHere)
        val day = ParentNavMapping.resolve(AppDestination.DAY_SUMMARY, isParent = true)
        assertEquals(NavTab.TODAY, day.tab)
        assertFalse(day.consumedHere)
        // The child's own shortcuts mean nothing on a parent phone: cleared, no tab change.
        assertEquals(ParentNavMapping.Resolution(null, true), ParentNavMapping.resolve(AppDestination.CHILD_TIME_REQUEST, isParent = true))
        assertEquals(ParentNavMapping.Resolution(null, true), ParentNavMapping.resolve(AppDestination.CHILD_SOS, isParent = true))
        // 4.0 SOS 2.0: incident deep links select "Ma" and stay pending for TodayScreen (list/detail).
        val incident = ParentNavMapping.resolve(AppDestination.SOS_INCIDENT, isParent = true)
        assertEquals(NavTab.TODAY, incident.tab)
        assertFalse(incident.consumedHere)
        val incidentList = ParentNavMapping.resolve(AppDestination.SOS_INCIDENT_LIST, isParent = true)
        assertEquals(NavTab.TODAY, incidentList.tab)
        assertFalse(incidentList.consumedHere)
    }

    @Test fun childDestinationsResolveToReachableTabs() {
        assertEquals(ParentNavMapping.Resolution(NavTab.TODAY, true), ParentNavMapping.resolve(AppDestination.TODAY, isParent = false))
        // No location tab on a child phone: cleared without a tab change.
        assertEquals(ParentNavMapping.Resolution(null, true), ParentNavMapping.resolve(AppDestination.LOCATION, isParent = false))
        assertEquals(ParentNavMapping.Resolution(null, true), ParentNavMapping.resolve(AppDestination.SIGNALS, isParent = false))
        assertEquals(ParentNavMapping.Resolution(null, true), ParentNavMapping.resolve(AppDestination.DAY_SUMMARY, isParent = false))
        // 4.0 SOS 2.0: no incident surfaces on a child phone via deep link — cleared, no tab change.
        assertEquals(ParentNavMapping.Resolution(null, true), ParentNavMapping.resolve(AppDestination.SOS_INCIDENT, isParent = false))
        assertEquals(ParentNavMapping.Resolution(null, true), ParentNavMapping.resolve(AppDestination.SOS_INCIDENT_LIST, isParent = false))
        // The child's shortcuts select "Ma" and stay pending for ChildTodayScreen.
        val time = ParentNavMapping.resolve(AppDestination.CHILD_TIME_REQUEST, isParent = false)
        assertEquals(NavTab.TODAY, time.tab)
        assertFalse(time.consumedHere)
        val sos = ParentNavMapping.resolve(AppDestination.CHILD_SOS, isParent = false)
        assertEquals(NavTab.TODAY, sos.tab)
        assertFalse(sos.consumedHere)
    }

    @Test fun everyDestinationResolvedTabIsInTheRoleTabList() {
        AppDestination.entries.forEach { dest ->
            listOf(true, false).forEach { isParent ->
                val resolution = ParentNavMapping.resolve(dest, isParent)
                val tabs = ParentNavMapping.tabsFor(isParent)
                if (resolution.tab != null) assertTrue("$dest parent=$isParent", resolution.tab in tabs)
            }
        }
    }

    @Test fun everyShortcutDestinationStaysReachable() {
        AppShortcutPlan.forRole(onboarded = true, isParent = true).forEach { shortcut ->
            val dest = AppShortcutPlan.destinationFor(shortcut.destination)
            assertNotNull(shortcut.id, dest)
            val resolution = ParentNavMapping.resolve(dest!!, isParent = true)
            assertTrue(shortcut.id, resolution.tab == null || resolution.tab in ParentNavMapping.parentTabs)
        }
        AppShortcutPlan.forRole(onboarded = true, isParent = false).forEach { shortcut ->
            val dest = AppShortcutPlan.destinationFor(shortcut.destination)
            assertNotNull(shortcut.id, dest)
            val resolution = ParentNavMapping.resolve(dest!!, isParent = false)
            assertTrue(shortcut.id, resolution.tab == null || resolution.tab in ParentNavMapping.childTabs)
        }
    }

    @Test fun notificationDestinationExtrasStillMap() {
        // The EXTRA_DESTINATION values MainActivity reads must keep mapping to destinations.
        assertEquals(AppDestination.TODAY, AppShortcutPlan.destinationFor(SyncNotifications.DEST_TODAY))
        assertEquals(AppDestination.LOCATION, AppShortcutPlan.destinationFor(SyncNotifications.DEST_LOCATION))
        assertEquals(AppDestination.SIGNALS, AppShortcutPlan.destinationFor(SyncNotifications.DEST_SIGNALS))
        assertNull(AppShortcutPlan.destinationFor("removed_value"))
    }
}
