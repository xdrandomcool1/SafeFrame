package com.childsafety.engine.keyboard.logic

/**
 * 4.0.8: the Enter gate's decision, pure so it is unit-tested without an IME.
 *
 * Enter either performs the editor action (send/search/go/...) or inserts a newline (multi-line
 * fields, IME_ACTION_NONE/UNSPECIFIED, IME_FLAG_NO_ENTER_ACTION). Both are gated the same way: a
 * risky, unacknowledged text is not submitted on the first press — the nudge is shown instead,
 * and after "OK" the next Enter submits.
 *
 * The gate never classifies on the main thread (AGENTS.md rule 9): when the current assessment
 * belongs to a different text than the one in the field (or to none), the decision is
 * [Decision.CLASSIFY_FIRST] and the service classifies on its worker thread, then commits or
 * gates when the result arrives.
 */
object EnterGate {

    enum class Decision {
        /** Submit now (clean, acknowledged, nudges off, or no nudge view exists). */
        COMMIT,
        /** Show the nudge instead of submitting; OK acknowledges this exact text. */
        SHOW_NUDGE,
        /** The assessment is stale for this text: classify off the main thread first. */
        CLASSIFY_FIRST
    }

    /**
     * @param assessmentNudge the current assessment says the text is risky.
     * @param assessedHash hash of the text the current assessment belongs to; 0 = none yet.
     * @param currentHash hash of the text in the field right now.
     * @param acknowledged the child pressed OK on the nudge for this exact text.
     * @param nudgesEnabled the parent allows keyboard nudges.
     * @param nudgeViewAvailable the nudge view exists (hardware keyboard: no input view — the
     *        old behaviour submitted in that case, and the signal is still recorded).
     */
    fun decide(
        assessmentNudge: Boolean,
        assessedHash: Int,
        currentHash: Int,
        acknowledged: Boolean,
        nudgesEnabled: Boolean,
        nudgeViewAvailable: Boolean
    ): Decision {
        if (assessedHash != currentHash) return Decision.CLASSIFY_FIRST
        if (!assessmentNudge) return Decision.COMMIT
        return if (nudgesEnabled && !acknowledged && nudgeViewAvailable) {
            Decision.SHOW_NUDGE
        } else {
            Decision.COMMIT
        }
    }
}
