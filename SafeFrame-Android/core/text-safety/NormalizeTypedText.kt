package com.childsafety.engine.text

import com.childsafety.engine.nativebridge.SafeFrameNative
import java.text.Normalizer

/**
 * Makes matching accent-, case-, leetspeak- and stretch-insensitive:
 * "HÜÜÜLYE vagy!!" -> " hulye vagy ", "k1ll yourself" -> " kil yourself ".
 * Repeated letters are squeezed to one, so lexicon entries are passed through the same
 * function and "mondd"/"mond" compare equal.
 */
object TextNormalizer {

    private val combiningMarks = Regex("\\p{Mn}+")

    fun foldAccents(text: String): String {
        if (SafeFrameNative.enabled) {
            SafeFrameNative.nativeTextFoldAccents(text)?.let { return it }
        }
        return Normalizer.normalize(text, Normalizer.Form.NFD).replace(combiningMarks, "")
    }

    /** Lowercase + accent fold only; digits and punctuation kept for phone/address patterns. */
    fun foldForPatterns(text: String): String = foldAccents(text.lowercase())

    fun normalize(text: String): String {
        if (SafeFrameNative.enabled) {
            SafeFrameNative.nativeTextNormalize(text)?.let { return it }
        }
        val folded = foldAccents(text.lowercase())
        val out = StringBuilder(folded.length + 2).append(' ')
        var i = 0
        while (i < folded.length) {
            val c = homoglyph(folded[i])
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

    /**
     * 2.7.0: Cyrillic and Greek letters that look like Latin ones ("kіll" with a Cyrillic і, "ѕеnd
     * nudеѕ"), so swapping a letter for its lookalike does not get past the lexicon.
     */
    fun homoglyph(c: Char): Char = when (c) {
        'а', 'α' -> 'a'; 'в' -> 'b'; 'е', 'ε', 'ё' -> 'e'; 'к', 'κ' -> 'k'; 'м' -> 'm'; 'н' -> 'h'
        'о', 'ο' -> 'o'; 'р', 'ρ' -> 'p'; 'с' -> 'c'; 'т', 'τ' -> 't'; 'у', 'γ' -> 'y'; 'х', 'χ' -> 'x'
        'і', 'ι', 'ї' -> 'i'; 'ј' -> 'j'; 'ѕ' -> 's'; 'ν' -> 'v'; 'υ' -> 'u'; 'ԁ' -> 'd'; 'ɡ' -> 'g'
        else -> c
    }

    /**
     * 2.7.0: runs of at least [MIN_SPELLED] single letters ("k i l l y o u r s e l f", "k.i.l.l")
     * glued together and squeezed, so a phrase spelled out letter by letter still matches. Words
     * of normal text are not touched; returns the glued runs only.
     */
    fun spelledRuns(normalized: String): List<String> {
        val tokens = normalized.trim().split(' ')
        val runs = ArrayList<String>()
        val run = StringBuilder()
        var letters = 0
        fun flush() {
            if (letters >= MIN_SPELLED) runs.add(squeeze(run.toString()))
            run.setLength(0); letters = 0
        }
        for (t in tokens) {
            if (t.length == 1 && t[0] in 'a'..'z') { run.append(t); letters++ } else flush()
        }
        flush()
        return runs
    }

    const val MIN_SPELLED = 4

    /** Letter runs squeezed to one letter ("kill" -> "kil"), like [normalize] does. */
    fun squeeze(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s) if (out.isEmpty() || out[out.length - 1] != c) out.append(c)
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
