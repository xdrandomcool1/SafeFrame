package com.childsafety.engine.ai

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Capture size (2.6.0). The model sees at most ~262x320 px per tile, so capturing a 1080x2400
 * screen at half size (540x1200) mostly paid for pixels that are thrown away when the tile is
 * scaled down. The long side is capped at [MAX_LONG_SIDE] (still above the 320 / 0.55 = 582 px a
 * tile needs), never more than half the screen, and the width is aligned to [ALIGN] px so the
 * ImageReader rows normally carry no padding (one bulk copy per frame). Pure arithmetic.
 */
object CaptureSize {
    const val MAX_LONG_SIDE = 800
    const val ALIGN = 16

    /** Returns (width, height) of the capture for a [screenW] x [screenH] screen. */
    fun of(screenW: Int, screenH: Int): Pair<Int, Int> {
        val long = max(screenW, screenH).coerceAtLeast(1)
        val scale = min(0.5f, MAX_LONG_SIDE.toFloat() / long)
        val w = align((screenW * scale).roundToInt())
        // Height follows the aligned width, so the aspect ratio stays the screen's.
        val h = (w.toFloat() * screenH / screenW.coerceAtLeast(1)).roundToInt().coerceAtLeast(2)
        return w to (h + (h and 1))
    }

    private fun align(v: Int): Int = max(ALIGN, (v / ALIGN) * ALIGN)
}

/**
 * Letterbox bars (2.6.0): a landscape video on a portrait phone, or a rotated phone mirrored into
 * the portrait capture, leaves black bars that the model used to look at too. From the change
 * detector's low-res luma (max per row and per column) this finds the content rectangle, so the
 * tiles only cover content and the video gets about twice the model resolution.
 *
 * A row or column is a bar when its brightest low-res pixel is at most [BAR_LUMA]. One low-res
 * step of margin is kept on every cut side, and nothing is cut unless the bars take at least
 * [MIN_CUT_SHARE] of that side (small bars are not worth a new geometry). The crop expands at
 * once (newly visible content is analysed on the next frame) and shrinks only after the same
 * smaller crop was seen [SHRINK_AFTER] times in a row, so a dark feed scrolling by does not
 * re-allocate the letterbox every frame. No allocation per frame.
 */
class ContentCrop(private val lowW: Int, private val lowH: Int) {
    companion object {
        const val BAR_LUMA = 16
        const val MIN_CUT_SHARE = 0.15f
        const val SHRINK_AFTER = 3
    }

    /** Current crop in low-res cells: [left, right) x [top, bottom). */
    var left = 0; private set
    var top = 0; private set
    var right = lowW; private set
    var bottom = lowH; private set

    private var candL = 0
    private var candT = 0
    private var candR = lowW
    private var candB = lowH
    private var stable = 0

    val isFull: Boolean get() = left == 0 && top == 0 && right == lowW && bottom == lowH

    fun reset() {
        left = 0; top = 0; right = lowW; bottom = lowH
        stable = 0
    }

    /** Feeds one frame's per-row / per-column max luma; returns true when the crop changed. */
    fun update(rowMax: IntArray, colMax: IntArray): Boolean {
        var t = 0
        while (t < lowH && rowMax[t] <= BAR_LUMA) t++
        if (t == lowH) {
            // All black: nothing to cut against, analyse the whole frame.
            return set(0, 0, lowW, lowH)
        }
        var b = lowH
        while (b > t && rowMax[b - 1] <= BAR_LUMA) b--
        var l = 0
        while (l < lowW && colMax[l] <= BAR_LUMA) l++
        var r = lowW
        while (r > l && colMax[r - 1] <= BAR_LUMA) r--

        // Margin, then drop the cut on an axis where it is too small to matter.
        t = max(0, t - 1); b = min(lowH, b + 1)
        l = max(0, l - 1); r = min(lowW, r + 1)
        if (lowH - (b - t) < MIN_CUT_SHARE * lowH) { t = 0; b = lowH }
        if (lowW - (r - l) < MIN_CUT_SHARE * lowW) { l = 0; r = lowW }

        val contains = l <= left && t <= top && r >= right && b >= bottom
        if (contains) {
            stable = 0
            return set(l, t, r, b)
        }
        // Not a pure expansion: cover both at once, shrink to the new one once it is stable.
        stable = if (l == candL && t == candT && r == candR && b == candB) stable + 1 else 1
        candL = l; candT = t; candR = r; candB = b
        return if (stable >= SHRINK_AFTER) {
            stable = 0
            set(l, t, r, b)
        } else {
            set(min(left, l), min(top, t), max(right, r), max(bottom, b))
        }
    }

