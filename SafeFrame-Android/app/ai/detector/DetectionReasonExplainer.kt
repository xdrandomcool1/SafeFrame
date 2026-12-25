package com.childsafety.engine.ai

/**
 * Decision codes → stable tokens shared by the live Decision Ledger and the detection log.
 * Protection 2.0 codes (11..15) are append-only and produced only when their default-OFF flag is on.
 */
object Explanation {
    /** Short, locale-independent token for a [MaskRules] decision. */
    fun decisionToken(decision: Int): String = when (decision) {
        MaskRules.MASK -> "mask"
        MaskRules.BELOW -> "below"
        MaskRules.SKIP_SKIN -> "skin"
        MaskRules.SKIP_SIZE -> "size"
        MaskRules.SKIP_UNCONFIRMED -> "wait"
        MaskRules.SKIP_SHAPE -> "shape"
        MaskRules.SKIP_HUGE -> "huge"
        MaskRules.SKIP_ASPECT -> "aspect"
        MaskRules.SKIP_FLAT -> "flat"
        MaskRules.SKIP_EDGE -> "edge"
        MaskRules.SKIP_CHROME -> "chrome"
        MaskRules.P2_RECHECK_PENDING -> "p2_recheck_pending"
        MaskRules.P2_RECHECK_CONFIRMED -> "p2_recheck_confirmed"
        MaskRules.P2_RECHECK_CLEARED -> "p2_recheck_cleared"
        MaskRules.P2_CONTEXT_SKIP -> "p2_context_skip"
        MaskRules.P2_MULTIVIEW_SKIP -> "p2_multiview_skip"
        MaskRules.SKIP_SCALE -> "scale"
        else -> "unknown"
    }

    /** Every token [decisionToken] can return, for histograms and legends. */
    val TOKENS: List<String> = listOf(
        "mask", "below", "skin", "size", "wait", "shape", "huge", "aspect", "flat", "edge", "chrome",
        "p2_recheck_pending", "p2_recheck_confirmed", "p2_recheck_cleared",
        "p2_context_skip", "p2_multiview_skip", "scale"
    )
}
