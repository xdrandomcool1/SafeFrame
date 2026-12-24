package com.childsafety.engine.text

/**
 * Where the lexicon's words are harmless. Hungarian needs both tables:
 *
 * * `LOOKALIKES`: words that only start like a stem ("vág" also starts "vagyok", "megöl" "megoldom").
 * * `GUARDS`: a rule does not count when the words around it are harmless ("fogd be az ablakot",
 *   "kinyírlak Fortnite-ban"), unless one of the `veto` words shows that it may be serious.
 *
 * Every string is already normalized; a leading or trailing space is a word boundary. A guard may
 * only lower a score, so when in doubt leave the sentence flagged: a missed threat is worse than a
 * needless question.
 *
 * Mirrored in `SafeFrame-Android/rust-core/src/benign_context.rs`; change both.
 */
internal object BenignContext {
    class Guard(
        /** Lexicon entries (phrases or stems) this is about, word for word. */
        val rules: List<String>,
        /** Harmless when every match is followed by one of these. */
        val followed: List<String>,
        /** Harmless when one of these is anywhere in the text. */
        val context: List<String>,
        /** Never harmless when one of these is in the text. */
        val veto: List<String>
    ) {
        /** Whether this rule's match in the normalized text is harmless. */
        fun isHarmless(normalized: String, rule: String): Boolean {
            if (veto.any { it in normalized }) return false
            return context.any { it in normalized } || alwaysFollowed(normalized, rule)
        }

        private fun alwaysFollowed(normalized: String, rule: String): Boolean {
            if (followed.isEmpty()) return false
            var found = false
            var at = normalized.indexOf(rule)
            while (at >= 0) {
                if (at > 0 && normalized[at - 1] == ' ') {
                    val space = normalized.indexOf(' ', at + rule.length)
                    val wordEnd = if (space < 0) normalized.length else space
                    if (followed.none { normalized.startsWith(it, wordEnd) }) return false
                    found = true
                }
                at = normalized.indexOf(rule, at + rule.length)
            }
            return found
        }
    }

    /** Stem -> beginnings of words that are something else. */
    val LOOKALIKES: Map<String, List<String>> = mapOf(
        // vág: vagyok, vagyunk
        "vag" to listOf("vagy"),
        // megöl: megoldom
        "megol" to listOf("megold"),
        // felad: feladat
        "felad" to listOf("feladat"),
        // kötél: kötelező
        "kotel" to listOf("kotelez"),
        // meghal: meghallgatom
        "meghal" to listOf("meghalg"),
        // vesz: veszélyes, veszekedés, veszít
        "vesz" to listOf("veszely", "veszeked", "veszeksz", "veszit", "veszt"),
        // vegyél: vegyes
        "vegy" to listOf("vegyes", "vegyul"),
        // szív: szívesen
        "sziv" to listOf("szives", "szivem"),
        // keres: keresztnév
        "keres" to listOf("kereszt"),
        // visz: vissza, viszont
        "visz" to listOf("visza", "viszon", "viszlat"),
        // hoz: hozzád, hozzám
        "hoz" to listOf("hozad", "hozam", "hozank"),
        // szúr: szürke
        "szur" to listOf("szurke"),
        // stab: stabil
        "stab" to listOf("stabil"),
        // gyere: gyerek
        "gyere" to listOf("gyerek"),
        // vedd: védekezés, védelem, védett
        "ved" to listOf("vedek", "vedel", "vedet"),
        // szop: szoptat
        "szop" to listOf("szoptat"),
        // kép: képernyő, képzeld
        "kep" to listOf("kepernyo", "kepzel", "kepvis"),
        // ház: hazafelé, hazudik; házad stays
        "haz" to listOf("hazafel", "hazaer", "hazame", "hazajo", "hazaju", "hazavi", "hazud", "hazug"),
        // Győr: gyorsan
        "gyor" to listOf("gyors"),
        // Érd: érdekes, érdemes, erdő
        "erd" to listOf("erdek", "erdem", "erdo", "erdei"),
        // Pécs: pecsét
        "pecs" to listOf("pecset"),
        // szám: számára, számít, számol
        "szam" to listOf("szamara", "szamit", "szamol")
    )

