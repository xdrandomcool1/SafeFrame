package com.childsafety.engine.ai

/** Decision codes → stable tokens shared by the live Decision Ledger and the detection log. */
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
        else -> "unknown"
    }

    /** Every token [decisionToken] can return, for histograms and legends. */
    val TOKENS: List<String> = listOf(
        "mask", "below", "skin", "size", "wait", "shape", "huge", "aspect", "flat", "edge", "chrome"
    )
}
