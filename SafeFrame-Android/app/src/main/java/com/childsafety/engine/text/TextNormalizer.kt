package com.childsafety.engine.text

import java.text.Normalizer

/**
 * Makes matching accent-, case-, leetspeak- and stretch-insensitive:
 * "HÜÜÜLYE vagy!!" -> " hulye vagy ", "k1ll yourself" -> " kil yourself ".
 * Repeated letters are squeezed to one, so lexicon entries are passed through the same
 * function and "mondd"/"mond" compare equal.
 */
object TextNormalizer {

    private val combiningMarks = Regex("\\p{Mn}+")

    fun foldAccents(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(combiningMarks, "")

    /** Lowercase + accent fold only; digits and punctuation kept for phone/address patterns. */
    fun foldForPatterns(text: String): String = foldAccents(text.lowercase())

    fun normalize(text: String): String {
        val folded = foldAccents(text.lowercase())
        val out = StringBuilder(folded.length + 2).append(' ')
        var i = 0
        while (i < folded.length) {
            val c = folded[i]
            val mapped = when {
                c in 'a'..'z' -> c
                c == '\'' || c == '’' -> null // "don't" -> "dont", "you're" -> "youre"
                isLeet(c) && touchesLetter(folded, i) -> leet(c)
                c.isLetterOrDigit() -> c
                else -> ' '
            }
            if (mapped != null) {
                val last = out[out.length - 1]
                // squeeze letter runs and whitespace runs
                if (!(mapped == last && (mapped == ' ' || mapped.isLetter()))) out.append(mapped)
            }
            i++
        }
        if (out[out.length - 1] != ' ') out.append(' ')
        return out.toString()
    }

    private fun isLeet(c: Char) = c in "013457@$"

    private fun leet(c: Char): Char = when (c) {
        '0' -> 'o'; '1' -> 'i'; '3' -> 'e'; '4' -> 'a'; '5' -> 's'; '7' -> 't'; '@' -> 'a'; '$' -> 's'
        else -> c
    }

    private fun touchesLetter(s: String, i: Int): Boolean =
        (i > 0 && s[i - 1] in 'a'..'z') || (i + 1 < s.length && s[i + 1] in 'a'..'z')
}
