package com.childsafety.engine

import com.childsafety.engine.ui.onboarding.OnboardingPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.15.0: the family PIN is set on the child's phone only; a half-finished 2.14.x setup resumes sanely. */
class OnboardingPlanTest {

    @Test
    fun onlyTheChildsPhoneSetsThePin() {
        val child = OnboardingPlan.steps(parent = false)
        val parent = OnboardingPlan.steps(parent = true)
        assertTrue(OnboardingPlan.PIN in child && OnboardingPlan.RECOVERY in child)
        assertFalse(OnboardingPlan.PIN in parent || OnboardingPlan.RECOVERY in parent)
        // The PIN comes after the permissions and before the end on the child's phone.
        assertTrue(child.indexOf(OnboardingPlan.PERMISSIONS) < child.indexOf(OnboardingPlan.PIN))
        assertEquals(OnboardingPlan.READY, child.last())
        assertEquals(OnboardingPlan.READY, parent.last())
    }

    @Test
    fun thePermissionsStepAndTheSummaryCountTheSameList() {
        // The step listed 8 rows on Android 13+, the summary counted to 7 (4.0.3).
        assertEquals(8, OnboardingPlan.permissions(parent = false, sdk = 34).size)
        assertEquals(7, OnboardingPlan.permissions(parent = false, sdk = 32).size)
        assertTrue(OnboardingPlan.SetupPermission.KEYBOARD_SELECTED in OnboardingPlan.permissions(parent = false, sdk = 34))
        assertEquals(listOf(OnboardingPlan.SetupPermission.NOTIFICATIONS), OnboardingPlan.permissions(parent = true, sdk = 34))
        assertTrue(OnboardingPlan.permissions(parent = true, sdk = 32).isEmpty())
    }

    @Test
    fun resumeAfterAnUpdateMidSetup() {
        // A parent who stopped at the 2.14.x PIN or recovery step has nothing left to set.
        assertEquals(OnboardingPlan.READY, OnboardingPlan.resume(OnboardingPlan.PIN, parent = true))
        assertEquals(OnboardingPlan.READY, OnboardingPlan.resume(OnboardingPlan.RECOVERY, parent = true))
        // The child's phone sets a fresh PIN (the recovery code is kept as a hash only).
        assertEquals(OnboardingPlan.PIN, OnboardingPlan.resume(OnboardingPlan.RECOVERY, parent = false))
        assertEquals(OnboardingPlan.PIN, OnboardingPlan.resume(OnboardingPlan.PIN, parent = false))
        assertEquals(OnboardingPlan.ROLE, OnboardingPlan.resume(OnboardingPlan.RESTORE, parent = true))
        assertEquals(OnboardingPlan.PERMISSIONS, OnboardingPlan.resume(OnboardingPlan.PERMISSIONS, parent = true))
        assertEquals(OnboardingPlan.WELCOME, OnboardingPlan.resume(null, parent = false))
        assertEquals(OnboardingPlan.WELCOME, OnboardingPlan.resume("SOMETHING_OLD", parent = false))
        // Every resumed step exists in that role's plan.
        for (stored in listOf(null, "PIN", "RECOVERY", "READY", "ROLE", "NAME", "PROMISE", "PERMISSIONS", "RESTORE", "x")) {
            for (parent in listOf(true, false)) {
                assertTrue(OnboardingPlan.resume(stored, parent) in OnboardingPlan.steps(parent))
            }
        }
    }
}
