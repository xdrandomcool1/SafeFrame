package com.childsafety.engine.keyboard.logic

/**
 * Gboard's shift: off → one tap = one capital (ONE_SHOT) → a double tap within [DOUBLE_TAP_MS] or a
 * tap on a one-shot shift that was set by auto-capitalisation does the obvious thing → LOCKED (caps
 * lock) → a tap turns it off. Auto-capitalisation sets ONE_SHOT, never LOCKED, and never overrides
 * caps lock. Pure; times come from the caller.
 */
class ShiftState {
    enum class Mode { OFF, ONE_SHOT, LOCKED }

    var mode: Mode = Mode.OFF
        private set
    /** ONE_SHOT came from auto-capitalisation, not from a tap. */
    var automatic: Boolean = false
        private set
    private var lastTapAt = Long.MIN_VALUE / 2

    val shifted: Boolean get() = mode != Mode.OFF

    fun tap(now: Long) {
        val doubleTap = now - lastTapAt <= DOUBLE_TAP_MS
        lastTapAt = now
        mode = when (mode) {
            Mode.OFF -> if (doubleTap) Mode.LOCKED else Mode.ONE_SHOT
            // A double tap (the second tap of OFF → ONE_SHOT → ...) locks; a slow tap clears.
            Mode.ONE_SHOT -> if (doubleTap && !automatic) Mode.LOCKED else Mode.OFF
            Mode.LOCKED -> Mode.OFF
        }
        automatic = false
    }

    /** After a character: a one-shot shift is used up. */
    fun afterChar() {
        if (mode == Mode.ONE_SHOT) { mode = Mode.OFF; automatic = false }
    }

    /** The editor says the next letter should be a capital (sentence start, empty field). */
    fun applyAuto(capitalize: Boolean) {
        if (mode == Mode.LOCKED) return
        if (capitalize) {
            if (mode == Mode.OFF) { mode = Mode.ONE_SHOT; automatic = true }
        } else if (mode == Mode.ONE_SHOT && automatic) {
            mode = Mode.OFF; automatic = false
        }
    }

    fun reset() { mode = Mode.OFF; automatic = false; lastTapAt = Long.MIN_VALUE / 2 }

    companion object {
        const val DOUBLE_TAP_MS = 350L
    }
}
