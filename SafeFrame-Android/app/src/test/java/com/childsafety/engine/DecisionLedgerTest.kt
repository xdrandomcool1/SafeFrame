package com.childsafety.engine

import com.childsafety.engine.ai.Explanation
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.telemetry.DecisionLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The Decision Ledger (2.10.0) is the parent-facing wall of every decision the live detector made
 * today: a ring of entries plus per-token counters, in memory only.
 *
 * **Never uploaded, by inspection of the API:** `DecisionLedger` has exactly the members below —
 * [DecisionLedger.record], [DecisionLedger.frame], [DecisionLedger.hasData],
 * [DecisionLedger.recent], [DecisionLedger.histogram], [DecisionLedger.totals],
 * [DecisionLedger.reset], the `Entry`/`Totals` data classes and private fields. There is no upload
 * method, no `FamilySync` reference, no HTTP client, no `SharedPreferences`, no file and no
 * serialisation anywhere in the file: the only outside call is `System.currentTimeMillis()` and
 * `TimeZone.getDefault().getOffset(...)` for the local-day rollover. Entries die with the process.
 * That cannot be asserted by a runtime test (a network call would simply be absent), so it is
 * recorded here: the guarantee is structural.
 *
 * Every test starts from [DecisionLedger.reset]; the ledger is a singleton and the tests share one
 * JVM. The local-day rollover compares the current local calendar day, so a reset inside a test
 * always pins "today" and no test depends on the wall clock's value.
 */
class DecisionLedgerTest {

    @Before
    fun clear() = DecisionLedger.reset()

    @Test
    fun noDataBeforeTheFirstDecision() {
        assertFalse(DecisionLedger.hasData())
        assertEquals(0, DecisionLedger.totals().decisions)
        assertEquals(0, DecisionLedger.totals().frames)
        assertTrue(DecisionLedger.recent().isEmpty())
        assertTrue(DecisionLedger.histogram().values.all { it == 0 })
    }

    @Test
    fun recordCountsTotalsAndTheHistogramBucket() {
        DecisionLedger.record(16, 0.90f, 0.05f, 1f, MaskRules.MASK)
        DecisionLedger.record(3, 0.80f, 0.04f, 0.90f, MaskRules.MASK)
        DecisionLedger.record(5, 0.70f, 0.05f, 0.05f, MaskRules.SKIP_SKIN)

        assertTrue(DecisionLedger.hasData())
        val totals = DecisionLedger.totals()
        assertEquals(3, totals.decisions)
        assertEquals(2, totals.masked)
        assertEquals(1, totals.skipped)
        // record() is a box, not a frame.
        assertEquals(0, totals.frames)

        val histogram = DecisionLedger.histogram()
        assertEquals(2, histogram["mask"])
        assertEquals(1, histogram["skin"])
        assertEquals(0, histogram["below"])
        assertEquals(0, histogram["size"])
        // The histogram has a bucket for every token, so the wall and the chart agree.
        assertEquals(Explanation.TOKENS.toSet(), histogram.keys)
    }

    @Test
    fun frameCountsAnalysedFramesOnly() {
        DecisionLedger.frame()
        DecisionLedger.frame()
        assertEquals(2, DecisionLedger.totals().frames)
        assertEquals(0, DecisionLedger.totals().decisions)
        assertFalse(DecisionLedger.hasData())
    }

    @Test
    fun entriesKeepEveryField() {
        DecisionLedger.record(14, 0.42f, 0.123f, 0.77f, MaskRules.SKIP_SIZE)
        val e = DecisionLedger.recent(1).single()
        assertEquals(14, e.classId)
        assertEquals(0.42f, e.score, 0f)
        assertEquals(0.123f, e.area, 0f)
        assertEquals(0.77f, e.skin, 0f)
        assertEquals(MaskRules.SKIP_SIZE, e.decision)
    }

    @Test
    fun recentIsNewestLastAndRespectsTheLimit() {
        for (cls in 3..7) DecisionLedger.record(cls, cls / 10f, 0.05f, 1f, MaskRules.MASK)

        val all = DecisionLedger.recent(10)
        assertEquals(5, all.size)
        assertEquals(listOf(3, 4, 5, 6, 7), all.map { it.classId })

        val two = DecisionLedger.recent(2)
        assertEquals(2, two.size)
        assertEquals(listOf(6, 7), two.map { it.classId })
        assertEquals(0.70f, two.last().score, 0f)

        assertTrue(DecisionLedger.recent(0).isEmpty())
        assertTrue(DecisionLedger.recent(-1).isEmpty())
    }

    @Test
    fun aFutureDecisionCodeIsStoredButNotCounted() {
        // Not a MaskRules constant, but inside the ring's signed-byte range: it must not corrupt
        // the per-token counters, yet the wall still shows the box (a code the UI cannot name yet
        // is better than a missing decision).
        DecisionLedger.record(16, 0.90f, 0.05f, 1f, 20)
        val totals = DecisionLedger.totals()
        assertEquals(0, totals.decisions)
        assertEquals(0, totals.masked)
        assertEquals(0, totals.skipped)
        assertFalse(DecisionLedger.hasData())
        assertEquals(20, DecisionLedger.recent(1).single().decision)
    }

    @Test
    fun theRingWrapsAndKeepsTheNewestEntries() {
        // The ring holds 4096 entries; record well past that.
        val n = 6000
        for (i in 0 until n) DecisionLedger.record(i % 18, i.toFloat(), 0.01f, 1f, MaskRules.MASK)

        val newest = DecisionLedger.recent(1).single()
        assertEquals("the newest entry survives the wrap", (n - 1).toFloat(), newest.score, 0f)
        assertEquals((n - 1) % 18, newest.classId)

        // The window is contiguous and in order, newest last.
        val window = DecisionLedger.recent(3).map { it.score }
        assertEquals(listOf((n - 3).toFloat(), (n - 2).toFloat(), (n - 1).toFloat()), window)
        assertEquals(10, DecisionLedger.recent(10).size)

        // The counters are not a ring: every decision of the day is counted.
        assertEquals(n, DecisionLedger.totals().decisions)
        assertEquals(n, DecisionLedger.histogram()["mask"])
    }

    @Test
    fun resetClearsTheLedger() {
        DecisionLedger.frame()
        DecisionLedger.record(16, 0.90f, 0.05f, 1f, MaskRules.MASK)
        DecisionLedger.record(5, 0.70f, 0.05f, 0.05f, MaskRules.SKIP_SKIN)

        DecisionLedger.reset()

        assertFalse(DecisionLedger.hasData())
        assertTrue(DecisionLedger.recent().isEmpty())
        assertEquals(0, DecisionLedger.totals().decisions)
        assertEquals(0, DecisionLedger.totals().frames)
        assertTrue(DecisionLedger.histogram().values.all { it == 0 })
    }
}
