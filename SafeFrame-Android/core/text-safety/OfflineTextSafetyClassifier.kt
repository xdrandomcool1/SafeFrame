package com.childsafety.engine.text

import com.childsafety.engine.nativebridge.SafeFrameNative

/**
 * On-device text risk detection for the SafeFrame keyboard.
 *
 * The text never leaves the classifier: callers get a category and a level, nothing else is
 * stored. `LexiconTextRiskClassifier` is the rule/lexicon baseline; a quantized model can be
 * plugged in later behind the same interface. Mirrored in Swift
 * (SafeFrame-iOS/Shared/TextRisk/TextRiskClassifier.swift) — keep both in sync.
 */
interface TextRiskClassifier {
    fun classify(text: String): RiskAssessment
}

enum class RiskCategory { BULLYING, GROOMING, PERSONAL_DATA, SELF_HARM }

enum class RiskLevel { NONE, LOW, MEDIUM, HIGH }

data class RiskAssessment(
    val level: RiskLevel,
    val category: RiskCategory?,
    val scores: Map<RiskCategory, Int> = emptyMap()
) {
    /** The child sees a nudge from MEDIUM up; LOW is never shown or recorded. */
    val shouldNudge: Boolean get() = level >= RiskLevel.MEDIUM

    companion object {
        val NONE = RiskAssessment(RiskLevel.NONE, null)
    }
}

