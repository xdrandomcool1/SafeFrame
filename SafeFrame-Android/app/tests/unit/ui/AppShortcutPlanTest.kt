package com.childsafety.engine.ui

import com.childsafety.engine.sync.SyncNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.7.6: launcher shortcuts follow the role and land on the right screen. */
class AppShortcutPlanTest {

    @Test fun noShortcutsBeforeOnboarding() {
        assertTrue(AppShortcutPlan.forRole(onboarded = false, isParent = true).isEmpty())
        assertTrue(AppShortcutPlan.forRole(onboarded = false, isParent = false).isEmpty())
    }

    @Test fun childAndParentNeverShareShortcuts() {
        val child = AppShortcutPlan.forRole(onboarded = true, isParent = false)
        val parent = AppShortcutPlan.forRole(onboarded = true, isParent = true)
        assertEquals(listOf(AppShortcutPlan.Shortcut.CHILD_TIME, AppShortcutPlan.Shortcut.CHILD_SOS), child)
        assertEquals(3, parent.size)
        assertTrue(child.intersect(parent.toSet()).isEmpty())
    }

    @Test fun everyShortcutHasADestination() {
        AppShortcutPlan.Shortcut.entries.forEach {
            assertTrue(it.name, AppShortcutPlan.destinationFor(it.destination) != null)
        }
        assertEquals(AppDestination.CHILD_SOS, AppShortcutPlan.destinationFor(AppShortcutPlan.DEST_CHILD_SOS))
        assertEquals(AppDestination.SIGNALS, AppShortcutPlan.destinationFor(SyncNotifications.DEST_SIGNALS))
        assertNull(AppShortcutPlan.destinationFor("unknown"))
        assertNull(AppShortcutPlan.destinationFor(null))
    }

    @Test fun signatureChangesWithTheIconAlias() {
        val s = AppShortcutPlan.forRole(onboarded = true, isParent = true)
        assertTrue(AppShortcutPlan.signature(s, "LauncherParent") != AppShortcutPlan.signature(s, "LauncherChild"))
    }
}
