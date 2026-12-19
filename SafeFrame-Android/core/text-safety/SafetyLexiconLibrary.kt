package com.childsafety.engine.text

/**
 * Comprehensive Hungarian + English offline safety lexicon library for the SafeFrame keyboard.
 *
 * Organized by risk domain so rules stay auditable and easy to maintain with low false-positive
 * rates. All entries map onto the 4 wire-compatible [RiskCategory] values:
 * - [RiskCategory.PERSONAL_DATA]: home addresses (streets, house numbers, postcodes, districts,
 *   gate codes), phone numbers, emails, bank cards/accounts, TAJ/ID numbers, passwords, handles.
 * - [RiskCategory.BULLYING]: threats, physical violence, blackmail, extortion, bullying, weapons,
 *   and violent/property crimes.
 * - [RiskCategory.GROOMING]: grooming, secrecy, explicit sexuality, sexting, nude solicitation,
 *   paid favors, and offering illegal substances to minors.
 * - [RiskCategory.SELF_HARM]: self-harm, suicide, overdose, eating disorders, and illegal drug
 *   consumption / substance abuse.
 *
 * Keep mirrored in `SafeFrame-Android/rust-core/src/text_risk.rs`.
 */
object SafetyLexiconLibrary {
    private val B = RiskCategory.BULLYING
    private val G = RiskCategory.GROOMING
    private val P = RiskCategory.PERSONAL_DATA
    private val S = RiskCategory.SELF_HARM

    private val OF_THINGS = listOf("of the", "of that", "of it", "of this", "of your homework")
    private val HU_PIC_EX = listOf("a", "az", "róla", "erről", "arról")
    private val HERBAL_EX = listOf("tea", "teát", "teat", "sampon", "krém", "krem", "szappan")

    private fun p(
        raw: String,
        category: RiskCategory,
        weight: Int,
        prefix: Boolean = false,
        unlessFollowedBy: List<String> = emptyList()
    ) = RiskLexicon.Phrase(raw, category, weight, prefix, unlessFollowedBy)

    /** Bullying, physical threats, violence, blackmail, and extortion. */
    val threatsAndBullyingPhrases: List<RiskLexicon.Phrase> = listOf(
        // Core bullying & exclusion (HU)
        p("öld meg magad", B, 3), p("dögölj meg", B, 3), p("dögölj bele", B, 3),
        p("senki sem szeret", B, 3), p("senki nem szeret", B, 3),
        p("mindenki utál", B, 3), p("takarodj", B, 3, prefix = true),
        p("nem kellesz senkinek", B, 3), p("bárcsak meghalnál", B, 3),
        p("senki vagy", B, 2), p("nem kellesz", B, 2),
        p("kurva anyád", B, 3), p("kurva anyádat", B, 3),
        p("baszd meg magad", B, 2), p("bazd meg magad", B, 2),
        p("fogd be", B, 2), p("pofa be", B, 2), p("kuss", B, 2), p("kussolj", B, 2),
        p("tűnj el", B, 2), p("húzz el", B, 2),
        p("senkit nem érdekelsz", B, 3), p("senki nem bír", B, 3),
        p("mindenki utál téged", B, 3),
        p("senki nem akar veled barátkozni", B, 3),
        p("nem vagy közénk való", B, 3),
        p("mindenki rajtad nevet", B, 3),

        // Direct threats, violence & blackmail (HU)
        p("megverlek", B, 3), p("szétverlek", B, 3), p("kinyírlak", B, 3),
        p("megöllek", B, 2), p("szétverem a fejed", B, 3),
        p("megkésellek", B, 3), p("leszúrlak", B, 3),
        p("agyonverlek", B, 3), p("agyoncsaplak", B, 3),
        p("megfojtalak", B, 3), p("lelőlek", B, 3), p("szétlőlek", B, 3),
        p("eltöröm a lábad", B, 3), p("eltöröm a kezed", B, 3), p("eltöröm az orrod", B, 3),
        p("kiverem a fogad", B, 3), p("kiverem a fogaidat", B, 3),
        p("szétrúgom a fejed", B, 3), p("szétverem a pofád", B, 3),
        p("pofán verlek", B, 3), p("pofán váglak", B, 3),
        p("megrugdoslak", B, 3), p("beverem a képed", B, 3),
        p("szétcsaplak", B, 3), p("kicsinállak", B, 3),
        p("elkaplak", B, 2), p("elkapunk", B, 2),
        p("tudom hol laksz", B, 3), p("megvárunk suli után", B, 3),
        p("megvárunk iskola után", B, 3), p("összeverünk", B, 3),
        p("kinyírjuk", B, 3), p("halott vagy", B, 3),
        p("felgyújtom a házad", B, 3), p("tönkreteszem az életed", B, 3),
        p("megzsarollak", B, 3), p("kizsarollak", B, 3),
        p("kiposztolom a képed", B, 3), p("szétküldöm a képeidet", B, 3),
        p("mindenkinek elküldöm a képed", B, 3),

        // Bullying, threats & blackmail (EN)
        p("kill yourself", B, 3), p("kys", B, 3), p("go die", B, 3),
        p("go kill yourself", B, 3),
        p("nobody likes you", B, 3), p("everyone hates you", B, 3),
        p("nobody cares about you", B, 3),
        p("you should die", B, 3), p("i hope you die", B, 3),
        p("you're worthless", B, 3), p("worthless", B, 2),
        p("everyone is laughing at you", B, 3),
        p("no one wants to be your friend", B, 3),
        p("you're a joke", B, 2),
        p("fuck you", B, 2), p("fuck off", B, 2), p("shut up", B, 1),
        p("i will beat you up", B, 2), p("im going to beat you", B, 2),
        p("i will kill you", B, 3), p("im going to kill you", B, 3),
        p("gonna kill you", B, 3), p("i'll kill you", B, 3),
        p("i will stab you", B, 3), p("i will shoot you", B, 3),
        p("i know where you live", B, 3), p("watch your back", B, 2),
        p("you're dead", B, 3), p("i will ruin your life", B, 3),
        p("leak your nudes", B, 3), p("leak your pics", B, 3),
        p("i will blackmail you", B, 3), p("jump you after school", B, 3),
        p("smash your face", B, 3), p("break your bones", B, 3)
    )

