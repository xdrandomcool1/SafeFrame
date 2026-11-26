package com.childsafety.engine.ai

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fixed square letterbox geometry: the source frame is scaled uniformly to fit
 * [size]x[size] and centered, the remainder is padding.
 * Pure arithmetic so it is unit-testable without Android stubs.
 */
class LetterboxGeometry(val srcWidth: Int, val srcHeight: Int, val size: Int) {
    val drawWidth: Int
    val drawHeight: Int
    val padX: Int
    val padY: Int

    init {
        val scale = min(size.toFloat() / srcWidth, size.toFloat() / srcHeight)
        drawWidth = (srcWidth * scale).roundToInt().coerceIn(1, size)
        drawHeight = (srcHeight * scale).roundToInt().coerceIn(1, size)
        padX = (size - drawWidth) / 2
        padY = (size - drawHeight) / 2
    }

    /** Model-space x (pixels in the letterboxed input) to source-normalized [0..1]. */
    fun toNormX(modelX: Float): Float = ((modelX - padX) / drawWidth).coerceIn(0f, 1f)

    /** Model-space y (pixels in the letterboxed input) to source-normalized [0..1]. */
    fun toNormY(modelY: Float): Float = ((modelY - padY) / drawHeight).coerceIn(0f, 1f)

    fun matches(w: Int, h: Int): Boolean = w == srcWidth && h == srcHeight
}

/**
 * A phone screen is about 9:20: letterboxed whole into 320x320 the content is only ~144 px wide.
 * A frame whose long side is at least [MIN_ASPECT] times the short one is analysed as two
 * overlapping tiles along the long side, each [TILE_SPAN] of it (10% overlap so nothing is cut
 * in half at the seam), so each model input gets ~262 px instead of ~144. Pure arithmetic.
 */
object FrameTiling {
    const val MIN_ASPECT = 1.4f
    const val TILE_SPAN = 0.55f

    fun tileCount(width: Int, height: Int): Int {
        val long = max(width, height).toFloat()
        val short = min(width, height).toFloat().coerceAtLeast(1f)
        return if (long / short >= MIN_ASPECT) 2 else 1
    }

    /** Tile length in pixels along the long side (both tiles share it, so the geometry is reused). */
    fun tileLength(longSide: Int): Int = (longSide * TILE_SPAN).roundToInt().coerceIn(1, longSide)
}

/**
 * Allocation-free box math on primitive arrays for the detector hot path.
 */
object DetectionMath {

    fun iou(
        l1: Float, t1: Float, r1: Float, b1: Float,
        l2: Float, t2: Float, r2: Float, b2: Float
    ): Float {
        val inter = max(0f, min(r1, r2) - max(l1, l2)) * max(0f, min(b1, b2) - max(t1, t2))
        val union = max(0f, r1 - l1) * max(0f, b1 - t1) + max(0f, r2 - l2) * max(0f, b2 - t2) - inter
        return if (union <= 0f) 0f else inter / union
    }

    /**
     * Greedy NMS over the first [count] candidates. Writes surviving indices into [keepOut]
     * ordered by descending score and returns how many were kept (at most [maxKeep]).
     * [order] is caller-owned scratch of at least [count] entries.
     */
    fun greedyNms(
        score: FloatArray, l: FloatArray, t: FloatArray, r: FloatArray, b: FloatArray,
        count: Int, iouThreshold: Float, order: IntArray, keepOut: IntArray, maxKeep: Int,
        /**
         * 2.7.0: optional group per candidate (the body part, [TemporalConfirm.part]). A box only
         * suppresses boxes of its own group, so a strong "belly" box can no longer swallow an
         * overlapping, weaker bare-genitalia box that the rules would mask on its own.
         */
        group: IntArray? = null
    ): Int {
        // Insertion sort by score: candidate counts are small (typically < 50).
        for (i in 0 until count) {
            var j = i
            while (j > 0 && score[order[j - 1]] < score[i]) {
                order[j] = order[j - 1]
                j--
            }
            order[j] = i
        }

        var kept = 0
        for (oi in 0 until count) {
            val c = order[oi]
            var suppressed = false
            for (k in 0 until kept) {
                val s = keepOut[k]
                if (group != null && group[s] != group[c]) continue
                if (iou(l[s], t[s], r[s], b[s], l[c], t[c], r[c], b[c]) > iouThreshold) {
                    suppressed = true
                    break
                }
            }
            if (!suppressed) {
                keepOut[kept++] = c
                if (kept >= maxKeep) break
            }
        }
        return kept
    }
}

