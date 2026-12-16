package com.childsafety.engine.text

import java.text.Normalizer

/**
 * 3.6.2 (owner's request): plain swearing in what the child types. Hungarian swear words written
 * with or without accents, with mixed accents ("kúrva", "fàsz"), stretched ("kuuurvaaa"), spelled
 * or dotted letter by letter ("k u r v a", "f.a.s.z"), split in short pieces ("ku rva", "kur-va"),
 * with digits and symbols for letters ("g3ci", "f@sz", "ba$zd"), with `*` or `#` for a letter
 * ("k*rva", "sz#r"), with q/w spellings ("qrva", "kurwa"), inflected ("faszomat", "picsába",
 * "szarul") and in compounds ("lófasz", "kibaszott", "seggfej", "geciláda"), plus a few English
 * ones.
 *
 * The keyboard shows one plain warning with a single "OK" for it. It is never a parent signal and
 * nothing is kept: the answer is a yes or no and the text stays with the caller. Pure Kotlin, no
 * network, no Android, called off the main thread. Insults, threats, grooming, personal data and
 * self-harm stay with [TextRiskClassifier] and its nudges.
 *
 * False positives matter as much as hits, so this matches whole words, never substrings: a word
 * is swearing only when it is `[allowed prefix] + stem + [allowed ending]` for one of [FAMILIES].
 * Where an innocent word shares a stem, the endings are listed rather than open: "szar" does not
 * match "szarvas", "szarka", "száraz", "huszár" or "leszármazott"; "fasz" does not match "faszén",
 * "faszobor", "faszálka" or "faszag"; "basz" does not match "basszus", "baszk" or "Baszra"; "pina"
 * does not match "spenót"/"spinát" or "piñata"; "segg" needs its double g, so "segít" and "segéd"
 * are safe. Where only the accent tells two words apart, a typed accent decides: "szár" (stalk)
 * and "Pócs" (a surname) are not swearing, "pöcs" is. `core/tests/HungarianProfanityTest.kt`
 * holds the hits and a long list of innocent words and sentences.
 */
object HungarianProfanity {

    /** Only the tail of the text is looked at, as in [LexiconTextRiskClassifier]. */
    const val MAX_CHARS = LexiconTextRiskClassifier.MAX_CHARS

    /** Whether [text] contains swearing. */
    fun contains(text: String): Boolean = firstMatch(text) != null

    /**
     * The stem of the first swear word found in [text], or null. For tests; never logged, stored
     * or sent.
     */
    fun firstMatch(text: String): String? {
        if (text.isBlank()) return null
        val tail = if (text.length > MAX_CHARS) text.substring(text.length - MAX_CHARS) else text
        val chars = prepare(tail)
        if (chars.isEmpty()) return null
        val words = words(chars)
        for (i in words.indices) {
            val next = words.getOrNull(i + 1)?.text
            check(words[i], next, anyStart = false)?.let { return it }
        }
        // Punctuation inside a word ("fa.szom", "ba-szd"): the chunk between spaces, glued.
        for (w in glued(chars)) check(w, null, anyStart = false)?.let { return it }
        // Spelled letter by letter ("k u r v a"): runs of one-letter words, glued.
        for (w in spelledRuns(words)) check(w, null, anyStart = true)?.let { return it }
        // Split in two or three short pieces ("ku rva", "ba szd meg").
        for (i in words.indices) {
            var j = i
            var joined: Word? = null
            while (j < words.size && j < i + MAX_PIECES && words[j].text.length in 1..MAX_PIECE_LEN) {
                joined = if (joined == null) words[j] else joined + words[j]
                if (j > i) check(joined, null, anyStart = false)?.let { return it }
                j++
            }
        }
        return null
    }

    private const val MAX_PIECES = 3
    private const val MAX_PIECE_LEN = 3
    private const val MIN_SPELLED = 3

    // ------------------------------------------------------------------------------------------
    // Normalization

    /**
     * One character after folding: a letter a-z, [HIDDEN] (a letter replaced by `*` or `#`),
     * [SPACE] or [INNER] (punctuation inside a word). [mark] is the original accented letter
     * ("á", "ö") or '\u0000'.
     */
    private class Ch(val c: Char, val mark: Char)