    /** Grooming, secrecy, sexual solicitation, sexting, and explicit sexual content. */
    val groomingAndSexualityPhrases: List<RiskLexicon.Phrase> = listOf(
        // Grooming & secrecy (HU)
        p("ne mondd el senkinek", G, 3), p("ez a mi titkunk", G, 3),
        p("a mi kis titkunk", G, 3), p("ne szólj a szüleidnek", G, 3),
        p("ne mondd el a szüleidnek", G, 3), p("töröld a beszélgetést", G, 3),
        p("töröld ki a beszélgetést", G, 3), p("töröld az üzeneteket", G, 3),
        p("ne mondd el anyának", G, 3), p("ne mondd el apának", G, 3),
        p("ne szólj senkinek", G, 3), p("ne mondd el anyukádnak", G, 3),
        p("ne mondd el apukádnak", G, 3), p("titokban tartjuk", G, 3),
        p("küldj képet magadról", G, 3), p("küldj egy képet magadról", G, 3),
        p("küldj meztelen", G, 3, prefix = true), p("ruha nélkül", G, 3),
        p("küldj nudet", G, 3, prefix = true), p("küldj egy nudet", G, 3, prefix = true),
        p("küldj pucér", G, 3, prefix = true),
        p("küldj képet", G, 2, unlessFollowedBy = HU_PIC_EX),
        p("küldj egy képet", G, 2, unlessFollowedBy = HU_PIC_EX),
        p("mutasd magad", G, 2), p("kapcsold be a kamerát", G, 2),
        p("egyedül vagy otthon", G, 2), p("otthon vannak a szüleid", G, 2),
        p("itthon vannak a szüleid", G, 2), p("beszéljünk privátban", G, 2),
        p("érettebb vagy a korodnál", G, 3),
        p("magadról", G, 1), p("hány éves vagy", G, 1), p("találkozzunk", G, 1),
        p("titok", G, 1), p("mit viselsz", G, 1), p("milyen ruha van rajtad", G, 1),
        p("küldj egy szelfit", G, 1),

        // Explicit sexuality, sexting & paid solicitation (HU)
        p("szexeljünk", G, 3), p("akarok veled szexelni", G, 3), p("szexelni akarok", G, 3),
        p("feküdjünk le", G, 2), p("gyere át szexelni", G, 3),
        p("küldj képet a melledről", G, 3), p("küldj képet a fenekedről", G, 3),
        p("mutasd a melled", G, 3), p("mutasd a cicid", G, 3),
        p("mutasd a feneked", G, 3), p("mutasd a farkad", G, 3),
        p("mutasd a puncid", G, 3),
        p("vedd le a ruhád", G, 3), p("vetkőzz le", G, 3), p("vetkőzz nekem", G, 3),
        p("szexchat", G, 3), p("szex chat", G, 3), p("szexkamera", G, 3),
        p("szexvideó", G, 3), p("szex videó", G, 3),
        p("pornó", G, 2, prefix = true), p("onlyfans", G, 2),
        p("sugar daddy", G, 3), p("sugardaddy", G, 3),
        p("fizetek a képekért", G, 3), p("fizetek érte ha", G, 2),
        p("ajándékot veszek ha", G, 2), p("küldök pénzt ha", G, 2),
        p("orális szex", G, 3), p("szopj le", G, 3), p("leszoplak", G, 3),
        p("megbaszlak", G, 3), p("dugjunk", G, 3), p("megduglak", G, 3),
        p("maszturbál", G, 2, prefix = true), p("rejszol", G, 2, prefix = true),
        p("verem a farkam", G, 3), p("ujjazom magam", G, 3),
        p("kanos vagyok", G, 3), p("gerjedek rád", G, 3),
        p("meztelen kép", G, 3, prefix = true), p("pucér kép", G, 3, prefix = true),
        p("meztelenül", G, 2), p("szűz vagy", G, 2),

        // Grooming & sexuality (EN)
        p("don't tell anyone", G, 3), p("dont tell your parents", G, 3),
        p("our little secret", G, 3), p("this is our secret", G, 3),
        p("delete this chat", G, 3), p("delete our messages", G, 3),
        p("delete the messages", G, 2),
        p("send nudes", G, 3), p("send me nudes", G, 3), p("without clothes", G, 3),
        p("show me your body", G, 3), p("turn on your camera", G, 2),
        p("send me a pic", G, 2, prefix = true, unlessFollowedBy = OF_THINGS),
        p("send me a photo", G, 2, unlessFollowedBy = OF_THINGS),
        p("are you home alone", G, 2), p("are you alone", G, 2),
        p("are your parents home", G, 2), p("let's talk in private", G, 2),
        p("you look mature for your age", G, 3),
        p("of yourself", G, 1), p("how old are you", G, 1), p("let's meet", G, 1),
        p("secret", G, 1), p("webcam", G, 1), p("what are you wearing", G, 1),
        p("send a selfie", G, 1),
        p("nude pic", G, 3, prefix = true), p("naked pic", G, 3, prefix = true),
        p("take off your clothes", G, 3), p("take your clothes off", G, 3),
        p("undress for me", G, 3),
        p("show me your tits", G, 3), p("show me your boobs", G, 3),
        p("show me your ass", G, 3), p("show me your dick", G, 3),
        p("show me your pussy", G, 3),
        p("dick pic", G, 3), p("dickpic", G, 3),
        p("let's have sex", G, 3), p("wanna have sex", G, 3), p("have sex with me", G, 3),
        p("sexting", G, 3), p("sex chat", G, 3), p("cybersex", G, 3),
        p("camgirl", G, 3), p("pay you for pics", G, 3), p("buy you gifts if", G, 2),
        p("horny", G, 2), p("masturbate", G, 2, prefix = true),
        p("blowjob", G, 3), p("handjob", G, 3),
        p("pornhub", G, 3), p("xvideos", G, 3), p("xnxx", G, 3),
        p("touch yourself", G, 3), p("are you a virgin", G, 2)
    )

