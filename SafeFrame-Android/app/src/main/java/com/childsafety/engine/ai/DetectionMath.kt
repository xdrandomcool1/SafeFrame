package com.childsafety.engine.ai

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
 * Skin-tone check against clothing (2.5.0). NudeNet scores a T-shirt over a man's chest or a
 * covered belly as if it were bare; where the box holds hardly any skin, it is not masked.
 *
 * Integer YCbCr (BT.601) with the classic skin box, checked on the owner's PC:
 * skin when `y > 40 && cb in 77..127 && cr in 133..173`. A sample is gray when
 * `max(r,g,b) - min(r,g,b) < 16`; on a mostly gray (black-and-white) box colour decides nothing.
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

    fun isSkin(r: Int, g: Int, b: Int): Boolean {
        val y = (77 * r + 150 * g + 29 * b) shr 8
        val cb = 128 + ((-43 * r - 85 * g + 128 * b) shr 8)
        val cr = 128 + ((128 * r - 107 * g - 21 * b) shr 8)
        return y > 40 && cb in 77..127 && cr in 133..173
    }

    fun isGray(r: Int, g: Int, b: Int): Boolean =
        max(r, max(g, b)) - min(r, min(g, b)) < 16

    /** [isSkin] on a packed ARGB pixel. */
    fun isSkin(argb: Int): Boolean = isSkin((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)

    /**
     * Share of skin samples in the box [x0, x1) x [y0, y1) of [pixels] (ARGB rows of [stride]),
     * sampled on a [GRID] x [GRID] grid of cell centres. The caller clamps the box to the image.
     * -1 when the box is empty or more than [MAX_GRAY] of the samples are gray.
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
            }
        }
        val total = GRID * GRID
        if (gray > MAX_GRAY * total) return -1f
        return skin.toFloat() / total
    }

    fun minSkinFor(cls: Int, minSkin: Float = MIN_SKIN, minSkinTorso: Float = MIN_SKIN_TORSO): Float =
        if (cls == 5 || cls == 13) minSkinTorso else minSkin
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
    val appBoost: Map<String, FloatArray> = emptyMap()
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
            appBoost = AppRules.clamp(appBoost)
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

        /** The tuning in use; replaced as a whole (RemoteConfig), read once per frame. */
        @Volatile
        var current: DetectionTuning = DEFAULT

        /** NaN or out of range: NaN takes the default, the rest is held inside [0, max]. */
        private fun fit(v: Float, maxValue: Float, default: Float): Float =
            if (v.isNaN()) default else v.coerceIn(0f, maxValue)
    }
}

/**
 * Whether one detection (after NMS) is masked: its class threshold, the [SizeRule] and the
 * [SkinTone] check. Pure, so the decisions are unit-tested.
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

    /** Bare genitalia / anus at this score or more is masked whatever the size or colour. */
    const val EXPLICIT_ALWAYS = 0.80f

    /**
     * 2.7.0 shape rule: a box whose long side is more than this times its short side (in screen
     * pixels) is a line of text or a banner. NudeNet body-part boxes stay well under 4:1.
     */
    const val MAX_ASPECT = 6f

    fun isExplicitExposed(cls: Int) = cls == 4 || cls == 14 || cls == 6

    /** Long side / short side of a box of [w] x [h] pixels (1 for an empty one). */
    fun aspect(w: Float, h: Float): Float {
        val short = minOf(w, h)
        return if (short <= 0f) 1f else maxOf(w, h) / short
    }

    fun decide(cls: Int, score: Float, area: Float, skin: Float, classThreshold: Float, t: DetectionTuning, aspect: Float = 1f): Int {
        if (score < classThreshold) return BELOW
        if (isExplicitExposed(cls) && score >= EXPLICIT_ALWAYS) return MASK
        if (score < SizeRule.threshold(classThreshold, area, t)) return SKIP_SIZE
        if (aspect > MAX_ASPECT) return SKIP_SHAPE
        // skin < 0: black-and-white or empty box, colour decides nothing: keep the mask.
        if (skin >= 0f && skin < SkinTone.minSkinFor(cls, t.minSkin, t.minSkinTorso)) return SKIP_SKIN
        return MASK
    }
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
