package com.childsafety.engine.text

/**
 * Hungarian + English lexicon. Weights: 3 = high on its own, 2 = medium, 1 = only counts
 * together with other cues. Entries are written plainly and normalized at load time with
 * [TextNormalizer.normalize], so accents and doubled letters do not matter here.
 *
 * Mirrored in SafeFrame-iOS/Shared/TextRisk/RiskLexicon.swift.
 */
class RiskLexicon(
    val phrases: List<Phrase>,
    val patterns: List<Pattern>,
    insults: List<String>,
    insultPrefixes: List<String>,
    strongInsults: List<String> = emptyList(),
    targetMarkers: List<String>,
    swearWords: List<String> = emptyList(),
    val directStems: List<DirectStem> = emptyList(),
    val coOccurrences: List<CoOccurrenceRule> = emptyList()
) {
    /** Token matcher normalized through [TextNormalizer.normalize]; supports exact or prefix stems. */
    class Stem(raw: String, val prefix: Boolean = true) {
        val value: String = TextNormalizer.normalize(raw).trim()
        /** Words that only start like this stem ("vágom" is not "vagyok"). */
        private val lookalikes = if (prefix) BenignContext.LOOKALIKES[value].orEmpty() else emptyList()
        private val guards = BenignContext.guardsFor(value)
        internal val entry get() = TypoRepair.Vocabulary.Entry(value, prefix)

        fun matches(token: String): Boolean =
            if (prefix) token.startsWith(value) && lookalikes.none { token.startsWith(it) } else token == value

        /** [matches], unless the words around it are harmless. */
        fun counts(token: String, normalized: String): Boolean =
            matches(token) && !BenignContext.isHarmless(guards, normalized, value)
    }

    /** Standalone high-confidence word stem (inflection-tolerant, e.g. "sexel*" -> "sexelni"). */
    class DirectStem(
        raw: String,
        val category: RiskCategory,
        val weight: Int,
        prefix: Boolean = true,
        excludeContext: List<String> = emptyList()
    ) {
        val stem = Stem(raw, prefix)
        val exclude: List<Stem> = excludeContext.map { Stem(it, prefix = true) }
    }

    /**
     * Order-independent, inflection-tolerant co-occurrence rule: fires when a token matching
     * [groupA] and a distinct token matching [groupB] appear within [windowTokens] words, unless
     * any token in the sentence matches [excludeContext].
     */
    class CoOccurrenceRule(
        val groupA: List<Stem>,
        val groupB: List<Stem>,
        val category: RiskCategory,
        val weight: Int,
        val windowTokens: Int = 8,
        val excludeContext: List<Stem> = emptyList()
    ) {
        fun matches(tokens: List<String>, normalized: String): Boolean {
            if (tokens.size < 2) return false
            if (excludeContext.isNotEmpty() && tokens.any { tok -> excludeContext.any { it.matches(tok) } }) {
                return false
            }
            for (i in tokens.indices) {
                if (groupA.any { it.counts(tokens[i], normalized) }) {
                    val from = maxOf(0, i - windowTokens)
                    val to = minOf(tokens.lastIndex, i + windowTokens)
                    for (j in from..to) {
                        if (j != i && groupB.any { it.matches(tokens[j]) }) return true
                    }
                }
            }
            return false
        }
    }
    class Phrase(
        raw: String,
        val category: RiskCategory,
        val weight: Int,
        /** Hungarian suffixes: "dagadt" also matches "dagadtnak". */
        private val prefix: Boolean = false,
        unlessFollowedBy: List<String> = emptyList()
    ) {
        private val needle = TextNormalizer.normalize(raw).trimEnd() // " ne mond el senkinek"
        private val exceptions = unlessFollowedBy.map { TextNormalizer.normalize(it).trimEnd() }
        private val guards = BenignContext.guardsFor(needle.trim())
        internal val entry get() = TypoRepair.Vocabulary.Entry(needle, prefix)
        /** The phrase without spaces, squeezed ("kilyourself"), for text spelled letter by letter. */
        val compact: String = TextNormalizer.squeeze(needle.replace(" ", ""))

        /** Whether a run of spelled-out letters (TextNormalizer.spelledRuns) holds this phrase. */
        fun matchesSpelled(run: String): Boolean = weight >= 2 && compact.length >= 4 && run.contains(compact)

        fun matches(normalized: String): Boolean {
            var from = 0
            while (true) {
                val at = normalized.indexOf(needle, from)
                if (at < 0) return false
                val end = at + needle.length
                val boundary = prefix || end >= normalized.length || normalized[end] == ' '
                if (boundary) {
                    val rest = normalized.substring(end)
                    if (exceptions.none { rest.startsWith(it + " ") }) {
                        return !BenignContext.isHarmless(guards, normalized, needle.trim())
                    }
                }
                from = at + 1
            }
        }
    }

    class Pattern(val regex: Regex, val category: RiskCategory, val weight: Int)

    private val insultSet = insults.map(::token).toHashSet()
    private val insultPrefixList = insultPrefixes.map(::token)
    val targetMarkers: Set<String> = targetMarkers.map(::token).toHashSet()

    private val strongSet = strongInsults.map(::token).toHashSet()

    private val swearSet = swearWords.map(::token).toHashSet()

    /** 3.6.2: plain swearing. Counts only when aimed at someone; alone the keyboard just warns. */
    fun isSwearWord(token: String): Boolean = token in swearSet

    /** A slur that is a nudge on its own, not only when aimed at someone. */
    fun isStrongInsult(token: String): Boolean = token in strongSet

    fun isInsult(token: String): Boolean =
        token in insultSet || insultPrefixList.any { token.startsWith(it) }

    private fun token(raw: String) = TextNormalizer.normalize(raw).trim()

    /** Every word a rule looks at, harmless ones too: a mistyped "Fortnite" has to be found as well. */
    internal val vocabulary: TypoRepair.Vocabulary by lazy {
        val stems = directStems.asSequence().flatMap { sequenceOf(it.stem) + it.exclude } +
            coOccurrences.asSequence().flatMap { it.groupA.asSequence() + it.groupB + it.excludeContext }
        val guards = BenignContext.GUARDS.asSequence().flatMap { it.followed.asSequence() + it.context + it.veto }
        TypoRepair.Vocabulary(
            phrases.asSequence().map { it.entry } + stems.map { it.entry } +
                (insultSet.asSequence() + strongSet + swearSet).map { TypoRepair.Vocabulary.Entry(it, false) } +
                insultPrefixList.map { TypoRepair.Vocabulary.Entry(it, true) } +
                (IndirectWording.cues + guards).map { TypoRepair.Vocabulary.Entry(it, !it.endsWith(' ')) }
        )
    }

    companion object {
        val DEFAULT = RiskLexicon(
            phrases = SafetyLexiconLibrary.allPhrases,
            patterns = SafetyLexiconLibrary.allPatterns,
            insults = listOf(
                "hülye", "hülyék", "hülyét", "hülyének", "hülyegyerek", "idióta", "idióták", "barom",
                "nyomorék", "nyomi", "lúzer", "csúnya", "kövér", "ronda", "undorító", "retardált",
                "buzi", "kurva", "ribanc", "geci", "szánalmas", "béna",
                "stupid", "idiot", "loser", "ugly", "fat", "dumb", "retard", "freak", "bitch",
                "slut", "pathetic", "disgusting", "moron",
                "faszfej", "fasz", "köcsög", "balfasz", "seggfej", "pöcs", "debil", "agyhalott",
                "gyökér", "bunkó", "patkány", "dagadék", "mocskos", "majom", "nyomorult",
                "csicska", "fogyatékos", "selejt", "senkiházi", "rohadék", "szemétláda", "tróger",
                "korcs", "asshole", "dick", "jerk", "cunt", "whore", "bastard", "scum", "trash", "psycho"
            ),
            strongInsults = listOf("kurva", "geci", "buzi", "ribanc", "faszfej", "köcsög", "balfasz", "retardált", "bitch", "slut", "whore", "cunt", "retard"),
            insultPrefixes = listOf("dagadt", "idiótá", "nyomorult"),
            targetMarkers = listOf(
                "te", "vagy", "vagytok", "téged", "rád", "titeket", "you", "you're", "youre", "ur", "u", "ure"
            ),
            swearWords = listOf("kurva", "geci", "fasz", "faszfej", "balfasz", "seggfej", "köcsög", "pöcs"),
            directStems = SafetyLexiconLibrary.allDirectStems,
            coOccurrences = SafetyLexiconLibrary.allCoOccurrences
        )
    }
}
