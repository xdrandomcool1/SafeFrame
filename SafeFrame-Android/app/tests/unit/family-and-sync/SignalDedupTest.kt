package com.childsafety.engine

import com.childsafety.engine.family.SignalDedup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0.8: signal merge decisions. A different risky text in the same category is a NEW signal;
 * the same text re-submitted still merges; keyless callers keep the old category-only merge.
 */
class SignalDedupTest {

    private val now = 1_000_000L

    @Test
    fun sameTextRepeatedMerges() {
        assertTrue(SignalDedup.merges(now - 60_000L, now, recentKey = 42, newKey = 42))
    }

    @Test
    fun differentTextInSameCategoryIsANewSignal() {
        // "megverlek" deleted, then "kinyírlak" — both BULLYING/HIGH, different hashes.
        assertFalse(SignalDedup.merges(now - 60_000L, now, recentKey = 42, newKey = 77))
    }

    @Test
    fun outsideTheWindowNeverMerges() {
        assertFalse(SignalDedup.merges(now - SignalDedup.DEDUP_MS, now, recentKey = 42, newKey = 42))
        assertFalse(SignalDedup.merges(now - SignalDedup.DEDUP_MS - 1L, now, recentKey = 42, newKey = 77))
    }

    @Test
    fun keylessCallersKeepTheOldMerge() {
        // The limit guard, DNS, uninstall protection pass no key: category-only merge as before.
        assertTrue(SignalDedup.merges(now - 60_000L, now, recentKey = 0, newKey = 0))
        assertTrue(SignalDedup.merges(now - 60_000L, now, recentKey = 42, newKey = 0))
    }

    @Test
    fun keyedSignalAfterKeylessOneDoesNotMerge() {
        // A keyless signal of the category is not the same text: the keyboard's signal stands.
        assertFalse(SignalDedup.merges(now - 60_000L, now, recentKey = 0, newKey = 42))
    }
}
