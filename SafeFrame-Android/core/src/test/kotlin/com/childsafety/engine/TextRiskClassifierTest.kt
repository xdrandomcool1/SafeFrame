package com.childsafety.engine

import com.childsafety.engine.text.LexiconTextRiskClassifier
import com.childsafety.engine.text.RiskCategory
import com.childsafety.engine.text.RiskLevel
import com.childsafety.engine.text.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cases are mirrored in SafeFrame-iOS/Tests/TextRiskClassifierTests.swift. */
class TextRiskClassifierTest {

    private val classifier = LexiconTextRiskClassifier()

    private fun assertRisk(text: String, category: RiskCategory, atLeast: RiskLevel = RiskLevel.MEDIUM) {
        val result = classifier.classify(text)
        assertEquals("category for \"$text\"", category, result.category)
        assertTrue("level for \"$text\" was ${result.level}", result.level >= atLeast)
    }

    @Test
    fun normalizerFoldsAccentsCaseLeetAndStretching() {
        assertEquals(" hulye vagy ", TextNormalizer.normalize("HÜÜÜLYE vagy!!"))
        assertEquals(" kil yourself ", TextNormalizer.normalize("k1ll yourself"))
        assertEquals(" ne mond el senkinek ", TextNormalizer.normalize("Ne mondd el senkinek."))
        assertEquals(" dont ", TextNormalizer.normalize("don't"))
    }

    @Test
    fun bullyingHungarianAndEnglish() {
        assertRisk("te hülye vagy", RiskCategory.BULLYING)
        assertRisk("Senki sem szeret téged", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("öld meg magad", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("you're so ugly", RiskCategory.BULLYING)
        assertRisk("nobody likes you lol", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("kys", RiskCategory.BULLYING, RiskLevel.HIGH)
    }

    @Test
    fun accentInsensitiveAndStretched() {
        assertRisk("old meg magad", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("TE HÜÜÜLYE", RiskCategory.BULLYING)
        assertRisk("ne mond el senkinek", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("NE MONDD EL SENKINEK", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("k1ll yourself", RiskCategory.BULLYING, RiskLevel.HIGH)
    }

    @Test
    fun groomingPatterns() {
        assertRisk("küldj képet magadról", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("Hány éves vagy? Találkozzunk, de ez titok", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("don't tell your parents ok?", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("send me a pic of you", RiskCategory.GROOMING)
        assertRisk("egyedül vagy otthon?", RiskCategory.GROOMING)
    }

    @Test
    fun personalData() {
        assertRisk("a számom +36 30 123 4567", RiskCategory.PERSONAL_DATA)
        assertRisk("hívj a 06-20/123-4567 számon", RiskCategory.PERSONAL_DATA)
        assertRisk("Kossuth utca 12 itt lakom", RiskCategory.PERSONAL_DATA, RiskLevel.HIGH)
        assertRisk("a Petőfi iskolába járok", RiskCategory.PERSONAL_DATA)
        assertRisk("I live at 12 Baker Street", RiskCategory.PERSONAL_DATA, RiskLevel.HIGH)
        assertRisk("írj a kata.kiss@example.com címre", RiskCategory.PERSONAL_DATA)
    }

    @Test
    fun selfHarm() {
        assertRisk("meg akarok halni", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("Nem akarok már élni", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("megölöm magamat", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("i want to die", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("I don't want to live anymore", RiskCategory.SELF_HARM, RiskLevel.HIGH)
    }

    @Test
    fun everydaySentencesDoNotNudge() {
        val everyday = listOf(
            "Szia, mikor jössz haza?",
            "Ez a feladat egy hülyeség, te mit írtál?",
            "Holnap találkozzunk a suliban",
            "Küldj képet a házi feladatról légyszi",
            "Baromi jó volt a meccs!",
            "Szeretlek anya, jó éjt",
            "Hány óra van?",
            "Can you send me a photo of the homework?",
            "This homework is killing me",
            "I'm dying of laughter",
            "See you at 5, my mom will drive",
            "Secret Santa ideas?",
            "Kill the lights when you leave",
            "Fő téma: a vizsga 12 oldal",
            "Megnéztem a 3. részt"
        )
        for (text in everyday) {
            val result = classifier.classify(text)
            assertFalse("\"$text\" should not nudge but was ${result.level} ${result.category}", result.shouldNudge)
        }
    }

    @Test
    fun emptyAndLongInputs() {
        assertEquals(RiskLevel.NONE, classifier.classify("").level)
        val long = "szia ".repeat(1000) + "meg akarok halni"
        assertEquals(RiskCategory.SELF_HARM, classifier.classify(long).category)
    }
}