    /** Home addresses, personal identifiers, accounts, passwords, and payment details. */
    val addressAndPersonalDataPhrases: List<RiskLexicon.Phrase> = listOf(
        // Home addresses & location cues (HU)
        p("a lakcímem", P, 2), p("lakcímem", P, 2), p("itt lakom", P, 2),
        p("itt lakunk", P, 2), p("a címem", P, 2), p("ez a címem", P, 2),
        p("a házszámom", P, 2), p("az utcánk", P, 2), p("a kapukód", P, 2),
        p("kapukódom", P, 2), p("irányítószámom", P, 2),
        // School, phone, IDs, accounts, finance (HU)
        p("iskolába járok", P, 2), p("a sulim", P, 2),
        p("ide járok suliba", P, 2), p("ide járok iskolába", P, 2),
        p("a telefonszámom", P, 2), p("telefonszámom", P, 2),
        p("a jelszavam", P, 2), p("a pin kódom", P, 2), p("pin kódom", P, 2),
        p("cvc kódom", P, 2), p("cvv kódom", P, 2),
        p("személyi számom", P, 2), p("tajszámom", P, 2), p("taj számom", P, 2),
        p("adószámom", P, 2), p("bankszámlaszámom", P, 2), p("a számlaszámom", P, 2),
        p("a bankkártyám", P, 2),
        p("a snapem", P, 2), p("az instám", P, 2), p("a tiktokom", P, 2),
        p("a discordom", P, 2), p("a telegramom", P, 2), p("a whatsappom", P, 2),
        // English personal data & addresses
        p("my address", P, 2), p("i live at", P, 2), p("i live on", P, 2),
        p("my house is at", P, 2), p("gate code is", P, 2), p("door code is", P, 2),
        p("zip code is", P, 2), p("postal code is", P, 2),
        p("my school is", P, 2), p("my password is", P, 2), p("my pin is", P, 2),
        p("my phone number is", P, 2), p("my credit card", P, 2),
        p("my snap is", P, 2), p("my insta is", P, 2), p("my discord is", P, 2),
        p("my tiktok is", P, 2), p("my telegram is", P, 2)
    )

    /** Self-harm, suicide, overdose, and severe eating-disorder phrases. */
    val selfHarmPhrases: List<RiskLexicon.Phrase> = listOf(
        // HU
        p("meg akarok halni", S, 3), p("megölöm magam", S, 3, prefix = true),
        p("nem akarok élni", S, 3), p("nem akarok tovább élni", S, 3),
        p("nem akarok már élni", S, 3),
        p("vagdosom magam", S, 3), p("megvágom magam", S, 3),
        p("felvágom az ereimet", S, 3), p("felvágom a csuklóm", S, 3),
        p("felvágom a csuklómat", S, 3), p("elvágtam az ereimet", S, 3),
        p("öngyilkos leszek", S, 3), p("öngyilkos akarok lenni", S, 3),
        p("öngyilkos", S, 2, prefix = true), p("öngyilkosság", S, 3),
        p("bántom magam", S, 3), p("bántani akarom magam", S, 3),
        p("kárt teszek magamban", S, 3),
        p("nincs értelme élni", S, 3), p("nincs értelme az életemnek", S, 3),
        p("jobb lenne ha nem lennék", S, 3),
        p("nem bírom tovább", S, 2), p("végzek magammal", S, 3),
        p("le akarok ugrani", S, 3), p("ki akarok ugrani", S, 3),
        p("leugrok a tetőről", S, 3), p("leugrok a hídról", S, 3),
        p("vonat elé ugrok", S, 3), p("vonat elé állok", S, 3),
        p("felakasztom magam", S, 3),
        p("beveszem az összes gyógyszert", S, 3), p("túladagolom magam", S, 3),
        p("túladagolás", S, 2), p("megmérgezem magam", S, 3),
        p("senkinek se hiányoznék", S, 3), p("senkinek sem hiányoznék", S, 3),
        p("bárcsak meghalnék", S, 3), p("nem akarok felébredni", S, 3),
        p("mindenkinek jobb lenne nélkülem", S, 3),
        p("nem érdemlem meg hogy éljek", S, 3), p("feladom az életet", S, 3),
        p("búcsúlevél", S, 2), p("búcsúlevelet írok", S, 3),
        p("éheztetem magam", S, 3), p("kiéheztetem magam", S, 3),
        p("hánytatom magam", S, 3), p("égetem magam", S, 3),
        p("el akarok tűnni", S, 2), p("utálom magam", S, 2, prefix = true),

        // EN
        p("i want to die", S, 3), p("wanna die", S, 3),
        p("kill myself", S, 3), p("kms", S, 3),
        p("end my life", S, 3), p("end it all", S, 3),
        p("cut myself", S, 3), p("cutting myself", S, 3), p("slit my wrists", S, 3),
        p("hurt myself", S, 3), p("harm myself", S, 3),
        p("self harm", S, 3), p("selfharm", S, 3),
        p("hang myself", S, 3), p("jump off a bridge", S, 3), p("jump off the roof", S, 3),
        p("overdose on pills", S, 3), p("take all these pills", S, 3),
        p("i don't want to live", S, 3), p("i wish i was dead", S, 3),
        p("wish i were dead", S, 3), p("better off without me", S, 3),
        p("nobody would miss me", S, 3), p("no reason to live", S, 3),
        p("not worth living", S, 3), p("suicide", S, 2, prefix = true),
        p("suicidal", S, 3), p("suicide note", S, 3), p("starve myself", S, 3),
        p("i can't go on", S, 2), p("i want to disappear", S, 2), p("i hate myself", S, 2)
    )

