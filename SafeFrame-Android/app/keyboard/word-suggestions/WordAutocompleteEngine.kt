package com.childsafety.engine.keyboard.suggest

import com.childsafety.engine.keyboard.logic.TextRules
import com.childsafety.engine.nativebridge.SafeFrameNative
import kotlin.math.ln
import kotlin.math.min

/** Which keys are neighbours (a typo on a neighbour costs less). Built from the letter rows. */
class Proximity private constructor(private val near: Map<Char, Set<Char>>) {
    fun adjacent(a: Char, b: Char): Boolean = near[a]?.contains(b) == true
    fun neighbours(a: Char): Set<Char> = near[a].orEmpty()

    companion object {
        /** Rows top to bottom with their stagger in key units (Gboard: 0, 0.5, 1.5). */
        fun of(rows: List<String>, offsets: List<Float> = listOf(0f, 0.5f, 1.5f)): Proximity {
            val pos = HashMap<Char, Pair<Float, Float>>()
            rows.forEachIndexed { r, row -> row.forEachIndexed { i, c -> pos[c] = (i + offsets.getOrElse(r) { 0f }) to r.toFloat() } }
            val near = HashMap<Char, Set<Char>>()
            for ((a, pa) in pos) {
                near[a] = pos.filter { (b, pb) ->
                    b != a && (pa.first - pb.first) * (pa.first - pb.first) + (pa.second - pb.second) * (pa.second - pb.second) <= 1.6f * 1.6f
                }.keys
            }
            return Proximity(near)
        }

        val HU = of(listOf("qwertzuiop", "asdfghjkl", "yxcvbnm"))
        val EN = of(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"))
    }
}

/** One suggestion. [kind] says why it is there; [distance] is its weighted edit cost. */
data class Candidate(val word: String, val score: Double, val kind: Kind, val distance: Double) {
    enum class Kind { TYPED, EXACT, ACCENT, COMPLETION, CORRECTION, USER }
}

/**
 * What the strip shows for [typed], and [autocorrect]: the word a space or punctuation will put in
 * place of [typed] (null = keep what was typed).
 */
class Suggestions(val typed: String, val candidates: List<Candidate>, val autocorrect: String?) {
    /** Gboard's three slots: [typed or 2nd] [best] [next]. */
    fun slots(): List<String> {
        if (typed.isEmpty() && candidates.isEmpty()) return emptyList()
        // Nothing to correct: the typed word itself sits in the middle (what a space will keep).
        val middle = autocorrect ?: typed.ifEmpty { candidates.firstOrNull()?.word ?: "" }
        val rest = candidates.map { it.word }.filter { !it.equals(middle, ignoreCase = false) }
        val left = if (!middle.equals(typed, ignoreCase = false) && typed.isNotEmpty()) typed else rest.firstOrNull()
        val right = rest.firstOrNull { it != left }
        return listOfNotNull(left, middle, right).distinct()
    }

