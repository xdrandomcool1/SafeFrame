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
    swearWords: List<String> = emptyList()
) {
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
                    if (exceptions.none { rest.startsWith(it + " ") }) return true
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
                "faszfej", "fasz", "köcsög", "balfasz", "seggfej", "pöcs", "debil", "agyhalott", "gyökér", "bunkó", "patkány", "dagadék", "mocskos", "majom", "hülyegyerek", "nyomorult", "asshole", "dick", "jerk", "cunt", "whore", "bastard"
            ),
            strongInsults = listOf("kurva", "geci", "buzi", "ribanc", "faszfej", "köcsög", "balfasz", "retardált", "bitch", "slut", "whore", "cunt", "retard"),
            insultPrefixes = listOf("dagadt", "idiótá", "nyomorult"),
            targetMarkers = listOf(
                "te", "vagy", "vagytok", "téged", "rád", "titeket", "you", "you're", "youre", "ur", "u", "ure"
            ),
            swearWords = listOf("kurva", "geci", "fasz", "faszfej", "balfasz", "seggfej", "köcsög", "pöcs")
        )
    }
}
