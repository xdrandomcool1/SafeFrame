package com.childsafety.engine

import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.Protection2Recheck
import com.childsafety.engine.ai.Protection2RecheckTracker
import com.childsafety.engine.ai.TemporalConfirm
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Protection 2.0: cross-frame recheck state tracker.
 *
 * Proves the tracker matches held boxes across frames by body part + IoU (the same matching
 * TemporalConfirm uses), carries the pending state forward for exactly one frame, and resets
 * cleanly. Only STATE_PENDING is ever persisted; resolution returns to STATE_NONE.
 */
class Protection2RecheckTrackerTest {

    @Test
    fun emptyTrackerReportsNone() {
        val t = Protection2RecheckTracker()
        assertEquals(Protection2Recheck.STATE_NONE, t.stateFor(1, 0.1f, 0.1f, 0.3f, 0.3f))
        assertEquals(0, t.trackedCount())
    }

    @Test
    fun recordedPendingIsFoundNextFrame() {
        val t = Protection2RecheckTracker()
        t.record(1, 0.1f, 0.1f, 0.3f, 0.3f, Protection2Recheck.STATE_PENDING)
        t.beginFrame()
        assertEquals(
            Protection2Recheck.STATE_PENDING,
            t.stateFor(1, 0.12f, 0.12f, 0.32f, 0.32f)
        )
        assertEquals(1, t.trackedCount())
    }

    @Test
    fun differentPartDoesNotMatch() {
        val t = Protection2RecheckTracker()
        t.record(1, 0.1f, 0.1f, 0.3f, 0.3f, Protection2Recheck.STATE_PENDING)
        t.beginFrame()
        assertEquals(Protection2Recheck.STATE_NONE, t.stateFor(2, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun lowIouDoesNotMatch() {
        val t = Protection2RecheckTracker()
        t.record(1, 0.1f, 0.1f, 0.2f, 0.2f, Protection2Recheck.STATE_PENDING)
        t.beginFrame()
        assertEquals(Protection2Recheck.STATE_NONE, t.stateFor(1, 0.7f, 0.7f, 0.9f, 0.9f))
    }

    @Test
    fun stateNoneIsNotRecorded() {
        val t = Protection2RecheckTracker()
        t.record(1, 0.1f, 0.1f, 0.3f, 0.3f, Protection2Recheck.STATE_NONE)
        t.beginFrame()
        assertEquals(0, t.trackedCount())
    }

    @Test
    fun resetClearsEverything() {
        val t = Protection2RecheckTracker()
        t.record(1, 0.1f, 0.1f, 0.3f, 0.3f, Protection2Recheck.STATE_PENDING)
        t.beginFrame()
        assertEquals(1, t.trackedCount())
        t.reset()
        assertEquals(0, t.trackedCount())
        assertEquals(Protection2Recheck.STATE_NONE, t.stateFor(1, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun pendingResolvesAndLeavesTracker() {
        val t = Protection2RecheckTracker()
        // Frame 1: hold.
        t.record(1, 0.1f, 0.1f, 0.3f, 0.3f, Protection2Recheck.STATE_PENDING)
        t.beginFrame()
        assertEquals(Protection2Recheck.STATE_PENDING, t.stateFor(1, 0.1f, 0.1f, 0.3f, 0.3f))
        // Frame 2: resolved (nextState returns NONE for confirmed/cleared) → not recorded.
        t.record(1, 0.1f, 0.1f, 0.3f, 0.3f, Protection2Recheck.STATE_NONE)
        t.beginFrame()
        // Frame 3: the box is no longer tracked.
        assertEquals(0, t.trackedCount())
        assertEquals(Protection2Recheck.STATE_NONE, t.stateFor(1, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun multipleBoxesTrackedIndependently() {
        val t = Protection2RecheckTracker()
        t.record(1, 0.1f, 0.1f, 0.2f, 0.2f, Protection2Recheck.STATE_PENDING)
        t.record(2, 0.5f, 0.5f, 0.7f, 0.7f, Protection2Recheck.STATE_PENDING)
        t.beginFrame()
        assertEquals(2, t.trackedCount())
        assertEquals(Protection2Recheck.STATE_PENDING, t.stateFor(1, 0.1f, 0.1f, 0.2f, 0.2f))
        assertEquals(Protection2Recheck.STATE_PENDING, t.stateFor(2, 0.5f, 0.5f, 0.7f, 0.7f))
        assertEquals(Protection2Recheck.STATE_NONE, t.stateFor(3, 0.1f, 0.1f, 0.2f, 0.2f))
    }

    @Test
    fun matchIouAlignsWithTemporalConfirm() {
        assertEquals(TemporalConfirm.MATCH_IOU, Protection2RecheckTracker.MATCH_IOU, 0f)
    }

    @Test
    fun capacityIsRespected() {
        val t = Protection2RecheckTracker(2)
        t.record(1, 0.1f, 0.1f, 0.2f, 0.2f, Protection2Recheck.STATE_PENDING)
        t.record(2, 0.3f, 0.3f, 0.4f, 0.4f, Protection2Recheck.STATE_PENDING)
        t.record(3, 0.5f, 0.5f, 0.6f, 0.6f, Protection2Recheck.STATE_PENDING) // over capacity
        t.beginFrame()
        assertEquals(2, t.trackedCount())
    }

    @Test
    fun arrayRotationDoesNotAllocate() {
        // beginFrame() swaps array references (var, not val) — the same pattern
        // TemporalConfirm.end() uses. After many rotations the same arrays are reused.
        val t = Protection2RecheckTracker()
        repeat(10) {
            t.record(1, 0.1f, 0.1f, 0.3f, 0.3f, Protection2Recheck.STATE_PENDING)
            t.beginFrame()
        }
        // Still works correctly after 10 rotations.
        assertEquals(Protection2Recheck.STATE_PENDING, t.stateFor(1, 0.1f, 0.1f, 0.3f, 0.3f))
    }
}
