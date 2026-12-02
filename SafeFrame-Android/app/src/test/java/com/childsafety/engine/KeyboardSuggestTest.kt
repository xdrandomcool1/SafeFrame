package com.childsafety.engine

import com.childsafety.engine.keyboard.glide.GlideDecoder
import com.childsafety.engine.keyboard.model.KeyGeometry
import com.childsafety.engine.keyboard.model.LayoutOptions
import com.childsafety.engine.keyboard.model.Layouts
import com.childsafety.engine.keyboard.suggest.Candidate
import com.childsafety.engine.keyboard.suggest.Fold
import com.childsafety.engine.keyboard.suggest.Suggester
import com.childsafety.engine.keyboard.suggest.WordList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 2.15.0 keyboard: word lists, completion, autocorrect, accent restoration and glide decoding. */
class KeyboardSuggestTest {

    private fun asset(name: String): String {
        val f = generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main/assets/keyboard/$name"), File(it, "app/src/main/assets/keyboard/$name")) }
            .first { it.exists() }
        return f.readText(Charsets.UTF_8)
    }

    private val hu by lazy { WordList.parse("hu", asset("hu.txt")) }
    private val en by lazy { WordList.parse("en", asset("en.txt")) }
    private val suggester by lazy { Suggester(hu, en) }

    @Test
    fun foldingAndTheListFormat() {
        assertEquals("aeiooouuu", Fold.word("áéíóöőúüű"))
        assertEquals("koszonom", Fold.word("Köszönöm"))
        val l = WordList.parse("x", "# comment\nalma 50\nkörte 900\nszilva\nalma")
        assertEquals(3, l.size)
        assertTrue(l.logFreq[l.indexOf("körte")] > l.logFreq[l.indexOf("alma")])
        assertTrue(l.contains("Szilva"))
        // The bundled lists load and are what the settings screen says they are (roughly).
        assertTrue("hu has ${hu.size}", hu.size in 1000..3000)
        assertTrue("en has ${en.size}", en.size in 400..1200)
    }

    @Test
    fun accentRestorationIsTheAutocorrection() {
        assertEquals("köszönöm", suggester.suggest("koszonom").autocorrect)
        assertEquals("Köszönöm", suggester.suggest("Koszonom").autocorrect)
        assertEquals("szülinap", suggester.suggest("szulinap").autocorrect)
        assertEquals("holnap", suggester.suggest("holnap").candidates.first().word)
        // A word that exists as typed is never changed ("kerek" is a word; "kérek" is only offered).
        val kerek = suggester.suggest("kerek")
        assertNull(kerek.autocorrect)
        assertTrue(kerek.slots().contains("kérek"))
    }

    @Test
    fun typosNearbyKeysAndCompletions() {
        // One neighbouring-key slip.
        assertEquals("holnap", suggester.suggest("holnsp").autocorrect)
        // A dropped letter.
        assertEquals("tényleg", suggester.suggest("tényeg").autocorrect)
        // Completion while typing, without autocorrecting to it.
        val s = suggester.suggest("hol")
        assertTrue(s.candidates.any { it.word == "holnap" && it.kind == Candidate.Kind.COMPLETION })
        assertNull(s.autocorrect)
        // Names and mixed case stay as typed; unknown short words stay.
        assertNull(suggester.suggest("Bencze").autocorrect)
        assertNull(suggester.suggest("iPhone").autocorrect)
        assertNull(suggester.suggest("xq").autocorrect)
        // The slots: typed on the left (quoted by the strip), the correction in the middle.
        val slots = suggester.suggest("koszonom").slots()
        assertEquals("koszonom", slots[0])
        assertEquals("köszönöm", slots[1])
    }

    @Test
    fun englishAsSecondLanguageAndPersonalWords() {
        assertEquals("thanks", suggester.suggest("thnaks").autocorrect)
        val user = mutableMapOf<String, Int>()
        val withUser = Suggester(hu, en) { user }
        assertTrue(withUser.suggest("bencze").autocorrect == null)
        user["benczeke"] = 3
        assertTrue(withUser.suggest("bencz").candidates.any { it.word == "benczeke" })
        assertTrue(withUser.knows("benczeke"))
    }