    private const val HIDDEN = '*'
    private const val SPACE = ' '
    private const val INNER = '.'
    private const val NO_MARK = '\u0000'

    private val ZERO_WIDTH = setOf('​', '‌', '‍', '⁠', '﻿', '­')
    private const val INNER_PUNCT = ".-_'’`´~^\"|/\\+:;,"

    private fun prepare(text: String): List<Ch> {
        val base = ArrayList<Ch>(text.length)
        for (raw in text) {
            if (raw in ZERO_WIDTH) continue
            val lower = TextNormalizer.homoglyph(raw.lowercaseChar())
            if (lower in 'a'..'z') { base.add(Ch(lower, NO_MARK)); continue }
            val folded = fold(lower)
            base.add(if (folded != null) Ch(folded, lower) else Ch(lower, NO_MARK))
        }
        val out = ArrayList<Ch>(base.size + 4)
        for (i in base.indices) {
            val ch = base[i]
            val c = ch.c
            val before = isLetter(base.getOrNull(i - 1))
            val after = isLetter(base.getOrNull(i + 1))
            val nearLetter = before || after
            // "!" stands for an i only inside a word ("f!sz"), never after one ("Ez szar!").
            val leet = if (c == '!' && !(before && after)) null else leet(c)
            when {
                c in 'a'..'z' -> when (c) {
                    // "qrva": q is read "kú"; "kurwa"
                    'q' -> { out.add(Ch('k', NO_MARK)); out.add(Ch('u', NO_MARK)) }
                    'w' -> out.add(Ch('v', NO_MARK))
                    else -> out.add(ch)
                }
                // Digits and symbols for letters only next to a letter ("g3ci"; "2023" stays).
                leet != null && nearLetter -> out.add(Ch(leet, NO_MARK))
                (c == '*' || c == '#') && nearLetter -> out.add(Ch(HIDDEN, NO_MARK))
                c in INNER_PUNCT -> out.add(Ch(INNER, NO_MARK))
                else -> out.add(Ch(SPACE, NO_MARK))
            }
        }
        return out
    }

    private fun isLetter(ch: Ch?): Boolean = ch != null && ch.c in 'a'..'z'

    private fun fold(c: Char): Char? {
        val d = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        val b = d.firstOrNull() ?: return null
        return if (b in 'a'..'z' && d.length > 1) b else null
    }

    private fun leet(c: Char): Char? = when (c) {
        '0' -> 'o'; '1' -> 'i'; '3' -> 'e'; '4' -> 'a'; '5' -> 's'; '7' -> 't'; '9' -> 'g'
        '@' -> 'a'; '$' -> 's'; '!' -> 'i'; '€' -> 'e'
        else -> null
    }

    /** A word: letters and [HIDDEN] marks, with each letter's accent mark. */
    private class Word(val text: String, val marks: CharArray) {
        operator fun plus(o: Word) = Word(text + o.text, marks + o.marks)
    }

    private fun words(chars: List<Ch>): List<Word> = split(chars, gluePunct = false)

    /** Chunks between spaces that had punctuation inside, with the punctuation left out. */
    private fun glued(chars: List<Ch>): List<Word> = split(chars, gluePunct = true)

    private fun split(chars: List<Ch>, gluePunct: Boolean): List<Word> {
        val out = ArrayList<Word>()
        val sb = StringBuilder()
        val marks = StringBuilder()
        var inner = false
        fun flush() {
            if (sb.isNotEmpty() && (!gluePunct || inner)) out.add(Word(sb.toString(), marks.toString().toCharArray()))
            sb.setLength(0); marks.setLength(0); inner = false
        }
        for (ch in chars) {
            when {
                ch.c in 'a'..'z' || ch.c == HIDDEN -> { sb.append(ch.c); marks.append(ch.mark) }
                ch.c == INNER && gluePunct -> if (sb.isNotEmpty()) inner = true
                else -> flush()
            }
        }
        flush()
        return out
    }

    /** Runs of at least [MIN_SPELLED] one-letter words glued together ("k u r v a" -> "kurva"). */
    private fun spelledRuns(words: List<Word>): List<Word> {
        val out = ArrayList<Word>()
        var run: Word? = null
        var n = 0
        fun flush() {
            if (run != null && n >= MIN_SPELLED) out.add(run!!)
            run = null; n = 0
        }
        for (w in words) {
            if (w.text.length == 1 && w.text[0] != HIDDEN) { run = run?.plus(w) ?: w; n++ } else flush()
        }
        flush()
        return out
    }

