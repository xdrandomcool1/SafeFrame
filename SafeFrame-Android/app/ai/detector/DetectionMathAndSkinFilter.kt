package com.childsafety.engine.ai

import com.childsafety.engine.nativebridge.SafeFrameNative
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

    /**
     * Tile [index] of [tiles] (1 or 2) over the region [x], [y], [w] x [h] of a frame, written into
     * [out] as left, top, right, bottom in frame pixels. One tile is the whole region; two run along
     * the long side, each [tileLength] long and the full short side wide, the second one ending at
     * the region's far edge. Both tiles have the same size, so one letterbox geometry fits both.
     */
    /**
     * Whether a tall frame's tiles are stretched into the whole input instead of letterboxed.
     *
     * Since 2.13.0 the detector has built the geometry of a tall two-tile frame from
     * tileLength x tileLength, so a 360 x 440 tile fills all of 320 x 320 (x 0.89, y 0.73: things
     * look 1.22x wider) instead of 262 x 320 with gray bars (the GEMINI.md §3B text, and the
     * pre-2.13.0 code). Measured with the model's face classes on harmless photos
     * (tools/eval/geometry_eval.py): the stretch finds small faces more often (48.7 % vs 41.3 %,
     * more pixels across) and large ones a little less well (box IoU 0.874 vs 0.889); false masks on
     * 900 generated screens 7 vs 9 (false_positive_eval.py --tile-geometry). Kept as it ships until the
     * owner decides; a landscape (wide) tile has always been letterboxed.
     */
    const val STRETCH_TALL_TILES = true

    /** [STRETCH_TALL_TILES] applies to this region and tile count. */
    fun stretchesTiles(tiles: Int, regionW: Int, regionH: Int): Boolean =
        STRETCH_TALL_TILES && tiles == 2 && regionH >= regionW

    fun tileBounds(x: Int, y: Int, w: Int, h: Int, tiles: Int, index: Int, out: IntArray) {
        if (tiles <= 1) {
            out[0] = x; out[1] = y; out[2] = x + w; out[3] = y + h
            return
        }
        if (h >= w) {
            val len = tileLength(h)
            val top = y + if (index == 0) 0 else h - len
            out[0] = x; out[1] = top; out[2] = x + w; out[3] = top + len
        } else {
            val len = tileLength(w)
            val left = x + if (index == 0) 0 else w - len
            out[0] = left; out[1] = y; out[2] = left + len; out[3] = y + h
        }
    }
}

/**
 * Tile reuse (after 3.2.0): where the detector asks whether a tile's pixels moved since its lane
 * last ran the model ([ChangeDetector] implements it on the low-res luma it already keeps).
 */
interface TileChangeSource {
    /** True when the frame-normalized region changed since [lane]'s keyframe, or when unknown. */
    fun changedSince(lane: Int, l: Float, t: Float, r: Float, b: Float): Boolean
    /** The current frame is now [lane]'s keyframe. */
    fun markAnalysed(lane: Int)
    /** No lane has a keyframe any more. */
    fun invalidateLanes()
}

/**
 * Tile reuse decision (after 3.2.0), pure. On a two-tile frame where only one tile's pixels moved
 * (a video in the top half, typing on the keyboard at the bottom) the other lane keeps the
 * candidates its model run produced on the same picture, instead of running the model again on
 * it. Simulated harmless sequences (tools/eval/tile_reuse_sim.py): 48 % fewer tile model runs while
 * a video plays in the top third, 40 % while typing, 22 % on a very slow scroll, none on a normal
 * scroll, a still screen or a video across both tiles.
 *
 * A lane may be reused only when its cache is [valid] (same tile, layout, skin rule and logging
 * mode as its last successful run, at most [MAX_AGE_MS] old) and its region is not [changed]
 * since that run; never while a weak box waits for its second look ([pendingBefore]: it gets a
 * real model run), never on a one-tile frame, and never both lanes (a frame that reached the model
 * always runs it at least once).
 */
object TileReuse {
    /** The longest a lane's candidates are reused: the cascade's forced rescan interval. */
    const val MAX_AGE_MS = 4_000L

    /** The lane (0 or 1) whose candidates are kept this frame, or -1: run every tile. */
    fun pick(
        tiles: Int, pendingBefore: Boolean,
        valid0: Boolean, changed0: Boolean, valid1: Boolean, changed1: Boolean
    ): Int {
        if (tiles != 2 || pendingBefore) return -1
        val keep0 = valid0 && !changed0
        val keep1 = valid1 && !changed1
        return when {
            keep0 && !keep1 -> 0
            keep1 && !keep0 -> 1
            else -> -1
        }
    }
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
        if (count > 0 && SafeFrameNative.enabled) {
            val k = SafeFrameNative.nativeGreedyNms(
                score, l, t, r, b, count, iouThreshold, order, keepOut, maxKeep, group
            )
            if (k >= 0) return k
        }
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
    /**
     * Least skin share in the box for most classes. 3.2.0 (owner's request): a box is masked only
     * when more than 70 % of it is skin-coloured, dark to light ([ratioSkin]); clothing is not
     * masked. Until 3.1.0 this was 0.20 (and 0.30 for the torso).
     */
    const val MIN_SKIN = 0.70f
    /** Male chest (5) and belly (13): the classes a shirt fools most. 3.2.0: the same 70 %. */
    const val MIN_SKIN_TORSO = 0.70f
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

    /**
     * 3.5.7: rejects red / crimson / burgundy / wine / rose-red / lit-red fabric that falls inside
     * the classic YCbCr `cr <= 173` skin box under indoor lighting or shading (e.g. `(85,20,22)`,
     * `(130,42,42)`, `(165,65,65)`, `(195,95,95)`). Real human skin across all 10 Monk Skin Tones
     * (including neutral, warm, cool and magenta casts) keeps `G >= 48 % of R`, and when `R - G`
     * is large it has warm orange-yellow `G > B` rather than pure/pinkish red.
     */
    internal fun isRedFabric(r: Int, g: Int, b: Int, cr: Int): Boolean {
        val rg = r - g
        if (r <= 0 || rg < 40) return false
        if (g * 100 < r * 45) return true
        if (rg >= 85 && cr >= 167 && g * 100 < r * 60 && (g - b) * 10 <= rg) return true
        return false
    }