    // --- glide ---

    private val geo by lazy { KeyGeometry(Layouts.letters(LayoutOptions()), 1080f, 4 * 140f, 12f, 18f) }
    private val decoder by lazy {
        val map = HashMap<Char, Pair<Float, Float>>()
        for (i in 0 until geo.keyCount) {
            val k = geo.key(i)
            if (k.isLetter && k.code in 'a'.code..'z'.code) map[k.code.toChar()] = geo.centerX(i) to geo.centerY(i)
        }
        GlideDecoder(map, geo.unit)
    }

    /** A finger path through the letters of [word], with [jitter] px of wobble and 8 points per segment. */
    private fun path(word: String, jitter: Float = 0f): Pair<FloatArray, FloatArray> {
        val pts = Fold.word(word).map { c -> geo.indexOfChar(c).let { geo.centerX(it) to geo.centerY(it) } }
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        var k = 0
        for (i in 0 until pts.size - 1) for (s in 0 until 8) {
            val t = s / 8f
            val wob = if (jitter == 0f) 0f else (if (k++ % 2 == 0) jitter else -jitter)
            xs += pts[i].first + (pts[i + 1].first - pts[i].first) * t + wob
            ys += pts[i].second + (pts[i + 1].second - pts[i].second) * t - wob
        }
        xs += pts.last().first; ys += pts.last().second
        return xs.toFloatArray() to ys.toFloatArray()
    }

    @Test
    fun glideFindsTheWordAlongItsPath() {
        for (w in listOf("szia", "holnap", "köszönöm", "mikor", "otthon", "tanulok")) {
            val (xs, ys) = path(w, jitter = geo.unit * 0.15f)
            val r = decoder.decode(xs, ys, xs.size, listOf(hu, en))
            assertTrue("$w → ${r.take(3)}", r.isNotEmpty() && r.take(3).any { it.word == w })
        }
        val (xs, ys) = path("szia")
        assertEquals("szia", decoder.decode(xs, ys, xs.size, listOf(hu)).first().word)
    }

    @Test
    fun glideOnTheEnglishLayoutWithHungarianSecond() {
        // Found on the emulator: "szia" glided on QWERTY (English subtype, Hungarian second) came out as "sis".
        val g = KeyGeometry(Layouts.letters(LayoutOptions(language = "en")), 1080f, 4 * 140f, 12f, 18f)
        val map = HashMap<Char, Pair<Float, Float>>()
        for (i in 0 until g.keyCount) {
            val k = g.key(i)
            if (k.isLetter && k.code in 'a'.code..'z'.code) map[k.code.toChar()] = g.centerX(i) to g.centerY(i)
        }
        val d = GlideDecoder(map, g.unit)
        val pts = "szia".map { c -> g.indexOfChar(c).let { g.centerX(it) to g.centerY(it) } }
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        for (i in 0 until pts.size - 1) for (s in 0 until 8) {
            xs += pts[i].first + (pts[i + 1].first - pts[i].first) * s / 8f
            ys += pts[i].second + (pts[i + 1].second - pts[i].second) * s / 8f
        }
        xs += pts.last().first; ys += pts.last().second
        val r = d.decode(xs.toFloatArray(), ys.toFloatArray(), xs.size, listOf(en, hu))
        assertEquals("szia", r.first().word)
    }

    @Test
    fun glideResampleIsEvenlySpaced() {
        val ox = FloatArray(5)
        val oy = FloatArray(5)
        GlideDecoder.resample(floatArrayOf(0f, 100f), floatArrayOf(0f, 0f), 2, ox, oy)
        assertEquals(listOf(0f, 25f, 50f, 75f, 100f), ox.toList())
        assertEquals(100f, GlideDecoder.length(floatArrayOf(0f, 60f, 60f), floatArrayOf(0f, 0f, 40f), 3), 0.001f)
    }
}
