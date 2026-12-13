package com.childsafety.engine.keyboard.logic

/**
 * The small typing rules Gboard applies, as pure functions over the text before the cursor.
 * The service asks the editor first (InputConnection.getCursorCapsMode); these are the rules it
 * uses for what the editor cannot answer, and what the unit tests pin down.
 */
object TextRules {

    /** Punctuation that hugs the word before it ("szia ." → "szia. "). */
    const val HUGGING = ".,!?;:)]}…%"
    /** After these, a space follows on its own when the punctuation ends a picked suggestion. */
    const val SPACE_AFTER = ".,!?;:…"
    private const val SENTENCE_END = ".!?…"

    /** Characters that end a word for suggestions (everything that is not a letter, digit, ' or -). */
    fun isWordChar(c: Char): Boolean = Character.isLetterOrDigit(c) || c == '\'' || c == '’' || c == '-'

    /** Should the next letter be a capital? Empty field, after a newline, or after ". " / "! " / "? ". */
    fun sentenceStart(before: CharSequence): Boolean {
        var i = before.length - 1
        if (i < 0) return true
        if (before[i] == '\n') return true
        if (before[i] != ' ' && before[i] != ' ') return false
        while (i >= 0 && (before[i] == ' ' || before[i] == ' ')) i--
        if (i < 0) return true
        if (before[i] == '\n') return true
        // Closing quotes and brackets after the full stop: "Igen." | Igen.) | Igen.”
        while (i >= 0 && before[i] in "\"”’')]") i--
        return i >= 0 && before[i] in SENTENCE_END
    }

    /**
     * Double space → ". " (Gboard): the text ends with a word character (or a closing quote) and
     * exactly one space that the user typed within [windowMs] of this second space.
     */
    fun doubleSpacePeriod(before: CharSequence, lastSpaceAt: Long, now: Long, windowMs: Long = 1200): Boolean {
        if (now - lastSpaceAt > windowMs) return false
        val n = before.length
        if (n < 2 || before[n - 1] != ' ') return false
        val prev = before[n - 2]
        return Character.isLetterOrDigit(prev) || prev in "\"”’')]"
    }

    /** The word being typed: the run of word characters right before the cursor. */
    fun currentWord(before: CharSequence): String {
        var i = before.length
        while (i > 0 && isWordChar(before[i - 1])) i--
        return before.subSequence(i, before.length).toString()
    }

    /**
     * How many characters a word-delete swipe of [words] words removes from [before] (Gboard's
     * swipe-left-from-delete): whitespace right before the cursor goes with the word before it.
     */
    fun charsForWords(before: CharSequence, words: Int): Int {
        var i = before.length
        repeat(words) {
            while (i > 0 && before[i - 1].isWhitespace()) i--
            if (i > 0 && !isWordChar(before[i - 1])) { i--; return@repeat }
            while (i > 0 && isWordChar(before[i - 1])) i--
        }
        return before.length - i
    }

    /**
     * Length of the last user-perceived character: an emoji with a skin tone, a ZWJ family, a flag
     * (two regional indicators), a keycap or a letter with combining accents counts as one. Written
     * out rather than left to BreakIterator, whose rules differ between Android versions and the JVM.
     */
    fun lastGraphemeLength(before: CharSequence): Int {
        if (before.isEmpty()) return 0
        val s = before.toString()
        var i = s.length
        var cp = s.codePointBefore(i)
        i -= Character.charCount(cp)
        if (isRegional(cp) && i > 0 && isRegional(s.codePointBefore(i))) {
            // Pair regional indicators from the start of the run: an odd count leaves this one alone.
            var run = 0
            var j = s.length
            while (j > 0 && isRegional(s.codePointBefore(j))) { run++; j -= Character.charCount(s.codePointBefore(j)) }
            if (run % 2 == 0) i -= Character.charCount(s.codePointBefore(i))
            return s.length - i
        }
        while (i > 0) {
            val prev = s.codePointBefore(i)
            when {
                isExtender(cp) -> { i -= Character.charCount(prev); cp = prev }
                prev == ZWJ && i - 1 > 0 -> {
                    i -= 1
                    val joined = s.codePointBefore(i)
                    i -= Character.charCount(joined)
                    cp = joined
                }
                isExtender(prev) || Character.getType(prev) == Character.NON_SPACING_MARK.toInt() && isExtender(cp) -> { i -= Character.charCount(prev); cp = prev }
                else -> break
            }
        }
        return (s.length - i).coerceAtLeast(1)
    }

    private const val ZWJ = 0x200D

    private fun isRegional(cp: Int) = cp in 0x1F1E6..0x1F1FF

    /** Code points that belong to the character before them. */
    private fun isExtender(cp: Int): Boolean = cp in 0x1F3FB..0x1F3FF || cp == 0xFE0F || cp == 0xFE0E || cp == 0x20E3 ||
        cp in 0xE0020..0xE007F || Character.getType(cp) == Character.NON_SPACING_MARK.toInt() ||
        Character.getType(cp) == Character.ENCLOSING_MARK.toInt()

    /** Applies the case of what was typed to a suggestion: "Kerek" → "Kérek", "KEREK" → "KÉREK". */
    fun matchCase(typed: String, word: String): String = when {
        typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> word.uppercase()
        typed.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercaseChar() }
        else -> word
    }
}
