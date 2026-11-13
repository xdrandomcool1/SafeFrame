package com.childsafety.engine.textguard

import org.json.JSONArray
import org.json.JSONObject

enum class FlagCategory(val displayName: String) {
    SELF_HARM("Önsértés"),
    BULLYING("Zaklatás"),
    VIOLENCE("Erőszak / fenyegetés"),
    SEXUAL("Szexuális tartalom"),
    GROOMING("Grooming / idegen veszély"),
    DRUGS("Drog"),
    PROFANITY("Trágárság");

    companion object {
        fun parse(s: String): FlagCategory = values().firstOrNull { it.name == s }
            ?: throw IllegalArgumentException("Unknown category: $s")
    }
}

data class FlagMatch(
    val entryId: String,
    val category: FlagCategory,
    val severity: Int,
    val label: String,
    /** The matched words, as written in the input (NFC). */
    val matchedText: String,
    val start: Int,
    val end: Int
)

/**
 * A lexicon string compiled for comparison.
 *
 * Patterns whose folded form is at least [FOLD_MIN_LENGTH] chars are compared accent-insensitively
 * (so "ongyilkos" == "öngyilkos"); shorter ones are compared with accents, because folding short
 * stems produces too many collisions ("ölöm" vs. "ólom", "szar" vs. "szár").
 */
class Pattern(source: String) {
    val exact: Boolean = source.startsWith("=")
    val norm: String
    val fold: String

    init {
        val body = source.removePrefix("=").trim()
        require(body.isNotEmpty() && body.none { it.isWhitespace() }) { "Invalid pattern: '$source'" }
        norm = HuTextNormalizer.normalizeWord(body) ?: throw IllegalArgumentException("Invalid pattern: '$source'")
        fold = HuTextNormalizer.fold(norm)
    }

    private val useFold get() = fold.length >= FOLD_MIN_LENGTH

    fun prefixOf(t: WordView) = if (useFold) t.fold.startsWith(fold) else t.norm.startsWith(norm)
    fun equalTo(t: WordView) = if (useFold) t.fold == fold else t.norm == norm
    fun matches(t: WordView) = if (exact) equalTo(t) else prefixOf(t)

    companion object {
        const val FOLD_MIN_LENGTH = 5
    }
}

/** A token, or a token with one verbal prefix (meg-, el-, ki- ...) stripped. */
data class WordView(val norm: String, val fold: String)

class LexiconEntry(
    val id: String,
    val category: FlagCategory,
    val severity: Int,
    val label: String,
    val stems: List<Pattern>,
    val forms: List<Pattern>,
    val phrases: List<List<Pattern>>,
    val except: List<Pattern>
)

class Lexicon(
    val version: Int,
    val verbPrefixes: List<String>,
    val phraseGap: Int,
    val entries: List<LexiconEntry>
) {
    companion object {
        const val MIN_STEM_FOLD_LENGTH = 4

        fun parse(json: String): Lexicon {
            val root = JSONObject(json)
            val prefixes = root.optJSONArray("verbPrefixes").strings()
                .map { HuTextNormalizer.fold(HuTextNormalizer.normalizeWord(it)!!) }
                .sortedByDescending { it.length }
            val gap = root.optInt("defaultPhraseGap", 2)
            val entries = ArrayList<LexiconEntry>()
            val ids = HashSet<String>()
            val arr = root.getJSONArray("entries")
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                val id = e.getString("id")
                require(ids.add(id)) { "Duplicate lexicon id: $id" }
                val severity = e.getInt("severity")
                require(severity in 1..3) { "$id: severity must be 1..3" }
                val stems = e.optJSONArray("stems").strings().map { Pattern(it) }
                stems.forEach {
                    require(it.fold.length >= MIN_STEM_FOLD_LENGTH) {
                        "$id: stem '${it.norm}' is shorter than $MIN_STEM_FOLD_LENGTH chars, use 'forms' instead"
                    }
                }
                val phrases = e.optJSONArray("phrases").strings().map { phrase ->
                    phrase.trim().split(Regex("\\s+")).map { Pattern(it) }
                }
                entries.add(
                    LexiconEntry(
                        id = id,
                        category = FlagCategory.parse(e.getString("category")),
                        severity = severity,
                        label = e.optString("label", id),
                        stems = stems,
                        forms = e.optJSONArray("forms").strings().map { Pattern("=" + it.removePrefix("=")) },
                        phrases = phrases,
                        except = e.optJSONArray("except").strings().map { Pattern(it.removePrefix("=")) }
                    )
                )
            }
            return Lexicon(root.optInt("version", 1), prefixes, gap, entries)
        }

        private fun JSONArray?.strings(): List<String> {
            if (this == null) return emptyList()
            return (0 until length()).map { getString(it) }
        }
    }
}