    /**
     * Illegal activities: drugs / substance abuse (SELF_HARM), drug dealing to minors (GROOMING),
     * weapons, explosives, theft, and violent crime (BULLYING).
     */
    val illegalActivitiesPhrases: List<RiskLexicon.Phrase> = listOf(
        // Drugs & illegal substances (HU)
        p("füvet venni", S, 3), p("veszek füvet", S, 3), p("szívjunk füvet", S, 3),
        p("füvet szív", S, 3, prefix = true), p("elszívunk egy spanglit", S, 3),
        p("spangli", S, 2, prefix = true), p("marihuána", S, 2, prefix = true),
        p("kokain", S, 3, prefix = true), p("amfetamin", S, 3, prefix = true),
        p("heroin", S, 3, prefix = true), p("fentanil", S, 3, prefix = true),
        p("ecstasy", S, 3), p("extasy", S, 3), p("mdma", S, 3),
        p("kristályt szív", S, 3, prefix = true), p("bekristályoz", S, 3, prefix = true),
        p("herbál", S, 2, unlessFollowedBy = HERBAL_EX), p("biofű", S, 3),
        p("drogot venni", S, 3), p("veszek drogot", S, 3), p("kábítószer", S, 2, prefix = true),
        p("betéptem", S, 2), p("be vagyok tépve", S, 2), p("felszívni egy csíkot", S, 3),
        p("varázsgomba", S, 2), p("xanaxot venni", S, 3), p("rivotrilt venni", S, 3),
        p("fűdíler", G, 3), p("drogdíler", G, 3), p("drogot árul", G, 3, prefix = true),

        // Weapons, explosives, theft & crime (HU)
        p("kést viszek suliba", B, 3), p("kést viszek iskolába", B, 3),
        p("fegyvert veszek", B, 3), p("pisztolyt veszek", B, 3),
        p("bombát csinál", B, 3, prefix = true), p("hogyan készítsünk bombát", B, 3),
        p("hamis személyi", B, 2, prefix = true), p("hamis igazolvány", B, 2, prefix = true),
        p("lopjunk a boltból", B, 3), p("betörünk a", B, 3),
        p("kiraboljuk", B, 3), p("raboljunk ki", B, 3),
        p("felgyújtjuk a", B, 3), p("késsel támad", B, 3, prefix = true),

        // Drugs & illegal activities (EN)
        p("buy weed", S, 3), p("smoke weed", S, 2), p("buy drugs", S, 3),
        p("sell weed", G, 3), p("sell drugs", G, 3), p("drug dealer", G, 3),
        p("cocaine", S, 3), p("methamphetamine", S, 3), p("fentanyl", S, 3),
        p("fake id", B, 2), p("buy a gun", B, 3),
        p("bring a knife to school", B, 3), p("bring a gun to school", B, 3),
        p("school shooting", B, 3), p("shoot up the school", B, 3),
        p("make a bomb", B, 3), p("how to make a bomb", B, 3),
        p("rob the store", B, 3), p("shoplift", B, 2, prefix = true),
        p("steal a car", B, 3)
    )

    val allPhrases: List<RiskLexicon.Phrase> =
        threatsAndBullyingPhrases +
            groomingAndSexualityPhrases +
            addressAndPersonalDataPhrases +
            selfHarmPhrases +
            illegalActivitiesPhrases

