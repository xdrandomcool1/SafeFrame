package com.childsafety.engine.telemetry

import android.net.TrafficStats
import android.os.Process

/**
 * How many bytes this app's UID has moved over the network, straight from the platform counter
 * (2.10.0, Integrity screen).
 *
 * Why it exists: the privacy claim ("content never leaves the phone") is easy to say and hard to
 * check. `TrafficStats` is the phone's own accounting, not ours: it is the same number Settings →
 * Data usage shows, so it cannot be talked up by the app.
 *
 * What it really measures, and what it does not:
 * - the counter runs since the last boot, not since midnight, and covers every interface
 *   (Wi-Fi, mobile, VPN) for the whole UID;
 * - it counts bytes, never content: it cannot say *what* was sent, only how much;
 * - a device that cannot report the UID's traffic returns [TrafficStats.UNSUPPORTED] (-1). That is
 *   a real answer and is passed through as [UNMEASURABLE] – it is never turned into a zero, because
 *   "0 bytes" would be a claim the phone did not make.
 *
 * Reading is cheap (two binder-backed reads), but it is still I/O-shaped: call [sample] from a
 * coroutine, never from composition or a per-frame path.
 */
object EgressMeter {

    /** The platform's "cannot tell you" answer, kept as a value instead of an exception. */
    const val UNMEASURABLE = -1L

    /**
     * One reading of the UID's counters. [rxBytes] / [txBytes] are [UNMEASURABLE] (-1) when the
     * platform refuses or cannot report them; a genuine 0 means "nothing moved".
     */
    data class Sample(
        val rxBytes: Long,        // -1 when the platform cannot report it
        val txBytes: Long,
        val measuredAtMillis: Long
    )

    /** Reads TrafficStats for this app's UID. Cheap; call from a coroutine, not from composition. */
    fun sample(): Sample {
        val uid = Process.myUid()
        return Sample(
            rxBytes = read { TrafficStats.getUidRxBytes(uid) },
            txBytes = read { TrafficStats.getUidTxBytes(uid) },
            measuredAtMillis = System.currentTimeMillis()
        )
    }

    /**
     * Bytes moved since [baseline], or -1 when either side is unmeasurable.
     *
     * A counter that went *backwards* is also -1: the counters are cleared on reboot (and a few
     * vendor ROMs reset them on a network change), so a negative difference is not "-3 MB sent",
     * it is a counter we cannot compare across.
     */
    fun delta(baseline: Sample, now: Sample): Sample = Sample(
        rxBytes = difference(baseline.rxBytes, now.rxBytes),
        txBytes = difference(baseline.txBytes, now.txBytes),
        measuredAtMillis = now.measuredAtMillis
    )

    /** True when both directions were readable, i.e. the sample carries a real measurement. */
    fun isMeasurable(sample: Sample): Boolean = sample.rxBytes >= 0L && sample.txBytes >= 0L

    private fun read(block: () -> Long): Long = try {
        val value = block()
        if (value < 0L) UNMEASURABLE else value
    } catch (t: Throwable) {
        // SecurityException on ROMs that gate the UID counters, or a platform without them.
        UNMEASURABLE
    }

    private fun difference(before: Long, after: Long): Long =
        if (before < 0L || after < 0L || after < before) UNMEASURABLE else after - before
}
