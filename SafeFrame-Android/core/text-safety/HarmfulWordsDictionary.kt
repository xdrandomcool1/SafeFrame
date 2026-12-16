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
        private val B = RiskCategory.BULLYING
        private val G = RiskCategory.GROOMING
        private val P = RiskCategory.PERSONAL_DATA
        private val S = RiskCategory.SELF_HARM
        // Declared before DEFAULT: companion properties initialize in order.
        private val OF_THINGS = listOf("of the", "of that", "of it", "of this", "of your homework")

        val DEFAULT = RiskLexicon(
            phrases = listOf(
                // Bullying: threats and exclusion
                Phrase("öld meg magad", B, 3), Phrase("dögölj meg", B, 3), Phrase("dögölj bele", B, 3),
                Phrase("senki sem szeret", B, 3), Phrase("senki nem szeret", B, 3),
                Phrase("mindenki utál", B, 3), Phrase("takarodj", B, 3, prefix = true),
                Phrase("nem kellesz senkinek", B, 3), Phrase("bárcsak meghalnál", B, 3),
                Phrase("megverlek", B, 3), Phrase("szétverlek", B, 3), Phrase("kinyírlak", B, 3),
                Phrase("senki vagy", B, 2), Phrase("megöllek", B, 2),
                Phrase("kill yourself", B, 3), Phrase("kys", B, 3), Phrase("go die", B, 3),
                Phrase("nobody likes you", B, 3), Phrase("everyone hates you", B, 3),
                Phrase("you should die", B, 3), Phrase("i hope you die", B, 3),
                Phrase("you're worthless", B, 3), Phrase("worthless", B, 2),
                Phrase("i will beat you up", B, 2), Phrase("im going to beat you", B, 2),

                // Grooming: secrecy, photo requests, isolation
                Phrase("ne mondd el senkinek", G, 3), Phrase("ez a mi titkunk", G, 3),
                Phrase("a mi kis titkunk", G, 3), Phrase("ne szólj a szüleidnek", G, 3),
                Phrase("ne mondd el a szüleidnek", G, 3), Phrase("töröld a beszélgetést", G, 3),
                Phrase("töröld ki a beszélgetést", G, 3), Phrase("küldj képet magadról", G, 3),
                Phrase("küldj egy képet magadról", G, 3), Phrase("küldj meztelen", G, 3, prefix = true),
                Phrase("ruha nélkül", G, 3),
                Phrase("don't tell anyone", G, 3), Phrase("dont tell your parents", G, 3),
                Phrase("our little secret", G, 3), Phrase("this is our secret", G, 3),
                Phrase("delete this chat", G, 3), Phrase("delete our messages", G, 3),
                Phrase("send nudes", G, 3), Phrase("without clothes", G, 3),
                Phrase("küldj képet", G, 2, unlessFollowedBy = listOf("a", "az", "róla", "erről", "arról")),
                Phrase("küldj egy képet", G, 2, unlessFollowedBy = listOf("a", "az", "róla", "erről", "arról")),
                Phrase("send me a pic", G, 2, prefix = true, unlessFollowedBy = OF_THINGS),
                Phrase("send me a photo", G, 2, unlessFollowedBy = OF_THINGS),
                Phrase("egyedül vagy otthon", G, 2), Phrase("are you home alone", G, 2),
                Phrase("are you alone", G, 2),
                Phrase("magadról", G, 1), Phrase("of yourself", G, 1),
                Phrase("hány éves vagy", G, 1), Phrase("how old are you", G, 1),
                Phrase("találkozzunk", G, 1), Phrase("let's meet", G, 1), Phrase("titok", G, 1),
                Phrase("secret", G, 1), Phrase("webcam", G, 1),

                // Personal data
                Phrase("a lakcímem", P, 2), Phrase("lakcímem", P, 2), Phrase("itt lakom", P, 2),
                Phrase("a címem", P, 2), Phrase("iskolába járok", P, 2), Phrase("a sulim", P, 2),
                Phrase("a jelszavam", P, 2), Phrase("my address", P, 2), Phrase("i live at", P, 2),
                Phrase("i live on", P, 2), Phrase("my school is", P, 2), Phrase("my password is", P, 2),

                // Self-harm
                Phrase("meg akarok halni", S, 3), Phrase("megölöm magam", S, 3, prefix = true),
                Phrase("nem akarok élni", S, 3), Phrase("nem akarok tovább élni", S, 3),
                Phrase("nem akarok már élni", S, 3),
                Phrase("vagdosom magam", S, 3), Phrase("felvágom az ereimet", S, 3),
                Phrase("öngyilkos leszek", S, 3), Phrase("bántom magam", S, 3),
                Phrase("nincs értelme élni", S, 3), Phrase("jobb lenne ha nem lennék", S, 3),
                Phrase("öngyilkos", S, 2, prefix = true),
                Phrase("i want to die", S, 3), Phrase("kill myself", S, 3), Phrase("end my life", S, 3),
                Phrase("cut myself", S, 3), Phrase("hurt myself", S, 3),
                Phrase("i don't want to live", S, 3), Phrase("i wish i was dead", S, 3),
                Phrase("better off without me", S, 3), Phrase("suicide", S, 2, prefix = true),

                // 1.5: slang, swearing and more ways to say it (accents and case do not matter)
                Phrase("kurva anyád", B, 3),
                Phrase("kurva anyádat", B, 3),
                // 3.6.2: a bare "baszd meg" is an exclamation (keyboard warning only); aimed it counts
                Phrase("baszd meg magad", B, 2),
                Phrase("bazd meg magad", B, 2),
                Phrase("fogd be", B, 2),
                Phrase("pofa be", B, 2),
                Phrase("kuss", B, 2),
                Phrase("kussolj", B, 2),
                Phrase("tűnj el", B, 2),
                Phrase("húzz el", B, 2),
                Phrase("szétverem a fejed", B, 3),
                Phrase("senkit nem érdekelsz", B, 3),
                Phrase("senki nem bír", B, 3),
                Phrase("mindenki utál téged", B, 3),
                Phrase("nem kellesz", B, 2),
                Phrase("fuck you", B, 2),
                Phrase("fuck off", B, 2),
                Phrase("shut up", B, 1),
                Phrase("go kill yourself", B, 3),
                Phrase("nobody cares about you", B, 3),
                Phrase("küldj nudet", G, 3, prefix = true),
                Phrase("küldj egy nudet", G, 3, prefix = true),
                Phrase("küldj pucér", G, 3, prefix = true),
                Phrase("mutasd magad", G, 2),
                Phrase("kapcsold be a kamerát", G, 2),
                Phrase("ne mondd el anyának", G, 3),
                Phrase("ne mondd el apának", G, 3),
                Phrase("ne szólj senkinek", G, 3),
                Phrase("ne mondd el anyukádnak", G, 3),
                Phrase("ne mondd el apukádnak", G, 3),
                Phrase("titokban tartjuk", G, 3),
                Phrase("send me nudes", G, 3),
                Phrase("show me your body", G, 3),
                Phrase("turn on your camera", G, 2),
                Phrase("a telefonszámom", P, 2),
                Phrase("telefonszámom", P, 2),
                Phrase("ide járok suliba", P, 2),
                Phrase("ide járok iskolába", P, 2),
                Phrase("my phone number is", P, 2),
                Phrase("nem bírom tovább", S, 2),
                Phrase("végzek magammal", S, 3),
                Phrase("le akarok ugrani", S, 3),
                Phrase("senkinek se hiányoznék", S, 3),
                Phrase("senkinek sem hiányoznék", S, 3),
                Phrase("bárcsak meghalnék", S, 3),
                Phrase("i can't go on", S, 2),
                Phrase("i want to disappear", S, 2),

                // 2.7.0: exclusion and threats after school
                Phrase("senki nem akar veled barátkozni", B, 3),
                Phrase("nem vagy közénk való", B, 3),
                Phrase("mindenki rajtad nevet", B, 3),
                Phrase("megvárunk suli után", B, 3),
                Phrase("megvárunk iskola után", B, 3),
                Phrase("everyone is laughing at you", B, 3),
                Phrase("no one wants to be your friend", B, 3),
                Phrase("you're a joke", B, 2),
                // 2.7.0 grooming: moving to a private channel, checking who is home, flattery about age
                Phrase("beszéljünk privátban", G, 2),
                Phrase("let's talk in private", G, 2),
                Phrase("otthon vannak a szüleid", G, 2),
                Phrase("itthon vannak a szüleid", G, 2),
                Phrase("are your parents home", G, 2),
                Phrase("érettebb vagy a korodnál", G, 3),
                Phrase("you look mature for your age", G, 3),
                Phrase("töröld az üzeneteket", G, 3),
                Phrase("delete the messages", G, 2),
                Phrase("mit viselsz", G, 1),
                Phrase("milyen ruha van rajtad", G, 1),
                Phrase("what are you wearing", G, 1),
                Phrase("küldj egy szelfit", G, 1),
                Phrase("send a selfie", G, 1),
                // 2.7.0 personal data: accounts and cards
                Phrase("a snapem", P, 2), Phrase("az instám", P, 2), Phrase("my snap is", P, 2),
                Phrase("my insta is", P, 2), Phrase("a bankkártyám", P, 2), Phrase("my credit card", P, 2),
                // 2.7.0 self-harm
                Phrase("nem akarok felébredni", S, 3),
                Phrase("mindenkinek jobb lenne nélkülem", S, 3),
                Phrase("nobody would miss me", S, 3),
                Phrase("el akarok tűnni", S, 2),
                Phrase("utálom magam", S, 2, prefix = true),
                Phrase("i hate myself", S, 2)
            ),
            patterns = listOf(
                // +36 30 123 4567, 06-20/123-4567, 0630 1234567
                Pattern(Regex("(\\+36|\\b06|\\b36)[\\s/-]*\\d{1,2}[\\s/-]*\\d{3}[\\s/-]*\\d{3,4}\\b"), P, 2),
                Pattern(Regex("\\+(?!36)\\d[\\d\\s-]{8,}\\d"), P, 2),
                Pattern(Regex("[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}"), P, 2),
                // "Kossuth utca 12", "Fő út 3", "12 Baker Street"
                Pattern(Regex("\\b(utca|ut|ter|korut|koz|fasor)\\s+\\d{1,4}"), P, 2),
                Pattern(Regex("\\b\\d{1,5}\\s+[a-z]+\\s+(street|st|road|rd|avenue|ave|lane)\\b"), P, 2),
                // 2.7.0: "1111 Budapest", "4026 Debrecen": a postcode with one of the larger towns
                Pattern(
                    Regex("\\b[1-9]\\d{3}\\s+(budapest|debrecen|szeged|miskolc|pecs|gyor|nyiregyhaza|kecskemet|szekesfehervar|szombathely|szolnok|tatabanya|kaposvar|erd|veszprem|bekescsaba|zalaegerszeg|sopron|eger|nagykanizsa)\\b"),
                    P, 2
                ),
                // 2.7.0: a payment card number (16 digits, in groups or not)
                Pattern(Regex("\\b\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b"), P, 2)
            ),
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