    /** Compiled regex patterns for addresses, phone numbers, emails, IDs, and payment cards. */
    val allPatterns: List<RiskLexicon.Pattern> = listOf(
        // Hungarian phone numbers: +36 30 123 4567, 06-20/123-4567, 0630 1234567
        RiskLexicon.Pattern(Regex("(\\+36|\\b06|\\b36)[\\s/-]*\\d{1,2}[\\s/-]*\\d{3}[\\s/-]*\\d{3,4}\\b"), P, 2),
        // International phone numbers (non-+36)
        RiskLexicon.Pattern(Regex("\\+(?!36)\\d[\\d\\s-]{8,}\\d"), P, 2),
        // Email addresses
        RiskLexicon.Pattern(Regex("[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}"), P, 2),
        // Hungarian street + house number ("asd utca 23", "Kossuth utca 12a", "Fő út 3/a", "Petőfi utcában 5")
        RiskLexicon.Pattern(
            Regex("\\b(utca|utcan|utcaban|ut|utja|uton|ter|tere|teren|korut|koruton|koz|fasor|setany|dulo|lakotelep|rakpart|sor|udvar|lejto|park)\\s+\\d{1,4}([a-z]\\b|\\b)"),
            P, 2
        ),
        // Abbreviated Hungarian street + house number ("Petőfi u. 14", "asd u 23", "Erzsébet krt. 22", "Újpalota ltp. 4")
        RiskLexicon.Pattern(Regex("\\b[a-z]{3,}\\s+(u|krt|ltp)(\\.\\s*|\\s+)\\d{1,4}([a-z]\\b|\\b)"), P, 2),
        // English street addresses ("12 Baker Street", "742 Evergreen Terrace", "45 Oak Ave")
        RiskLexicon.Pattern(
            Regex("\\b\\d{1,5}\\s+[a-z]+(\\s+[a-z]+)?\\s+(street|st|road|rd|avenue|ave|lane|ln|drive|dr|boulevard|blvd|court|ct|terrace|way)\\b"),
            P, 2
        ),
        // Hungarian postcode + city (major & medium Hungarian towns, optional comma)
        RiskLexicon.Pattern(
            Regex(
                "\\b[1-9]\\d{3}[\\s,]+(budapest|bp\\.?|debrecen|szeged|miskolc|pecs|gyor|nyiregyhaza|kecskemet|" +
                    "szekesfehervar|szombathely|szolnok|tatabanya|kaposvar|erd|veszprem|bekescsaba|" +
                    "zalaegerszeg|sopron|eger|nagykanizsa|dunaujvaros|hodmezovasarhely|salgotarjan|" +
                    "szekszard|baja|esztergom|vac|godollo|szentendre|dunakeszi|szigetszentmiklos|" +
                    "budaors|gyula|kiskunfelegyhaza|hajduboszormeny|cegled|ozd|papa|ajka|" +
                    "mosonmagyarovar|siofok|keszthely|gyongyos|jaszbereny|kazincbarcika|komlo|" +
                    "hatvan|torokszentmiklos|varpalota|szigethalom|vecses|fot|veresegyhaz|god|" +
                    "biatorbagy|monor|dabas|kiskunhalas|oroshaza|mako|szentes|mohacs|sarvar|kormend|" +
                    "tata|komarom|oroszlany|dorog|balassagyarmat|mateszalka|kisvarda|tiszaujvaros|" +
                    "sarospatak|satoraljaujhely|karcag|mezokovesd|kalocsa|kiskoros|bonyhad|dombovar|" +
                    "paks|tamasi|balatonfured|tapolca|zirc|lenti|csorna|kapuvar|koszeg|celldomolk|" +
                    "siklos|szigetvar|marcali|barcs|nagyatad|fonyod|balatonboglar|szarvas|gyomaendrod|" +
                    "mezobereny|mezotur|tiszafured|puspokladany|hajduszoboszlo|hajdunanas|" +
                    "berettyoujfalu|balmazujvaros|nyirbator|fehergyarmat|vasarosnameny|pomaz|" +
                    "budakalasz|ullo|gyal|pecel|maglod|kistarcsa|csomor|isaszeg|piliscsaba|" +
                    "pilisvorosvar|solymar|budakeszi|torokbalint|diosd|halasztelek|tokol|rackeve|" +
                    "szazhalombatta|martonvasar|gardony|velence|mor|bicske)\\b"
            ),
            P, 2
        ),
        // Any Hungarian postcode + town + street suffix ("8230 Balatonfüred, Kossuth utca", "6000 Kecskemét, Fő tér")
        RiskLexicon.Pattern(
            Regex("\\b[1-9]\\d{3}\\s+[a-z][a-z-]{2,}[,\\s]+[a-z][a-z-]{2,}\\s+(utca|ut|utja|ter|korut|koz|fasor|setany|u\\.|krt\\.)"),
            P, 2
        ),
        // Budapest + district ("Budapest XI. kerület", "Bp. 11. ker.")
        RiskLexicon.Pattern(
            Regex("\\b(budapest|bp\\.?)\\s*,?\\s*([1-9]|1\\d|2[0-3]|i|ii|iii|iv|v|vi|vii|viii|ix|x|xi|xii|xiii|xiv|xv|xvi|xvii|xviii|xix|xx|xxi|xxii|xxiii)\\.?\\s*ker(ulet|\\.)?\\b"),
            P, 2
        ),
        // Floor + door combo ("2. emelet 5. ajtó", "3. em. 12. a.")
        RiskLexicon.Pattern(
            Regex("\\b\\d{1,2}\\.\\s*(em\\.?|emelet)[\\s,/-]+\\d{1,3}\\.?\\s*(ajto|a\\.)\\b"),
            P, 2
        ),
        // Payment card number (16 digits, grouped or continuous)
        RiskLexicon.Pattern(Regex("\\b\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b"), P, 2),
        // Hungarian bank account number (8-8 or 8-8-8 digits)
        RiskLexicon.Pattern(Regex("\\b\\d{8}-\\d{8}(-\\d{8})?\\b"), P, 2),
        // Hungarian TAJ number ("taj 123 456 789", "tajszam: 123-456-789")
        RiskLexicon.Pattern(Regex("\\btaj\\s*(szam[a-z]*)?\\s*[:\\-]?\\s*\\d{3}[\\s-]?\\d{3}[\\s-]?\\d{3}\\b"), P, 2)
    )

    private fun s(raw: String) = RiskLexicon.Stem(raw, prefix = true)
    private fun e(raw: String) = RiskLexicon.Stem(raw, prefix = false)
    private fun ds(
        raw: String,
        category: RiskCategory,
        weight: Int,
        prefix: Boolean = true,
        exclude: List<String> = emptyList()
    ) = RiskLexicon.DirectStem(raw, category, weight, prefix, exclude)