/**
 * Hungarian keyword / phrase detector.
 *
 * Matching rules (shared contract, see shared/lexicon/README.md):
 *  - stems:   a word matches if it (or the word with one verbal prefix removed) STARTS WITH the stem;
 *             this covers Hungarian suffixation: öngyilkos → öngyilkosságot, öngyilkosnak.
 *  - forms:   whole-word equality (with or without verbal prefix): ölöm, megöllek.
 *  - except:  a word starting with an exception never matches stems/forms of that entry (szar ≠ szarvas).
 *  - phrases: space separated patterns that must appear in order, with at most `defaultPhraseGap`
 *             other words between neighbours. "=word" means whole-word match instead of prefix.
 */
class FlagEngine(private val lexicon: Lexicon) {

    val lexiconVersion: Int get() = lexicon.version

    /** All matches anywhere in [text]. */
    fun analyze(text: String): List<FlagMatch> {
        val nt = HuTextNormalizer.normalize(text)
        val views = nt.tokens.map { candidates(it) }
        val out = ArrayList<FlagMatch>()
        for (end in nt.tokens.indices) collectAt(nt, views, end, out)
        return out
    }

    /**
     * Matches that END at the last word of [text]. Used while typing: called once per completed
     * word, so every match is reported exactly once.
     */
    fun analyzeTail(text: String): List<FlagMatch> {
        val nt = HuTextNormalizer.normalize(text)
        if (nt.tokens.isEmpty()) return emptyList()
        val views = nt.tokens.map { candidates(it) }
        val out = ArrayList<FlagMatch>()
        collectAt(nt, views, nt.tokens.lastIndex, out)
        return out
    }

    private fun collectAt(nt: NormalizedText, views: List<List<WordView>>, end: Int, out: MutableList<FlagMatch>) {
        for (entry in lexicon.entries) {
            val wordHit = wordMatches(entry, views[end])
            if (wordHit) {
                out.add(match(entry, nt, end, end))
                continue
            }
            for (phrase in entry.phrases) {
                val start = phraseStart(phrase, views, end)
                if (start >= 0) {
                    out.add(match(entry, nt, start, end))
                    break
                }
            }
        }
    }

    private fun match(entry: LexiconEntry, nt: NormalizedText, startTok: Int, endTok: Int): FlagMatch {
        val s = nt.tokens[startTok].start
        val e = nt.tokens[endTok].end
        return FlagMatch(entry.id, entry.category, entry.severity, entry.label, nt.text.substring(s, e), s, e)
    }

    private fun wordMatches(entry: LexiconEntry, cands: List<WordView>): Boolean {
        if (entry.stems.isEmpty() && entry.forms.isEmpty()) return false
        if (entry.except.any { ex -> cands.any { ex.prefixOf(it) } }) return false
        return cands.any { c -> entry.stems.any { it.prefixOf(c) } || entry.forms.any { it.equalTo(c) } }
    }

    /** Returns the token index where [phrase] starts if it ends exactly at [end], else -1. */
    private fun phraseStart(phrase: List<Pattern>, views: List<List<WordView>>, end: Int): Int {
        fun back(p: Int, t: Int): Int {
            if (views[t].none { phrase[p].matches(it) }) return -1
            if (p == 0) return t
            val lo = maxOf(0, t - 1 - lexicon.phraseGap)
            for (j in t - 1 downTo lo) {
                val r = back(p - 1, j)
                if (r >= 0) return r
            }
            return -1
        }
        return back(phrase.lastIndex, end)
    }

    private fun candidates(t: Token): List<WordView> {
        val list = ArrayList<WordView>(2)
        list.add(WordView(t.norm, t.fold))
        for (p in lexicon.verbPrefixes) {
            if (t.fold.length > p.length + 1 && t.fold.startsWith(p)) {
                list.add(WordView(t.norm.substring(p.length), t.fold.substring(p.length)))
            }
        }
        return list
    }

    companion object {
        const val ASSET_NAME = "flagwords_hu.json"
    }
}
