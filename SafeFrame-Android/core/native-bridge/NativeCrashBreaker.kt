package com.childsafety.engine.nativebridge

/**
 * Where the [NativeCrashBreaker] keeps its marker between process runs. One short line of text;
 * the app keeps it in a file in no-backup storage (a restored backup must never carry another
 * phone's marker). [save] must be durable when it returns: the next native crash can come
 * milliseconds later. Implementations must not throw (a broken store reads as `null`).
 */
interface NativeCrashStore {
    /** The saved marker, or null when there is none or it cannot be read. */
    fun load(): String?

    /** Replaces the marker. */
    fun save(raw: String)
}

/**
 * 3.6.1: crash breaker for the Rust engine ([SafeFrameNative]).
 *
 * `catch_unwind` in `rust-core/src/jni_bridge.rs` turns a panic into a fallback answer, but a
 * SIGSEGV or an abort on an unsafe path kills the process. The child's protection then restarts
 * (sticky services, the watchdog, the next app start) and can crash again on the same path. This
 * breaker notices that and switches the native engine off, so every caller takes its Kotlin
 * fallback (the same results, only slower).
 *
 * **What counts as an unclean start** (the rule, evaluated once per process in [onProcessStart]):
 * 1. When the platform knows why the previous process ended ([PreviousExit], Android 11+
 *    `ApplicationExitInfo`, matched to the previous run by time): only a **native crash** counts;
 *    any other end (low memory, swipe-away, user stop, a Java crash, ANR, an update) breaks the
 *    chain and resets the count.
 * 2. When it does not know (Android 10, or no record newer than the previous run): the previous
 *    run counts only if it was **started but neither stopped cleanly nor alive for
 *    [STABLE_AFTER_MS]** (60 s). A crash loop dies within seconds of each start; the system
 *    killing a process it no longer needs (swipe-away, low memory) almost always comes much later,
 *    so it is not counted again and again. A long-lived run that is killed is never counted.
 *
 * [TRIP_AFTER] (2) consecutive unclean starts switch the engine off for [COOL_DOWN_MS] (24 h)
 * **or until the app's versionCode changes** (an update may carry the fix), whichever comes
 * first. A wall clock set back before the trip time also ends the cool-down (it must never become
 * "off forever"). While the engine is off nothing is counted (native code did not run).
 *
 * A marker that cannot be parsed is treated as no marker (engine on) and overwritten.
 *
 * Pure and deterministic: the clock and the store are injected; nothing here touches Android.
 * Not thread-safe; the app wraps it in one synchronized holder. Allocates only per call (a few
 * times per process run), never per frame.
 */