    fun isSkin(r: Int, g: Int, b: Int): Boolean {
        // Cheap first: a nearly gray sample is never skin (2.8.0), whatever the chroma says.
        if (max(r, max(g, b)) - min(r, min(g, b)) < MIN_SKIN_CHROMA) return false
        val y = luma(r, g, b)
        val cb = 128 + ((-43 * r - 85 * g + 128 * b) shr 8)
        val cr = 128 + ((128 * r - 107 * g - 21 * b) shr 8)
        if (isRedFabric(r, g, b, cr)) return false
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

    /** 3.0.0 skin rule ([ratio]): the share of skin samples. The `skinRule: 1` kill switch. */
    const val RULE_STRICT = 1
    /** 3.1.0 skin rule ([ratioFair]): only confidently non-skin colour can drop a box. */
    const val RULE_FAIR = 2
    /** 3.2.0 skin rule ([ratioSkin]), the default: the share of skin-coloured samples, dark to light. */
    const val RULE_SKIN = 3

    /** Dark path ([isDarkSkin]): luma range. Under 12 is black, from 100 the [isSkin] box decides. */
    const val DARK_MIN_Y = 12
    const val DARK_MAX_Y = 100
    /** Dark path: least channel spread, absolute and as a share of the red channel (percent). */
    const val DARK_MIN_CHROMA = 6
    const val DARK_REL_CHROMA_PCT = 12
    /** Dark path: hue window of a warm (r >= g >= b) sample, in degrees. Skin sits at ~15..30. */
    const val DARK_HUE_MIN = 4
    const val DARK_HUE_MAX = 52

    /**
     * 3.1.0: skin in the dark. Cb/Cr shrink towards 128 with the brightness, so the fixed [isSkin]
     * box misses the darkest skin tones and any skin in shadow (Monk Skin Tone 9 and 10 never pass
     * it, 7 and 8 fail in shade). Here the test is relative to the brightness: a warm channel order
     * (r >= g >= b), a spread of at least [DARK_REL_CHROMA_PCT] % of the red channel and a hue
     * in [DARK_HUE_MIN]..[DARK_HUE_MAX] degrees. Dark wood and dark hair pass too; that only keeps
     * a box the model already flagged (the safe side). Neutral and cool darks (#121212, navy,
     * Material dark surfaces) do not.
     */
    fun isDarkSkin(r: Int, g: Int, b: Int): Boolean {
        if (r < g || g < b) return false
        if (r - g >= 40 && g * 100 < r * 45) return false
        val y = luma(r, g, b)
        if (y < DARK_MIN_Y || y >= DARK_MAX_Y) return false
        val chroma = r - b
        if (chroma < DARK_MIN_CHROMA || chroma * 100 < r * DARK_REL_CHROMA_PCT) return false
        val hue60 = (g - b) * 60
        return hue60 >= DARK_HUE_MIN * chroma && hue60 <= DARK_HUE_MAX * chroma
    }

    /** Light path ([isLightSkin]): least luma and least warm spread (r - b). */
    const val LIGHT_MIN_Y = 150
    const val LIGHT_MIN_CHROMA = 8

    /**
     * 3.2.0: the lightest skin tones (Monk Skin Tone 1-2) have a channel spread under
     * [MIN_SKIN_CHROMA], so [isSkin] never accepts them. Here a bright (luma >= [LIGHT_MIN_Y]),
     * warm (r >= g >= b) sample in that band, spread [LIGHT_MIN_CHROMA]..[MIN_SKIN_CHROMA]-1, with
     * the hue window of [isDarkSkin] counts as skin. Cream and light beige surfaces pass too.
     */
    fun isLightSkin(r: Int, g: Int, b: Int): Boolean {
        if (r < g || g < b) return false
        val chroma = r - b
        if (chroma < LIGHT_MIN_CHROMA || chroma >= MIN_SKIN_CHROMA) return false
        if (luma(r, g, b) < LIGHT_MIN_Y) return false
        val hue60 = (g - b) * 60
        return hue60 >= DARK_HUE_MIN * chroma && hue60 <= DARK_HUE_MAX * chroma
    }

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
     * 3.1.0 fair skin share (the default, [RULE_FAIR]): the share of samples that are *not
     * confidently something else*. Skin ([isSkin] or [isDarkSkin]), gray and undecided samples all
     * count; only chromatic, clearly non-skin samples (a blue or red shirt, coloured text cards,
     * sky, grass) count against the box. So [MaskRules.decide] drops a box for its colour only
     * when at least 1 - minSkin of it is clearly not skin.
     *
     * Why: [ratio] counts a sample as skin only inside a fixed YCbCr box, so it missed the lightest
     * and the darkest skin tones (synthetic Monk Skin Tone swatches, 65 % of a box over 10
     * backgrounds, 6 light levels, 4 colour casts: 29 % of correct boxes dropped, MST 1-2 and 9-10
     * about half; with this rule 2.7 %, and 0 % in neutral light; tools/eval/skin_fairness.py).
     * Coloured shirts, sky and grass are still dropped. On 150 generated harmless screens in 8
     * looks (plain, gray, sepia, warm, cool, inverted, rotated, dim) it added 1 false mask in
     * 1 200 (tools/eval/false_positive_eval.py --transform). The same -1 as [ratio] when
     * more than [MAX_GRAY] of the samples are gray, so [MaskRules.SKIP_FLAT] keeps its meaning.
     */
    fun ratioFair(pixels: IntArray, stride: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return -1f
        var notSkin = 0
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
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                when {
                    chroma < GRAY_SPREAD -> gray++
                    chroma < MIN_SKIN_CHROMA -> Unit // undecided: not evidence against skin
                    isSkin(r, g, b) || isDarkSkin(r, g, b) -> Unit
                    else -> notSkin++
                }
            }
        }
        val total = GRID * GRID
        if (gray > MAX_GRAY * total) return -1f
        return (total - notSkin).toFloat() / total
    }

    /**
     * 3.4.0: chromatic skin test for [ratioSkin]. Extends [isSkin] in two narrow ways that keep
     * clothing (blue, red, orange, green, purple, teal, sky, olive) excluded:
     * - magenta-cast skin (Cb up to 140, still well below purple 174 and sky 168) down to luma 36;
     * - bright pale skin (MST 3-4, luma >= 160) where R clips near 255 and sensor noise dips Cr to
     *   129..132 or pushes G slightly above R.
     */
    fun isChromaticSkin(r: Int, g: Int, b: Int): Boolean {
        val hi = max(r, max(g, b))
        val lo = min(r, min(g, b))
        if (hi - lo < MIN_SKIN_CHROMA) return false
        val y = luma(r, g, b)
        val cb = 128 + ((-43 * r - 85 * g + 128 * b) shr 8)
        val cr = 128 + ((128 * r - 107 * g - 21 * b) shr 8)
        if (isRedFabric(r, g, b, cr)) return false
        if (y > 35 && cb in 77..140 && cr in 133..173) return true
        return y >= 160 && r + 5 >= g && g >= b && r - b >= 20 && cb in 77..127 && cr in 129..173
    }

    /**
     * 3.4.0: skin test on a luma-bucket average in [ratioSkin], where sensor noise has averaged
     * out across the bucket. Covers [isChromaticSkin], dark skin (luma 12..99, relative chroma >=
     * 12 % of R), mid- and light-luma low-chroma warm skin (MST 1-2 across dim to bright light,
     * filling the 3.2.0 gap at luma 100..149), and magenta-cast dark/light skin (R >= B > G).
     */
    fun isDenoisedSkin(r: Int, g: Int, b: Int): Boolean {
        if (isChromaticSkin(r, g, b)) return true
        val y = luma(r, g, b)
        if (y < DARK_MIN_Y) return false
        val chroma = max(r, max(g, b)) - min(r, min(g, b))
        if (chroma < DARK_MIN_CHROMA || chroma >= BUCKET_MAX_CHROMA) return false
        if (r >= g && r >= b) {
            if (r - g >= 40 && g * 100 < r * 45) return false
            if (g >= b) {
                if (y < DARK_MAX_Y && chroma * 100 < r * DARK_REL_CHROMA_PCT) return false
                val hue60 = (g - b) * 60
                return hue60 >= DARK_HUE_MIN * chroma && hue60 <= DARK_HUE_MAX * chroma
            }
            val cb = 128 + ((-43 * r - 85 * g + 128 * b) shr 8)
            val cr = 128 + ((128 * r - 107 * g - 21 * b) shr 8)
            if (isRedFabric(r, g, b, cr)) return false
            return cb in 77..140 && cr in 132..173
        }
        return false
    }

    /** Low-chroma bucket ceiling for [ratioSkin]: below olive (50) and coloured shirts. */
    private const val BUCKET_MAX_CHROMA = 48
    /** Luma split between the dark, mid and light denoising buckets in [ratioSkin]. */
    private const val BUCKET_DARK_Y = 100
    private const val BUCKET_LIGHT_Y = 165
    /** Bright near-achromatic ceiling (cool-cast pale skin): max >= 120 and chroma < 17 % of max. */
    private const val BRIGHT_GRAY_MIN_MAX = 120
    private const val BRIGHT_GRAY_MAX_PCT = 17

    /**
     * 3.2.0 skin share (updated in 3.4.0, default [RULE_SKIN]): "mask only when more than 70 % of
     * the box is skin-coloured, dark to light".
     *
     * 3.4.0 fix for Monk Skin Tone 1-2 and 9-10 under sensor noise: in 3.2.0, per-pixel channel
     * ordering (`r >= g >= b`) and narrow chroma gates dropped 66-97 % of 90 %-skin boxes on the
     * extreme tones at σ = 7 noise, because `r - g` and `g - b` are only 4-9 counts there.
     *
     * Now clearly chromatic skin ([isChromaticSkin]) counts immediately, while low-to-moderate
     * chroma samples (< [BUCKET_MAX_CHROMA]) are accumulated into three luma buckets (dark, mid,
     * light — stack primitives only, zero allocation) so sensor noise averages out without mixing
     * a bright shirt with dark skin or a dark shirt with light skin. Each bucket's mean is then
     * tested as skin ([isDenoisedSkin]) or achromatic gray; mixed or coloured shirts stay non-skin
     * and drop as in 3.2.0.
     *
     * The same -1 as [ratio] when more than [MAX_GRAY] of the samples are gray (a black-and-white
     * image: colour decides nothing, the mask stays). Skin-coloured fabric (brown, tan, beige,
     * pink, cream) is skin by colour (tools/eval/skin_fairness.py).
     */
    fun ratioSkin(pixels: IntArray, stride: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return -1f
        var skin = 0
        var gray = 0
        // Three luma buckets (0: y < 100, 1: 100..164, 2: y >= 165) in stack primitives (zero alloc).
        var c0 = 0; var r0 = 0; var g0 = 0; var b0 = 0; var gp0 = 0; var wp0 = 0
        var c1 = 0; var r1 = 0; var g1 = 0; var b1 = 0; var gp1 = 0; var wp1 = 0
        var c2 = 0; var r2 = 0; var g2 = 0; var b2 = 0; var gp2 = 0; var wp2 = 0
        for (j in 0 until GRID) {
            val py = y0 + ((2 * j + 1) * h) / (2 * GRID)
            val row = py * stride
            for (i in 0 until GRID) {
                val px = pixels[row + x0 + ((2 * i + 1) * w) / (2 * GRID)]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (isChromaticSkin(r, g, b)) {
                    skin++
                } else {
                    val chroma = max(r, max(g, b)) - min(r, min(g, b))
                    val isG = chroma < GRAY_SPREAD
                    if (chroma < BUCKET_MAX_CHROMA) {
                        val y = luma(r, g, b)
                        val isW = isDarkSkin(r, g, b) || isLightSkin(r, g, b)
                        when {
                            y < BUCKET_DARK_Y -> {
                                c0++; r0 += r; g0 += g; b0 += b
                                if (isW) wp0++ else if (isG) gp0++
                            }
                            y < BUCKET_LIGHT_Y -> {
                                c1++; r1 += r; g1 += g; b1 += b
                                if (isW) wp1++ else if (isG) gp1++
                            }
                            else -> {
                                c2++; r2 += r; g2 += g; b2 += b
                                if (isW) wp2++ else if (isG) gp2++
                            }
                        }
                    } else if (isG) {
                        gray++
                    }
                }
            }
        }
        // Resolve each bucket without allocating an array or lambda.
        if (c0 > 0) {
            val mr = r0 / c0; val mg = g0 / c0; val mb = b0 / c0
            val hi = max(mr, max(mg, mb)); val mc = hi - min(mr, min(mg, mb))
            when {
                isDenoisedSkin(mr, mg, mb) -> skin += c0
                wp0 * 2 >= c0 -> { skin += wp0; gray += gp0 }
                mc < GRAY_SPREAD && (gp0 + wp0) * 3 >= c0 -> gray += c0
                hi >= BRIGHT_GRAY_MIN_MAX && mc * 100 < hi * BRIGHT_GRAY_MAX_PCT -> {
                    gray += c0 - wp0; skin += wp0
                }
                else -> { gray += gp0; skin += wp0 }
            }
        }
        if (c1 > 0) {
            val mr = r1 / c1; val mg = g1 / c1; val mb = b1 / c1
            val hi = max(mr, max(mg, mb)); val mc = hi - min(mr, min(mg, mb))
            when {
                isDenoisedSkin(mr, mg, mb) -> skin += c1
                wp1 * 2 >= c1 -> { skin += wp1; gray += gp1 }
                mc < GRAY_SPREAD && (gp1 + wp1) * 3 >= c1 -> gray += c1
                hi >= BRIGHT_GRAY_MIN_MAX && mc * 100 < hi * BRIGHT_GRAY_MAX_PCT -> {
                    gray += c1 - wp1; skin += wp1
                }
                else -> { gray += gp1; skin += wp1 }
            }
        }
        if (c2 > 0) {
            val mr = r2 / c2; val mg = g2 / c2; val mb = b2 / c2
            val hi = max(mr, max(mg, mb)); val mc = hi - min(mr, min(mg, mb))
            when {
                isDenoisedSkin(mr, mg, mb) -> skin += c2
                wp2 * 2 >= c2 -> { skin += wp2; gray += gp2 }
                mc < GRAY_SPREAD && (gp2 + wp2) * 3 >= c2 -> gray += c2
                hi >= BRIGHT_GRAY_MIN_MAX && mc * 100 < hi * BRIGHT_GRAY_MAX_PCT -> {
                    gray += c2 - wp2; skin += wp2
                }
                else -> { gray += gp2; skin += wp2 }
            }
        }
        val total = GRID * GRID
        if (gray > MAX_GRAY * total) return -1f
        return skin.toFloat() / total
    }

    /** The skin share of [rule] ([RULE_STRICT], [RULE_FAIR] or [RULE_SKIN]); no allocation. */
    fun ratioFor(rule: Int, pixels: IntArray, stride: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        if (SafeFrameNative.enabled) {
            // 3.6.0: NaN = the native call failed (bad bounds, caught panic): Kotlin path.
            val r = SafeFrameNative.nativeSkinRatioFor(rule, pixels, stride, x0, y0, x1, y1)
            if (!r.isNaN()) return r
        }
        return when (rule) {
            RULE_STRICT -> ratio(pixels, stride, x0, y0, x1, y1)
            RULE_FAIR -> ratioFair(pixels, stride, x0, y0, x1, y1)
            else -> ratioSkin(pixels, stride, x0, y0, x1, y1)
        }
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
     * phone test (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Detection log") shows the weighted share separates shirts from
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
        if (SafeFrameNative.enabled) {
            val r = SafeFrameNative.nativeSkinSpread(pixels, stride, x0, y0, x1, y1)
            if (!r.isNaN()) return r
        }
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

    /** Minimum pixel thickness/width of an outside band for [haloFor] to consider it readable. */
    private const val MIN_HALO_BAND_PX = 4

    /**
     * 3.5.5: measures bare-skin share in the bands *outside* a `COVERED` box `[x0, y0, x1, y1]`
     * inside a `[imgW] x [imgH]` tile (stride [imgW]), written into [out] as
     * `[topSkin, bottomSkin, sideSkin]`.
     *
     * Used to distinguish swimwear / underwear (bare skin both above AND below the fabric) from
     * plain T-shirts / jeans (fabric covers the belly below a T-shirt and the waist/legs around
     * pants or shorts). Returns -1f for any band clipped out of bounds or grayscale; zero allocation.
     */
    fun haloFor(
        rule: Int, pixels: IntArray, imgW: Int, imgH: Int,
        x0: Int, y0: Int, x1: Int, y1: Int, out: FloatArray
    ) {
        if (SafeFrameNative.enabled &&
            SafeFrameNative.nativeSkinHaloFor(rule, pixels, imgW, imgH, x0, y0, x1, y1, out)
        ) {
            return
        }
        val bw = (x1 - x0).coerceAtLeast(1)
        val bh = (y1 - y0).coerceAtLeast(1)
        val gapY = max(2, (bh * 0.08f).toInt())
        val gapX = max(2, (bw * 0.08f).toInt())
        val bandH = (bh * 0.45f).toInt().coerceIn(8, 48)
        val bandW = (bw * 0.35f).toInt().coerceIn(6, 40)

        fun band(bx0: Int, by0: Int, bx1: Int, by1: Int): Float {
            val l = bx0.coerceIn(0, imgW)
            val t = by0.coerceIn(0, imgH)
            val r = bx1.coerceIn(0, imgW)
            val b = by1.coerceIn(0, imgH)
            if (r - l < MIN_HALO_BAND_PX || b - t < MIN_HALO_BAND_PX) return -1f
            return ratioFor(rule, pixels, imgW, l, t, r, b)
        }

        // 3.5.7: inset top/bottom halo bands horizontally by 15 % on each side (central 70 % of
        // the torso) so bare arms next to a cinched-waist dress never pollute the belly band.
        val insetX = if (bw >= 12) (bw * 0.15f).toInt() else 0
        val topS = band(x0 + insetX, y0 - gapY - bandH, x1 - insetX, y0 - gapY)
        val botS = band(x0 + insetX, y1 + gapY, x1 - insetX, y1 + gapY + bandH)
        val leftS = band(x0 - gapX - bandW, y0, x0 - gapX, y1)
        val rightS = band(x1 + gapX, y0, x1 + gapX + bandW, y1)
        val sideS = when {
            leftS >= 0f && rightS >= 0f -> (leftS + rightS) * 0.5f
            leftS >= 0f -> leftS
            rightS >= 0f -> rightS
            else -> -1f
        }
        out[0] = topS
        out[1] = botS
        out[2] = sideS
    }
}

/**
 * Size rule (2.5.0): small boxes are mostly text, icons and thumbnails (detection log 2026-11-23:
 * 99% of the masks were under 1% of the screen, and small boxes score lower). A box under
 * [SMALL_BOX_AREA] of the screen needs its class threshold + [SMALL_BOX_BOOST] (at most
 * [MAX_THRESHOLD]); under [TINY_BOX_AREA] it needs at least [TINY_BOX_MIN_SCORE] as well.
 * The values can be tuned remotely within limits ([DetectionTuning]).
 */
object SizeRule {
    /**
     * 3.5.4: lowered so body parts inside 1/8- and 1/12-screen thumbnails (~0.25-0.8 % of the
     * screen) are no longer penalised by +20 % or forced to 0.80, while sub-icon specks still get
     * a stricter score. Remotely tunable within [DetectionTuning].
     */
    const val SMALL_BOX_AREA = 0.002f
    const val SMALL_BOX_BOOST = 0.10f
    const val MAX_THRESHOLD = 0.90f
    const val TINY_BOX_AREA = 0.0005f
    const val TINY_BOX_MIN_SCORE = 0.65f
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
    val maxArea: Float = SizeRule.MAX_AREA,
    /**
     * 2.18.3: how long a masked box stays under its plate on a still screen without the model
     * seeing it again ([PlateMemory]: the capture records our own black plate, so the model cannot
     * see under it). 0 switches the plate memory off (2.18.2 behaviour). Held inside
     * 0..[MAX_HOLD_MS]; a longer hold only ever keeps a plate up longer.
     */
    val holdMaxMs: Long = PlateMemory.HOLD_MAX_MS,
    /**
     * 2.18.3: mean luma difference (0..255) of the ring around a held plate over which the hold
     * ends (the content around it changed). Held inside [MIN_RING_TOLERANCE]..[MAX_RING_TOLERANCE].
     */
    val ringTolerance: Int = PlateMemory.RING_TOLERANCE,
    /**
     * Which skin share the detector measures: [SkinTone.RULE_SKIN] (3.2.0 default, skin-coloured
     * samples dark to light), [SkinTone.RULE_FAIR] (3.1.0, `"skinRule": 2`) or
     * [SkinTone.RULE_STRICT] (3.0.0, `"skinRule": 1`). Anything else takes the default.
     */
    val skinRule: Int = SkinTone.RULE_SKIN,
    /**
     * 3.1.0: how many earlier analysed frames may confirm a weak detection ([TemporalConfirm]).
     * 2 (default) = "2 of the last 3 frames"; 1 = only the previous frame, the 3.0.0 rule and the
     * kill switch `"confirmWindow": 1`. Held inside 1..[TemporalConfirm.MAX_WINDOW].
     */
    val confirmWindow: Int = TemporalConfirm.DEFAULT_WINDOW,
    /**
     * 3.6.0: how the live screen is analysed. [SCHEDULER_GRID] (1, default): the live screen is
     * divided into 3 overlapping squares (320x320 on a 320-wide capture) driven by [GridScheduler].
     * [SCHEDULER_TILES] (0): the legacy whole-screen 2-tile path, kept as a remote kill switch
     * (`"scheduler": 0` in config.json). Anything else takes the default.
     */
    val scheduler: Int = SCHEDULER_GRID,
    /**
     * 3.6.2: motion-following plates while scrolling ([MOTION_ON], default). A frame whose content
     * moved as one vertical scroll is not treated as a new scene: the boxes of the squares not
     * analysed in it move with the content instead of being dropped, the plate memory moves too,
     * plates are grown ahead in the scroll direction, and the square at the incoming edge is
     * analysed in every slot. [MOTION_OFF] (`"motion": 0` in config.json) restores 3.6.1.
     */
    val motion: Int = MOTION_ON,
    /** 4.3.5: [CrossScaleCheck] on (1, default) or off (`"scaleCheck": 0`, the 4.3.4 rules). */
    val scaleCheck: Int = 1,
    /** 4.3.5: [SkinFirstOrder] on (1, default) or off (`"skinFirst": 0`, the fixed order). */
    val skinFirst: Int = 1
) {
    val scaleCheckOn: Boolean get() = scaleCheck == 1
    val skinFirstOn: Boolean get() = skinFirst == 1

    /** 3.6.2: whether the motion-following path is on. */
    val motionOn: Boolean get() = motion == MOTION_ON

    /** Whether a live frame takes the grid scheduler path. */
    fun usesGrid(): Boolean = scheduler == SCHEDULER_GRID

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
            maxArea = if (maxArea.isNaN()) SizeRule.MAX_AREA else maxArea.coerceIn(MIN_HUGE_AREA, MAX_HUGE_AREA),
            holdMaxMs = holdMaxMs.coerceIn(0L, MAX_HOLD_MS),
            ringTolerance = ringTolerance.coerceIn(MIN_RING_TOLERANCE, MAX_RING_TOLERANCE),
            skinRule = if (skinRule in SkinTone.RULE_STRICT..SkinTone.RULE_SKIN) skinRule else SkinTone.RULE_SKIN,
            confirmWindow = confirmWindow.coerceIn(1, TemporalConfirm.MAX_WINDOW),
            scheduler = if (scheduler == SCHEDULER_TILES || scheduler == SCHEDULER_GRID) scheduler else SCHEDULER_GRID,
            motion = if (motion == MOTION_OFF || motion == MOTION_ON) motion else MOTION_ON,
            scaleCheck = if (scaleCheck == 0) 0 else 1,
            skinFirst = if (skinFirst == 0) 0 else 1
        )
    }

    companion object {
        val DEFAULT = DetectionTuning()

        /** Legacy whole-screen 2-tile path (`"scheduler": 0` remote kill switch). */
        const val SCHEDULER_TILES = 0
        /** 3.6.0 default: 3 overlapping squares driven by [GridScheduler]. */
        const val SCHEDULER_GRID = 1

        /** 3.6.2: `"motion": 0` remote kill switch: scrolling is handled as in 3.6.1. */
        const val MOTION_OFF = 0
        /** 3.6.2 default: plates follow a measured scroll. */
        const val MOTION_ON = 1

        /** 3.2.0: 0.70, the built-in skin minimum; the relay may lower it, never raise it. */
        const val MAX_MIN_SKIN = 0.70f
        const val MAX_SMALL_BOX_BOOST = 0.30f
        /**
         * 4.0.8: lowered from 0.90 to 0.80. At 0.90 a compromised relay could require a near-
         * perfect score from every box under [MAX_TINY_BOX_AREA] of the screen — in practice
         * unmaskable, i.e. the protection off for small detections inside the clamp limits. 0.80
         * is still strict for specks and equals [MaskRules.EXPLICIT_ALWAYS], the score real
         * detections reach. Reviewed and kept: [MAX_SMALL_BOX_BOOST] 0.30 (with the 0.45 score
         * floor a small box needs at most 0.75 — strict but reachable) and [MAX_SMALL_BOX_AREA] /
         * [MAX_TINY_BOX_AREA] (the owner's list; they only widen which boxes the size rule
         * applies to, and the boost cap above bounds the damage).
         */
        const val MAX_TINY_BOX_MIN_SCORE = 0.80f
        // Not in the owner's list, but needed for the same guarantee: "every box is tiny" with
        // a 0.9 minimum would switch the protection off just as well. Twice the defaults.
        const val MAX_SMALL_BOX_AREA = 0.02f
        const val MAX_TINY_BOX_AREA = 0.006f
        const val MAX_CONFIRM_MARGIN = 0.30f
        const val MAX_APP_BOOST = 0.30f
        /** 2.8.0 huge-box limit: loosest a remote config may set it (60% of the screen). */
        const val MAX_HUGE_AREA = 0.60f
        /**
         * Floor for the same field. 4.0.8: raised from 0.10 to 0.25 — at 0.10 a compromised relay
         * could declare every box over 10% of the screen "huge" ([MaskRules.SKIP_HUGE]) and switch
         * off masking for exactly the large, high-score detections, inside the clamp limits. At
         * 0.25 the relay can only skip boxes over a quarter of the screen, which no real body
         * part reaches; the default stays [SizeRule.MAX_AREA] (0.35).
         */
        const val MIN_HUGE_AREA = 0.25f
        /** 2.18.3 plate memory: longest hold a remote config may set (2 minutes). */
        const val MAX_HOLD_MS = 120_000L
        const val MIN_RING_TOLERANCE = 2
        const val MAX_RING_TOLERANCE = 32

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

    // --- Protection 2.0 decision-layer codes (append-only, never renumber 0..10 above) ---
    // All Protection2 features are default OFF (Protection2Tuning.DEFAULT); when off, none of
    // these codes is ever produced and every decision is bit-for-bit the legacy one.

    /**
     * Protection 2.0: the box passed every legacy rule but its score sits inside the recheck
     * band just above the effective threshold — too close to the line to mask on one look.
     * The same model re-runs on the same region next slot (existing pending-confirmation
     * infrastructure); not masked yet.
     */
    const val P2_RECHECK_PENDING = 11

    /**
     * Protection 2.0: the same-model recheck confirmed the box (second look still over the
     * effective threshold). Masked when the recheck feature is on. The decision layer returns this
     * code; current detector logging intentionally records the legacy decision before the P2 hook
     * until final-decision logging is integrated.
     */
    const val P2_RECHECK_CONFIRMED = 12

    /**
     * Protection 2.0: the same-model recheck cleared the box (second look fell under the
     * effective threshold). Not masked. Only produced when the recheck feature is on.
     */
    const val P2_RECHECK_CLEARED = 13

    /**
     * Protection 2.0: the context feature skipped the box (surrounding-region context vetoed
     * it). Default OFF; only produced when the context feature is on.
     */
    const val P2_CONTEXT_SKIP = 14

    /**
     * Protection 2.0: the multi-view feature skipped the box (a second view of the same region
     * did not reproduce it). Default OFF; only produced when the multi-view feature is on.
     */
    const val P2_MULTIVIEW_SKIP = 15
    /** 4.3.5: found in a small square, while the big square saw nothing there ([CrossScaleCheck]). */
    const val SKIP_SCALE = 16

    /** Bare genitalia / anus at this score or more is masked whatever the size or colour. */
    const val EXPLICIT_ALWAYS = 0.80f

    /**
     * 3.6.0 (owner's request, lowered from 0.60): no box under this score is masked, whatever its
     * class threshold (those start at 0.30). Not remote-tunable. The detector applies it to the
     * class threshold ([floorThreshold]), so the size rule, the temporal check and the ledger see
     * it too.
     */
    const val MIN_MASK_SCORE = 0.45f

    /**
     * Exposed NudeNet classes always masked under the 70 % skin rule (`MASKED_CLASSES`).
     */
    val MASKED_CLASSES = intArrayOf(2, 3, 4, 5, 6, 13, 14)

    /**
     * 3.5.5: covered classes (`0` genitalia, `15` anus, `16` breast, `17` buttocks covered) that
     * are evaluated ONLY through the strict bikini/underwear Skin Halo rule ([decideCovered]).
     * Plain T-shirts, shorts and jeans have fabric immediately above or below the box and are
     * rejected cleanly.
     */
    val BIKINI_COVERED_CLASSES = intArrayOf(0, 15, 16, 17)

    /** All 11 classes scanned per anchor in `collectLane`: exposed + Skin-Halo-gated covered. */
    val DETECTED_CLASSES = intArrayOf(0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17)

    /** Minimum confidence for standalone covered bikini/underwear (higher than bare 0.45). */
    const val BIKINI_MIN_SCORE = 0.55f
    /** Both top AND bottom outside bands must hold at least this share of bare skin (rejects dresses, T-shirts & jeans). */
    const val BIKINI_HALO_BAND_MIN = 0.50f
    /** Average across top, bottom and side bands outside a standalone bikini box. */
    const val BIKINI_HALO_AVG_MIN = 0.55f
    /** Open-side skin share required when an adjacent confirmed bare BELLY already anchors the other side. */
    const val BIKINI_BELLY_BAND_MIN = 0.35f

    /** 3.2.0: a covered-body-part class (gated by [decideCovered], never masked as plain clothing). */
    fun isCovered(cls: Int) = cls == 0 || cls == 15 || cls == 16 || cls == 17

    /**
     * Whether a confirmed bare BELLY box `(bl, bt, br, bb)` sits immediately adjacent to a covered
     * candidate `(cl, ct, cr, cb)`: below for `BREAST_COVERED` ([expectBellyBelow] = true), or
     * above for `GENITALIA/BUTTOCKS/ANUS_COVERED` ([expectBellyBelow] = false). Pure.
     */
    fun isAdjacentBelly(
        cl: Float, ct: Float, cr: Float, cb: Float,
        bl: Float, bt: Float, br: Float, bb: Float,
        expectBellyBelow: Boolean
    ): Boolean {
        val cw = cr - cl; val ch = cb - ct
        val bw = br - bl; val bh = bb - bt
        if (cw <= 0f || ch <= 0f || bw <= 0f || bh <= 0f) return false
        val horizOverlap = min(cr, br) - max(cl, bl)
        if (horizOverlap <= 0.15f * min(cw, bw)) return false
        val maxGap = max(ch, bh) * 0.75f
        return if (expectBellyBelow) {
            // Belly sits below breast_covered (touching, slightly overlapping, or within maxGap).
            bt >= ct && bt <= cb + maxGap && bb > cb
        } else {
            // Belly sits above bikini bottom (touching, slightly overlapping, or within maxGap).
            bb <= cb && bb >= ct - maxGap && bt < ct
        }
    }

    /** [classThreshold] raised to [MIN_MASK_SCORE]. */
    fun floorThreshold(classThreshold: Float): Float = max(classThreshold, MIN_MASK_SCORE)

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
     * confirm it with a phone test before relying on it (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Detection log").
     */
    const val MIN_SPREAD = 6f

    /**
     * 2.8.0 edge limit (idea 69, [EdgeDensity.ratio]): above this share of high-gradient cells a
     * small box is text, an icon or a UI control, not a body part.
     */
    const val MAX_EDGE = 0.55f

    /** 2.8.0: a box inside the chrome band is skipped only up to this area (idea 70). */
    const val CHROME_MAX_AREA = 0.03f

    /** Area cap for the flatness and edge-density UI/clothing filters (keeps guarding up to 1 %). */
    const val FLAT_EDGE_MAX_AREA = 0.01f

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
     *  1. class threshold, at least [MIN_MASK_SCORE] (3.2.0) → [BELOW]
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
        // 3.2.0: the class threshold is never under MIN_MASK_SCORE, here and in the size rule.
        val th = floorThreshold(classThreshold)
        if (score < th) return BELOW
        if (isExplicitExposed(cls) && score >= EXPLICIT_ALWAYS) return MASK
        // Chrome: a status bar, a navigation bar or a tab bar. The smallest real body part is
        // larger than 3% of the screen; anything that fits the band is a UI label or an icon.
        if (chrome && area <= CHROME_MAX_AREA) return SKIP_CHROME
        if (score < SizeRule.threshold(th, area, t)) return SKIP_SIZE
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
        if (spread >= 0f && skin >= 0f && spread < MIN_SPREAD && area < FLAT_EDGE_MAX_AREA) return SKIP_FLAT
        if (edgeDensity >= 0f && edgeDensity > MAX_EDGE && area < FLAT_EDGE_MAX_AREA) return SKIP_EDGE
        return MASK
    }

    /**
     * 3.5.5: decision for a `COVERED` candidate (`0, 15, 16, 17`) using its *outside* Skin Halo
     * ([haloTop], [haloBottom], [haloSide]) and optional adjacent confirmed bare BELLY anchor
     * ([bellyAdjacent]).
     *
     * Guarantees plain short-sleeve T-shirts, tank tops, crop-tops, shorts and jeans are NEVER
     * masked (they have fabric directly below the chest or above/below the waist), while two-piece
     * bikini tops and bottoms surrounded by bare skin ARE masked. Grayscale (-1) never passes.
     */
    fun decideCovered(
        cls: Int, score: Float, area: Float,
        haloTop: Float, haloBottom: Float, haloSide: Float,
        classThreshold: Float, t: DetectionTuning,
        aspect: Float = 1f,
        chrome: Boolean = false,
        bellyAdjacent: Boolean = false
    ): Int {
        val baseFloor = if (bellyAdjacent) MIN_MASK_SCORE else BIKINI_MIN_SCORE
        val th = max(classThreshold, baseFloor)
        if (score < th) return BELOW
        if (chrome && area <= CHROME_MAX_AREA) return SKIP_CHROME
        if (score < SizeRule.threshold(th, area, t)) return SKIP_SIZE
        if (area > t.maxArea) return SKIP_HUGE
        if (aspect > MAX_ASPECT) return SKIP_SHAPE
        if (aspect > maxAspectFor(cls)) return SKIP_ASPECT
        val passesHalo = if (bellyAdjacent) {
            if (cls == 16) {
                // Bikini top above confirmed bare belly: upper chest/collarbone must also be bare skin
                // (rules out crew-neck crop-top T-shirts).
                haloTop >= BIKINI_BELLY_BAND_MIN
            } else {
                // Bikini bottom below confirmed bare belly: thighs below must also be bare skin
                // (rules out jeans / leggings / long pants).
                haloBottom >= BIKINI_BELLY_BAND_MIN
            }
        } else {
            // Standalone: BOTH above AND below the fabric must be confirmed chromatic bare skin
            // (a normal short-sleeve T-shirt has fabric below -> haloBottom ~0; shorts+shirt has
            // fabric above -> haloTop ~0; grayscale returns -1 and never passes).
            if (haloTop < BIKINI_HALO_BAND_MIN || haloBottom < BIKINI_HALO_BAND_MIN) {
                false
            } else {
                val avg = if (haloSide >= 0f) (haloTop + haloBottom + haloSide) / 3f else (haloTop + haloBottom) * 0.5f
                avg >= BIKINI_HALO_AVG_MIN
            }
        }
        return if (passesHalo) MASK else SKIP_SKIN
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
 * Temporal check (2.6.0): a weak detection (score under its threshold + margin) is masked only if
 * the previous analysed frame had a box of the same body part over it (IoU >= [MATCH_IOU]). One
 * frame false alarms (a pattern, a blur, a scroll) then never flash a plate. Strong detections and
 * bare genitalia/anus at [MaskRules.EXPLICIT_ALWAYS]+ are masked at once, as before.
 *
 * 3.1.0, "2 of the last 3": with a window of 2 ([DEFAULT_WINDOW]) either of the two previous
 * analysed frames confirms. A borderline score that dips under its threshold on every other frame
 * (A, -, A, -) was never masked with the previous frame alone; now it is from its second hit on.
 * A detection the model sees on consecutive frames is masked exactly as early as before (second
 * analysed frame: 200 ms at 5 FPS). Measured on 150 scrolled harmless sequences (8 frames each):
 * plates on 61 of 1 200 frames instead of 60 (tools/eval/temporal_confirm_sim.py). Window 1 = 3.0.0.
 *
 * Frames further apart than [MAX_GAP_MS] do not confirm each other. Fixed arrays, no allocation.
 * Not thread-safe: one instance per detector, called from its analysis thread.
 */
class TemporalConfirm(private val capacity: Int = 64) {
    companion object {
        const val DEFAULT_MARGIN = 0.15f
        const val MATCH_IOU = 0.30f
        /** 3.1.0: earlier analysed frames that may confirm (2 = "2 of the last 3"). */
        const val DEFAULT_WINDOW = 2
        /** Most earlier frames kept (the arrays below hold this many). */
        const val MAX_WINDOW = 2
        /**
         * Longer than the gap between two *analysed* frames. The slowest scan frequency is one
         * frame every 2 s; on a static screen the 2.8.0 forced rescan makes that 4 s (2.14.1:
         * raised from 2.5 s, which the 4 s rescan defeated — every analysed static frame looked
         * "too far apart" and weak detections were never confirmed while the screen was still).
         */
        const val MAX_GAP_MS = 4_500L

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

    // 3.1.0: the frame before the previous one, for the "2 of the last 3" window.
    private var prev2L = FloatArray(capacity); private var prev2T = FloatArray(capacity)
    private var prev2R = FloatArray(capacity); private var prev2B = FloatArray(capacity)
    private var prev2Part = IntArray(capacity)
    private var prev2Count = 0
    private var prev2At = Long.MIN_VALUE

    private var curL = FloatArray(capacity); private var curT = FloatArray(capacity)
    private var curR = FloatArray(capacity); private var curB = FloatArray(capacity)
    private var curPart = IntArray(capacity)
    private var curCount = 0
    private var curAt = 0L

    /**
     * Starts a frame analysed at [now]. Earlier frames more than [maxGapMs] (or [maxGap2Ms] for
     * the frame before last) ago do not confirm. The 3-square path passes its revisit window and
     * twice that for [prev2] ([RegionTemporal]); every other caller keeps [MAX_GAP_MS] for both.
     */
    fun begin(now: Long, maxGapMs: Long = MAX_GAP_MS, maxGap2Ms: Long = maxGapMs) {
        curCount = 0
        curAt = now
        if (prevAt == Long.MIN_VALUE || now - prevAt > maxGapMs) prevCount = 0
        if (prev2At == Long.MIN_VALUE || now - prev2At > maxGap2Ms) prev2Count = 0
    }

    /**
     * Read-only check against this history's most recent finished run ([prev]), if it occurred at
     * most [maxGapMs] before [now]. Used by [RegionTemporal] for cross-square confirmation in
     * overlap zones without mutating the other square's history. No allocation.
     */
    fun seenInLast(cls: Int, l: Float, t: Float, r: Float, b: Float, now: Long, maxGapMs: Long): Boolean {
        if (prevCount == 0 || prevAt == Long.MIN_VALUE) return false
        val age = now - prevAt
        if (age < 0L || age > maxGapMs) return false
        val part = part(cls)
        for (i in 0 until prevCount) {
            if (prevPart[i] != part) continue
            if (DetectionMath.iou(prevL[i], prevT[i], prevR[i], prevB[i], l, t, r, b) >= MATCH_IOU) return true
            if (scrolled(prevL[i], prevT[i], prevR[i], prevB[i], l, t, r, b)) return true
        }
        return false
    }

    /**
     * Whether the previous frame had a box of the same body part over this one, or (2.7.0) the
     * same box moved by a scroll: about the same size, at most one box height up or down and a
     * quarter width sideways. At 2 FPS a scrolled image no longer overlaps itself enough for IoU.
     */
    fun seenBefore(cls: Int, l: Float, t: Float, r: Float, b: Float, window: Int = 1): Boolean {
        val part = part(cls)
        for (i in 0 until prevCount) {
            if (prevPart[i] != part) continue
            if (DetectionMath.iou(prevL[i], prevT[i], prevR[i], prevB[i], l, t, r, b) >= MATCH_IOU) return true
            if (scrolled(prevL[i], prevT[i], prevR[i], prevB[i], l, t, r, b)) return true
        }
        if (window < 2) return false
        // 3.1.0: the frame before the previous one (same tests). A scroll over two frames can move
        // a box twice as far, so the scroll test is the plain one: it stays the conservative side.
        for (i in 0 until prev2Count) {
            if (prev2Part[i] != part) continue
            if (DetectionMath.iou(prev2L[i], prev2T[i], prev2R[i], prev2B[i], l, t, r, b) >= MATCH_IOU) return true
            if (scrolled(prev2L[i], prev2T[i], prev2R[i], prev2B[i], l, t, r, b)) return true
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
        // 3.1.0: three sets rotate, prev2 <- prev <- cur <- (old prev2's arrays). No allocation.
        var x = prev2L; prev2L = prevL; prevL = curL; curL = x
        x = prev2T; prev2T = prevT; prevT = curT; curT = x
        x = prev2R; prev2R = prevR; prevR = curR; curR = x
        x = prev2B; prev2B = prevB; prevB = curB; curB = x
        val p = prev2Part; prev2Part = prevPart; prevPart = curPart; curPart = p
        prev2Count = prevCount
        prev2At = prevAt
        prevCount = curCount
        prevAt = curAt
        curCount = 0
    }

    /** A frame where nothing was analysed (inference failed): forget the previous one. */
    fun reset() {
        prevCount = 0
        prev2Count = 0
        curCount = 0
        prevAt = Long.MIN_VALUE
        prev2At = Long.MIN_VALUE
    }

    /**
     * Whether a detection that [MaskRules.decide] would mask must wait for a second frame.
     * [threshold] is the effective threshold (class + app boost + size rule).
     */
    fun mustWait(
        cls: Int, score: Float, threshold: Float, margin: Float, l: Float, t: Float, r: Float, b: Float,
        window: Int = 1
    ): Boolean {
        if (margin <= 0f) return false
        if (MaskRules.isExplicitExposed(cls) && score >= MaskRules.EXPLICIT_ALWAYS) return false
        if (score >= threshold + margin) return false
        return !seenBefore(cls, l, t, r, b, window)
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