    private fun set(l: Int, t: Int, r: Int, b: Int): Boolean {
        val changed = l != left || t != top || r != right || b != bottom
        left = l; top = t; right = r; bottom = b
        return changed
    }
}

/**
 * Frames without skin (2.6.0). A detection needs a skin share of at least 0.20 in its box to be
 * masked (MaskRules); on a colourful frame with almost no skin at all (most games, cartoons) the
 * model cannot produce a mask that survives that rule, so the run is skipped. Not on mostly gray
 * frames: on a black-and-white box colour decides nothing and the mask stays, so those are always
 * analysed. A full analysis still runs at least every 2 s (SafetyCascadeEngine), whatever this
 * says, which also covers the bare-genitalia rule that ignores skin.
 */
object SkinGate {
    /** Less skin than this share of the low-res frame: nothing to mask. */
    const val MAX_SKIN = 0.004f
    /** At least this share gray (UI white/black, black-and-white photos): always analyse. */
    const val MAX_GRAY = 0.35f

    fun skip(skinShare: Float, grayShare: Float): Boolean = skinShare < MAX_SKIN && grayShare < MAX_GRAY
}

/**
 * The scan interval floor from the parent's scan frequency and the phone's power state (2.6.0).
 * With battery saver on, or under [LOW_BATTERY_PCT] while not charging, the floor is at least
 * [LOW_POWER_INTERVAL_MS]. Like the parent's choice it only ever lowers the rate (GEMINI §3D).
 * An unknown battery level (0) never lowers it.
 */
object ScanPolicy {
    const val LOW_BATTERY_PCT = 20f
    const val LOW_POWER_INTERVAL_MS = 1_000L

    fun lowPower(powerSave: Boolean, batteryPct: Float, charging: Boolean): Boolean =
        powerSave || (!charging && batteryPct > 0f && batteryPct <= LOW_BATTERY_PCT)

    fun minIntervalMs(parentFloorMs: Long, powerSave: Boolean, batteryPct: Float, charging: Boolean): Long =
        if (lowPower(powerSave, batteryPct, charging)) max(parentFloorMs, LOW_POWER_INTERVAL_MS) else parentFloorMs
}

/**
 * The model and execution provider that won the warm-up benchmark on this phone (2.6.0), kept in
 * SharedPreferences under [key] (phone build + app version: an OS update or a new APK benchmarks
 * again). Stored as `model|provider|ms`. Pure, unit-tested.
 */
data class EngineChoice(val model: String, val provider: Provider, val warmupMs: Long) {
    enum class Provider { DEFAULT, XNNPACK }

    fun format(): String = "$model|${provider.name}|$warmupMs"

    companion object {
        const val PREFS = "sf_engine_choice"
        /** XNNPACK must beat the default provider by this factor to be chosen (noise margin). */
        const val XNNPACK_GAIN = 0.85f

        fun key(buildFingerprint: String, versionCode: Int): String = "${buildFingerprint.take(200)}#$versionCode"

        fun parse(s: String?): EngineChoice? {
            val parts = s?.split('|') ?: return null
            if (parts.size != 3 || parts[0].isBlank()) return null
            val provider = Provider.entries.firstOrNull { it.name == parts[1] } ?: return null
            val ms = parts[2].toLongOrNull() ?: return null
            return EngineChoice(parts[0], provider, ms)
        }

        /** Whether a candidate measured [candidateMs] (-1 = failed) replaces the current [currentMs]. */
        fun prefer(currentMs: Long, candidateMs: Long): Boolean =
            candidateMs >= 0 && candidateMs < currentMs * XNNPACK_GAIN
    }
}

