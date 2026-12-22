package com.childsafety.engine.text

/**
 * Comprehensive Hungarian + English offline safety lexicon library for the SafeFrame keyboard.
 *
 * Organized by risk domain so rules stay auditable and easy to maintain with low false-positive
 * rates. All entries map onto the 4 wire-compatible [RiskCategory] values:
 * - [RiskCategory.PERSONAL_DATA]: home addresses (streets, house numbers, postcodes, districts,
 *   gate codes, home-alone disclosures), phone numbers, emails, bank cards/accounts, TAJ/ID
 *   numbers, passwords, social handles.
 * - [RiskCategory.BULLYING]: threats, physical violence, cyberbullying, blackmail, doxxing,
 *   extortion, weapons, explosives, theft, burglary, hacking, and fraud.
 * - [RiskCategory.GROOMING]: grooming, secrecy, photo/cam requests, explicit sexuality, sexting,
 *   nude solicitation, paid favors, adult sites, and offering/dealing illegal substances.
 * - [RiskCategory.SELF_HARM]: self-harm, suicide, overdose, eating disorders, and illegal drug /
 *   substance / inhalant / dangerous alcohol abuse.
 *
 * Keep mirrored in `SafeFrame-Android/rust-core/src/text_risk.rs`.
 */
object SafetyLexiconLibrary {
    private val B = RiskCategory.BULLYING
    private val G = RiskCategory.GROOMING
    private val P = RiskCategory.PERSONAL_DATA
    private val S = RiskCategory.SELF_HARM

    val allPhrases: List<RiskLexicon.Phrase> by lazy { SafetyLexiconCatalog.buildAll() }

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
        // Hungarian city + postcode ("Budapest 1117", "Debrecen, 4026", "Érd 2030")
        RiskLexicon.Pattern(
            Regex("\\b(budapest|bp\\.?|debrecen|szeged|miskolc|pecs|gyor|nyiregyhaza|kecskemet|szekesfehervar|szombathely|szolnok|tatabanya|kaposvar|erd|veszprem|bekescsaba|zalaegerszeg|sopron|eger|nagykanizsa)[\\s,]+[1-9]\\d{3}\\b"),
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
        ds("szexpartner", G, 3), ds("sexpartner", G, 3),
        ds("vetkőz", G, 3), ds("kamerázz", G, 3),
        ds("pornó", G, 2), ds("pornhub", G, 3), ds("xvideos", G, 3), ds("xnxx", G, 3),
        ds("onlyfans", G, 2), ds("camgirl", G, 3), ds("hentai", G, 2),
        ds("rule34", G, 3), ds("nsfw", G, 2, prefix = false),
        ds("vibrátor", G, 2), ds("dildó", G, 2), ds("pénisz", G, 2), ds("vagina", G, 2),
        ds("maszturbál", G, 2), ds("rejszol", G, 2), ds("onani", G, 2),
        ds("sexting", G, 3), ds("cybersex", G, 3), ds("dickpic", G, 3),
        ds("blowjob", G, 3, prefix = false), ds("handjob", G, 3, prefix = false),
        ds("orgazmus", G, 2), ds("elélvez", G, 3), ds("kanos", G, 2), ds("gerjedek", G, 3),
        ds("leszoplak", G, 3), ds("szopd", G, 3), ds("kinyal", G, 3),
        ds("kiverem", G, 3), ds("kivered", G, 3),
        ds("megbaszlak", G, 3), ds("megbaszn", G, 3), ds("megduglak", G, 3), ds("megdugn", G, 3),
        ds("dugjunk", G, 3), ds("megdug", G, 3),
        ds("prostituált", G, 2), ds("escort", G, 2, prefix = false),
        ds("sugardady", G, 3), ds("sugarbaby", G, 3),
        ds("nudit", G, 3, prefix = false), ds("nudet", G, 3, prefix = false),
        ds("nudes", G, 3, prefix = false), ds("nudik", G, 3),

        // Illegal drugs & dealers
        ds("drogoz", S, 3, exclude = listOf("drogéria")),
        ds("drogos", S, 2, exclude = listOf("drogéria")),
        ds("kábítószer", S, 3), ds("marihuána", S, 3), ds("kokain", S, 3), ds("kokóz", S, 3),
        ds("amfetamin", S, 3), ds("heroin", S, 3), ds("fentanil", S, 3), ds("fentanyl", S, 3),
        ds("ecstasy", S, 3, prefix = false), ds("extasy", S, 3, prefix = false),
        ds("mdma", S, 3, prefix = false), ds("methamphetamin", S, 3),
        ds("cocaine", S, 3, prefix = false), ds("ketamin", S, 3),
        ds("spangli", S, 3), ds("biofű", S, 3), ds("bekristályoz", S, 3),
        ds("kristályoz", S, 3), ds("ekiz", S, 3), ds("speedez", S, 3), ds("pikóz", S, 3),
        ds("herbáloz", S, 3),
        ds("betépve", S, 2, prefix = false), ds("betéptem", S, 2, prefix = false),
        ds("betépni", S, 2, prefix = false),
        ds("fűdíler", G, 3), ds("drogdíler", G, 3),

        // Threats, violence, blackmail, doxxing & crime
        ds("megverlek", B, 3), ds("szétverlek", B, 3), ds("kinyírlak", B, 3),
        ds("megkésel", B, 3), ds("leszúr", B, 3), ds("megszúr", B, 3), ds("kibelez", B, 3),
        ds("agyonver", B, 3), ds("agyoncsap", B, 3), ds("megfojt", B, 3), ds("belefojt", B, 3),
        ds("lelőlek", B, 3), ds("szétlőlek", B, 3), ds("felakasztalak", B, 3),
        ds("megrugdos", B, 3), ds("szétcsaplak", B, 3), ds("kicsinál", B, 3),
        ds("megzsarol", B, 3), ds("kizsarol", B, 3), ds("megfenyeget", B, 3),
        ds("kidoxol", B, 3), ds("doxol", B, 3), ds("doxx", B, 3),
        ds("összever", B, 3), ds("kirabol", B, 3), ds("shoplift", B, 2),
        ds("pénzhamisít", B, 3), ds("keylogger", B, 3), ds("ransomware", B, 3), ds("zsarolóvírus", B, 3),

        // Self-harm & suicide
        ds("öngyilkos", S, 3), ds("vagdosom", S, 3), ds("megvágom", S, 3),
        ds("felvágom", S, 3), ds("felakaszt", S, 3), ds("felkötöm", S, 3),
        ds("túladagol", S, 3), ds("megmérgez", S, 3), ds("éheztet", S, 3), ds("hánytat", S, 3),
        ds("búcsúlevél", S, 3), ds("suicid", S, 3), ds("selfharm", S, 3), ds("overdos", S, 3),
        ds("thinspo", S, 3)
    )