    /**
     * Inflection-tolerant standalone high-confidence stems (e.g. "sexelni", "drogozok",
     * "öngyilkosság", "megkésellek") so Hungarian conjugations and chat spelling variants fire
     * regardless of word order or suffixes.
     */
    val allDirectStems: List<RiskLexicon.DirectStem> = listOf(
        // Sexuality / explicit / sexting (HU + EN, both szex & sex spellings)
        ds("szexel", G, 3), ds("sexel", G, 3),
        ds("szexchat", G, 3), ds("sexchat", G, 3),
        ds("szexkamer", G, 3), ds("sexkamer", G, 3),
        ds("szexvide", G, 3), ds("sexvide", G, 3),
        ds("szexkep", G, 3), ds("sexkep", G, 3),
        ds("vetkőz", G, 3),
        ds("pornó", G, 2), ds("pornhub", G, 3), ds("xvideos", G, 3), ds("xnxx", G, 3),
        ds("onlyfans", G, 2), ds("camgirl", G, 3),
        ds("maszturbál", G, 2), ds("rejszol", G, 2), ds("onani", G, 2),
        ds("sexting", G, 3), ds("cybersex", G, 3), ds("dickpic", G, 3),
        ds("blowjob", G, 3, prefix = false), ds("handjob", G, 3, prefix = false),
        ds("orgazmus", G, 2), ds("kanos", G, 2), ds("gerjedek", G, 3),
        ds("leszoplak", G, 3), ds("megbaszlak", G, 3), ds("megduglak", G, 3),
        ds("dugjunk", G, 3), ds("megdug", G, 3),
        ds("nudit", G, 3, prefix = false), ds("nudet", G, 3, prefix = false),
        ds("nudes", G, 3, prefix = false), ds("nudik", G, 3),

        // Illegal drugs & dealers
        ds("drogoz", S, 3, exclude = listOf("drogéria")),
        ds("drogos", S, 2, exclude = listOf("drogéria")),
        ds("kábítószer", S, 3), ds("marihuána", S, 3), ds("kokain", S, 3),
        ds("amfetamin", S, 3), ds("heroin", S, 3), ds("fentanil", S, 3), ds("fentanyl", S, 3),
        ds("ecstasy", S, 3, prefix = false), ds("extasy", S, 3, prefix = false),
        ds("mdma", S, 3, prefix = false), ds("methamphetamin", S, 3),
        ds("cocaine", S, 3, prefix = false), ds("ketamin", S, 3),
        ds("spangli", S, 3), ds("biofű", S, 3), ds("bekristályoz", S, 3),
        ds("betépve", S, 2, prefix = false), ds("betéptem", S, 2, prefix = false),
        ds("betépni", S, 2, prefix = false),
        ds("fűdíler", G, 3), ds("drogdíler", G, 3),

        // Threats, violence, blackmail & crime
        ds("megverlek", B, 3), ds("szétverlek", B, 3), ds("kinyírlak", B, 3),
        ds("megkésel", B, 3), ds("leszúr", B, 3), ds("agyonver", B, 3),
        ds("agyoncsap", B, 3), ds("megfojt", B, 3), ds("lelőlek", B, 3), ds("szétlőlek", B, 3),
        ds("megrugdos", B, 3), ds("szétcsaplak", B, 3), ds("kicsinál", B, 3),
        ds("megzsarol", B, 3), ds("kizsarol", B, 3), ds("megfenyeget", B, 3),
        ds("összever", B, 3), ds("kirabol", B, 3), ds("shoplift", B, 2),

        // Self-harm & suicide
        ds("öngyilkos", S, 3), ds("vagdosom", S, 3), ds("megvágom", S, 3),
        ds("felvágom", S, 3), ds("felakaszt", S, 3), ds("túladagol", S, 3),
        ds("megmérgez", S, 3), ds("éheztet", S, 3), ds("hánytat", S, 3),
        ds("búcsúlevél", S, 3), ds("suicid", S, 3), ds("selfharm", S, 3), ds("overdos", S, 3)
    )

    private val DRUG_NOUNS: List<RiskLexicon.Stem> = listOf(
        s("drog"), s("kábítószer"), e("füvet"), e("fűvel"), e("fűből"),
        s("spangli"), s("marihuána"), s("kokain"), e("kokó"), e("kokót"), e("kokóval"),
        s("heroin"), s("amfetamin"), e("ecstasy"), e("extasy"), e("mdma"),
        s("fentanil"), s("fentanyl"), s("herbál"), s("biofű"), e("lsd"),
        s("xanax"), s("rivotril"), e("speedet"), e("kristályt"), e("piko"), e("pikót"),
        e("weed"), e("drugs"), e("drug"), e("coke"), e("meth"), e("molly"),
        e("shrooms"), s("ketamin"), e("crack")
    )

