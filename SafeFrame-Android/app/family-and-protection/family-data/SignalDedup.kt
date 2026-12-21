package com.childsafety.engine.family

/**
 * 4.0.8: the merge decision for [FamilyStore.recordSignal], pure so it is unit-tested.
 *
 * Repeats of the same category within [DEDUP_MS] used to merge unconditionally, so a second,
 * different risky message in the same category ("megverlek" deleted, then "kinyírlak", both
 * BULLYING/HIGH) never reached the parent as a new signal. Now a caller may pass a content-
 * derived dedup key (the keyboard passes the classified text's hash): a keyed signal merges only
 * into a recent signal with the SAME key — a different text is a new signal, the same text
 * re-submitted still merges. Keyless callers (the limit guard, DNS, uninstall protection) keep
 * the old category-only merge.
 *
 * The key never leaves the process: it is held in a process-local map in FamilyStore, never
 * stored in [SafetySignal], never persisted, never synced. The parent still sees category +
 * time + severity only.
 */
object SignalDedup {

    /** Repeats within this window merge (was SIGNAL_DEDUP_MS in FamilyStore). */
    const val DEDUP_MS = 10 * 60_000L

    /**
     * @param recentAtMs when the recent same-category signal was recorded.
     * @param nowMs now.
     * @param recentKey the dedup key of the most recent signal of this category (0 = keyless).
     * @param newKey the new signal's dedup key (0 = keyless caller).
     */
    fun merges(recentAtMs: Long, nowMs: Long, recentKey: Int, newKey: Int): Boolean {
        if (nowMs - recentAtMs >= DEDUP_MS) return false
        if (newKey == 0) return true
        return recentKey == newKey
    }
}