    // ------------------------------------------------------------------------------------------
    // Families

    /** How a typed accent on one stem letter changes the match. */
    private enum class Accent {
        /** Accents do not matter. */
        IGNORE,
        /** An accent on [Family.accentAt] means another word ("szár"): no match. */
        REJECT,
        /** "pöcs": ö/ő opens every ending, another accent ("Pócs") is no match. */
        UMLAUT_OPENS
    }

    /**
     * One swear-word family. [stem] is plain a-z; a doubled letter must be doubled in the text
     * ("segg"), any letter may be stretched. [prefixes]: what may stand before the stem in the same
     * word (verb prefixes, "ló", "bal"). [endings]: the allowed endings (null = any ending except
     * those starting with one of [badEndings]); endings are compared with stretched letters
     * squeezed.
     */
    private class Family(
        val stem: String,
        prefixes: Collection<String> = listOf(""),
        endings: Collection<String>? = null,
        badEndings: Collection<String> = emptyList(),
        val accent: Accent = Accent.IGNORE,
        val accentAt: Int = -1,
        /** No match when the next word is one of these ("piña colada"). */
        val unlessNext: Set<String> = emptySet(),
        /** May start anywhere in a word: no innocent word contains it. */
        val anywhere: Boolean = false,
        /** A prefix is required ("leszop"): the bare stem is an innocent word. */
        val prefixRequired: Boolean = false,
        /** Endings starting with one of [badEndings] that are swearing anyway ("baszki"). */
        goodEndings: Collection<String> = emptyList()
    ) {
        val runs: List<Pair<Char, Int>> = runsOf(stem)
        val prefixes: Set<String> = prefixes.toHashSet()
        val endings: Set<String>? = endings?.map(TextNormalizer::squeeze)?.toHashSet()
        val badEndings: List<String> = badEndings.map(TextNormalizer::squeeze)
        val goodEndings: Set<String> = goodEndings.map(TextNormalizer::squeeze).toHashSet()
    }

    /** Hungarian verb prefixes, accents folded. */
    private val VERB = listOf(
        "", "meg", "el", "ki", "be", "le", "fel", "fol", "ra", "re", "at", "szet", "ossze", "agyon",
        "oda", "ide", "vissza", "tul", "hozza", "bele", "tele", "korul"
    )

    /** Case and possessive endings shared by the noun stems. */
    private val NOUN = listOf(
        "", "t", "ok", "okat", "nak", "ba", "ban", "bol", "ra", "rol", "hoz", "tol", "nal",
        "ert", "ig", "om", "omat", "omba", "omra", "ombol", "omnak", "od", "odat", "odba",
        "odra", "unk", "uk", "a", "at", "aba", "ara"
    )