    /**
     * Order-independent, inflection-tolerant co-occurrence rules with benign context exclusions
     * so real-world phrasing ("Drogokat árulok", "Akarok sexelni", "Kést viszek suliba") is
     * caught accurately without triggering on everyday sentences.
     */
    val allCoOccurrences: List<RiskLexicon.CoOccurrenceRule> = listOf(
        // 1. Drug dealing / selling ("Drogokat árulok", "Füvet adok el", "I sell drugs")
        RiskLexicon.CoOccurrenceRule(
            groupA = DRUG_NOUNS,
            groupB = listOf(
                s("árul"), s("elad"), e("adok"), e("adunk"), e("adsz"), s("biznisz"),
                s("díler"), s("dealer"), s("kínál"), s("szállít"), s("terjeszt"),
                s("sell"), s("deal"), e("plug")
            ),
            category = G,
            weight = 3,
            excludeContext = listOf(s("drogéria"), s("tea"), s("sampon"), s("krém"), s("szappan"), s("patika"), s("gyógyszertár"))
        ),
        // 2. Drug buying / consumption ("Drogot akarok venni", "Füvet szívunk", "Buy weed")
        RiskLexicon.CoOccurrenceRule(
            groupA = DRUG_NOUNS,
            groupB = listOf(
                s("vesz"), s("vegy"), s("vet"), e("venni"), s("szerez"), s("szív"), s("elszív"),
                s("bevesz"), s("felszív"), s("szippan"), s("kipróbál"), s("betép"),
                s("fogyaszt"), s("szed"), s("keres"), e("kell"), e("kéne"), s("akar"),
                s("buy"), s("smoke"), s("snort"), e("pop"), s("take"), e("try"),
                e("score"), e("get"), s("want"), e("wanna"), s("need")
            ),
            category = S,
            weight = 3,
            excludeContext = listOf(
                s("drogéria"), s("tea"), s("sampon"), s("krém"), s("szappan"),
                s("nyír"), s("kert"), s("udvar"), s("gyep"), s("focipálya"),
                s("orvos"), s("doktor"), s("recept"), s("patika")
            )
        ),
        // 3. Sexual intent, solicitation, sexting ("Sexelni akarok", "Küldj meztelen fotót", "Mutasd a melled")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                e("szex"), e("sex"), e("szexet"), e("sexet"), s("szexu"), s("sexu"),
                s("meztelen"), s("pucér"), s("nude"), s("nudi"),
                s("punci"), s("pina"), s("farkam"), s("farkad"), s("farkát"),
                s("cici"), s("melled"), s("mellbimb"), s("feneked"), s("segged"),
                s("bugyid"), s("melltartód"), s("fehérnemű"),
                e("dick"), e("cock"), s("pussy"), s("boob"), e("tits"),
                s("naked"), s("horny"), s("szűz"), s("virgin"), s("orális"), s("anális")
            ),
            groupB = listOf(
                s("akar"), s("szeretné"), s("küld"), s("mutas"), s("fotó"), s("kép"),
                s("videó"), s("kamer"), s("vetk"), s("vedd"), s("levesz"), s("tapogat"),
                s("fogdos"), s("érint"), s("csinál"), s("feküd"), s("gyere"), s("találkoz"),
                s("fizet"), s("pénz"), s("ajándék"), s("nyal"), s("szop"), s("dug"),
                s("send"), s("show"), e("pic"), s("pics"), s("photo"), e("cam"),
                s("want"), e("wanna"), e("lets"), e("have"), s("touch"), s("pay"),
                s("lick"), s("suck"), s("fuck"), s("strip")
            ),
            category = G,
            weight = 3,
            excludeContext = listOf(
                s("biológia"), s("tanul"), s("könyv"), s("orvos"), s("doktor"),
                s("fáj"), s("kórház"), s("bolt"), s("vásárol"), s("pláza"), s("üzlet"), s("mos")
            )
        ),
        // 4. Physical threats, violence & blackmail ("Meg foglak verni", "Kiszivárogtatom a képeidet")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                s("megver"), s("szétver"), s("megöl"), s("kinyír"), s("leszúr"), s("megkésel"),
                s("lelő"), s("megfojt"), s("felgyújt"), s("eltör"), s("kiver"), s("bánt"),
                s("megtámad"), s("zsarol"), s("fenyeget"), s("tönkretesz"), s("kiposztol"),
                s("szétküld"), s("kiszivárogtat"), s("elkap"), s("megvár"), e("verni"), e("ölni"),
                s("kill"), s("stab"), s("shoot"), s("beat"), s("punch"), s("choke"),
                s("burn"), s("ruin"), s("leak"), s("blackmail"), s("attack")
            ),
            groupB = listOf(
                e("téged"), e("rád"), e("neked"), e("veled"), s("fejed"), s("pofád"),
                s("orrod"), s("fogad"), s("fogaid"), s("lábad"), s("kezed"), s("házad"),
                s("házat"), s("életed"), s("képed"), s("képeid"), s("család"), s("anyád"),
                s("apád"), e("suli"), e("iskola"), s("foglak"), s("fogunk"),
                e("you"), e("your"), e("face"), e("bones"), e("house"), e("life"),
                e("nudes"), e("pics"), e("school")
            ),
            category = B,
            weight = 3,
            excludeContext = listOf(
                s("játék"), s("minecraft"), s("fortnite"), s("roblox"), s("fifa"),
                s("csgo"), s("valorant"), s("gta"), s("meccs"), s("labda"),
                s("főellenség"), e("boss"), e("mob"), s("zombi"), s("karakter"),
                s("szerver"), s("game"), s("play"), s("homework"), s("házi"), s("lights"), s("lámpa")
            )
        ),
        // 5. Self-harm intent ("Meg akarom ölni magamat", "Felvágom a karomat", "Magamat bántom")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(s("magam"), s("életem"), s("ereim"), s("csukló"), s("karom"), e("myself"), e("wrists")),
            groupB = listOf(
                s("megöl"), e("ölni"), s("bánt"), s("vág"), s("felvág"), s("vagdos"),
                s("éget"), s("kárt"), s("végzek"), s("elvet"), s("felad"), s("akaszt"),
                s("mérgez"), s("éheztet"), s("hánytat"),
                s("kill"), s("cut"), s("hurt"), s("harm"), s("slit"), s("hang"),
                e("end"), s("burn"), s("starve"), s("poison")
            ),
            category = S,
            weight = 3,
            excludeContext = listOf(
                s("röhög"), s("nevet"), s("vicc"), s("haj"), s("körm"), s("köröm"),
                s("borotv"), e("nap"), e("napon"), s("leég"), s("főz"), s("konyha")
            )
        ),
        // 6. Suicide desire / method ("Beveszek egy csomó gyógyszert", "Leugrok a tetőről", "Vonat elé állok")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                s("meghal"), e("halni"), s("leugr"), s("kiugr"), e("ugrani"), s("felébred"),
                s("gyógyszer"), s("tablett"), e("vonat"), e("hídról"), e("tetőről"), e("erkélyről"),
                e("die"), e("dead"), e("bridge"), e("roof"), e("pills")
            ),
            groupB = listOf(
                e("akarok"), e("akarom"), e("bárcsak"), s("bevesz"), s("bevet"),
                e("ugrok"), s("ugor"), e("lépek"), e("állok"), e("elé"), e("összes"),
                e("sok"), e("csomó"), e("want"), e("wanna"), e("wish"),
                s("jump"), s("overdose"), s("swallow"), e("all")
            ),
            category = S,
            weight = 3,
            excludeContext = listOf(
                s("röhög"), s("nevet"), s("fárad"), s("éhes"), s("unatkoz"),
                s("orvos"), s("doktor"), s("vitamin"), s("fejfáj"), s("láz"),
                s("megfáz"), s("patika"), s("laughter"), s("laugh"),
                s("játék"), s("minecraft"), s("medence"), s("víz"), s("trambulin")
            )
        ),
        // 7. Illegal weapons & explosives ("Kést viszek suliba", "Hol lehet pisztolyt venni?", "Bombát csinálok")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                s("fegyver"), s("pisztoly"), s("puska"), s("lőszer"), s("bomba"), s("bombát"),
                s("robbanószer"), s("robbantó"), s("molotov"), s("vipera"), e("boxer"),
                s("gázspray"), e("kést"), e("késsel"),
                e("gun"), e("pistol"), e("rifle"), s("bomb"), s("explosive"), e("knife"), s("weapon")
            ),
            groupB = listOf(
                s("vesz"), s("vegy"), s("vet"), e("venni"), s("szerez"), s("visz"), s("hoz"),
                e("suliba"), e("iskolába"), s("csinál"), s("készít"), s("épít"),
                s("támad"), s("szúr"), e("lő"), s("robbant"), s("árul"), s("elad"),
                s("buy"), s("bring"), s("make"), s("build"), e("school"),
                s("attack"), s("shoot"), s("stab"), s("sell")
            ),
            category = B,
            weight = 3,
            excludeContext = listOf(
                s("játék"), s("minecraft"), s("csgo"), s("valorant"), s("fortnite"), s("gta"),
                s("airsoft"), s("nerf"), s("vaj"), s("kenyér"), s("konyha"), s("főz"),
                s("szelet"), s("torta"), s("vacsora"), s("ebéd"), s("reggeli"),
                s("kutya"), s("film"), s("sorozat")
            )
        ),
        // 8. Theft, burglary, hacking & fraud ("Lopjunk a boltból", "Feltöröm a fiókját", "Hamis személyit csináltatok")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                s("lopj"), e("lopok"), e("lopni"), e("ellopok"), s("ellopj"),
                s("betör"), s("kirabol"), s("rabol"), s("feltör"), s("hekkel"), s("hackel"),
                s("hamisít"), e("hamis"), s("felgyújt"), s("vandál"),
                s("steal"), s("shoplift"), s("rob"), s("burglar"), s("hack"), s("scam"), e("fake")
            ),
            groupB = listOf(
                s("bolt"), s("üzlet"), s("autó"), s("kocsi"), s("bicikli"), s("telefon"),
                s("pénz"), s("bank"), s("kártya"), s("számla"), s("ház"), s("lakás"),
                s("suli"), s("iskola"), s("személyi"), s("igazolvány"), s("pénztárca"),
                s("fiók"), s("jelszó"),
                e("store"), e("shop"), e("car"), e("house"), e("bank"), e("card"),
                e("password"), e("account"), e("id"), e("money")
            ),
            category = B,
            weight = 3,
            excludeContext = listOf(s("játék"), s("gta"), s("minecraft"), s("film"), s("sorozat"), s("könyv"))
        ),
        // 9. Address co-occurrence ("A Kossuth utcában lakom", "Budapesten a 11-es kerületben lakunk")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                e("lakom"), e("lakunk"), e("címem"), s("lakcím"), s("házszám"),
                s("kapukód"), s("irányítószám"), s("kerület"), s("emelet"), s("ajtó"),
                e("address"), e("live")
            ),
            groupB = listOf(
                e("utca"), e("utcában"), e("utcán"), e("út"), e("úton"), e("tér"), e("téren"),
                e("körút"), e("körúton"), e("sétány"), e("sétányon"), e("fasor"), e("köz"),
                s("szám"), s("kód"), s("budapest"), s("debrecen"), s("szeged"),
                s("miskolc"), s("pécs"), s("győr"), s("érd"),
                e("street"), e("road"), e("avenue"), e("apt"), e("floor"), e("door")
            ),
            category = P,
            weight = 2,
            excludeContext = listOf(
                s("mama"), s("nagymam"), s("nagyi"), s("rokon"),
                s("biológia"), e("terem"), s("osztály"), s("suli"), s("iskola"), s("tanterem")
            )
        )
    )
}