/**
 * Per-tile candidates of the last analysis (2.6.0): when one tile's area did not change, its
 * candidates are copied back instead of running the model on it again. Preallocated primitive
 * arrays, no allocation per frame. A cache entry is valid only for the same tile rectangle, the
 * same tile count and less than the given age.
 */
class TileCache(private val tiles: Int, private val capacity: Int) {
    private val at = LongArray(tiles)
    private val ok = BooleanArray(tiles)
    private val rectL = IntArray(tiles)
    private val rectT = IntArray(tiles)
    private val rectR = IntArray(tiles)
    private val rectB = IntArray(tiles)
    private val ofCount = IntArray(tiles)
    private val n = IntArray(tiles)
    private val score = Array(tiles) { FloatArray(capacity) }
    private val l = Array(tiles) { FloatArray(capacity) }
    private val t = Array(tiles) { FloatArray(capacity) }
    private val r = Array(tiles) { FloatArray(capacity) }
    private val b = Array(tiles) { FloatArray(capacity) }
    private val cls = Array(tiles) { IntArray(capacity) }
    private val skin = Array(tiles) { FloatArray(capacity) }

    fun invalidate() = java.util.Arrays.fill(ok, false)

    fun valid(tile: Int, rect: android.graphics.Rect, tileCount: Int, now: Long, maxAgeMs: Long): Boolean =
        validRect(tile, rect.left, rect.top, rect.right, rect.bottom, tileCount, now, maxAgeMs)

    fun validRect(tile: Int, left: Int, top: Int, right: Int, bottom: Int, tileCount: Int, now: Long, maxAgeMs: Long): Boolean =
        tile < tiles && ok[tile] && ofCount[tile] == tileCount && now - at[tile] in 0 until maxAgeMs &&
            rectL[tile] == left && rectT[tile] == top && rectR[tile] == right && rectB[tile] == bottom

    fun save(
        tile: Int, rect: android.graphics.Rect, tileCount: Int, now: Long, from: Int, to: Int,
        cScore: FloatArray, cL: FloatArray, cT: FloatArray, cR: FloatArray, cB: FloatArray, cCls: IntArray, cSkin: FloatArray
    ) = saveRect(tile, rect.left, rect.top, rect.right, rect.bottom, tileCount, now, from, to, cScore, cL, cT, cR, cB, cCls, cSkin)

    fun saveRect(
        tile: Int, left: Int, top: Int, right: Int, bottom: Int, tileCount: Int, now: Long, from: Int, to: Int,
        cScore: FloatArray, cL: FloatArray, cT: FloatArray, cR: FloatArray, cB: FloatArray, cCls: IntArray, cSkin: FloatArray
    ) {
        if (tile >= tiles) return
        val count = (to - from).coerceIn(0, capacity)
        System.arraycopy(cScore, from, score[tile], 0, count)
        System.arraycopy(cL, from, l[tile], 0, count)
        System.arraycopy(cT, from, t[tile], 0, count)
        System.arraycopy(cR, from, r[tile], 0, count)
        System.arraycopy(cB, from, b[tile], 0, count)
        System.arraycopy(cCls, from, cls[tile], 0, count)
        System.arraycopy(cSkin, from, skin[tile], 0, count)
        n[tile] = count
        at[tile] = now
        ofCount[tile] = tileCount
        rectL[tile] = left; rectT[tile] = top; rectR[tile] = right; rectB[tile] = bottom
        ok[tile] = true
    }

    /** Appends the tile's cached candidates after [count]; returns the new count (at most [max]). */
    fun restore(
        tile: Int, count: Int,
        cScore: FloatArray, cL: FloatArray, cT: FloatArray, cR: FloatArray, cB: FloatArray, cCls: IntArray, cSkin: FloatArray,
        max: Int
    ): Int {
        val k = minOf(n[tile], max - count).coerceAtLeast(0)
        System.arraycopy(score[tile], 0, cScore, count, k)
        System.arraycopy(l[tile], 0, cL, count, k)
        System.arraycopy(t[tile], 0, cT, count, k)
        System.arraycopy(r[tile], 0, cR, count, k)
        System.arraycopy(b[tile], 0, cB, count, k)
        System.arraycopy(cls[tile], 0, cCls, count, k)
        System.arraycopy(skin[tile], 0, cSkin, count, k)
        return count + k
    }
}