    private val FAMILIES: List<Family> = listOf(
        // No Hungarian word contains "kurv" (the German "Kurve" is left alone).
        Family("kurv", anywhere = true, badEndings = listOf("e", "en")),
        Family("geci", prefixes = listOf("", "kis", "nagy", "lo", "kurva", "fasz", "agy")),
        Family(
            "basz", prefixes = VERB + listOf("kurva", "agy", "anyad"),
            // bass ("basszus" never matches: no z), Basque ("baszk"), Basra, basmati
            badEndings = listOf("k", "ra", "mati", "us", "ist"),
            goodEndings = listOf("ki", "kodik", "kodj", "kodsz", "kodni", "kodott", "kodtak", "kodnak", "kodas", "kodo", "kodunk")
        ),
        Family("bazd", prefixes = VERB, endings = listOf("", "meg", "ki", "d")),
        Family("bazm", endings = listOf("eg")),
        Family("bmeg", endings = listOf("")),
        Family("bzmg", endings = listOf("")),
        Family("bzmeg", endings = listOf("")),
        Family("bzdmg", endings = listOf("")),
        Family(
            "fasz", prefixes = VERB + listOf("lo", "bal", "agy", "kis", "nagy", "kutya", "hulye", "kurva"),
            endings = NOUN + listOf(
                "i", "ik", "ikat", "it", "inak", "os", "osan", "sag", "sagot", "sagok", "sagokat",
                "sagban", "sagra", "fej", "fejek", "fejet", "fejnek", "fejem", "fejed", "kalap",
                "kalapok", "kalapot", "kalapnak", "arc", "arcu", "arcot", "szopo", "szopok", "opo", "opok", "veres",
                "kodik", "kodj", "kodsz", "kodni", "kodott", "kodtak", "kodnak", "kodtok", "kodas",
                "kodo", "kodunk", "ol", "olsz", "olt", "oltam", "olas", "olni", "ozott", "ozik",
                "kivan", "tudja", "omert"
            )
        ),
        Family(
            "szar", prefixes = listOf("", "le", "be", "ossze", "tele", "ki", "lo", "kutya", "tehen", "macska", "kurva"),
            endings = listOf(
                "", "t", "ok", "ik", "ja", "jad", "jak", "jatok", "jal", "jon", "om", "od", "unk",
                "tok", "nak", "os", "osan", "osok", "osat", "osnak", "sag", "sagot", "sagok",
                "sagban", "sagnak", "fej", "fejek", "fejet", "fejnek", "hazi", "hazit", "hazinak",
                "rago", "ba", "ban", "bol", "ra", "ral", "hoz", "ul", "abb", "abbat", "as", "ast",
                "ni", "hat", "hatsz", "tam", "tad", "ta", "tak", "tal", "tunk", "tatok", "ert", "sz",
                "nal"
            ),
            accent = Accent.REJECT, accentAt = 2
        ),
        Family("picsa", prefixes = VERB + listOf("kurva", "anyad")),
        Family(
            "pina", endings = listOf("", "t", "k", "kat", "ja", "jat", "d", "dat", "m", "mat", "ba", "ra", "nak", "val", "s", "hoz"),
            unlessNext = setOf("colada")
        ),
        Family("segg", prefixes = listOf("", "nagy", "kis", "lo", "be", "ki")),
        Family("segfej", endings = listOf("", "ek", "et", "nek")),
        // "pocsolya", "pocsék" are innocent: without the ö only these forms.
        Family(
            "pocs", endings = listOf("", "fej", "fejek", "fejet", "fejnek", "ok", "ot", "om", "od"),
            accent = Accent.UMLAUT_OPENS, accentAt = 1
        ),
        Family("kocsog"),
        Family("ribanc"),
        Family("buzi", badEndings = listOf("nk")),
        Family("szopd", endings = listOf("", "le", "ki", "meg")),
        Family("szopj", endings = listOf("", "al", "atok")),
        Family(
            "szop", prefixes = listOf("le", "fasz"), prefixRequired = true,
            endings = listOf("", "om", "od", "ja", "jad", "ta", "tam", "tad", "tak", "ni", "jal", "d", "j", "o", "ok", "hat", "lak")
        ),
        // English
        Family("fuck", anywhere = true),
        Family("fck", endings = listOf("", "ing", "in", "ed", "er", "s")),
        Family("shit", prefixes = listOf("", "bull", "horse", "dip"), endings = listOf("", "s", "ty", "ting", "ted", "head", "hole", "face", "ter")),
        Family("bitch", endings = listOf("", "es", "y", "ing", "in")),
        Family("cunt", endings = listOf("", "s")),
        Family("asshole", endings = listOf("", "s")),
        // "wtf": w is read as v above.
        Family("vtf", endings = listOf("")),
        Family("stfu", endings = listOf("")),
        Family("gec", endings = listOf(""))
    )

    /** Whole words compared with a word written with `*` / `#` for letters. */
    private val HIDDEN_WORDS = listOf(
        "kurva", "kurvara", "kurvak", "kurvaanyad", "fasz", "faszom", "faszt", "faszfej", "faszkalap",
        "baszd", "baszdmeg", "bazdmeg", "bazmeg", "baszom", "baszki", "basztad", "baszott", "kibaszott",
        "geci", "gecik", "picsa", "picsaba", "pina", "segg", "seggfej", "szar", "szaros", "leszarom",
        "kocsog", "ribanc", "buzi", "fuck", "fucking", "shit", "bitch", "cunt"
    )

    // ------------------------------------------------------------------------------------------
    // Matching

