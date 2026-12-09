package com.childsafety.engine

import com.childsafety.engine.metrics.StageTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.4.0 (#2): per-stage frame timing for the `[PerfMetrics]` line. */
class StageTimesTest {

    private fun ms(v: Long) = v * 1_000_000L

    @Test
    fun noPercentileUntilEnoughSamples() {
        val t = StageTimes()
        repeat(StageTimes.MIN_SAMPLES - 1) { t.record(StageTimes.RUN0, ms(10)) }
        assertEquals(-1L, t.percentileNanos(StageTimes.RUN0, 50))
        t.record(StageTimes.RUN0, ms(10))
        assertEquals(ms(10), t.percentileNanos(StageTimes.RUN0, 50))
    }

    @Test
    fun nearestRankP50AndP90() {
        val t = StageTimes()
        // 1..10 ms in shuffled order: nearest rank on (n - 1) * p / 100, like the latency p90.
        for (v in longArrayOf(7, 3, 10, 1, 5, 9, 2, 8, 4, 6)) t.record(StageTimes.PACK0, ms(v))
        assertEquals(ms(5), t.percentileNanos(StageTimes.PACK0, 50))
        assertEquals(ms(9), t.percentileNanos(StageTimes.PACK0, 90))
    }

    @Test
    fun ringKeepsOnlyTheLastWindow() {
        val t = StageTimes()
        repeat(StageTimes.WINDOW) { t.record(StageTimes.COPY, ms(100)) }
        repeat(StageTimes.WINDOW) { t.record(StageTimes.COPY, ms(2)) }
        assertEquals(StageTimes.WINDOW, t.samples(StageTimes.COPY))
        assertEquals(ms(2), t.percentileNanos(StageTimes.COPY, 90))
    }

    @Test
    fun stagesAreIndependent() {
        val t = StageTimes()
        repeat(10) { t.record(StageTimes.RUN0, ms(40)) }
        repeat(10) { t.record(StageTimes.RUN1, ms(20)) }
        assertEquals(ms(40), t.percentileNanos(StageTimes.RUN0, 50))
        assertEquals(ms(20), t.percentileNanos(StageTimes.RUN1, 50))
        assertEquals(0, t.samples(StageTimes.POST))
    }

    @Test
    fun negativeAndOutOfRangeAreSafe() {
        val t = StageTimes()
        t.record(-1, ms(1))
        t.record(StageTimes.STAGES, ms(1))
        repeat(5) { t.record(StageTimes.POST, -5L) }
        assertEquals(0L, t.percentileNanos(StageTimes.POST, 90))
    }

    @Test
    fun segmentFormatsMillisecondsAndDashes() {
        val t = StageTimes()
        repeat(10) { t.record(StageTimes.COPY, 2_150_000L) }
        repeat(10) { t.record(StageTimes.RUN0, 31_040_000L) }
        val s = t.formatSegment()
        assertTrue(s, s.startsWith("Szakasz p50/p90 ms: Másol 2.2/2.2, Pakol0 -, Pakol1 -, ORT0 31.0/31.0"))
        assertTrue(s, s.endsWith("UI -"))
        for (label in StageTimes.LABELS) assertTrue(label, s.contains(label))
    }

    @Test
    fun resetForgetsEverything() {
        val t = StageTimes()
        repeat(10) { t.record(StageTimes.UI, ms(1)) }
        t.reset()
        assertEquals(0, t.samples(StageTimes.UI))
        assertEquals(-1L, t.percentileNanos(StageTimes.UI, 50))
    }

    /**
     * The hot path: recording a sample allocates nothing (no boxing, no growth). The unit tests
     * compile against android.jar, which has no java.lang.management: the JVM bean is reached by
     * reflection (its own boxing is a few bytes, far under the limit).
     */
    @Test
    fun recordAllocatesNothing() {
        val bean = try {
            Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        } catch (_: Throwable) { return }
        val api = try { Class.forName("com.sun.management.ThreadMXBean") } catch (_: Throwable) { return }
        if (!api.isInstance(bean)) return
        if (api.getMethod("isThreadAllocatedMemorySupported").invoke(bean) != true) return
        api.getMethod("setThreadAllocatedMemoryEnabled", java.lang.Boolean.TYPE).invoke(bean, true)
        val allocated = api.getMethod("getThreadAllocatedBytes", java.lang.Long.TYPE)
        val t = StageTimes()
        // Warm up (class init, JIT) before measuring.
        repeat(10_000) { t.record(it % StageTimes.STAGES, it.toLong()) }
        val id = Thread.currentThread().id
        val before = allocated.invoke(bean, id) as Long
        repeat(100_000) { t.record(it % StageTimes.STAGES, it.toLong()) }
        val after = allocated.invoke(bean, id) as Long
        // A per-call allocation would be >= 1.6 MB here; allow a little measurement noise.
        assertTrue("allocated ${after - before} bytes", after - before < 4_096L)
    }
}
