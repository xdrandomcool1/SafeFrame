package com.childsafety.engine.metrics

/**
 * 3.4.0 (#2): where an analysed frame spends its time, per stage, before anything is optimized.
 *
 * Every stage keeps its last [WINDOW] durations (nanoseconds) in a fixed primitive ring, so a
 * sample costs two `System.nanoTime` reads at the call site and one array write here: nothing is
 * allocated per frame. The p50/p90 are computed once per [PerformanceMonitor] log window into a
 * reused scratch array and appended to the `[PerfMetrics]` line (the only log kind allowed).
 *
 * Writers: the capture thread ([COPY]), the analysis lane (pack, run, post, overlay) and the main
 * thread ([UI]). Each call holds this object's monitor for a few array writes; uncontended in
 * practice, and it keeps the display values consistent. Only the live screen is timed: a Proof
 * Room photo never records a sample.
 */
class StageTimes {

    companion object {
        /** ImageReader plane into the pooled frame bitmap (`ScreenFrameProcessor.copyImageToBitmap`). */
        const val COPY = 0
        /** Tile scale + `getPixels` + CHW float pack, lane 0 / lane 1 (`PreciseSpatialDetector.packTile`). */
        const val PACK0 = 1
        const val PACK1 = 2
        /** ONNX Runtime `run`, lane 0 / lane 1 (`ModelRuntime.runLane`). */
        const val RUN0 = 3
        const val RUN1 = 4
        /** Lane merge + NMS + mask rules + temporal confirm (detector) + plate memory (cascade). */
        const val POST = 5
        /** Policy evaluation + the overlay update call on the analysis lane (debounce, dispatch). */
        const val OVERLAY = 6
        /** The plate layout the overlay posts to the main thread (`applyMasksOnMainThread`). */
        const val UI = 7
        const val STAGES = 8

        /** Samples kept per stage; the time span depends on the frame and grid-slot rate. */
        const val WINDOW = 64

        /** Fewer samples than this and a stage reports no percentile (-1). */
        const val MIN_SAMPLES = 5

        /** Short labels of the log line, in stage order. */
        val LABELS = arrayOf("Másol", "Pakol0", "Pakol1", "ORT0", "ORT1", "Utó", "Overlay", "UI")

        /** The live screen's timings (one process, one capture). */
        val live = StageTimes()
    }

    private val ring = LongArray(STAGES * WINDOW)
    private val head = IntArray(STAGES)
    private val count = IntArray(STAGES)
    private val scratch = LongArray(WINDOW)

    /** Records one [nanos] duration for [stage]; a negative value (clock oddity) counts as 0. */
    @Synchronized
    fun record(stage: Int, nanos: Long) {
        if (stage < 0 || stage >= STAGES) return
        val h = head[stage]
        ring[stage * WINDOW + h] = if (nanos < 0L) 0L else nanos
        head[stage] = if (h + 1 == WINDOW) 0 else h + 1
        if (count[stage] < WINDOW) count[stage]++
    }

    /** Samples currently held for [stage] (at most [WINDOW]). */
    @Synchronized
    fun samples(stage: Int): Int = count[stage]

    /**
     * The [percent] percentile (nearest rank, the same rule as the latency p90) of [stage] in
     * nanoseconds, or -1 with fewer than [MIN_SAMPLES] samples. No allocation.
     */
    @Synchronized
    fun percentileNanos(stage: Int, percent: Int): Long {
        val n = count[stage]
        if (n < MIN_SAMPLES) return -1L
        System.arraycopy(ring, stage * WINDOW, scratch, 0, n)
        java.util.Arrays.sort(scratch, 0, n)
        return scratch[((n - 1) * percent.coerceIn(0, 100)) / 100]
    }

    /**
     * The log segment: `Szakasz p50/p90 ms: Másol 2.1/3.4, Pakol0 4.0/5.2, ...`. A stage without
     * enough samples (the second lane on a one-tile screen, the UI on a clean screen) shows `-`.
     * Called once per log window, never per frame.
     */
    fun formatSegment(): String {
        val sb = StringBuilder(160)
        sb.append("Szakasz p50/p90 ms: ")
        for (s in 0 until STAGES) {
            if (s > 0) sb.append(", ")
            sb.append(LABELS[s]).append(' ')
            val p50 = percentileNanos(s, 50)
            val p90 = percentileNanos(s, 90)
            if (p50 < 0L || p90 < 0L) sb.append('-') else sb.append(ms(p50)).append('/').append(ms(p90))
        }
        return sb.toString()
    }

    /** Forgets every sample (a new capture session). */
    @Synchronized
    fun reset() {
        ring.fill(0L)
        head.fill(0)
        count.fill(0)
    }

    /** Nanoseconds as milliseconds with one decimal, rounded half up (`1_250_000` -> `1.3`). */
    private fun ms(nanos: Long): String {
        val tenths = (nanos + 50_000L) / 100_000L
        return "${tenths / 10}.${tenths % 10}"
    }
}
