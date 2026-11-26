package com.childsafety.engine.ai

import android.graphics.RectF

/**
 * 2.10.0 (competition): the full decision trace of one candidate box.
 *
 * [MaskRules.decide] already computes every number that decided a mask and then throws them away
 * (only the resulting byte reaches the detection log). This type keeps them so the Proof Room can
 * show, on the device, why a box was masked or skipped. It is built only by [DetectorLab] — the
 * live capture path never allocates one.
 *
 * @param classId NudeNet class (0..17).
 * @param score the box's confidence after NMS.
 * @param area the box's share of the screen (0..1).
 * @param skin skin share in the box ([SkinTone.ratio]); negative = colour could not decide.
 * @param threshold the class threshold before the size rule.
 * @param required the score the box actually had to beat ([SizeRule.threshold]); -1 when unknown.
 * @param aspect long side / short side in screen pixels.
 * @param decision a [MaskRules] constant.
 * @param box normalized (0..1) coordinates over the analysed image.
 */
data class BoxExplanation(
    val classId: Int,
    val score: Float,
    val area: Float,
    val skin: Float,
    val threshold: Float,
    val required: Float,
    val aspect: Float,
    val decision: Int,
    val box: RectF
) {
    /** The NudeNet class name, e.g. "BREAST". */
    val className: String
        get() = PreciseSpatialDetector.CLASS_LABELS.getOrElse(classId) { "?" }

    val masked: Boolean get() = decision == MaskRules.MASK

    /** True when the box was masked only because it is bare genitalia/anus at [MaskRules.EXPLICIT_ALWAYS]. */
    val alwaysMasked: Boolean
        get() = masked && MaskRules.isExplicitExposed(classId) && score >= MaskRules.EXPLICIT_ALWAYS
}

/**
 * Decision codes → stable tokens. The tokens are the same strings the detection log sends to the
 * relay (`why`), so a number seen in the Proof Room means the same thing in the server report.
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
        else -> "unknown"
    }

    /** Every token [decisionToken] can return, for histograms and legends. */
    val TOKENS: List<String> = listOf(
        "mask", "below", "skin", "size", "wait", "shape", "huge", "aspect", "flat", "edge", "chrome"
    )

    /**
     * The single number that decided a skipped box, or -1 for a mask. Used by the Proof Room's
     * one-line verdict: "score 0.31 < 0.32 required", "skin 0.08 < 0.20 required", ...
     *
     * @param required the score the box had to beat; -1 when the caller does not know it.
     * @param minSkin the skin minimum that applied to this class.
     */
    fun thresholdFor(e: BoxExplanation, minSkin: Float): Float = when (e.decision) {
        MaskRules.BELOW, MaskRules.SKIP_SIZE -> if (e.required > 0f) e.required else e.threshold
        MaskRules.SKIP_SKIN -> minSkin
        MaskRules.SKIP_SHAPE, MaskRules.SKIP_ASPECT -> MaskRules.maxAspectFor(e.classId)
        MaskRules.SKIP_HUGE -> -1f
        else -> -1f
    }

    /**
     * The measured value that [thresholdFor] compares against (same units). Takes only the box: the
     * measured side of a comparison never depends on the limit it is compared with, so the caller
     * cannot pass a mismatched pair.
     */
    fun measuredFor(e: BoxExplanation): Float = when (e.decision) {
        MaskRules.BELOW, MaskRules.SKIP_SIZE -> e.score
        MaskRules.SKIP_SKIN -> e.skin
        MaskRules.SKIP_SHAPE, MaskRules.SKIP_ASPECT -> e.aspect
        MaskRules.SKIP_HUGE -> e.area
        else -> -1f
    }
}
