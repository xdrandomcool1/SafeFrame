package com.childsafety.engine.textguard

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class FlagEngineTest {

    companion object {
        private lateinit var engine: FlagEngine

        private fun sharedFile(name: String): File {
            val candidates = listOf(
                File("../shared/lexicon/$name"),
                File("shared/lexicon/$name")
            )
            return candidates.firstOrNull { it.exists() }
                ?: error("Cannot find shared/lexicon/$name from ${File(".").absolutePath}")
        }

        @BeforeClass
        @JvmStatic
        fun load() {
            engine = FlagEngine(Lexicon.parse(sharedFile(FlagEngine.ASSET_NAME).readText()))
        }
    }

    @Test
    fun sharedTestCases() {
        val cases = JSONObject(sharedFile("testcases_hu.json").readText()).getJSONArray("cases")
        val failures = ArrayList<String>()
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val text = c.getString("text")
            val expectArr = c.getJSONArray("expect")
            val expected = (0 until expectArr.length()).map { expectArr.getString(it) }.toSet()
            val actual = engine.analyze(text).map { it.entryId }.toSet()
            if (expected != actual) failures.add("'$text': expected $expected, got $actual")
        }
        assertTrue("Lexicon test failures:\n" + failures.joinToString("\n"), failures.isEmpty())
        assertTrue(cases.length() >= 40)
    }

    @Test
    fun tailOnlyReportsMatchesEndingAtLastWord() {
        assertEquals(listOf("selfharm.suicide"), engine.analyzeTail("öngyilkos").map { it.entryId })
        // The match is behind us: typing the next word must not report it again.
        assertTrue(engine.analyzeTail("öngyilkos leszek").isEmpty())
        // A phrase is reported once, when its last word is completed.
        assertTrue(engine.analyzeTail("meg akarok").isEmpty())
        assertEquals(listOf("selfharm.wish_to_die"), engine.analyzeTail("meg akarok halni").map { it.entryId })
    }

    @Test
    fun matchedTextPointsToOriginalWords() {
        val m = engine.analyze("Figyelj: ne mondd el senkinek!").single()
        assertEquals("grooming.secrecy", m.entryId)
        assertEquals("ne mondd el senkinek", m.matchedText)
        assertEquals(FlagCategory.GROOMING, m.category)
        assertEquals(3, m.severity)
    }

    @Test
    fun normalizerHandlesObfuscation() {
        assertEquals(listOf("ongyilkos"), HuTextNormalizer.normalize("Ö-N-G-Y-I-L-K-O-S").tokens.map { it.fold })
        assertEquals(listOf("kurva"), HuTextNormalizer.normalize("KUUUURVA").tokens.map { it.norm })
        assertEquals(listOf("hulye"), HuTextNormalizer.normalize("hülye").tokens.map { it.fold })
        assertEquals(listOf("hőség"), HuTextNormalizer.normalize("hôség").tokens.map { it.norm })
        assertEquals(listOf("2024", "ben"), HuTextNormalizer.normalize("2024-ben").tokens.map { it.norm })
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTooShortStems() {
        Lexicon.parse("""{"entries":[{"id":"x","category":"DRUGS","severity":1,"stems":["fű"]}]}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDuplicateIds() {
        Lexicon.parse(
            """{"entries":[{"id":"x","category":"DRUGS","severity":1,"forms":["a"]},
               {"id":"x","category":"DRUGS","severity":1,"forms":["b"]}]}"""
        )
    }
}
