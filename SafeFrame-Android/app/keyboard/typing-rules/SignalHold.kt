package com.childsafety.engine.keyboard.logic

import com.childsafety.engine.text.RiskAssessment
import com.childsafety.engine.text.RiskCategory
import com.childsafety.engine.text.RiskLevel

/**
 * Holds a parent signal back until the sentence is finished, pure so it is unit-tested without an IME.
 *
 * The keyboard classifies while the child types, so it also sees half sentences: "kinyírlak" is a
 * threat until "Fortnite-ban" follows. The child's own nudge is immediate, but a parent signal
 * cannot be taken back, so it waits until the typing pauses for [settleMs] (at most [maxMs]).
 *
 * Only one thing drops a held signal: the risky words are still in the text and the whole text is
 * harmless. Deleting them, sending the message, clearing or leaving the field all release it.
 * The text lives in memory only while a signal is held.
 */
class SignalHold(private val settleMs: Long = SETTLE_MS, private val maxMs: Long = MAX_MS) {

    data class Signal(val category: RiskCategory, val level: RiskLevel, val textHash: Int)

    private class Held(val text: String, val signal: Signal, val since: Long)

    private var held: Held? = null

    val waiting: Boolean get() = held != null

    /**
     * A new assessment of the field.
     *
     * @param normalized the assessed text, through `TextNormalizer.normalize`.
     * @param startsSignal this risky text is worth a signal of its own (not another keystroke of
     *   one that was already signalled).
     * @return a signal to record now, or null.
     */
    fun assess(normalized: String, result: RiskAssessment, textHash: Int, startsSignal: Boolean, now: Long): Signal? {
        val text = normalized.trimEnd()
        val category = result.category
        val signal = if (result.shouldNudge && category != null) Signal(category, result.level, textHash) else null
        val before = held
        if (before == null) {
            if (signal != null && startsSignal) held = Held(text, signal, now)
            return null
        }
        val continued = text.contains(before.text)
        if (signal == null) {
            held = null
            return if (continued) null else before.signal
        }
        if (continued) {
            held = Held(text, signal, before.since)
            return null
        }
        if (signal.category == before.signal.category) {
            held = Held(text, signal.copy(level = maxOf(signal.level, before.signal.level)), before.since)
            return null
        }
        held = Held(text, signal, now)
        return before.signal
    }

    /** The typing paused, the message was sent or the field was left: whatever is held is due. */
    fun release(): Signal? = held?.signal.also { held = null }

    /** How long to wait from [now], if nothing else is typed. */
    fun delay(now: Long): Long {
        val since = held?.since ?: return settleMs
        return minOf(settleMs, since + maxMs - now).coerceAtLeast(0L)
    }

    companion object {
        const val SETTLE_MS = 3_000L
        const val MAX_MS = 15_000L
    }
}