    companion object {
        val NONE = Suggestions("", emptyList(), null)
    }
}

/**
 * Completion, correction and accent restoration over one or two [WordList]s and the (optional,
 * on-device, off-by-default) personal words. Pure and allocation-light: a few hundred candidates
 * per keystroke for a few thousand words.
 *
 * Accent restoration: words are matched on their folded form, so "koszonom" finds "köszönöm" with a
 * tiny cost; when what was typed is not a word and only differs in accents from a known one, that
 * word is the autocorrection (Gboard's Hungarian behaviour). A typed word that is itself in a list
 * is never autocorrected.
 */
class Suggester(
    private val primary: WordList,
    private val secondary: WordList? = null,
    private val proximity: Proximity = Proximity.HU,
    /** Personal words (word → times used), read per call; empty when learning is off. */
    private val userWords: () -> Map<String, Int> = { emptyMap() }
) {
    fun knows(word: String): Boolean {
        val w = word.lowercase()
        return primary.contains(w) || secondary?.contains(w) == true || userWords().containsKey(w)
    }

    fun suggest(typed: String, max: Int = 3, allowAutocorrect: Boolean = true): Suggestions {
        if (typed.isEmpty()) return Suggestions.NONE
        val lower = typed.lowercase()
        val tf = Fold.word(lower)
        val best = HashMap<String, Candidate>()
        fun offer(c: Candidate) {
            val prev = best[c.word]
            if (prev == null || prev.score < c.score) best[c.word] = c
        }
        scan(primary, lower, tf, 0.0, ::offer)
        secondary?.let { scan(it, lower, tf, SECONDARY_PENALTY, ::offer) }
        for ((w, uses) in userWords()) {
            val wf = Fold.word(w)
            val d = when {
                w == lower -> 0.0
                wf == tf -> ACCENT_COST
                wf.startsWith(tf) && wf.length > tf.length -> completionCost(wf.length - tf.length)
                else -> continue
            }
            offer(Candidate(w, ln(uses + 2.0) + USER_BONUS - DISTANCE_WEIGHT * d, if (d == 0.0) Candidate.Kind.EXACT else Candidate.Kind.USER, d))
        }
        val typedKnown = knows(lower)
        val ranked = best.values.sortedByDescending { it.score }
        val autocorrect = if (allowAutocorrect) pickAutocorrect(typed, lower, typedKnown, ranked) else null
        val out = ranked.take(max + 1).map { it.copy(word = TextRules.matchCase(typed, it.word)) }
        return Suggestions(typed, out, autocorrect?.let { TextRules.matchCase(typed, it) })
    }

    private fun pickAutocorrect(typed: String, lower: String, typedKnown: Boolean, ranked: List<Candidate>): String? {
        if (typedKnown || lower.length < 2) return null
        // Mixed case like "iPhone", digits or symbols: the user meant it.
        if (typed.drop(1).any { it.isUpperCase() } && typed.any { it.isLowerCase() }) return null
        if (lower.any { !it.isLetter() && it != '\'' && it != '-' }) return null
        val top = ranked.firstOrNull { it.kind != Candidate.Kind.COMPLETION } ?: return null
        return when (top.kind) {
            Candidate.Kind.ACCENT -> top.word
            // A capitalised unknown word mid-sentence is likely a name: accents only.
            Candidate.Kind.CORRECTION -> if (typed.first().isUpperCase() || lower.length < 3 || top.distance > MAX_AUTOCORRECT_COST) null else top.word
            Candidate.Kind.USER -> if (top.distance <= ACCENT_COST) top.word else null
            else -> null
        }
    }

    private fun scan(list: WordList, lower: String, tf: String, penalty: Double, offer: (Candidate) -> Unit) {
        // Accent variants of exactly what was typed.
        for (i in list.sameFold(tf)) {
            val w = list.words[i]
            val d = if (w == lower) 0.0 else ACCENT_COST
            offer(Candidate(w, list.logFreq[i] - penalty - DISTANCE_WEIGHT * d + (if (d == 0.0) EXACT_BONUS else 0.0),
                if (d == 0.0) Candidate.Kind.EXACT else Candidate.Kind.ACCENT, d))
        }
        val first = tf[0]
        val maxD = if (tf.length <= 4) 1.0 else 2.0
        // Completions and corrections that keep the first letter, then those that change it to a neighbour.
        visit(list, first, lower, tf, penalty, maxD, offer, completions = true)
        if (tf.length >= 3) {
            for (n in proximity.neighbours(first)) visit(list, n, lower, tf, penalty, 1.0, offer, completions = false)
            if (tf.length >= 2 && tf[1] != first) visit(list, tf[1], lower, tf, penalty, 1.0, offer, completions = false) // swapped first two
        }
    }

    private fun visit(list: WordList, bucket: Char, lower: String, tf: String, penalty: Double, maxD: Double, offer: (Candidate) -> Unit, completions: Boolean) {
        var completionsSeen = 0
        for (i in list.startingWith(bucket)) {
            val wf = list.folded[i]
            if (wf == tf) continue // handled as exact/accent
            if (completions && completionsSeen < MAX_COMPLETIONS && wf.length > tf.length && wf.startsWith(tf)) {
                completionsSeen++
                val accentPenalty = if (list.words[i].startsWith(lower)) 0.0 else 0.15
                val d = completionCost(wf.length - tf.length) + accentPenalty
                offer(Candidate(list.words[i], list.logFreq[i] - penalty - DISTANCE_WEIGHT * d, Candidate.Kind.COMPLETION, d))
                continue
            }
            if (kotlin.math.abs(wf.length - tf.length) > maxD) continue
            val d = distance(tf, wf, maxD)
            if (d <= maxD) offer(Candidate(list.words[i], list.logFreq[i] - penalty - DISTANCE_WEIGHT * (d + 0.25), Candidate.Kind.CORRECTION, d))
        }
    }

    /**
     * Optimal string alignment distance on folded words: substitution 1 (a neighbouring key 0.6),
     * insertion/deletion 1, adjacent transposition 0.8. Gives up above [limit].
     */
    fun distance(a: String, b: String, limit: Double): Double {
        val n = a.length
        val m = b.length
        if (n > 24 || m > 24) return Double.MAX_VALUE
        if (SafeFrameNative.enabled && isAscii(a) && isAscii(b)) {
            val native = SafeFrameNative.nativeOsaDistance(
                a.toByteArray(Charsets.ISO_8859_1),
                b.toByteArray(Charsets.ISO_8859_1),
                proxMask,
                limit
            )
            // 3.6.0: NaN = the native call failed (JNI error or caught panic): use the Kotlin path.
            if (!native.isNaN()) return native
        }
        val d = rows
        for (j in 0..m) d[0][j] = j.toDouble()
        for (i in 1..n) {
            d[i][0] = i.toDouble()
            var rowMin = d[i][0]
            for (j in 1..m) {
                val ca = a[i - 1]
                val cb = b[j - 1]
                val sub = if (ca == cb) 0.0 else if (proximity.adjacent(ca, cb)) 0.6 else 1.0
                var v = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + sub)
                if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) v = min(v, d[i - 2][j - 2] + 0.8)
                d[i][j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > limit) return Double.MAX_VALUE
        }
        return d[n][m]
    }

    private fun isAscii(s: String): Boolean {
        for (i in s.indices) if (s[i].code > 127) return false
        return true
    }

    // 26-entry proximity bitmask for O(1) native OSA lookup.
    private val proxMask = IntArray(26) { i ->
        val c = ('a'.code + i).toChar()
        var mask = 0
        for (nb in proximity.neighbours(c)) {
            if (nb in 'a'..'z') mask = mask or (1 shl (nb - 'a'))
        }
        mask
    }

    // One buffer per Suggester (used from one worker thread).
    private val rows = Array(26) { DoubleArray(26) }

    private fun completionCost(missing: Int) = 0.35 + 0.06 * missing

    companion object {
        const val ACCENT_COST = 0.1
        const val DISTANCE_WEIGHT = 3.0
        const val EXACT_BONUS = 2.0
        const val USER_BONUS = 1.0
        const val SECONDARY_PENALTY = 1.0
        const val MAX_COMPLETIONS = 40
        const val MAX_AUTOCORRECT_COST = 1.0
    }
}
