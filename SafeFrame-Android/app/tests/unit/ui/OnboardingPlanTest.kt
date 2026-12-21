package com.childsafety.engine

import com.childsafety.engine.ui.onboarding.OnboardingPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Role-specific setup steps and safe resume after the 4.0.6 parent Google/profile change. */
class OnboardingPlanTest {

    @Test
    fun googleIsParentOnlyAndInitialNameIsGoneForBothRoles() {
        val child = OnboardingPlan.steps(parent = false)
        val parent = OnboardingPlan.steps(parent = true)
        assertEquals(
            listOf(
                OnboardingPlan.WELCOME, OnboardingPlan.ROLE, OnboardingPlan.PROMISE,
                OnboardingPlan.PERMISSIONS, OnboardingPlan.PIN, OnboardingPlan.RECOVERY, OnboardingPlan.READY
            ),
            child
        )
        assertEquals(
            listOf(
                OnboardingPlan.WELCOME, OnboardingPlan.ROLE, OnboardingPlan.GOOGLE,
                OnboardingPlan.PROMISE, OnboardingPlan.PERMISSIONS, OnboardingPlan.READY
            ),
            parent
        )
        assertFalse(OnboardingPlan.NAME in child || OnboardingPlan.NAME in parent)
        assertFalse(OnboardingPlan.GOOGLE in child)
        assertTrue(OnboardingPlan.PIN in child && OnboardingPlan.RECOVERY in child)
        assertFalse(OnboardingPlan.PIN in parent || OnboardingPlan.RECOVERY in parent)
    }

    @Test
    fun thePermissionsStepAndTheSummaryCountTheSameList() {
        assertEquals(8, OnboardingPlan.permissions(parent = false, sdk = 34).size)
        assertEquals(7, OnboardingPlan.permissions(parent = false, sdk = 32).size)
        assertTrue(OnboardingPlan.SetupPermission.KEYBOARD_SELECTED in OnboardingPlan.permissions(parent = false, sdk = 34))
        assertEquals(listOf(OnboardingPlan.SetupPermission.NOTIFICATIONS), OnboardingPlan.permissions(parent = true, sdk = 34))
        assertTrue(OnboardingPlan.permissions(parent = true, sdk = 32).isEmpty())
    }

    @Test
    fun childResumeSkipsLegacyNameAndGoogleSteps() {
        assertEquals(OnboardingPlan.PROMISE, OnboardingPlan.resume(OnboardingPlan.NAME, parent = false))
        assertEquals(OnboardingPlan.PROMISE, OnboardingPlan.resume(OnboardingPlan.GOOGLE, parent = false))
        assertEquals(OnboardingPlan.PIN, OnboardingPlan.resume(OnboardingPlan.RECOVERY, parent = false))
        assertEquals(OnboardingPlan.PIN, OnboardingPlan.resume(OnboardingPlan.PIN, parent = false))
        assertEquals(OnboardingPlan.WELCOME, OnboardingPlan.resume(null, parent = false))
        assertEquals(OnboardingPlan.WELCOME, OnboardingPlan.resume("SOMETHING_OLD", parent = false))
    }

    @Test
    fun parentResumePreservesTheDestinationAndGoogleCoversItUntilSignIn() {
        assertEquals(OnboardingPlan.PROMISE, OnboardingPlan.resume(OnboardingPlan.NAME, parent = true))
        assertEquals(OnboardingPlan.PROMISE, OnboardingPlan.resume(OnboardingPlan.GOOGLE, parent = true))
        assertEquals(OnboardingPlan.PROMISE, OnboardingPlan.resume(OnboardingPlan.PROMISE, parent = true))
        assertEquals(OnboardingPlan.PERMISSIONS, OnboardingPlan.resume(OnboardingPlan.PERMISSIONS, parent = true))
        assertEquals(OnboardingPlan.READY, OnboardingPlan.resume(OnboardingPlan.PIN, parent = true))
        assertEquals(OnboardingPlan.READY, OnboardingPlan.resume(OnboardingPlan.RECOVERY, parent = true))
        assertEquals(OnboardingPlan.READY, OnboardingPlan.resume(OnboardingPlan.READY, parent = true))
        assertEquals(OnboardingPlan.ROLE, OnboardingPlan.resume(OnboardingPlan.RESTORE, parent = true))
        assertEquals(OnboardingPlan.WELCOME, OnboardingPlan.resume(OnboardingPlan.WELCOME, parent = true))

        for (destination in listOf(OnboardingPlan.PROMISE, OnboardingPlan.PERMISSIONS, OnboardingPlan.READY)) {
            assertTrue("signed-out parent must be covered at $destination",
                OnboardingPlan.googleRequired(parent = true, googleSignedIn = false, step = destination))
            assertFalse("sign-in returns to the same $destination without rewriting it",
                OnboardingPlan.googleRequired(parent = true, googleSignedIn = true, step = destination))
        }
        for (step in listOf(OnboardingPlan.WELCOME, OnboardingPlan.ROLE, OnboardingPlan.GOOGLE, OnboardingPlan.RESTORE)) {
            assertFalse(OnboardingPlan.googleRequired(parent = true, googleSignedIn = false, step = step))
        }
        assertFalse(OnboardingPlan.googleRequired(parent = false, googleSignedIn = false, step = OnboardingPlan.PERMISSIONS))
    }

    @Test
    fun everyResumedStepExistsInThatRolesPlan() {
        val storedSteps = listOf(
            null, OnboardingPlan.WELCOME, OnboardingPlan.ROLE, OnboardingPlan.NAME,
            OnboardingPlan.GOOGLE, OnboardingPlan.PROMISE, OnboardingPlan.PERMISSIONS,
            OnboardingPlan.PIN, OnboardingPlan.RECOVERY, OnboardingPlan.READY,
            OnboardingPlan.RESTORE, "SOMETHING_OLD"
        )
        for (stored in storedSteps) {
            for (parent in listOf(true, false)) {
                val resumed = OnboardingPlan.resume(stored, parent)
                assertTrue("$stored/$parent -> $resumed", resumed in OnboardingPlan.steps(parent))
            }
        }
    }
}
