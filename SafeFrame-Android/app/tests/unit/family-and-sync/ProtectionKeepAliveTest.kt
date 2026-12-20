package com.childsafety.engine

import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.service.ProtectionKeepAlive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.7.10: Background persistence, child guard eligibility, and capture auto-prompt rules. */
class ProtectionKeepAliveTest {

    @Test
    fun childGuardRunsOnlyOnOnboardedChildDevice() {
        assertTrue(ProtectionKeepAlive.shouldRunChildGuard(onboarded = true, role = DeviceRole.CHILD))
        assertFalse(ProtectionKeepAlive.shouldRunChildGuard(onboarded = false, role = DeviceRole.CHILD))
        assertFalse(ProtectionKeepAlive.shouldRunChildGuard(onboarded = true, role = DeviceRole.PARENT))
        assertFalse(ProtectionKeepAlive.shouldRunChildGuard(onboarded = false, role = DeviceRole.PARENT))
    }

    @Test
    fun autoPromptRequiresWantedStoppedUnlockedAndOverlays() {
        val now = 1_000_000L
        assertTrue(
            ProtectionKeepAlive.shouldAutoPromptCapture(
                wanted = true,
                running = false,
                canDrawOverlays = true,
                interactive = true,
                keyguardLocked = false,
                nowMs = now,
                lastDeclinedAtMs = 0L
            )
        )
        assertFalse(
            ProtectionKeepAlive.shouldAutoPromptCapture(
                wanted = false,
                running = false,
                canDrawOverlays = true,
                interactive = true,
                keyguardLocked = false,
                nowMs = now,
                lastDeclinedAtMs = 0L
            )
        )
        assertFalse(
            ProtectionKeepAlive.shouldAutoPromptCapture(
                wanted = true,
                running = true,
                canDrawOverlays = true,
                interactive = true,
                keyguardLocked = false,
                nowMs = now,
                lastDeclinedAtMs = 0L
            )
        )
        assertFalse(
            ProtectionKeepAlive.shouldAutoPromptCapture(
                wanted = true,
                running = false,
                canDrawOverlays = false,
                interactive = true,
                keyguardLocked = false,
                nowMs = now,
                lastDeclinedAtMs = 0L
            )
        )
        assertFalse(
            ProtectionKeepAlive.shouldAutoPromptCapture(
                wanted = true,
                running = false,
                canDrawOverlays = true,
                interactive = false,
                keyguardLocked = false,
                nowMs = now,
                lastDeclinedAtMs = 0L
            )
        )
        assertFalse(
            ProtectionKeepAlive.shouldAutoPromptCapture(
                wanted = true,
                running = false,
                canDrawOverlays = true,
                interactive = true,
                keyguardLocked = true,
                nowMs = now,
                lastDeclinedAtMs = 0L
            )
        )
    }

    @Test
    fun autoPromptRespectsDeclineCooldownAndResumesAfterward() {
        val cooldown = ProtectionKeepAlive.AUTO_PROMPT_COOLDOWN_MS
        val declinedAt = 500_000L
        // Inside cooldown window: suppressed
        assertFalse(
            ProtectionKeepAlive.shouldAutoPromptCapture(
                wanted = true,
                running = false,
                canDrawOverlays = true,
                interactive = true,
                keyguardLocked = false,
                nowMs = declinedAt + cooldown - 1L,
                lastDeclinedAtMs = declinedAt,
                cooldownMs = cooldown
            )
        )
        // Once cooldown expires: allowed again
        assertTrue(
            ProtectionKeepAlive.shouldAutoPromptCapture(
                wanted = true,
                running = false,
                canDrawOverlays = true,
                interactive = true,
                keyguardLocked = false,
                nowMs = declinedAt + cooldown,
                lastDeclinedAtMs = declinedAt,
                cooldownMs = cooldown
            )
        )
    }
}
