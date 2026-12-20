package com.childsafety.engine.ui.parent

import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.SignalCategory

/**
 * 4.0.0: pure decisions behind the map-centric parent location screen ("Térkép"). Kept free of
 * Compose so the freshness, SOS-focus and saved-place rules are unit-tested.
 *
 * SOS focus rule: the child sends the position envelope before the SOS signal envelope (the
 * outbox is flushed in order), so the position the parent holds when the SOS is first observed
 * is the SOS-time pin. While that focus is captured for the active SOS, a newer fix never
 * silently replaces it on the map; the bottom card always shows the pin's own freshness.
 */
internal object LocationFocusLogic {
    /** A position older than this shows the stale warning (unchanged from 3.7.13). */
    const val STALE_AFTER_MS = 15 * 60_000L

    /** An SOS stays an attention item and a map focus for this long after it arrived. */
    const val SOS_ATTENTION_WINDOW_MS = 30 * 60_000L

    fun isStale(loc: ChildLocation, now: Long): Boolean = now - loc.atMillis > STALE_AFTER_MS

    /**
     * The newest SOS signal still inside the attention window, or null. [signals] is newest-first
     * (the store prepends), so the first match is the most recent SOS.
     */
    fun activeSosSignal(signals: List<SafetySignal>, now: Long): SafetySignal? =
        signals.firstOrNull {
            it.category == SignalCategory.SOS && now >= it.atMillis && now - it.atMillis <= SOS_ATTENTION_WINDOW_MS
        }

    /**
     * 4.0.2: which position the map centers on. Priority:
     * 1. the active SOS signal's own persisted fix ([SafetySignal.location], parsed and validated
     *    from the SOS signal body) — an old SOS fix lives on the signal and can never overwrite a
     *    newer current location;
     * 2. the position captured when the SOS was observed ([SosMapFocus]) — the fallback for old
     *    signals that carry no fix of their own;
     * 3. the current location — only a fallback, never a silent substitute while an SOS focus
     *    exists.
     */
    fun mapFocusLocation(current: ChildLocation?, activeSos: SafetySignal?, sosFocus: SosMapFocus.Focus?): ChildLocation? {
        if (activeSos != null) {
            activeSos.location?.let { return it }
            if (sosFocus != null && sosFocus.signalAtMillis == activeSos.atMillis && sosFocus.location != null) {
                return sosFocus.location
            }
        }
        return current
    }

    /** The saved place the child is currently inside (worked out on this phone), or null. */
    fun currentPlaceName(state: FamilyState): String? =
        state.places.firstOrNull { it.id in state.insidePlaces }?.name
}

/**
 * 4.0.0: the position the map focused on when an SOS was observed, held process-locally on the
 * parent phone. Never persisted, never sent anywhere: it only stops a newer fix from dragging
 * the map away from the SOS pin while that SOS is the attention item.
 */
internal object SosMapFocus {
    data class Focus(val signalAtMillis: Long, val location: ChildLocation?)

    @Volatile
    private var current: Focus? = null

    val focus: Focus? get() = current

    /**
     * Captures the position current when the SOS was first observed. Re-observing the same SOS
     * keeps the original capture; a new SOS signal replaces it.
     */
    fun captureIfNew(signalAtMillis: Long, location: ChildLocation?) {
        if (current?.signalAtMillis != signalAtMillis) current = Focus(signalAtMillis, location)
    }

    fun clear() {
        current = null
    }
}
