package com.childsafety.engine.keyboard.glide

import com.childsafety.engine.keyboard.suggest.WordList
import com.childsafety.engine.nativebridge.SafeFrameNative
import kotlin.math.hypot

/**
 * Glide (swipe) typing: which words a finger path over the letter keys spells. Shape matching in
 * the style of SHARK2 (Kristensson & Zhai, 2004; a published method, own implementation): every
 * candidate word is turned into its ideal path through the key centres, both paths are resampled to
 * [SAMPLES] points by arc length, and the mean distance between them (in key widths) is the shape
 * cost. Words whose letters are far from the path, or that start or end on other keys, are pruned
 * first. The word's frequency breaks ties.
 *
 * Pure: key centres come in as a map from a base letter (a–z, folded) to (x, y). Accented letters
 * are glided over their base key ("köszönöm" over k-o-s-z-o-n-o-m). One decoder per thread: the
 * resample buffers are reused.
 */
class GlideDecoder(private val keys: Map<Char, Pair<Float, Float>>, private val keyWidth: Float) {
    private val ux = FloatArray(SAMPLES)
    private val uy = FloatArray(SAMPLES)
    private val wx = FloatArray(SAMPLES)
    private val wy = FloatArray(SAMPLES)
    private val px = FloatArray(MAX_LETTERS)
    private val py = FloatArray(MAX_LETTERS)

    data class Result(val word: String, val cost: Double)

    /** [xs]/[ys]: the finger path ([n] points, in the same pixels as [keys]). Best first. */
    fun decode(xs: FloatArray, ys: FloatArray, n: Int, lists: List<WordList>, max: Int = 5): List<Result> {
        if (n < 2 || keys.isEmpty()) return emptyList()
        resample(xs, ys, n, ux, uy)
        val pathLen = length(xs, ys, n)
        val starts = nearKeys(xs[0], ys[0])
        val ends = nearKeys(xs[n - 1], ys[n - 1])
        val out = ArrayList<Result>()
        val seen = HashSet<String>()
        lists.forEachIndexed { li, list ->
            for (first in starts) {
                for (i in list.startingWith(first)) {
                    val f = list.folded[i]
                    if (f.length < 2 || f.last() !in ends || f.length > MAX_LETTERS) continue
                    val cost = cost(f, pathLen) ?: continue
                    val w = list.words[i]
                    if (!seen.add(w)) continue
                    // Frequency: ln(count) of a few thousand words spans ~10; worth about one key width of shape.
                    out += Result(w, cost - FREQ_WEIGHT * list.logFreq[i] + li * SECONDARY_PENALTY)
                }
            }
        }
        out.sortBy { it.cost }
        return out.take(max)
    }

    /** Shape cost of [folded], or null when pruned. */
    private fun cost(folded: String, pathLen: Float): Double? {
        var m = 0
        var last = ' '
        for (c in folded) {
            if (c == last) continue // "tt" is one key on the path
            val p = keys[c] ?: return null
            px[m] = p.first; py[m] = p.second; m++
            last = c
        }
        if (m == 1) { px[1] = px[0]; py[1] = py[0]; m = 2 }
        if (SafeFrameNative.enabled) {
            val c = SafeFrameNative.nativeGlideWordCost(px, py, m, ux, uy, pathLen, keyWidth)
            // NaN = pruned (another word); 3.6.0: -inf = the native call failed, use the Kotlin path.
            if (c != Double.NEGATIVE_INFINITY) return if (c.isNaN()) null else c
        }
        val idealLen = length(px, py, m)
        // A path far longer or shorter than the word's own is another word.
        if (pathLen > 0f && (idealLen > pathLen * 2.2f + keyWidth || idealLen < pathLen * 0.35f - keyWidth)) return null
        // Every letter must lie near the path.
        var miss = 0.0
        for (k in 0 until m) {
            var best = Float.MAX_VALUE
            for (s in 0 until SAMPLES) {
                val d = hypot(px[k] - ux[s], py[k] - uy[s])
                if (d < best) best = d
            }
            val rel = best / keyWidth
            if (rel > 1.4f) return null
            if (rel > 0.6f) miss += rel - 0.6
        }
        resample(px, py, m, wx, wy)
        var sum = 0.0
        for (s in 0 until SAMPLES) sum += hypot(wx[s] - ux[s], wy[s] - uy[s])
        return sum / SAMPLES / keyWidth + miss
    }

    private fun nearKeys(x: Float, y: Float): Set<Char> {
        val r = keyWidth * 1.05f
        val set = HashSet<Char>()
        var bestKey = ' '
        var best = Float.MAX_VALUE
        for ((c, p) in keys) {
            val d = hypot(p.first - x, p.second - y)
            if (d <= r) set += c
            if (d < best) { best = d; bestKey = c }
        }
        if (set.isEmpty() && bestKey != ' ') set += bestKey
        return set
    }

    companion object {
        const val SAMPLES = 32
        const val MAX_LETTERS = 24
        const val FREQ_WEIGHT = 0.06
        const val SECONDARY_PENALTY = 0.4

        fun length(xs: FloatArray, ys: FloatArray, n: Int): Float {
            var l = 0f
            for (i in 1 until n) l += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            return l
        }

        /** Resamples a polyline of [n] points to [ox].size points evenly spaced by arc length. */
        fun resample(xs: FloatArray, ys: FloatArray, n: Int, ox: FloatArray, oy: FloatArray) {
            if (SafeFrameNative.enabled && n > 0 && ox.isNotEmpty() &&
                SafeFrameNative.nativeGlideResample(xs, ys, n, ox, oy)
            ) {
                return
            }
            val out = ox.size
            val total = length(xs, ys, n)
            if (total <= 0f || n < 2) {
                for (i in 0 until out) { ox[i] = xs[0]; oy[i] = ys[0] }
                return
            }
            val step = total / (out - 1)
            var seg = 1
            var segStart = 0f
            var segLen = hypot(xs[1] - xs[0], ys[1] - ys[0])
            for (i in 0 until out) {
                val target = step * i
                while (seg < n - 1 && segStart + segLen < target) {
                    segStart += segLen
                    seg++
                    segLen = hypot(xs[seg] - xs[seg - 1], ys[seg] - ys[seg - 1])
                }
                val t = if (segLen <= 0f) 0f else ((target - segStart) / segLen).coerceIn(0f, 1f)
                ox[i] = xs[seg - 1] + (xs[seg] - xs[seg - 1]) * t
                oy[i] = ys[seg - 1] + (ys[seg] - ys[seg - 1]) * t
            }
        }
    }
}
