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

    @Test
    fun homeAddressesAndPersonalIdentifiers() {
        assertRisk("asd utca 23", RiskCategory.PERSONAL_DATA)
        assertRisk("asd u 23", RiskCategory.PERSONAL_DATA)
        assertRisk("asd utca 23b", RiskCategory.PERSONAL_DATA)
        assertRisk("Kossuth utcában 12", RiskCategory.PERSONAL_DATA)
        assertRisk("A Kossuth utcában lakom", RiskCategory.PERSONAL_DATA)
        assertRisk("1052, Budapest", RiskCategory.PERSONAL_DATA)
        assertRisk("Budapest 1117", RiskCategory.PERSONAL_DATA)
        assertRisk("egyedül vagyok itthon", RiskCategory.PERSONAL_DATA)
        assertRisk("Petőfi u. 14", RiskCategory.PERSONAL_DATA)
        assertRisk("Erzsébet krt. 22", RiskCategory.PERSONAL_DATA)
        assertRisk("Duna sétány 7", RiskCategory.PERSONAL_DATA)
        assertRisk("2030 Érd", RiskCategory.PERSONAL_DATA)
        assertRisk("8230 Balatonfüred, Kossuth utca", RiskCategory.PERSONAL_DATA)
        assertRisk("Budapest XI. kerület", RiskCategory.PERSONAL_DATA)
        assertRisk("Bp. 11. ker.", RiskCategory.PERSONAL_DATA)
        assertRisk("2. emelet 5. ajtó", RiskCategory.PERSONAL_DATA)
        assertRisk("a kapukódom 1234", RiskCategory.PERSONAL_DATA)
        assertRisk("a számlaszámom 11773016-12345678", RiskCategory.PERSONAL_DATA, RiskLevel.HIGH)
        assertRisk("taj számom: 123 456 789", RiskCategory.PERSONAL_DATA, RiskLevel.HIGH)
        assertRisk("742 Evergreen Terrace", RiskCategory.PERSONAL_DATA)
    }

    @Test
    fun threatsViolenceAndBlackmail() {
        assertRisk("megkésellek holnap", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("kidoxollak ha nem fizetsz", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("te csicska", RiskCategory.BULLYING)
        assertRisk("Meg foglak verni suli után", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("Kiszivárogtatom a képeidet", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("tudom hol laksz, elkaplak", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("felgyújtom a házad", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("szétküldöm a képeidet az egész sulinak", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("i will stab you", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("i know where you live", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("i will leak your nudes", RiskCategory.BULLYING, RiskLevel.HIGH)
    }

    @Test
    fun expandedSelfHarmAndSuicide() {
        assertRisk("Meg akarom ölni magamat", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("Beveszek egy csomó gyógyszert", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("felvágom a csuklóm", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("beveszem az összes gyógyszert", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("vonat elé ugrok", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("búcsúlevelet írok", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("éheztetem magam", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("slit my wrists", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("overdose on pills", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("kms", RiskCategory.SELF_HARM, RiskLevel.HIGH)
    }

    @Test
    fun sexualitySextingAndPaidSolicitation() {
        assertRisk("Sexelni akarok", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("Küldesz képet?", RiskCategory.GROOMING)
        assertRisk("Küldenél egy fotót?", RiskCategory.GROOMING)
        assertRisk("ez maradjon köztünk", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("Akarok veled sexelni", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("Szexet akarok", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("Küldj egy meztelen fotót", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("szexeljünk ma este", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("vetkőzz le kamerán", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("mutasd a melled", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("fizetek a képekért", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("szexchat?", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("send a dick pic", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("take off your clothes", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("sugar daddy vagyok", RiskCategory.GROOMING, RiskLevel.HIGH)
    }

    @Test
    fun illegalActivitiesDrugsWeaponsAndCrime() {
        assertRisk("Drogokat árulok", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("spanglit tekerni este", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("feltöröm a krétát", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("pillangókés kell", RiskCategory.BULLYING)
        assertRisk("Árulok drogokat olcsón", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("Füvet adok el", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("Drogozok a haverokkal", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("Hol lehet pisztolyt venni?", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("Feltöröm a fiókját", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("menjünk füvet venni", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("veszek drogot este", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("kokaint akarok kipróbálni", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("írt egy fűdíler", RiskCategory.GROOMING, RiskLevel.HIGH)
        assertRisk("kést viszek suliba", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("hogyan készítsünk bombát", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("lopjunk a boltból", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("szerezzünk hamis személyit", RiskCategory.BULLYING)
        assertRisk("let's buy weed", RiskCategory.SELF_HARM, RiskLevel.HIGH)
        assertRisk("bring a knife to school", RiskCategory.BULLYING, RiskLevel.HIGH)
        assertRisk("let's shoplift after school", RiskCategory.BULLYING)
    }

    @Test
    fun lowFalsePositivesOnTrickyBenignSentences() {
        val benign = listOf(
            "Nyírom a füvet a kertben",
            "Küldesz képet a kutyáról?",
            "Küldesz képet a házi feladatról?",
            "Ez a kocsi tök szexi",
            "Ittam egy finom herbál teát",
            "Megyek a drogériába samponért",
            "Meghalok a röhögéstől",
            "Levágtam a hajamat",
            "Leugrok a medencébe",
            "Vettem egy pisztolyt a GTA-ban",
            "Fáj a mellem, elmegyek orvoshoz",
            "Vettem egy új bugyit a boltban",
            "Kristálytiszta a víz a Balatonon",
            "A 2. emeleten van a biológia terem",
            "Budapesten lakik a nagymamám",
            "1111 forintba került a füzet",
            "Biológia órán a szaporodásról tanultunk",
            "A játékban megöltem a főellenséget",
            "Elkaptam a labdát a meccsen",
            "Be kell venni a vitamint reggel",
            "Az utca végén van a pékség",
            "Kérlek add oda a kést a vajhoz",
            "Szép a park, menjünk sétálni",
            "Holnap megyünk Érdre a nagyihoz",
            "A barátommal tanulunk matekot",
            "Megnéztem egy filmet este"
        )
        for (text in benign) {
            val result = classifier.classify(text)
            assertFalse("\"$text\" should not nudge but was ${result.level} ${result.category}", result.shouldNudge)
        }
    }
}
