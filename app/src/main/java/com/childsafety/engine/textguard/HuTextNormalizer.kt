package com.childsafety.engine.textguard

import java.text.Normalizer
import java.util.Locale

/**
 * One normalized word of the input.
 *
 * [norm] keeps Hungarian accents (lowercased, leet-decoded, repeated letters collapsed),
 * [fold] is the same string with accents removed (á→a, ő→o, ű→u ...). Both strings always have
 * the same length, so a verbal prefix can be stripped from both by the same char count.
 * [start]/[end] are char offsets into [NormalizedText.text] (the NFC form of the input).
 */
data class Token(val norm: String, val fold: String, val start: Int, val end: Int)

data class NormalizedText(val text: String, val tokens: List<Token>)

/**
 * Hungarian-aware text normalizer used by [FlagEngine].
 *
 * The exact algorithm is part of the shared lexicon contract (see shared/lexicon/README.md):
 * every platform implementation must produce the same tokens for the same input.
 */
object HuTextNormalizer {

    private val HU = Locale("hu", "HU")

    private val LEET = mapOf(
        '0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '@' to 'a', '$' to 's'
    )

    // Common wrong-keyboard substitutes for the Hungarian double-acute letters.
    private val TYPO = mapOf('ô' to 'ő', 'õ' to 'ő', 'û' to 'ű', 'ũ' to 'ű')

    private val FOLD = mapOf(
        'á' to 'a', 'é' to 'e', 'í' to 'i', 'ó' to 'o', 'ö' to 'o', 'ő' to 'o',
        'ú' to 'u', 'ü' to 'u', 'ű' to 'u',
        'à' to 'a', 'â' to 'a', 'ä' to 'a', 'è' to 'e', 'ê' to 'e', 'ë' to 'e',
        'ì' to 'i', 'î' to 'i', 'ï' to 'i', 'ò' to 'o', 'ù' to 'u', 'û' to 'u'
    )

    /** Minimum length of a run of single-letter tokens that is glued back into one word ("h.ü.l.y.e"). */
    private const val SINGLE_LETTER_RUN = 3

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '@' || c == '$'

    fun fold(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(FOLD[c] ?: c)
        return sb.toString()
    }

    /**
     * Normalizes a single word (no separators inside) to its `norm` form.
     * Returns null when nothing word-like remains.
     */
    fun normalizeWord(raw: String): String? {
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(HU)
        val hasLetter = lower.any { it.isLetter() }
        if (!hasLetter && lower.none { it.isDigit() }) return null

        val mapped = StringBuilder(lower.length)
        for (c in lower) {
            val m = if (hasLetter) LEET[c] ?: c else c
            mapped.append(TYPO[m] ?: m)
        }

        // Collapse runs of 3+ identical chars to one ("kuuuurva" -> "kurva"); Hungarian legitimately
        // doubles letters but never triples them.
        val out = StringBuilder(mapped.length)
        var i = 0
        while (i < mapped.length) {
            val c = mapped[i]
            var j = i
            while (j < mapped.length && mapped[j] == c) j++
            val run = j - i
            if (run >= 3) out.append(c) else repeat(run) { out.append(c) }
            i = j
        }
        return out.toString()
    }

    fun normalize(input: String): NormalizedText {
        val text = Normalizer.normalize(input, Normalizer.Form.NFC)
        val raw = ArrayList<Token>()
        var i = 0
        while (i < text.length) {
            if (!isWordChar(text[i])) { i++; continue }
            val start = i
            while (i < text.length && isWordChar(text[i])) i++
            val norm = normalizeWord(text.substring(start, i)) ?: continue
            raw.add(Token(norm, fold(norm), start, i))
        }
        return NormalizedText(text, mergeSingleLetterRuns(raw))
    }

    private fun mergeSingleLetterRuns(tokens: List<Token>): List<Token> {
        if (tokens.size < SINGLE_LETTER_RUN) return tokens
        val out = ArrayList<Token>(tokens.size)
        var i = 0
        while (i < tokens.size) {
            var j = i
            while (j < tokens.size && tokens[j].norm.length == 1 && tokens[j].norm[0].isLetter()) j++
            if (j - i >= SINGLE_LETTER_RUN) {
                val norm = buildString { for (k in i until j) append(tokens[k].norm) }
                out.add(Token(norm, fold(norm), tokens[i].start, tokens[j - 1].end))
                i = j
            } else {
                out.add(tokens[i])
                i++
            }
        }
        return out
    }
}