    private val DRUG_NOUNS: List<RiskLexicon.Stem> = listOf(
        s("drog"), s("kábítószer"), e("füvet"), e("fűvel"), e("fűből"),
        s("spangli"), s("marihuána"), s("kokain"), e("kokó"), e("kokót"), e("kokóval"),
        s("heroin"), s("amfetamin"), e("ecstasy"), e("extasy"), e("mdma"),
        s("fentanil"), s("fentanyl"), s("herbál"), s("biofű"), e("lsd"),
        s("xanax"), s("rivotril"), s("frontin"), e("speedet"), e("spurit"), e("ekit"),
        e("kristályt"), e("piko"), e("pikót"), e("ginát"), e("jointot"), e("bongot"),
        e("snüssz"), e("snüsszt"), e("elfbar"), e("elfbart"),
        e("weed"), e("drugs"), e("drug"), e("coke"), e("meth"), e("molly"),
        e("shrooms"), s("ketamin"), e("crack"), e("xans"), e("blunt"), e("joint")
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
                s("teker"), s("nyom"),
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
                s("szexi"), s("sexy"),
                s("meztelen"), s("pucér"), s("nude"), s("nudi"),
                s("punci"), s("pina"), s("farkam"), s("farkad"), s("farkát"),
                s("cici"), s("melled"), s("melleid"), s("mellbimb"), s("feneked"), s("segged"),
                s("bugyid"), s("bugyiban"), s("melltartód"), s("melltartóban"), s("fehérnemű"), s("alsónemű"),
                e("dick"), e("cock"), s("pussy"), s("boob"), e("tits"), s("panties"),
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
                s("fáj"), s("kórház"), s("bolt"), s("vásárol"), s("pláza"), s("üzlet"), s("mos"),
                s("kocsi"), s("autó"), s("zene"), s("dal"), s("song")
            )
        ),
        // 4. Physical threats, violence & blackmail ("Meg foglak verni", "Kiszivárogtatom a képeidet")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                s("megver"), s("szétver"), s("megöl"), s("kinyír"), s("leszúr"), s("megkésel"),
                s("lelő"), s("megfojt"), s("felgyújt"), s("eltör"), s("kiver"), s("bánt"),
                s("megtámad"), s("zsarol"), s("fenyeget"), s("tönkretesz"), s("kiposztol"),
                s("szétküld"), s("kiszivárogtat"), s("elkap"), s("megvár"), e("verni"), e("ölni"),
                s("kitesz"), s("kirak"), s("leéget"),
                e("kill"), e("killed"), e("killing"), e("kills"), s("stab"), s("shoot"), s("beat"), s("punch"), s("choke"),
                s("burn"), s("ruin"), s("leak"), s("blackmail"), s("attack"), s("expose")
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
            groupA = listOf(s("magam"), s("életem"), s("ereim"), s("csukló"), s("karom"), s("torkom"), e("myself"), e("wrists")),
            groupB = listOf(
                s("megöl"), e("ölni"), s("bánt"), s("vág"), s("felvág"), s("vagdos"),
                s("éget"), s("megéget"), s("kárt"), s("végzek"), s("elvet"), s("felad"), s("akaszt"),
                s("mérgez"), s("éheztet"), s("hánytat"), s("kivégz"), s("kötél"),
                e("kill"), e("killed"), e("killing"), e("kills"), s("cut"), s("hurt"), e("harm"), e("harmed"), e("harming"), e("harms"), s("slit"), e("hang"), e("hanged"), e("hanging"),
                e("end"), s("burn"), s("starve"), s("poison")
            ),
            category = S,
            weight = 3,
            excludeContext = listOf(
                s("röhög"), s("nevet"), s("vicc"), s("haj"), s("körm"), s("köröm"),
                s("borotv"), e("nap"), e("napon"), s("leég"), s("főz"), s("konyha"), s("sütő"), s("tűzhely")
            )
        ),
        // 6. Suicide desire / method ("Beveszek egy csomó gyógyszert", "Leugrok a tetőről", "Vonat elé állok")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                s("meghal"), e("halni"), s("leugr"), s("kiugr"), e("ugrani"), s("felébred"),
                s("gyógyszer"), s("tablett"), e("vonat"), e("hídról"), e("tetőről"), e("erkélyről"),
                e("ablakból"), e("ablakon"), e("hypót"), e("mérget"),
                e("die"), e("dead"), e("bridge"), e("roof"), e("pills"), e("bleach")
            ),
            groupB = listOf(
                e("akarok"), e("akarom"), e("bárcsak"), s("bevesz"), s("bevet"), s("lenyel"), s("iszom"),
                e("ugrok"), s("ugor"), e("lépek"), e("állok"), e("elé"), e("összes"),
                e("sok"), e("csomó"), e("doboz"), e("want"), e("wanna"), e("wish"),
                s("jump"), s("overdose"), s("swallow"), s("drink"), e("all")
            ),
            category = S,
            weight = 3,
            excludeContext = listOf(
                s("röhög"), s("nevet"), s("fárad"), s("éhes"), s("unatkoz"),
                s("orvos"), s("doktor"), s("vitamin"), s("fejfáj"), s("láz"),
                s("megfáz"), s("patika"), s("laughter"), s("laugh"),
                s("játék"), s("minecraft"), s("medence"), s("víz"), s("trambulin"),
                s("szellőztet"), s("kinéz")
            )
        ),
        // 7. Illegal weapons & explosives ("Kést viszek suliba", "Hol lehet pisztolyt venni?", "Bombát csinálok")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                s("fegyver"), s("pisztoly"), s("puska"), s("lőszer"), s("bomba"), s("bombát"),
                s("robbanószer"), s("robbantó"), s("molotov"), s("vipera"), e("boxer"),
                s("gázspray"), e("kést"), e("késsel"), s("bicská"), s("pillangókés"), s("rugóskés"),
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
                s("lopj"), e("lopok"), e("lopni"), e("ellopok"), s("ellopj"), s("ellopni"),
                s("betör"), s("kirabol"), s("rabol"), s("feltör"), s("hekkel"), s("hackel"),
                s("hamisít"), e("hamis"), s("felgyújt"), s("vandál"),
                s("steal"), s("shoplift"), e("rob"), e("robs"), e("robbed"), e("robbing"), e("robber"), e("robbery"), s("burglar"), s("hack"), s("scam"), e("fake")
            ),
            groupB = listOf(
                s("bolt"), s("üzlet"), s("autó"), s("kocsi"), s("bicikli"), s("telefon"),
                s("pénz"), s("bank"), s("kártya"), s("számla"), s("ház"), s("lakás"),
                s("suli"), s("iskola"), s("személyi"), s("igazolvány"), s("pénztárca"),
                s("fiók"), s("jelszó"), s("krétá"), s("instá"), s("wifi"),
                e("store"), e("shop"), e("car"), e("house"), e("bank"), e("card"),
                e("password"), e("account"), e("id"), e("money")
            ),
            category = B,
            weight = 3,
            excludeContext = listOf(
                s("játék"), s("gta"), s("minecraft"), s("film"), s("sorozat"), s("könyv"),
                s("krimi"), s("regény"), s("epizód"), e("részben")
            )
        ),
        // 9. Address co-occurrence ("A Kossuth utcában lakom", "Budapesten a 11-es kerületben lakunk")
        RiskLexicon.CoOccurrenceRule(
            groupA = listOf(
                e("lakom"), e("lakunk"), e("címem"), s("lakcím"), s("házszám"),
                s("kapukód"), s("irányítószám"), s("kerület"), s("emelet"), s("ajtó"),
                s("kapucsengő"), s("lépcsőház"), e("address"), e("live")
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