class LexiconTextRiskClassifier(
    private val lexicon: RiskLexicon = RiskLexicon.DEFAULT
) : TextRiskClassifier {

    private val nativeOut = ThreadLocal.withInitial { IntArray(6) }

    override fun classify(text: String): RiskAssessment {
        if (text.isBlank()) return RiskAssessment.NONE
        // Only the tail matters while typing; also bounds the work per keystroke.
        val tail = if (text.length > MAX_CHARS) text.substring(text.length - MAX_CHARS) else text
        if (lexicon === RiskLexicon.DEFAULT && SafeFrameNative.enabled) {
            val out = nativeOut.get()!!
            // 3.6.0: the tail is cut here (UTF-16 units, as below) and handed over, so the native
            // classifier sees exactly the same text; it used to cut 500 Unicode scalars itself,
            // which differs from this path for long text with emoji (surrogate pairs).
            if (SafeFrameNative.nativeTextClassifyDefault(tail, out)) {
                val lvlIdx = out[0]
                val catIdx = out[1]
                if (lvlIdx <= 0 || catIdx < 0) return RiskAssessment.NONE
                val scores = HashMap<RiskCategory, Int>(4)
                val cats = RiskCategory.entries
                for (i in 0 until 4) {
                    val v = out[2 + i]
                    if (v > 0) scores[cats[i]] = v
                }
                return RiskAssessment(RiskLevel.entries[lvlIdx], cats[catIdx], scores)
            }
        }
        val normalized = TextNormalizer.normalize(tail)
        val folded = TextNormalizer.foldForPatterns(tail)
        val asTyped = score(normalized, folded)
        if (asTyped.shouldNudge || lexicon !== RiskLexicon.DEFAULT) return asTyped
        // A mistyped word ("megvrelek") is judged as the word it was meant to be; that may only add a warning.
        val repaired = lexicon.vocabulary.repaired(normalized)?.let { score(it, folded) }
        return if (repaired?.shouldNudge == true) repaired else asTyped
    }

    /** One pass of every rule over the text. */
    private fun score(normalized: String, folded: String): RiskAssessment {
        val tokens = normalized.trim().split(' ').filter { it.isNotEmpty() }
        val scores = HashMap<RiskCategory, Int>()
        fun add(category: RiskCategory, weight: Int) {
            scores[category] = (scores[category] ?: 0) + weight
        }

        // Spelled out letter by letter ("k i l l  y o u r s e l f"): checked on the glued runs only.
        val spelled = TextNormalizer.spelledRuns(normalized)
        for (term in lexicon.phrases) {
            if (term.matches(normalized) || spelled.any { term.matchesSpelled(it) }) add(term.category, term.weight)
        }
        for (pattern in lexicon.patterns) {
            if (pattern.regex.containsMatchIn(folded)) add(pattern.category, pattern.weight)
        }
        // Inflection-tolerant standalone stems ("sexelni", "drogozok", "öngyilkosság").
        for (rule in lexicon.directStems) {
            val excluded = rule.exclude.isNotEmpty() && tokens.any { tok -> rule.exclude.any { it.matches(tok) } }
            if (!excluded && tokens.any { rule.stem.counts(it, normalized) }) {
                add(rule.category, rule.weight)
            }
        }
        // Order-independent co-occurrence rules ("Drogokat árulok", "Sexelni akarok", "Kést viszek suliba").
        for (rule in lexicon.coOccurrences) {
            if (rule.matches(tokens, normalized)) add(rule.category, rule.weight)
        }
        // An insult alone is LOW; aimed at someone ("hülye vagy", "you're ugly") it is MEDIUM.
        // 3.6.2 (owner): a swear word not aimed at anyone counts nothing, so plain swearing never
        // reaches the parent; the keyboard shows its own warning with "OK" instead.
        tokens.forEachIndexed { i, token ->
            val insult = lexicon.isStrongInsult(token) || (lexicon.isInsult(token) && !isNegated(tokens, i))
            if (insult) {
                val from = maxOf(0, i - TARGET_WINDOW)
                val to = minOf(tokens.lastIndex, i + TARGET_WINDOW)
                val targeted = (from..to).any { it != i && tokens[it] in lexicon.targetMarkers }
                if (targeted || !lexicon.isSwearWord(token)) {
                    add(RiskCategory.BULLYING, if (lexicon.isStrongInsult(token)) 2 else 1)
                    if (targeted) add(RiskCategory.BULLYING, 1)
                }
            }
        }

        // Indirect wording lifts a category to its weight, it does not add to what other rules found.
        if (lexicon === RiskLexicon.DEFAULT) {
            for (idea in IndirectWording.all) {
                if ((scores[idea.category] ?: 0) < idea.weight && idea.matches(normalized)) {
                    scores[idea.category] = idea.weight
                }
            }
        }

        if (scores.isEmpty()) return RiskAssessment.NONE
        val top = scores.entries.maxWith(
            compareBy<Map.Entry<RiskCategory, Int>> { it.value }.thenBy { PRIORITY.indexOf(it.key) }
        )
        return RiskAssessment(levelFor(top.value), top.key, scores)
    }

    companion object {
        const val MAX_CHARS = 500
        private const val TARGET_WINDOW = 3

        private val NEGATION_FILLERS = setOf("te", "olyan", "anyira", "so", "that")

        /** "Nem vagy hülye", "you are not stupid": the word before says the opposite. */
        internal fun isNegated(tokens: List<String>, i: Int): Boolean {
            val at = if (i > 0 && tokens[i - 1] in NEGATION_FILLERS) i - 1 else i
            if (at < 2) return false
            val verb = tokens[at - 1]
            return when (tokens[at - 2]) {
                "nem", "sem" -> verb == "vagy"
                "are", "youre", "ure", "ur" -> verb == "not"
                "you" -> verb == "arent"
                else -> false
            }
        }

        /** Tie-break: the more serious category wins. */
        private val PRIORITY = listOf(
            RiskCategory.PERSONAL_DATA, RiskCategory.BULLYING, RiskCategory.GROOMING, RiskCategory.SELF_HARM
        )

        fun levelFor(score: Int): RiskLevel = when {
            score >= 3 -> RiskLevel.HIGH
            score == 2 -> RiskLevel.MEDIUM
            score == 1 -> RiskLevel.LOW
            else -> RiskLevel.NONE
        }
    }
}
