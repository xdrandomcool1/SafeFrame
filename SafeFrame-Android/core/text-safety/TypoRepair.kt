package com.childsafety.engine.text

/**
 * One typing mistake in a word the rules know ("megvrelek", "hiányznék", "kinyíelak"): two letters
 * swapped, one missing, one too many, or one hit next to the right key. When a word is repaired and
 * when it is left alone is described in `SafeFrame-Android/rust-core/src/typo_repair.rs`; change both.
 */
internal object TypoRepair {
    /** Shortest lexicon word that is repaired, by kind of mistake. */
    private const val MIN_SWAPPED = 5
    /** The same for a lexicon word that is only a beginning: more real words start alike. */
    private const val MIN_SWAPPED_OPEN = 6
    private const val MIN_OTHER = 7

    /**
     * Beginnings of real words that are one mistake away from a lexicon word. The same block is in
     * the Rust file; `TextRiskVectorsTest` fails when they differ.
     */
    const val REAL_WORDS = """
ablakin ablakpon ajtosz alatot alomasatol alomasrol altatoit anatol anyagal aterni atmenet atveni
baratom bejelentkezet bejelentkeztet bekosz belefont belepesk belepet beleptet beselj beszelgeteset
beszelhet beszelunk beved bevet birtam bracsak csapatol cserehe cserene csinalunk csoportblo csoportol
csucska csuklojat dolgozak dolgozta dontunk egyesul ekszerdi eladas eleged elegseg elemnek elemnel
elemsz elenorzi eleseg eleszt eletevet elevez elmentsek elmenyek eloenged elotunek elotunik elvar
elveszik elvet elvezuk emelte erdemel eredet erkezes ertekek ertekme ertelem esetenkent eszebe etelek
etelme etezes feladatm felelni felhosz felkelek felkerem felkolt felkosz felnotweb felold felosz felszem
felvar felveszem felvet fizeted fizetesk folyat folyhat forasra fozom fuzetek fuzetem gondolko gondolod
gyakorlo gyaloglo halban hanyat hatos hegyeso hegyeszo helyet helyezt helyzeted helyzeteket helyzetem
hianyzol hibaval hibazhat honapig honapnak honapot honlap igazna jelszokn kameras kapcsolod kapcsolta
kapuhal karacsonyra karater kenyerert kepeklet keresben kereset kereslek kertes kerulte keszitunk ketmin
kezded kezdem kezdet kezelni kihagyom kinyit kitoltotunk kived kivet kizarol konyed konyvar kovetke
kozelbe kulcsar kulcsta labdat laszik lekerul lelok licence linker magaban magahoz magara magarol
magasra magatol magukat maskara matrixa megalt megerek megerin megert megfont meghiba megismetle
megkerek megkeresek megkerlek megkertek megmert megnevet megnezem megold megtalaljak megtelni megtudha
megvar megved megveszlek megvet melyki meregz midnig mindenhol mindenme naplozas nevetek nevezek nevre
nyugat nyugtaro oszeger oszeved oszevet oszgyujt oszver othontol pakolo parolo patkany reszen sarmany
september server seting sirko szalma szamal szamti szefunk szegel szeleit szeleted szelne szelte
szemelyhi szemelyki szemen szerek szerelek szerelem szeretek szeretnek szeretnem szerettek szerverunk
szerze szetlok szetvalunk szetved szetvet szletes szoljunk szolunk szuleinek szulesz szunte szupre
szurol tanterme tanuljunk taplalkoz termeszt testerol testme teszel torlod tukorfe uresek uzeneteiket
uzenetekert uzenetemet uzenetim vagnia valakit valasat valaszat valaszst valtunk vasarlo vilmos viszke
zarolas zarolni
"""

    private val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    /** Neighbouring keys, and y/z, which the Hungarian layout swaps. */
    private fun near(a: Char, b: Char): Boolean {
        if ((a == 'y' && b == 'z') || (a == 'z' && b == 'y')) return true
        val r = ROWS.indexOfFirst { a in it }
        val s = ROWS.indexOfFirst { b in it }
        if (r < 0 || s < 0) return false
        return kotlin.math.abs(r - s) <= 1 && kotlin.math.abs(ROWS[r].indexOf(a) - ROWS[s].indexOf(b)) <= 1
    }

    private fun String.goesOn(from: Int, word: String, wordFrom: Int): Boolean =
        regionMatches(from, word, wordFrom, word.length - wordFrom)

    /** How many letters of [typed] stand for all of [word], if exactly one mistake explains it; else -1. */
    private fun typedFor(typed: String, word: String, open: Boolean): Int {
        val n = word.length
        val at = (0 until minOf(typed.length, n)).firstOrNull { typed[it] != word[it] } ?: return -1
        if (at == 0) return -1
        val swapped = n >= (if (open) MIN_SWAPPED_OPEN else MIN_SWAPPED) && at + 1 < n && typed.length >= n &&
            typed[at] == word[at + 1] && typed[at + 1] == word[at] && typed.goesOn(at + 2, word, at + 2)
        if (swapped) return n
        if (n < MIN_OTHER) return -1
        if (at + 2 < n && typed.goesOn(at, word, at + 1)) return n - 1
        // The key next to the right one, hit together with it.
        if ((near(typed[at], word[at]) || near(typed[at], word[at - 1])) && typed.goesOn(at + 1, word, at)) return n + 1
        if (at + 1 < n && near(typed[at], word[at]) && typed.goesOn(at + 1, word, at + 1)) return n
        return -1
    }

    /** The words of a lexicon, by first letter. */
    class Vocabulary(entries: Sequence<Entry>) {
        /** A normalized lexicon entry; [open] when its last word is only a beginning. */
        class Entry(val text: String, val open: Boolean)

        private class Word(val value: String, val open: Boolean)

        private val real = REAL_WORDS.split(' ', '\n').filter { it.isNotEmpty() }

        /** Longest first, so the first repair found is the most specific one. */
        private val words: Map<Char, List<Word>>

        init {
            val open = HashMap<String, Boolean>()
            for (entry in entries) {
                val parts = entry.text.split(' ').filter { it.isNotEmpty() }
                parts.forEachIndexed { i, word ->
                    if (word.length >= MIN_SWAPPED && word.all { it in 'a'..'z' }) {
                        open[word] = open[word] == true || (entry.open && i == parts.lastIndex)
                    }
                }
            }
            words = open.map { Word(it.key, it.value) }
                .sortedWith(compareByDescending<Word> { it.value.length }.thenBy { it.value })
                .groupBy { it.value[0] }
        }

        private fun repair(typed: String): String? {
            if (typed.length < MIN_SWAPPED || real.any { typed.startsWith(it) }) return null
            val candidates = words[typed[0]] ?: return null
            if (candidates.any { it.value == typed }) return null
            for (word in candidates) {
                if (word.open && typed.startsWith(word.value)) return null // already the longest word it can be
                val used = typedFor(typed, word.value, word.open)
                if (used >= 0 && (word.open || used == typed.length)) return word.value + typed.substring(used)
            }
            return null
        }

        /** The (normalized) text with its mistyped words repaired, or null when there is none. */
        fun repaired(normalized: String): String? {
            var changed = false
            val out = normalized.split(' ').filter { it.isNotEmpty() }.joinToString(" ", " ", " ") { word ->
                repair(word)?.also { changed = true } ?: word
            }
            return if (changed) out else null
        }
    }
}