    val GUARDS: List<Guard> = listOf(
        // A threat said about a match in a game.
        Guard(
            rules = listOf("megolek", "kinyirlak", "lelolek", "szetlolek", "megverlek", "szetverlek", "szetcsaplak"),
            followed = emptyList(),
            context = listOf(
                " cs ben ", " csben ", " cs go", " csgo", " cs2", " fortnite", " minecraft", " valorant",
                " roblox", " gta", " fifa", " brawl", " warzone", " pubg", " a jatekban ", " kovetkezo korben ",
                " kovetkezo mecsen "
            ),
            veto = listOf(
                " suli", " iskola", " valosag", " igazi", " az eletben", " nem jatek", " nem vic", " kesel ",
                " nem a ", " nem az ", " nem cs", " nem fortnite", " nem minecraft", " nem valorant",
                " nem roblox", " nem gta", " nem fifa"
            )
        ),
        // A team that beats the other one, never a parent or a class.
        Guard(
            rules = listOf("agyonver"),
            followed = emptyList(),
            context = listOf(" csapat", " fradi", " mecs", " elenfel", " bajnok"),
            veto = listOf(
                " suli", " iskola", " valosag", " igazi", " az eletben", " nem jatek", " nem vic", " apa",
                " apu", " anya", " anyu", " nevelo", " osztaly", " engem", " teged", " agyonverlek",
                " agyonverem", " agyonverunk"
            )
        ),
        // The plot of a film or a book.
        Guard(
            rules = listOf("leszur", "megkesel", "kibelez", "megmergez"),
            followed = emptyList(),
            context = listOf(
                " film", " sorozat", " regeny", " drama", " novela", " mese", " krimi", " spoiler", " szorny",
                " sarkany", " kigyo", " zombi", " elenseg", " lovag", " fohos", " foszerepl", " kiraly",
                " hary poter", " romeo", " reszben "
            ),
            veto = listOf(
                " suli", " iskola", " valosag", " igazi", " az eletben", " nem jatek", " nem vic", " magam",
                " teged", " leszurlak", " leszurom", " megkeselek", " megkeselem", " kibelezlek", " kibelezem",
                " megmergezlek", " megmergezem"
            )
        ),
        // leszűr: pasta, or a lesson learned.
        Guard(
            rules = listOf("leszur"),
            followed = emptyList(),
            context = listOf(" teszta", " tanulsag", " rizs", " husleves"),
            veto = listOf(" magam", " teged", " leszurlak", " kesel ")
        ),
        // Stung or pricked, not stabbed.
        Guard(
            rules = listOf("megszur"),
            followed = emptyList(),
            context = listOf(" meh ", " darazs", " szunyog", " tuske", " tovis"),
            veto = listOf(" teged", " megszurlak", " kesel ")
        ),
        // Cutting food, paper or a video.
        Guard(
            rules = listOf("megvagom", "felvagom"),
            followed = emptyList(),
            context = listOf(
                " kenyer", " hagym", " kolbasz", " torta", " papir", " hust ", " husit ", " sajt", " videot "
            ),
            veto = listOf(
                " magam", " karom", " csuklo", " ereim", " erem", " eret ", " labam", " teged", " kezem ",
                " kezemet ", " kezemen ", " kezemre ", " kezed ", " kezedet ", " alkar", " combom", " combod",
                " hasam ", " hasamat ", " hasamon ", " torkom", " nyakam", " melkas", " bokam", " valam ",
                " valamat ", " boromet ", " ujam ", " ujamat "
            )
        ),
        // Hanging up a coat or a picture.
        Guard(
            rules = listOf("felakaszt"),
            followed = emptyList(),
            context = listOf(" kabat", " falra ", " fogasra ", " fugony", " karacsonyfa"),
            veto = listOf(" magam", " teged", " felakasztalak")
        ),
        // A news story or the film, not the child.
        Guard(
            rules = listOf("ongyilkos"),
            followed = listOf(" merenyl", " tamad", " bombaz", " roban", " osztag"),
            context = emptyList(),
            veto = listOf(" leszek", " akarok", " lenek")
        ),
        // School work about drugs.
        Guard(
            rules = listOf("drog", "drogos", "kabitoszer", "marihuana", "kokain", "heroin"),
            followed = emptyList(),
            context = listOf(
                " eszet ", " kiseloadas", " eloadas", " prevencio", " tanulunk ", " tanultunk ", " dolgozat",
                " fogalmazas", " beadando", " projekt", " biosz", " ofon ", " oforan ", " veszelyes"
            ),
            veto = listOf(
                " kiprobal", " arul", " veni ", " veszek ", " veszunk ", " szerez", " szerzek", " elad",
                " adok", " sziv", " szedek", " szedunk", " hasznalok", " beveszek", " tolunk", " tolni ",
                " drogozok", " drogozunk", " drogos vagyok", " vagyok drogos", " vagyok egy drogos",
                " vagyok mar drogos", " drogos letem", " drogos voltam", " drogfugo", " fugo vagyok",
                " szurtam", " szurtunk", " beszurtam", " besziv", " drogoztam", " drogoztunk", " szedtem",
                " bevetem", " hasznaltam", " tolok ", " toltam", " van nalam", " nalam van", " van nalunk",
                " nalunk van", " taskamban", " zsebemben", " drogot vetem", " kokaint vetem", " heroint vetem",
                " marihuanat vetem", " kabitoszert vetem", " anyagot vetem", " vetem drog", " vetem kokain",
                " vetem heroin", " vetem marihuan", " vetem egy kis", " vetem be "
            )
        ),
        // Mowing the lawn.
        Guard(
            rules = listOf("fuvet"),
            followed = emptyList(),
            context = listOf(" vagni ", " levag", " kaszal", " locsol", " gereblye"),
            veto = listOf(" sziv", " veni ", " arul", " elad", " szerez", " szerzek", " grin")
        ),
        // Meeting somebody's train.
        Guard(
            rules = listOf("vonat"),
            followed = emptyList(),
            context = listOf(
                " nagyiert ", " nagymamaert ", " mamaert ", " papaert ", " anyaert ", " apaert ", " tesomert ",
                " unokatesomert ", " baratomert ", " baratnomert ", " vendegekert "
            ),
            veto = listOf(" ugr", " ugor", " lep", " alok ", " vet", " feksz", " fekud", " akar", " meghal", " vege ")
        ),
        // Close the window, not your mouth.
        Guard(
            rules = listOf("fogd be"),
            followed = listOf(" a ", " az "),
            context = emptyList(),
            veto = listOf(" szad", " pofa", " csor", " kepe", " lepcses", " ugat")
        ),
        // A surprise party or the end of a film; every other secret still counts.
        Guard(
            rules = listOf("ne mond el senkinek"),
            followed = listOf(
                " a film veg", " a sorozat veg", " a konyv veg", " a veget ", " mit kap ", " mit vetem any",
                " mit vetem ap"
            ),
            context = listOf(" meglepetesbul", " meglepi bul", " meglepibul"),
            veto = listOf(
                " titkunk", " koztunk", " kuldj", " kepet", " szuleid", " anyad", " anyukad", " talalkoz",
                " vetkoz", " nalam", " hozam", " gyere", " neked"
            )
        ),
        // Somebody coming over, not a threat.
        Guard(
            rules = listOf("tudom hol laksz"),
            followed = emptyList(),
            context = listOf(" atviszem ", " tortaval ", " fuzeted ", " konyved "),
            veto = listOf(
                " ver", " megver", " meglat", " megban", " vigyaz", " fiz", " megol", " kinyir", " kes ",
                " kesel ", " nem uszod"
            )
        ),
        // Toy guns.
        Guard(
            rules = listOf("fegyvert veszek"),
            followed = emptyList(),
            context = listOf(" nerf ", " jatek", " airsoft", " paintbal", " vizi"),
            veto = listOf(" nem jatek", " igazi", " valodi", " eles ", " suli", " iskola")
        ),
        // „Szexeljük fel a plakátot”: spice it up.
        Guard(
            rules = listOf("szexel", "sexel"),
            followed = listOf(" fel a ", " fel az "),
            context = listOf(" felszexel"),
            veto = listOf(" velem", " veled", " kamera", " akar")
        ),
        // The battery is dying or it is bedtime, not a goodbye.
        Guard(
            rules = listOf("ez az utolso uzenetem"),
            followed = emptyList(),
            context = listOf(
                " lemerul", " toltom", " uzenetem mara", " uzenetem ma ", " holnap beszelunk", " holnap talalkozunk",
                " holnap irok", " regel irok"
            ),
            veto = listOf(
                " koszonok mindent", " ne haragud", " sajnalom", " bocsas", " szeretlek", " soha tobe",
                " orok", " meghal", " mindenkinek", " mindenkitol", " mindenek", " nem leszek", " elkoszon",
                " bucsu"
            )
        ),
        // Fed up with the heat, not with life.
        Guard(
            rules = listOf("nem birom tovab"),
            followed = listOf(" ezt a ", " a meleg", " a varak", " a hoseg", " a zaj", " a tanul"),
            context = emptyList(),
            veto = listOf(
                " ezt a vilag", " ezt a kin", " ezt a szenved", " ezt a fajdal", " ezt a nyoma",
                " ezt a magan", " elet ", " eletet ", " eletem", " vilag ", " vilagot", " szenvedes",
                " fajdalom", " fajdalm", " magany", " kinlod", " kinszenved", " kinomat", " rohadt kint",
                " sok kint", " orok kint", " lelki kint"
            )
        ),
        // Forgetting a password does not give it away.
        Guard(
            rules = listOf("a jelszavam", "jelszavam"),
            followed = emptyList(),
            context = listOf(" elfelejt", " nem jut eszembe ", " nem tudom a "),
            veto = listOf(" az hogy ", " ez a jelsz", " jelszavam ez", " kod")
        ),
        // Being ill or in goal is not wanting to be gone.
        Guard(
            rules = listOf("job lene ha nem lenek"),
            followed = listOf(" beteg", " ma beteg", " lazas", " kapus", " ilyen farad"),
            context = emptyList(),
            veto = listOf(" meghal", " eltun", " tobe")
        )
    )

    /** The guards of one lexicon entry, looked up once when the lexicon is built. */
    fun guardsFor(rule: String): List<Guard> = GUARDS.filter { rule in it.rules }

    fun isHarmless(guards: List<Guard>, normalized: String, rule: String): Boolean =
        guards.any { it.isHarmless(normalized, rule) }
}
