package com.childsafety.engine.keyboard.suggest

import kotlin.math.ln

/** Accent folding for matching: "Köszönöm" → "koszonom". Lower-cases too. */
object Fold {
    private const val FROM = "áàâäãåāăąéèêëēęěíìîïīóòôöõőøōúùûüűūůýÿçćčďđłńňñřśšşťžźżœæß"
    private const val TO = "aaaaaaaaaeeeeeeeiiiiioooooooouuuuuuuyycccddlnnnrsssszzzoas"

    fun char(c: Char): Char {
        val l = c.lowercaseChar()
        val i = FROM.indexOf(l)
        return if (i >= 0) TO[i] else l
    }

    fun word(s: String): String {
        val b = CharArray(s.length)
        for (i in s.indices) b[i] = char(s[i])
        return String(b)
    }
}

/**
 * A frequency-ordered word list (assets/keyboard/<lang>.txt). Format, chosen to be easy to replace
 * with a licensed list: UTF-8 text; `#` starts a comment; otherwise whitespace-separated tokens. A
 * token that is a whole number is the count of the word before it ("alma 1234", the usual
 * frequency-list format); words without a count are ranked by order (most frequent first).
 */
class WordList(val language: String, words: List<String>, counts: List<Int?>) {
    val size: Int
    val words: Array<String>
    val folded: Array<String>
    /** ln(frequency), so scores add instead of multiply. */
    val logFreq: DoubleArray
    private val exact = HashMap<String, Int>()
    private val byFold = HashMap<String, IntArray>()
    /** Index of words by the first folded letter, most frequent first. */
    private val byFirst = HashMap<Char, IntArray>()

    init {
        val seen = LinkedHashMap<String, Int?>()
        for (i in words.indices) {
            val w = words[i].trim().lowercase()
            if (w.isEmpty() || w in seen) continue
            seen[w] = counts.getOrNull(i)
        }
        size = seen.size
        this.words = seen.keys.toTypedArray()
        folded = Array(size) { Fold.word(this.words[it]) }
        val n = size.toDouble()
        logFreq = DoubleArray(size)
        var rank = 0
        for ((w, c) in seen) {
            // Rank-only lists get a Zipf-like count: the 1st word ~ n*10, the last ~ 10.
            logFreq[rank] = ln((c?.toDouble() ?: (10.0 * (n - rank) / n * n + 10.0)).coerceAtLeast(1.0))
            exact[w] = rank
            rank++
        }
        val foldTmp = HashMap<String, MutableList<Int>>()
        val firstTmp = HashMap<Char, MutableList<Int>>()
        for (i in 0 until size) {
            foldTmp.getOrPut(folded[i]) { mutableListOf() }.add(i)
            folded[i].firstOrNull()?.let { firstTmp.getOrPut(it) { mutableListOf() }.add(i) }
        }
        foldTmp.forEach { (k, v) -> byFold[k] = v.toIntArray() }
        firstTmp.forEach { (k, v) -> byFirst[k] = v.toIntArray() }
    }

    fun indexOf(word: String): Int = exact[word.lowercase()] ?: -1
    fun contains(word: String): Boolean = indexOf(word) >= 0
    fun sameFold(folded: String): IntArray = byFold[folded] ?: EMPTY
    fun startingWith(first: Char): IntArray = byFirst[first] ?: EMPTY

    companion object {
        private val EMPTY = IntArray(0)

        fun parse(language: String, text: String): WordList {
            val words = ArrayList<String>()
            val counts = ArrayList<Int?>()
            text.lineSequence().forEach { raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) return@forEach
                for (t in line.split(' ', '\t')) {
                    if (t.isEmpty()) continue
                    val n = t.toIntOrNull()
                    if (n != null && words.isNotEmpty() && counts.last() == null) counts[counts.size - 1] = n
                    else if (n == null) { words += t; counts += null }
                }
            }
            return WordList(language, words, counts)
        }
    }
}