/**
 * Skin-tone check against clothing (2.5.0, tightened in 2.8.0). NudeNet scores a T-shirt over a
 * man's chest or a covered belly as if it were bare; where the box holds hardly any skin, it is
 * not masked.
 *
 * Integer YCbCr (BT.601) with the classic skin box, checked on the owner's PC:
 * skin when `y > 40 && cb in 77..127 && cr in 133..173`. A sample is gray when
 * `max(r,g,b) - min(r,g,b) < 16`; on a mostly gray (black-and-white) box colour decides nothing.
 *
 * 2.8.0 saturation gate: the YCbCr box on its own also accepts low-saturation beige and greige
 * surfaces (painted walls, gray-brown furniture, sand in shade), which sit right at the edge of
 * the box. The detection log of 2026-11-23 (GEMINI.md §11) had 99% of the masks under 1% of the
 * screen, and those flat neutral surfaces were among the false ones: "where there is no skin, do
 * not mask." Real skin is always chromatic (the five reference tones below span 62..132), so a
 * sample counts as skin only when its channel spread reaches [MIN_SKIN_CHROMA]. Samples between
 * the gray limit and that value (16..23) are *undecided*: neither skin nor gray. They lower the
 * skin share (so the mask is skipped) while the gray short-cut still answers -1 honestly instead
 * of pretending that the colour decided one way or the other.
 *
 * The gate does not reject a strongly coloured beige (a bright wall measures a spread of 32):
 * that surface is flat, and [spread] (idea 65) is the rule that catches it. The two are
 * complementary, one on colour, one on shading.
 *
 * Pure arithmetic, no allocation: runs on the detector hot path.
 */
object SkinTone {
    /** Least skin share in the box for most classes. */
    const val MIN_SKIN = 0.20f
    /** Male chest (5) and belly (13): the classes a shirt fools most. */
    const val MIN_SKIN_TORSO = 0.30f
    /** Samples per side of the grid laid over the box (12 x 12 = 144 samples). */
    const val GRID = 12
    /** More gray samples than this share: the colour cannot decide, [ratio] answers -1. */
    const val MAX_GRAY = 0.70f
    /** Below this channel spread (`max - min`) a sample is gray, see [isGray]. */
    const val GRAY_SPREAD = 16
    /**
     * Least channel spread for skin (2.8.0). The five reference skin tones span 62..132, while the
     * low-saturation surfaces the YCbCr box wrongly accepted (greige walls, gray-brown wood, sand
     * in shade) sit at 16..23 — the band this gate closes.
     *
     * Reverting this one constant to 0 restores the exact 2.7.0 skin rule (the YCbCr box alone).
     */
    const val MIN_SKIN_CHROMA = 24

    /** Integer BT.601 luma (the Y of [isSkin]); shared with [EdgeDensity] and [spread]. */
    fun luma(r: Int, g: Int, b: Int): Int = (77 * r + 150 * g + 29 * b) shr 8

    fun isSkin(r: Int, g: Int, b: Int): Boolean {
        // Cheap first: a nearly gray sample is never skin (2.8.0), whatever the chroma says.
        if (max(r, max(g, b)) - min(r, min(g, b)) < MIN_SKIN_CHROMA) return false
        val y = luma(r, g, b)
        val cb = 128 + ((-43 * r - 85 * g + 128 * b) shr 8)
        val cr = 128 + ((128 * r - 107 * g - 21 * b) shr 8)
        return y > 40 && cb in 77..127 && cr in 133..173
    }

    fun isGray(r: Int, g: Int, b: Int): Boolean =
        max(r, max(g, b)) - min(r, min(g, b)) < GRAY_SPREAD

    /**
     * 2.8.0: chromatic enough not to be gray, not chromatic enough to be skin
     * ([GRAY_SPREAD]..[MIN_SKIN_CHROMA]-1). Counted as neither, so the share of samples the
     * colour actually decides stays honest.
     */
    fun isUndecided(r: Int, g: Int, b: Int): Boolean {
        val chroma = max(r, max(g, b)) - min(r, min(g, b))
        return chroma >= GRAY_SPREAD && chroma < MIN_SKIN_CHROMA
    }