class NativeCrashBreaker(
    private val store: NativeCrashStore,
    private val clock: Clock,
    private val versionCode: Long
) {
    /** Wall-clock milliseconds (they must survive a reboot, so not elapsedRealtime). */
    fun interface Clock {
        fun nowMs(): Long
    }

    /** Why the previous process of the app ended, as far as the platform knows. */
    enum class PreviousExit {
        /** The platform recorded a native crash (SIGSEGV, SIGABRT, ...). */
        NATIVE_CRASH,
        /** The platform recorded any other end (low memory, user, Java crash, ANR, update, ...). */
        OTHER,
        /** No record that belongs to the previous run (Android 10, or the list was empty). */
        UNKNOWN
    }

    /** What [onProcessStart] decided. */
    data class Decision(
        /** The native engine must stay off for this process. */
        val disabled: Boolean,
        /** This start tripped the breaker (log it once). */
        val justTripped: Boolean,
        /** Consecutive unclean starts counted so far (0 after a trip or a clean run). */
        val unclean: Int,
        /** Wall-clock end of the cool-down, ms; 0 when the engine is on. */
        val disabledUntilMs: Long
    )

    /** The persisted state; also the unit of the tests. */
    data class Marker(
        /** A run started and was not stopped cleanly (yet). */
        val open: Boolean = false,
        /** The open run lived at least [STABLE_AFTER_MS]. */
        val stable: Boolean = false,
        /** Consecutive unclean starts. */
        val unclean: Int = 0,
        /** Wall-clock start of the open run, ms. */
        val startedAtMs: Long = 0L,
        /** Wall-clock trip time, ms; 0 = not tripped. */
        val disabledAtMs: Long = 0L,
        /** versionCode the trip happened on. */
        val disabledVersion: Long = 0L
    ) {
        fun encode(): String =
            "$FORMAT|${if (open) 1 else 0}|${if (stable) 1 else 0}|$unclean|$startedAtMs|$disabledAtMs|$disabledVersion"

        companion object {
            /** Null for anything that is not exactly a marker this code wrote. */
            fun decode(raw: String?): Marker? {
                if (raw == null) return null
                val p = raw.trim().split('|')
                if (p.size != 7 || p[0] != FORMAT) return null
                val open = p[1].toFlag() ?: return null
                val stable = p[2].toFlag() ?: return null
                val unclean = p[3].toIntOrNull()?.takeIf { it in 0..MAX_COUNT } ?: return null
                val startedAt = p[4].toLongOrNull()?.takeIf { it >= 0L } ?: return null
                val disabledAt = p[5].toLongOrNull()?.takeIf { it >= 0L } ?: return null
                val disabledVersion = p[6].toLongOrNull()?.takeIf { it >= 0L } ?: return null
                return Marker(open, stable, unclean, startedAt, disabledAt, disabledVersion)
            }

            private fun String.toFlag(): Boolean? = when (this) {
                "0" -> false
                "1" -> true
                else -> null
            }
        }
    }

    /** The marker as last read or written by this instance. */
    var marker: Marker = Marker()
        private set

    /**
     * Once per process, before anything uses the native engine: counts the previous run, decides
     * whether the engine stays on, and opens this run. [previousExitAtMs] is the platform's time
     * of [previousExit]; a record older than the previous run's start is about an earlier run and
     * reads as [PreviousExit.UNKNOWN].
     */
    fun onProcessStart(previousExit: PreviousExit, previousExitAtMs: Long = 0L): Decision {
        val now = clock.nowMs()
        val old = Marker.decode(store.load()) ?: Marker()
        val tripped = old.disabledAtMs > 0L
        val coolingDown = tripped && isCoolingDown(old, now)

        var unclean = when {
            // While off, native code did not run: nothing to count, and a fresh start afterwards.
            coolingDown || tripped -> 0
            else -> when (exitFor(old, previousExit, previousExitAtMs)) {
                PreviousExit.NATIVE_CRASH -> old.unclean + 1
                PreviousExit.OTHER -> 0
                PreviousExit.UNKNOWN -> if (old.open && !old.stable) old.unclean + 1 else 0
            }
        }.coerceAtMost(MAX_COUNT)

        var disabledAt = if (coolingDown) old.disabledAtMs else 0L
        var disabledVersion = if (coolingDown) old.disabledVersion else 0L
        var justTripped = false
        if (!coolingDown && unclean >= TRIP_AFTER) {
            disabledAt = now
            disabledVersion = versionCode
            justTripped = true
            unclean = 0
        }

        marker = Marker(
            open = true,
            stable = false,
            unclean = unclean,
            startedAtMs = now,
            disabledAtMs = disabledAt,
            disabledVersion = disabledVersion
        )
        store.save(marker.encode())
        val disabled = disabledAt > 0L
        return Decision(
            disabled = disabled,
            justTripped = justTripped,
            unclean = unclean,
            disabledUntilMs = if (disabled) disabledAt + COOL_DOWN_MS else 0L
        )
    }

    /**
     * The protection engine (capture pipeline) starts inside an already running process: a new
     * run opens (for the 60 s rule) without counting anything.
     */
    fun onEngineStart() {
        val now = clock.nowMs()
        marker = current().copy(open = true, stable = false, startedAtMs = now)
        store.save(marker.encode())
    }

    /** The open run has lived [STABLE_AFTER_MS]; idempotent. */
    fun onStable() {
        val m = current()
        if (!m.open || m.stable) return
        if (clock.nowMs() - m.startedAtMs < STABLE_AFTER_MS) return
        marker = m.copy(stable = true)
        store.save(marker.encode())
    }

    /** A clean stop (service stop, processor release): the run is closed and the chain broken. */
    fun onCleanStop() {
        val m = current()
        if (!m.open && m.unclean == 0) return
        marker = m.copy(open = false, stable = false, unclean = 0)
        store.save(marker.encode())
    }

    /** Whether a marker in [store] keeps the engine off right now (read only, nothing counted). */
    fun isDisabledNow(): Boolean {
        val m = Marker.decode(store.load()) ?: return false
        return m.disabledAtMs > 0L && isCoolingDown(m, clock.nowMs())
    }

    private fun current(): Marker = Marker.decode(store.load()) ?: marker

    private fun isCoolingDown(m: Marker, now: Long): Boolean =
        m.disabledVersion == versionCode && now >= m.disabledAtMs && now - m.disabledAtMs < COOL_DOWN_MS

    private fun exitFor(old: Marker, exit: PreviousExit, exitAtMs: Long): PreviousExit {
        if (exit == PreviousExit.UNKNOWN) return PreviousExit.UNKNOWN
        // A record from before the previous run started belongs to an earlier run.
        if (old.startedAtMs > 0L && exitAtMs < old.startedAtMs) return PreviousExit.UNKNOWN
        return exit
    }

    companion object {
        internal const val FORMAT = "ncb1"

        /** Consecutive unclean starts that switch the native engine off. */
        const val TRIP_AFTER = 2

        /** A run alive this long is not a crash-loop run (the fallback rule). */
        const val STABLE_AFTER_MS = 60_000L

        /** How long the engine stays off after a trip (unless the versionCode changes first). */
        const val COOL_DOWN_MS = 24L * 60L * 60L * 1000L

        /** Upper bound on the stored count (a corrupt huge number is refused, not trusted). */
        internal const val MAX_COUNT = 1_000
    }
}
