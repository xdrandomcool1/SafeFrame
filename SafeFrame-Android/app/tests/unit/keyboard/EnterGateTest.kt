package com.childsafety.engine

import com.childsafety.engine.keyboard.logic.EnterGate
import org.junit.Assert.assertEquals
import org.junit.Test

/** 4.0.8: the Enter gate — send actions and newlines are gated identically, off the main thread. */
class EnterGateTest {

    private val clean = EnterGate.Decision.COMMIT
    private val nudge = EnterGate.Decision.SHOW_NUDGE
    private val classify = EnterGate.Decision.CLASSIFY_FIRST

    @Test
    fun cleanFreshTextCommits() {
        assertEquals(clean, EnterGate.decide(false, 111, 111, acknowledged = false, nudgesEnabled = true, nudgeViewAvailable = true))
    }

    @Test
    fun riskyFreshTextShowsTheNudge() {
        assertEquals(nudge, EnterGate.decide(true, 111, 111, acknowledged = false, nudgesEnabled = true, nudgeViewAvailable = true))
    }

    @Test
    fun acknowledgedRiskyTextCommits() {
        // After "OK" the next Enter submits — for sends and newlines alike.
        assertEquals(clean, EnterGate.decide(true, 111, 111, acknowledged = true, nudgesEnabled = true, nudgeViewAvailable = true))
    }

    @Test
    fun nudgesOffCommits() {
        assertEquals(clean, EnterGate.decide(true, 111, 111, acknowledged = false, nudgesEnabled = false, nudgeViewAvailable = true))
    }

    @Test
    fun noNudgeViewCommitsButStillClassifies() {
        // Hardware keyboard (no input view): the old behaviour submitted; the signal is still
        // recorded by the classification itself.
        assertEquals(clean, EnterGate.decide(true, 111, 111, acknowledged = false, nudgesEnabled = true, nudgeViewAvailable = false))
    }

    @Test
    fun staleAssessmentClassifiesFirst() {
        // The assessment belongs to an older text (or none): never decide from it, never
        // classify on the main thread.
        assertEquals(classify, EnterGate.decide(false, 0, 111, acknowledged = false, nudgesEnabled = true, nudgeViewAvailable = true))
        assertEquals(classify, EnterGate.decide(false, 222, 111, acknowledged = false, nudgesEnabled = true, nudgeViewAvailable = true))
        assertEquals(classify, EnterGate.decide(true, 222, 111, acknowledged = false, nudgesEnabled = true, nudgeViewAvailable = true))
        // ...even when the stale assessment was risky and the new text may be clean.
        assertEquals(classify, EnterGate.decide(true, 222, 111, acknowledged = true, nudgesEnabled = true, nudgeViewAvailable = true))
    }
}
