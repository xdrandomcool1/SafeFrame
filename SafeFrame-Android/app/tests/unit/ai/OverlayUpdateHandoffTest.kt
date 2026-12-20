package com.childsafety.engine

import com.childsafety.engine.overlay.OverlayBarrierKind
import com.childsafety.engine.overlay.OverlayUpdate
import com.childsafety.engine.overlay.OverlayUpdateHandoff
import com.childsafety.engine.overlay.PlateSettle
import com.childsafety.engine.overlay.fullScreenDismissAllowed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayUpdateHandoffTest {
    private fun update(title: String?, sceneCut: Boolean = false) = OverlayUpdate().also {
        it.title = title
        it.sceneCut = sceneCut
    }

    @Test
    fun dequeuedOldApplyCannotConsumeFreshUpdateOrSurviveItsCleanupBarrier() {
        val handoff = OverlayUpdateHandoff()
        val out = OverlayUpdate()
        val oldGeneration = handoff.offer(update("old"))!!

        // The old message is dequeued but paused. clearAll() invalidates it and posts cleanup D;
        // a fresh update B is then posted behind D with the new generation.
        val cleanupGeneration = handoff.invalidate()
        val freshGeneration = handoff.offer(update("new"))!!
        val events = mutableListOf<String>()

        if (handoff.beginApply(oldGeneration, attached = true, out = out)) events += "old-apply"
        if (handoff.isCleanupCurrent(cleanupGeneration)) events += "cleanup"
        if (handoff.beginApply(freshGeneration, attached = true, out = out)) events += "fresh-apply"

        assertEquals(listOf("cleanup", "fresh-apply"), events)
        assertEquals("new", out.title)
        assertFalse(handoff.isCleanupCurrent(oldGeneration))
    }

    @Test
    fun fullScreenDismissKeepsSealedApplyBeforeItAndFreshCoverAfterIt() {
        val handoff = OverlayUpdateHandoff()
        val out = OverlayUpdate()
        val oldGeneration = handoff.offer(update("old-cover").also { it.fullScreen = true })!!

        // Original APPLY A keeps its queue position; dismiss D and fresh cover B use a new generation.
        val dismissGeneration = handoff.sealForFullScreenDismiss()
        val freshGeneration = handoff.offer(update("new-cover").also { it.fullScreen = true })!!
        val events = mutableListOf<String>()
        if (handoff.beginApply(oldGeneration, attached = true, out = out)) events += "old-cover"
        handoff.finishApply(oldGeneration)
        if (handoff.isCleanupCurrent(dismissGeneration)) events += "dismiss"
        if (handoff.beginApply(freshGeneration, attached = true, out = out)) events += "new-cover"

        assertEquals(listOf("old-cover", "dismiss", "new-cover"), events)
        assertTrue(out.fullScreen)
        assertEquals("new-cover", out.title)
        assertFalse(handoff.isCleanupCurrent(oldGeneration))
    }

    @Test
    fun fullScreenDismissPreservesOriginalOrdinaryApplyAndExpiryQueuePosition() {
        val handoff = OverlayUpdateHandoff()
        val out = OverlayUpdate()
        val oldGeneration = handoff.offer(update("plates"))!!
        val dismissGeneration = handoff.sealForFullScreenDismiss()
        assertTrue("a sealed apply still blocks a clean-frame skip", handoff.hasPendingOrApplying())
        val freshGeneration = handoff.offer(update("latest-plates"))!!
        assertNull("newer frames coalesce only into the post-dismiss apply",
            handoff.offer(update("newest-plates")))

        val events = mutableListOf<String>()
        if (handoff.beginApply(oldGeneration, attached = true, out = out)) events += "old-apply"
        assertEquals("plates", out.title)
        handoff.finishApply(oldGeneration)
        events += "expiry-at-its-original-position"
        if (handoff.isCleanupCurrent(dismissGeneration)) events += "dismiss"
        if (handoff.beginApply(freshGeneration, attached = true, out = out)) events += "fresh-apply"

        assertEquals(
            listOf("old-apply", "expiry-at-its-original-position", "dismiss", "fresh-apply"),
            events
        )
        assertEquals("newest-plates", out.title)
        assertFalse(out.fullScreen)
    }

    @Test
    fun fullCleanupSupersedesSealedDismissAndFreshApply() {
        val handoff = OverlayUpdateHandoff()
        val oldGeneration = handoff.offer(update("old"))!!
        val dismissGeneration = handoff.sealForFullScreenDismiss()
        val freshGeneration = handoff.offer(update("new"))!!
        val cleanupGeneration = handoff.invalidate()

        assertFalse(handoff.beginApply(oldGeneration, attached = true, out = OverlayUpdate()))
        assertFalse(handoff.beginApply(freshGeneration, attached = true, out = OverlayUpdate()))
        assertFalse(handoff.isCleanupCurrent(dismissGeneration))
        assertTrue(handoff.isCleanupCurrent(cleanupGeneration))
    }

    @Test
    fun weakerDismissCannotSupersedeFullCleanupOrEarlierDismiss() {
        assertTrue(fullScreenDismissAllowed(OverlayBarrierKind.NONE))
        assertFalse(fullScreenDismissAllowed(OverlayBarrierKind.FULL))
        assertFalse(fullScreenDismissAllowed(OverlayBarrierKind.FULL_SCREEN))
    }

    @Test
    fun applyAlreadyStartedIsFollowedByCleanupThenFreshUpdate() {
        val handoff = OverlayUpdateHandoff()
        val oldOut = OverlayUpdate()
        val freshOut = OverlayUpdate()
        val oldGeneration = handoff.offer(update("old"))!!
        assertTrue(handoff.beginApply(oldGeneration, attached = true, out = oldOut))

        val cleanupGeneration = handoff.invalidate()
        val freshGeneration = handoff.offer(update("new"))!!
        handoff.finishApply(oldGeneration)

        assertEquals("old", oldOut.title)
        assertTrue(handoff.isCleanupCurrent(cleanupGeneration))
        assertTrue(handoff.beginApply(freshGeneration, attached = true, out = freshOut))
        assertEquals("new", freshOut.title)
    }

    @Test
    fun staleCleanupCannotRemoveNewerGeneration() {
        val handoff = OverlayUpdateHandoff()
        handoff.offer(update("old"))
        val oldCleanup = handoff.invalidate()
        val currentCleanup = handoff.invalidate()
        val freshGeneration = handoff.offer(update("new"))!!

        assertFalse(handoff.isCleanupCurrent(oldCleanup))
        assertTrue(handoff.isCleanupCurrent(currentCleanup))
        assertTrue(handoff.beginApply(freshGeneration, attached = true, out = OverlayUpdate()))
    }

    @Test
    fun sceneCutAccumulatesAcrossCoalescedUpdates() {
        val handoff = OverlayUpdateHandoff()
        val generation = handoff.offer(update("cut", sceneCut = true))!!
        assertNull(handoff.offer(update("latest", sceneCut = false)))

        val out = OverlayUpdate()
        assertTrue(handoff.beginApply(generation, attached = true, out = out))
        assertEquals("latest", out.title)
        assertTrue("the earlier cut must not be overwritten by a later non-cut frame", out.sceneCut)
    }

    @Test
    fun cleanUpdatePostedDuringApplySurvivesFinish() {
        val handoff = OverlayUpdateHandoff()
        val firstOut = OverlayUpdate()
        val cleanOut = OverlayUpdate()
        val firstGeneration = handoff.offer(update("visible"))!!
        assertTrue(handoff.beginApply(firstGeneration, attached = true, out = firstOut))

        val cleanGeneration = handoff.offer(update(null))!!
        handoff.finishApply(firstGeneration)

        assertTrue(handoff.beginApply(cleanGeneration, attached = true, out = cleanOut))
        assertNull(cleanOut.title)
        assertTrue(cleanOut.masks.isEmpty())
        assertFalse(cleanOut.fullScreen)
    }

    @Test
    fun failedPostCanBeRetriedWithoutStalePostedFlag() {
        val handoff = OverlayUpdateHandoff()
        val generation = handoff.offer(update("first"))!!
        handoff.postFailed(generation)
        assertFalse(handoff.hasPendingOrApplying())

        val retryGeneration = handoff.offer(update("retry"))!!
        val out = OverlayUpdate()
        assertTrue(handoff.beginApply(retryGeneration, attached = true, out = out))
        assertEquals("retry", out.title)
    }

    @Test
    fun expiryCallbackRearmsForRefreshedSurvivor() {
        // Empty pass at t=0 scheduled t=390; unchanged pass refreshed lastSeen to t=16.
        // At t=100 the old callback is early, so the next delay must use the refreshed deadline.
        assertEquals(306L, PlateSettle.expiryDelayMs(100L, 16L, 350L, 40L))
        assertEquals(0L, PlateSettle.expiryDelayMs(1_000L, 16L, 350L, 40L))
        assertTrue("a first apply must arm expiry", PlateSettle.shouldArmExpiry(false, Long.MAX_VALUE, 390L))
        assertFalse("an already-earlier callback stays armed", PlateSettle.shouldArmExpiry(true, 390L, 406L))
        assertTrue("a later callback moves earlier", PlateSettle.shouldArmExpiry(true, 500L, 406L))
    }
}