    private fun check(word: Word, next: String?, anyStart: Boolean): String? {
        // "*kurva*": stars around a word are decoration, not hidden letters.
        val trimmed = trimHidden(word)
        if (trimmed.text.length < 3) return null
        if (trimmed.text.indexOf(HIDDEN) >= 0) return hidden(trimmed.text)
        for (f in FAMILIES) {
            if (next != null && next in f.unlessNext) continue
            if (matches(f, trimmed, anyStart || f.anywhere)) return f.stem
        }
        return null
    }

    private fun trimHidden(w: Word): Word {
        var a = 0
        var b = w.text.length
        while (a < b && w.text[a] == HIDDEN) a++
        while (b > a && w.text[b - 1] == HIDDEN) b--
        return if (a == 0 && b == w.text.length) w else Word(w.text.substring(a, b), w.marks.copyOfRange(a, b))
    }

    private fun hidden(text: String): String? {
        if (text.count { it != HIDDEN } < 2) return null
        val sq = TextNormalizer.squeeze(text)
        val re = StringBuilder("^")
        var i = 0
        while (i < sq.length) {
            // squeeze() already turned "**" into one mark: one to three hidden letters.
            if (sq[i] == HIDDEN) re.append("[a-z]{1,3}") else re.append(sq[i])
            i++
        }
        re.append('$')
        val regex = Regex(re.toString())
        return HIDDEN_WORDS.firstOrNull { regex.matches(TextNormalizer.squeeze(it)) }
    }

    private fun matches(f: Family, w: Word, anyStart: Boolean): Boolean {
        val text = w.text
        for (start in 0 until text.length) {
            if (!anyStart) {
                val pre = text.substring(0, start)
                if (pre !in f.prefixes) continue
                if (f.prefixRequired && pre.isEmpty()) continue
            }
            val stretch = IntArray(2)
            val end = matchStem(f.runs, text, start, stretch)
            if (end < 0) continue
            var open = false
            if (f.accent != Accent.IGNORE) {
                val mark = w.marks[stemIndex(f.runs, text, start, f.accentAt)]
                when (f.accent) {
                    Accent.REJECT -> if (mark != NO_MARK) continue
                    Accent.UMLAUT_OPENS -> when (mark) {
                        NO_MARK -> {}
                        'ö', 'ő' -> open = true
                        else -> continue
                    }
                    Accent.IGNORE -> {}
                }
            }
            if (open) return true
            val rest = text.substring(end)
            if (endingOk(f, TextNormalizer.squeeze(rest))) return true
            // The last stem letter's run may have swallowed the ending's first letter ("szarra").
            if (stretch[0] > 1 && endingOk(f, TextNormalizer.squeeze(text[end - 1] + rest))) return true
        }
        return false
    }

    private fun endingOk(f: Family, ending: String): Boolean = when {
        f.endings != null -> ending in f.endings
        ending in f.goodEndings -> true
        else -> f.badEndings.none { ending.startsWith(it) }
    }

    /**
     * Matches the stem's letter runs from [start]; a run in the word may be longer than in the
     * stem ("kuuurva"), never shorter ("seg" is not "segg"). Returns the index after the stem, or
     * -1; `stretch[0]` = how many letters beyond the stem's own the last run took.
     */
    private fun matchStem(runs: List<Pair<Char, Int>>, text: String, start: Int, stretch: IntArray): Int {
        var i = start
        for ((c, n) in runs) {
            var k = 0
            while (i < text.length && text[i] == c) { i++; k++ }
            if (k < n) return -1
            stretch[0] = k - n + 1
        }
        return i
    }

    /** Index in [text] of the stem's [stemIndex]-th letter when the stem starts at [start]. */
    private fun stemIndex(runs: List<Pair<Char, Int>>, text: String, start: Int, stemIndex: Int): Int {
        var seen = 0
        var i = start
        for ((c, n) in runs) {
            val runStart = i
            while (i < text.length && text[i] == c) i++
            if (stemIndex < seen + n) return runStart + (stemIndex - seen)
            seen += n
        }
        return start
    }

    private fun runsOf(s: String): List<Pair<Char, Int>> {
        val out = ArrayList<Pair<Char, Int>>()
        var i = 0
        while (i < s.length) {
            var j = i
            while (j < s.length && s[j] == s[i]) j++
            out.add(s[i] to (j - i))
            i = j
        }
        return out
    }
}