    /** [isSkin] on a packed ARGB pixel. */
    fun isSkin(argb: Int): Boolean = isSkin((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)

    /**
     * Share of skin samples in the box [x0, x1) x [y0, y1) of [pixels] (ARGB rows of [stride]),
     * sampled on a [GRID] x [GRID] grid of cell centres. The caller clamps the box to the image.
     * -1 when the box is empty or more than [MAX_GRAY] of the samples are gray.
     *
     * 2.8.0: the total is still every sample of the grid, so a box of undecided samples reports a
     * low share (not masked) while the gray short-cut is unchanged.
     */
    fun ratio(pixels: IntArray, stride: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return -1f
        var skin = 0
        var gray = 0
        for (j in 0 until GRID) {
            val y = y0 + ((2 * j + 1) * h) / (2 * GRID)
            val row = y * stride
            for (i in 0 until GRID) {
                val x = x0 + ((2 * i + 1) * w) / (2 * GRID)
                val px = pixels[row + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (isGray(r, g, b)) gray++ else if (isSkin(r, g, b)) skin++
                // Everything else is undecided ([isUndecided]): neither skin nor gray, so it only
                // lowers the share below without touching the gray count.
            }
        }
        val total = GRID * GRID
        if (gray > MAX_GRAY * total) return -1f
        return skin.toFloat() / total
    }

    /**
     * Centre-weighted skin share (2.8.0, idea 64): the same [GRID] x [GRID] grid as [ratio], but
     * the outer ring of cells counts half. Boxes from the model are loose: the ring is mostly
     * background (wall, shirt sleeve, sofa) and the body part sits in the middle.
     *
     * Integer weights (inside 2, ring 1) instead of floats, so the sum is exact: the answer is
     * still 0..1 with 1 meaning "all skin", and the gray test is the plain sample count of
     * [ratio] (a mostly gray box still answers -1).
     *
     * [ratio] stays the detector's default; switching to this one is a one-line change after a
     * phone test (docs/RUNBOOK.md "Detection log") shows the weighted share separates shirts from
     * skin better on real frames.
     */
    fun ratioWeighted(pixels: IntArray, stride: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return -1f
        var skinWeight = 0
        var totalWeight = 0
        var gray = 0
        for (j in 0 until GRID) {
            val y = y0 + ((2 * j + 1) * h) / (2 * GRID)
            val row = y * stride
            for (i in 0 until GRID) {
                val x = x0 + ((2 * i + 1) * w) / (2 * GRID)
                val px = pixels[row + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (isGray(r, g, b)) gray++
                val weight = if (i == 0 || j == 0 || i == GRID - 1 || j == GRID - 1) 1 else 2
                totalWeight += weight
                if (isSkin(r, g, b)) skinWeight += weight
            }
        }
        val total = GRID * GRID
        if (gray > MAX_GRAY * total) return -1f
        return skinWeight.toFloat() / totalWeight
    }

    /**
     * Mean absolute deviation of luma over the same [GRID] x [GRID] grid (2.8.0, idea 65): a
     * printed T-shirt is a flat colour, skin has shading (light from one side, folds, a
     * collarbone). A flat fill measures 0..2; a smooth gradient across the box roughly a quarter of
     * its luma range, because the grid samples only 12 points per side.
     *
     * Two passes over the grid (mean, then deviation) with no scratch array: nothing to allocate
     * and nothing shared between threads, and the ~288 pixel reads of a 320x320 tile cost far
     * less than one inference. -1 for an empty box: no information, the caller keeps today's
     * decision.
     */
    fun spread(pixels: IntArray, stride: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return -1f
        val total = GRID * GRID
        var sum = 0
        for (j in 0 until GRID) {
            val y = y0 + ((2 * j + 1) * h) / (2 * GRID)
            val row = y * stride
            for (i in 0 until GRID) {
                val x = x0 + ((2 * i + 1) * w) / (2 * GRID)
                val px = pixels[row + x]
                sum += luma((px shr 16) and 0xFF, (px shr 8) and 0xFF, px and 0xFF)
            }
        }
        val mean = sum / total
        var deviation = 0
        for (j in 0 until GRID) {
            val y = y0 + ((2 * j + 1) * h) / (2 * GRID)
            val row = y * stride
            for (i in 0 until GRID) {
                val x = x0 + ((2 * i + 1) * w) / (2 * GRID)
                val px = pixels[row + x]
                deviation += abs(luma((px shr 16) and 0xFF, (px shr 8) and 0xFF, px and 0xFF) - mean)
            }
        }
        return deviation.toFloat() / total
    }

    fun minSkinFor(cls: Int, minSkin: Float = MIN_SKIN, minSkinTorso: Float = MIN_SKIN_TORSO): Float =
        if (cls == 5 || cls == 13) minSkinTorso else minSkin

    /**
     * 2.10.0: the pixel a grid cell centre samples, exactly as [ratio] and [spread] compute it, so
     * [MaskOutline] rasterizes the very same points the skin share was measured on (one skin
     * predicate, one sampling lattice). [origin] is the box start, [extent] its size in pixels,
     * [index] the cell and [cells] the cells per side.
     */
    fun cellCentre(origin: Int, extent: Int, index: Int, cells: Int = GRID): Int =
        origin + ((2 * index + 1) * extent) / (2 * cells)
}

/**
 * Size rule (2.5.0): small boxes are mostly text, icons and thumbnails (detection log 2026-11-23:
 * 99% of the masks were under 1% of the screen, and small boxes score lower). A box under
 * [SMALL_BOX_AREA] of the screen needs its class threshold + [SMALL_BOX_BOOST] (at most
 * [MAX_THRESHOLD]); under [TINY_BOX_AREA] it needs at least [TINY_BOX_MIN_SCORE] as well.
 * The values can be tuned remotely within limits ([DetectionTuning]).
 */
object SizeRule {
    const val SMALL_BOX_AREA = 0.01f
    const val SMALL_BOX_BOOST = 0.20f
    const val MAX_THRESHOLD = 0.90f
    const val TINY_BOX_AREA = 0.003f
    const val TINY_BOX_MIN_SCORE = 0.80f
    /**
     * 2.8.0 (idea 66): a body-part box over this share of the screen is a detector bug, not a
     * body part — a BREAST box at 40% of the screen cannot be real, and masking it covers the
     * whole app. Remotely tunable within [DetectionTuning.MAX_HUGE_AREA].
     */
    const val MAX_AREA = 0.35f

    /** The score a box of [area] (share of the screen) needs, given its class threshold. */
    fun threshold(classThreshold: Float, area: Float, t: DetectionTuning = DetectionTuning.DEFAULT): Float {
        if (area >= t.smallBoxArea) return classThreshold
        val boosted = max(classThreshold, min(classThreshold + t.smallBoxBoost, MAX_THRESHOLD))
        return if (area < t.tinyBoxArea) max(boosted, t.tinyBoxMinScore) else boosted
    }
}

/**
 * The values the relay may tune without a new APK (`GET /app/android/config`, 2.5.0). [clamped]
 * keeps every value inside limits, so even a compromised relay cannot switch the protection off:
 * at most it can make it as strict as the defaults allow loosening by a little. The per-class
 * thresholds are never remote.
 */
data class DetectionTuning(
    val smallBoxBoost: Float = SizeRule.SMALL_BOX_BOOST,
    val smallBoxArea: Float = SizeRule.SMALL_BOX_AREA,
    val tinyBoxArea: Float = SizeRule.TINY_BOX_AREA,
    val tinyBoxMinScore: Float = SizeRule.TINY_BOX_MIN_SCORE,
    val minSkin: Float = SkinTone.MIN_SKIN,
    val minSkinTorso: Float = SkinTone.MIN_SKIN_TORSO,
    /** Most tiles per frame (1 or 2); the thermal guard may use fewer. */
    val tiles: Int = 2,
    /**
     * 2.6.0 temporal check ([TemporalConfirm]): a detection scoring less than its threshold plus
     * this margin is masked only if the previous analysed frame had it too. 0 turns the check off.
     */
    val confirmMargin: Float = TemporalConfirm.DEFAULT_MARGIN,
    /**
     * 2.6.0 per-app rules: package name -> extra threshold per NudeNet class (index = class).
     * Only raises thresholds, never for bare genitalia/anus, at most [MAX_APP_BOOST], and the
     * result never goes over [SizeRule.MAX_THRESHOLD] (see [AppRules]).
     */
    val appBoost: Map<String, FloatArray> = emptyMap(),
    /**
     * 2.8.0 (idea 66): a body-part box over this share of the screen is not masked
     * ([MaskRules.SKIP_HUGE]). Default [SizeRule.MAX_AREA]; held inside
     * [MIN_HUGE_AREA]..[MAX_HUGE_AREA] so the relay can loosen it a little but never switch the
     * protection off (a 0 would skip every box).
     */
    val maxArea: Float = SizeRule.MAX_AREA
) {
    /** Extra threshold for [cls] in [app]; 0 when there is no rule. No allocation. */
    fun boost(app: String, cls: Int): Float {
        val b = appBoost[app] ?: return 0f
        return if (cls in b.indices) b[cls] else 0f
    }

    fun clamped(): DetectionTuning {
        val small = fit(smallBoxArea, MAX_SMALL_BOX_AREA, SizeRule.SMALL_BOX_AREA)
        return DetectionTuning(
            smallBoxBoost = fit(smallBoxBoost, MAX_SMALL_BOX_BOOST, SizeRule.SMALL_BOX_BOOST),
            smallBoxArea = small,
            tinyBoxArea = fit(tinyBoxArea, min(MAX_TINY_BOX_AREA, small), min(SizeRule.TINY_BOX_AREA, small)),
            tinyBoxMinScore = fit(tinyBoxMinScore, MAX_TINY_BOX_MIN_SCORE, SizeRule.TINY_BOX_MIN_SCORE),
            minSkin = fit(minSkin, MAX_MIN_SKIN, SkinTone.MIN_SKIN),
            minSkinTorso = fit(minSkinTorso, MAX_MIN_SKIN, SkinTone.MIN_SKIN_TORSO),
            tiles = if (tiles == 1 || tiles == 2) tiles else 2,
            confirmMargin = fit(confirmMargin, MAX_CONFIRM_MARGIN, TemporalConfirm.DEFAULT_MARGIN),
            appBoost = AppRules.clamp(appBoost),
            maxArea = if (maxArea.isNaN()) SizeRule.MAX_AREA else maxArea.coerceIn(MIN_HUGE_AREA, MAX_HUGE_AREA)
        )
    }

    companion object {
        val DEFAULT = DetectionTuning()

        const val MAX_MIN_SKIN = 0.40f
        const val MAX_SMALL_BOX_BOOST = 0.30f
        const val MAX_TINY_BOX_MIN_SCORE = 0.90f
        // Not in the owner's list, but needed for the same guarantee: "every box is tiny" with
        // a 0.9 minimum would switch the protection off just as well. Twice the defaults.
        const val MAX_SMALL_BOX_AREA = 0.02f
        const val MAX_TINY_BOX_AREA = 0.006f
        const val MAX_CONFIRM_MARGIN = 0.30f
        const val MAX_APP_BOOST = 0.30f
        /** 2.8.0 huge-box limit: loosest a remote config may set it (60% of the screen). */
        const val MAX_HUGE_AREA = 0.60f
        /** Floor for the same field: a smaller value would skip every box, i.e. switch masking off. */
        const val MIN_HUGE_AREA = 0.10f

        /** The tuning in use; replaced as a whole (RemoteConfig), read once per frame. */
        @Volatile
        var current: DetectionTuning = DEFAULT

        /** NaN or out of range: NaN takes the default, the rest is held inside [0, max]. */
        private fun fit(v: Float, maxValue: Float, default: Float): Float =
            if (v.isNaN()) default else v.coerceIn(0f, maxValue)
    }
}

/**
 * Whether one detection (after NMS) is masked: its class threshold, the [SizeRule], the
 * [SkinTone] check, and from 2.8.0 the box-shape and chrome guards. Pure, so the decisions are
 * unit-tested.
 *
 * The decision numbers are stored in the detection log as a byte (`why`), so they are append-only:
 * [SKIP_HUGE] and [SKIP_ASPECT] are 6 and 7, not the 4 and 5 the 2.8.0 design notes proposed,
 * because 4 ([SKIP_UNCONFIRMED]) and 5 ([SKIP_SHAPE]) were already taken by 2.6.0 and 2.7.0.
 */
object MaskRules {
    const val MASK = 0
    /** Under the class threshold (logged when the detection log is on, never masked). */
    const val BELOW = 1
    /** Over the class threshold, but the box holds too little skin. */
    const val SKIP_SKIN = 2
    /** Over the class threshold, but too small for its score ([SizeRule]). */
    const val SKIP_SIZE = 3
    /** Would be masked, but it is weak and the previous frame did not have it (TemporalConfirm). */
    const val SKIP_UNCONFIRMED = 4
    /** 2.7.0: a very long, thin box (a text line, a banner), not a body part. */
    const val SKIP_SHAPE = 5
    /**
     * 2.8.0 (idea 66): a body-part box larger than [SizeRule.MAX_AREA] of the screen. A BREAST
     * box at 40% of the screen is a detector bug: masking it covers the whole app for nothing.
     */
    const val SKIP_HUGE = 6
    /**
     * 2.8.0 (idea 67): per-class aspect limit, tighter than the global [MAX_ASPECT]: a belly or a
     * breast is never 4:1, a text line or a progress bar easily is.
     */
    const val SKIP_ASPECT = 7
    /** 2.8.0 (idea 65): skin-coloured but perfectly flat (a printed T-shirt), and small. */
    const val SKIP_FLAT = 8
    /** 2.8.0 (idea 69): a small box full of edges: text, an icon, a UI control. */
    const val SKIP_EDGE = 9
    /** 2.8.0 (idea 70): the box lies in the status bar / navigation bar / tab bar. */
    const val SKIP_CHROME = 10

    /** Bare genitalia / anus at this score or more is masked whatever the size or colour. */
    const val EXPLICIT_ALWAYS = 0.80f

    /**
     * 2.7.0 shape rule: a box whose long side is more than this times its short side (in screen
     * pixels) is a line of text or a banner. NudeNet body-part boxes stay well under 4:1.
     */
    const val MAX_ASPECT = 6f

    /**
     * 2.8.0 per-class aspect limit for the wide body parts (breast 3/16, buttocks 2/17, belly
     * 8/13): even a lying body does not give a 4:1 box, while a banner does.
     */
    const val MAX_ASPECT_WIDE = 4f

    /**
     * 2.8.0 flatness limit (idea 65, [SkinTone.spread]): below this mean absolute luma deviation
     * the box is one flat colour — a printed shirt, a wall, a plastic chair. Luma units over the
     * 12x12 grid: a flat fill gives 0..2, and a lit body part (one side darker, folds) gives well
     * over 6, so the limit sits between them with room on both sides.
     *
     * A starting value from the 2026-11-23 detection-log report, not yet measured on real frames:
     * confirm it with a phone test before relying on it (docs/RUNBOOK.md "Detection log").
     */
    const val MIN_SPREAD = 6f

    /**
     * 2.8.0 edge limit (idea 69, [EdgeDensity.ratio]): above this share of high-gradient cells a
     * small box is text, an icon or a UI control, not a body part.
     */
    const val MAX_EDGE = 0.55f

    /** 2.8.0: a box inside the chrome band is skipped only up to this area (idea 70). */
    const val CHROME_MAX_AREA = 0.03f

    fun isExplicitExposed(cls: Int) = cls == 4 || cls == 14 || cls == 6

    /** Long side / short side of a box of [w] x [h] pixels (1 for an empty one). */
    fun aspect(w: Float, h: Float): Float {
        val short = minOf(w, h)
        return if (short <= 0f) 1f else maxOf(w, h) / short
    }

    /** 2.8.0: the aspect limit of [cls]; wide parts get [MAX_ASPECT_WIDE], the rest [MAX_ASPECT]. */
    fun maxAspectFor(cls: Int): Float = when (cls) {
        2, 3, 8, 13, 16, 17 -> MAX_ASPECT_WIDE
        else -> MAX_ASPECT
    }

    /**
     * The whole decision for one NMS survivor.
     *
     * Order (each step is the cheapest decisive test at that point):
     *  1. class threshold → [BELOW]
     *  2. bare genitalia/anus at [EXPLICIT_ALWAYS] → [MASK] (never skipped by anything below)
     *  3. chrome band → [SKIP_CHROME] (unless the box is over [CHROME_MAX_AREA])
     *  4. [SizeRule] (small boxes need a higher score) → [SKIP_SIZE]
     *  5. per-class huge box → [SKIP_HUGE]
     *  6. global 2.7.0 shape rule → [SKIP_SHAPE], then the tighter per-class limit → [SKIP_ASPECT]
     *  7. skin share → [SKIP_SKIN]
     *  8. flatness → [SKIP_FLAT], edge density → [SKIP_EDGE]
     *
     * Every 2.8.0 parameter has a default that means "no information", so a caller that passes
     * none of them gets exactly the 2.7.0 decisions. Reverting is deleting the wiring, not editing
     * this function.
     *
     * Wiring (the integration step, in `PreciseSpatialDetector`; all optional):
     *  - [spread]: `SkinTone.spread(contentPixels, dw, x0, y0, x1, y1)` on the same letterbox box
     *    that `candSkin` is measured on (compute it in the candidate loop, store it per candidate).
     *  - [edgeDensity]: `EdgeDensity.ratio(...)` on that same box.
     *  - [chrome]: `ScreenBands.isInChrome(candT[i], candB[i], frameW.toFloat() / frameH)` in
     *    `finish()`, source-normalized coordinates.
     *  - [t]: `DetectionTuning.maxArea` must also be read by `RemoteConfig.parse`
     *    (`maxArea = num("maxArea", d.maxArea)`) or it stays at its default; the field is already
     *    clamped by [DetectionTuning.clamped].
     *  - `DetectionLog` needs the new decision numbers mapped to `why` strings (6..10), otherwise
     *    the relay sees an unmasked box with no reason.
     *
     * @param cls NudeNet class.
     * @param score the box's confidence after NMS.
     * @param area the box's share of the screen (0..1).
     * @param skin skin share from [SkinTone.ratio]; negative = colour cannot decide (keep the mask).
     * @param classThreshold the class threshold, already raised by [AppRules] for the app.
     * @param t the tuning snapshot of this frame.
     * @param aspect long/short side in screen pixels ([aspect]).
     * @param spread mean absolute luma deviation ([SkinTone.spread]), -1 = not measured.
     * @param edgeDensity share of high-gradient cells ([EdgeDensity.ratio]), -1 = not measured.
     * @param chrome whether the box lies in the screen chrome ([ScreenBands.isInChrome]).
     */
    fun decide(
        cls: Int, score: Float, area: Float, skin: Float, classThreshold: Float, t: DetectionTuning,
        aspect: Float = 1f,
        spread: Float = -1f,
        edgeDensity: Float = -1f,
        chrome: Boolean = false
    ): Int {
        if (score < classThreshold) return BELOW
        if (isExplicitExposed(cls) && score >= EXPLICIT_ALWAYS) return MASK
        // Chrome: a status bar, a navigation bar or a tab bar. The smallest real body part is
        // larger than 3% of the screen; anything that fits the band is a UI label or an icon.
        if (chrome && area <= CHROME_MAX_AREA) return SKIP_CHROME
        if (score < SizeRule.threshold(classThreshold, area, t)) return SKIP_SIZE
        // 2.8.0: a body part cannot cover a third of the screen (a detector bug), and it cannot be
        // a 4:1 strip (a banner). Both run before the skin filter, which is the costlier test.
        if (area > t.maxArea) return SKIP_HUGE
        // 2.8.0 per-class limit after the 2.7.0 global one, deliberately: a box over 6:1 keeps
        // answering SKIP_SHAPE, so the `why: "shape"` byte that old logs and the relay summary
        // already understand does not change meaning. The per-class limit then catches the band
        // the global rule lets through (4:1..6:1), where a banner still is a banner but a body
        // part never is. Both are independent of the detector's own global shape net.
        if (aspect > MAX_ASPECT) return SKIP_SHAPE
        if (aspect > maxAspectFor(cls)) return SKIP_ASPECT
        // skin < 0: black-and-white or empty box, colour decides nothing: keep the mask.
        if (skin >= 0f && skin < SkinTone.minSkinFor(cls, t.minSkin, t.minSkinTorso)) return SKIP_SKIN
        // 2.8.0: small, skin-coloured (the colour decided skin, above) and flat is a printed
        // shirt; small and full of edges is text or an icon.
        if (spread >= 0f && skin >= 0f && spread < MIN_SPREAD && area < SizeRule.SMALL_BOX_AREA) return SKIP_FLAT
        if (edgeDensity >= 0f && edgeDensity > MAX_EDGE && area < SizeRule.SMALL_BOX_AREA) return SKIP_EDGE
        return MASK
    }

    /**
     * Everything [decide] needs in one object, for callers that build the inputs once (the
     * integration step may prefer this shape). The plain overload above stays the hot path: this
     * one allocates the holder.
     */
    data class MaskInputs(
        val cls: Int,
        val score: Float,
        val area: Float,
        val skin: Float,
        val classThreshold: Float,
        val tuning: DetectionTuning,
        val aspect: Float = 1f,
        val spread: Float = -1f,
        val edgeDensity: Float = -1f,
        val chrome: Boolean = false
    )

    fun decide(i: MaskInputs): Int =
        decide(i.cls, i.score, i.area, i.skin, i.classThreshold, i.tuning, i.aspect, i.spread, i.edgeDensity, i.chrome)
}

/**
 * Thermal guard (2.5.0): two tiles cost two inference runs per frame. When the battery is over
 * [HOT_C] or the analysis p90 over [SLOW_P90_MS], one tile is used; only once the battery is
 * under [COOL_C] and the p90 under [FAST_P90_MS] does it go back to two (hysteresis, no flapping).
 *
 * Latencies are recorded as "what this frame would cost with two tiles" (time / tiles used x 2):
 * otherwise one tile would always look fast enough to switch back, and it would flap every window.
 * Unknown temperature (0 or less) counts as not hot and not cool-blocking. No allocation.
 *
 * 2.6.0: the latency limits follow the 5 FPS frame budget (200 ms). 2.5.0 used 120/80 ms, but a
 * real phone (one tile p90 ~52 ms, two-tile equivalent ~104 ms) then never got back under 80 ms
 * and stayed on one tile at 31 °C. Two tiles now drop to one only when they would eat most of the
 * frame budget (p90 > 170 ms) and come back once they fit with room to spare (< 130 ms).
 */
class ThermalGuard {
    companion object {
        const val HOT_C = 38f
        const val COOL_C = 35f
        const val SLOW_P90_MS = 170L
        const val FAST_P90_MS = 130L
        const val WINDOW = 30
        /** Fewer samples than this: the latency does not decide yet. */
        const val MIN_SAMPLES = 10
        /** PowerManager.THERMAL_STATUS_MODERATE / _SEVERE (API 29), as plain numbers for the JVM tests. */
        const val STATUS_MODERATE = 2
        const val STATUS_SEVERE = 3
    }

    private val samples = LongArray(WINDOW)
    private val scratch = LongArray(WINDOW)
    private var head = 0
    private var count = 0

    /** Tiles allowed now (1 or 2). */
    @Volatile
    var tiles = 2
        private set

    /** The last p90 (two-tile equivalent, ms), -1 before enough samples. */
    @Volatile
    var p90Ms = -1L
        private set

    /** One analysed frame that took [latencyMs] with [tilesUsed] tiles. */
    @Synchronized
    fun addLatency(latencyMs: Long, tilesUsed: Int) {
        samples[head] = latencyMs * 2 / tilesUsed.coerceIn(1, 2)
        head = (head + 1) % WINDOW
        if (count < WINDOW) count++
    }

    @Synchronized
    fun p90(): Long {
        if (count < MIN_SAMPLES) return -1L
        System.arraycopy(samples, 0, scratch, 0, count)
        java.util.Arrays.sort(scratch, 0, count)
        return scratch[((count - 1) * 9) / 10]
    }

    /**
     * Re-decides with the current battery temperature and (2.7.0) Android's own thermal status
     * (PowerManager.THERMAL_STATUS_*, 0 = unknown/none): SEVERE or worse drops to one tile at once,
     * two tiles come back only below MODERATE. Returns the tiles allowed.
     */
    @Synchronized
    fun update(batteryTempC: Float, thermalStatus: Int = 0): Int {
        val p90 = p90()
        p90Ms = p90
        val known = batteryTempC > 0f
        val hot = (known && batteryTempC > HOT_C) || p90 > SLOW_P90_MS || thermalStatus >= STATUS_SEVERE
        val cool = (!known || batteryTempC < COOL_C) && p90 in 0 until FAST_P90_MS && thermalStatus < STATUS_MODERATE
        tiles = when {
            hot -> 1
            cool -> 2
            else -> tiles
        }
        return tiles
    }
}

/**
 * Temporal check (2.6.0): a weak detection (score under its threshold + margin) is masked only if
 * the previous analysed frame had a box of the same body part over it (IoU >= [MATCH_IOU]). One
 * frame false alarms (a pattern, a blur, a scroll) then never flash a plate. Strong detections and
 * bare genitalia/anus at [MaskRules.EXPLICIT_ALWAYS]+ are masked at once, as before.
 *
 * Frames further apart than [MAX_GAP_MS] do not confirm each other. Fixed arrays, no allocation.
 * Not thread-safe: one instance per detector, called from its analysis thread.
 */
class TemporalConfirm(private val capacity: Int = 64) {
    companion object {
        const val DEFAULT_MARGIN = 0.15f
        const val MATCH_IOU = 0.30f
        /** Longer than the slowest scan frequency (one frame every 2 s) plus jitter. */
        const val MAX_GAP_MS = 2_500L

        /** Sizes within this share of each other count as "the same box" for [scrolled]. */
        const val SCROLL_SIZE_TOLERANCE = 0.30f

        /** The same box moved by a scroll (see [seenBefore]). Pure. */
        fun scrolled(l1: Float, t1: Float, r1: Float, b1: Float, l2: Float, t2: Float, r2: Float, b2: Float): Boolean {
            val w1 = r1 - l1; val h1 = b1 - t1; val w2 = r2 - l2; val h2 = b2 - t2
            if (w1 <= 0f || h1 <= 0f || w2 <= 0f || h2 <= 0f) return false
            if (kotlin.math.abs(w1 - w2) > SCROLL_SIZE_TOLERANCE * maxOf(w1, w2)) return false
            if (kotlin.math.abs(h1 - h2) > SCROLL_SIZE_TOLERANCE * maxOf(h1, h2)) return false
            val dx = kotlin.math.abs((l1 + r1) - (l2 + r2)) / 2f
            val dy = kotlin.math.abs((t1 + b1) - (t2 + b2)) / 2f
            return dx <= 0.25f * maxOf(w1, w2) && dy <= maxOf(h1, h2)
        }

        /** Body part of a NudeNet class: covered and exposed of the same part match. */
        fun part(cls: Int): Int = when (cls) {
            3, 16 -> 1      // breast
            2, 17 -> 2      // buttocks
            0, 4 -> 3       // female genitalia
            14 -> 4         // male genitalia
            6, 15 -> 5      // anus
            5 -> 6          // male chest
            8, 13 -> 7      // belly
            else -> 100 + cls
        }
    }

    private var prevL = FloatArray(capacity); private var prevT = FloatArray(capacity)
    private var prevR = FloatArray(capacity); private var prevB = FloatArray(capacity)
    private var prevPart = IntArray(capacity)
    private var prevCount = 0
    private var prevAt = Long.MIN_VALUE

    private var curL = FloatArray(capacity); private var curT = FloatArray(capacity)
    private var curR = FloatArray(capacity); private var curB = FloatArray(capacity)
    private var curPart = IntArray(capacity)
    private var curCount = 0
    private var curAt = 0L

    /** Starts a frame analysed at [now]. */
    fun begin(now: Long) {
        curCount = 0
        curAt = now
        if (prevAt == Long.MIN_VALUE || now - prevAt > MAX_GAP_MS) prevCount = 0
    }

    /**
     * Whether the previous frame had a box of the same body part over this one, or (2.7.0) the
     * same box moved by a scroll: about the same size, at most one box height up or down and a
     * quarter width sideways. At 2 FPS a scrolled image no longer overlaps itself enough for IoU.
     */
    fun seenBefore(cls: Int, l: Float, t: Float, r: Float, b: Float): Boolean {
        val part = part(cls)
        for (i in 0 until prevCount) {
            if (prevPart[i] != part) continue
            if (DetectionMath.iou(prevL[i], prevT[i], prevR[i], prevB[i], l, t, r, b) >= MATCH_IOU) return true
            if (scrolled(prevL[i], prevT[i], prevR[i], prevB[i], l, t, r, b)) return true
        }
        return false
    }

    /** Remembers a detection over its class threshold (masked or not) for the next frame. */
    fun add(cls: Int, l: Float, t: Float, r: Float, b: Float) {
        if (curCount >= capacity) return
        curL[curCount] = l; curT[curCount] = t; curR[curCount] = r; curB[curCount] = b
        curPart[curCount] = part(cls)
        curCount++
    }

    /** Ends the frame: it becomes "the previous frame" (arrays swapped, nothing allocated). */
    fun end() {
        var x = prevL; prevL = curL; curL = x
        x = prevT; prevT = curT; curT = x
        x = prevR; prevR = curR; curR = x
        x = prevB; prevB = curB; curB = x
        val p = prevPart; prevPart = curPart; curPart = p
        prevCount = curCount
        prevAt = curAt
        curCount = 0
    }

    /** A frame where nothing was analysed (inference failed): forget the previous one. */
    fun reset() {
        prevCount = 0
        curCount = 0
        prevAt = Long.MIN_VALUE
    }

    /**
     * Whether a detection that [MaskRules.decide] would mask must wait for a second frame.
     * [threshold] is the effective threshold (class + app boost + size rule).
     */
    fun mustWait(cls: Int, score: Float, threshold: Float, margin: Float, l: Float, t: Float, r: Float, b: Float): Boolean {
        if (margin <= 0f) return false
        if (MaskRules.isExplicitExposed(cls) && score >= MaskRules.EXPLICIT_ALWAYS) return false
        if (score >= threshold + margin) return false
        return !seenBefore(cls, l, t, r, b)
    }
}

/**
 * Per-app class rules (2.6.0, `apps` in the remote config): e.g. on TikTok covered breast needs
 * +0.25. Only raises thresholds, so the relay can make the protection stricter per app, never
 * weaker than [DetectionTuning.MAX_APP_BOOST] and never for bare genitalia/anus.
 */
object AppRules {
    const val MAX_APPS = 32
    const val NUM_CLASSES = 18

    /** Classes whose threshold can never be raised remotely. */
    fun isLocked(cls: Int) = MaskRules.isExplicitExposed(cls)

    fun clamp(raw: Map<String, FloatArray>): Map<String, FloatArray> {
        if (raw.isEmpty()) return emptyMap()
        val out = HashMap<String, FloatArray>()
        for ((app, boosts) in raw) {
            if (out.size >= MAX_APPS) break
            if (app.isBlank() || app.length > 128) continue
            val b = FloatArray(NUM_CLASSES)
            var any = false
            for (cls in 0 until minOf(NUM_CLASSES, boosts.size)) {
                val v = boosts[cls]
                if (isLocked(cls) || v.isNaN() || v <= 0f) continue
                b[cls] = v.coerceAtMost(DetectionTuning.MAX_APP_BOOST)
                any = true
            }
            if (any) out[app] = b
        }
        return out
    }

    /** Class threshold with the app's boost, never over [SizeRule.MAX_THRESHOLD]. */
    fun threshold(classThreshold: Float, boost: Float): Float =
        if (boost <= 0f) classThreshold else maxOf(classThreshold, minOf(classThreshold + boost, SizeRule.MAX_THRESHOLD))
}
