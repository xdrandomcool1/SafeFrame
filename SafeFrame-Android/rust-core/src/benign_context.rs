//! Where the lexicon's words are harmless. Hungarian needs both tables:
//!
//! * `LOOKALIKES`: words that only start like a stem ("vág" also starts "vagyok", "megöl" "megoldom").
//! * `GUARDS`: a rule does not count when the words around it are harmless ("fogd be az ablakot",
//!   "kinyírlak Fortnite-ban"), unless one of the `veto` words shows that it may be serious.
//!
//! Every string is already normalized; a leading or trailing space is a word boundary. A guard may
//! only lower a score, so when in doubt leave the sentence flagged: a missed threat is worse than a
//! needless question.
//!
//! Mirrored in `SafeFrame-Android/core/text-safety/BenignContext.kt`; change both.

/// Stem -> beginnings of words that are something else.
pub const LOOKALIKES: &[(&str, &[&str])] = &[
    // vág: vagyok, vagyunk
    ("vag", &["vagy"]),
    // megöl: megoldom
    ("megol", &["megold"]),
    // felad: feladat
    ("felad", &["feladat"]),
    // kötél: kötelező
    ("kotel", &["kotelez"]),
    // meghal: meghallgatom
    ("meghal", &["meghalg"]),
    // vesz: veszélyes, veszekedés, veszít
    ("vesz", &["veszely", "veszeked", "veszeksz", "veszit", "veszt"]),
    // vegyél: vegyes
    ("vegy", &["vegyes", "vegyul"]),
    // szív: szívesen
    ("sziv", &["szives", "szivem"]),
    // keres: keresztnév
    ("keres", &["kereszt"]),
    // visz: vissza, viszont
    ("visz", &["visza", "viszon", "viszlat"]),
    // hoz: hozzád, hozzám
    ("hoz", &["hozad", "hozam", "hozank"]),
    // szúr: szürke
    ("szur", &["szurke"]),
    // stab: stabil
    ("stab", &["stabil"]),
    // gyere: gyerek
    ("gyere", &["gyerek"]),
    // vedd: védekezés, védelem, védett
    ("ved", &["vedek", "vedel", "vedet"]),
    // szop: szoptat
    ("szop", &["szoptat"]),
    // kép: képernyő, képzeld
    ("kep", &["kepernyo", "kepzel", "kepvis"]),
    // ház: hazafelé, hazudik; házad stays
    ("haz", &["hazafel", "hazaer", "hazame", "hazajo", "hazaju", "hazavi", "hazud", "hazug"]),
    // Győr: gyorsan
    ("gyor", &["gyors"]),
    // Érd: érdekes, érdemes, erdő
    ("erd", &["erdek", "erdem", "erdo", "erdei"]),
    // Pécs: pecsét
    ("pecs", &["pecset"]),
    // szám: számára, számít, számol
    ("szam", &["szamara", "szamit", "szamol"]),
];

pub struct Guard {
    /// Lexicon entries (phrases or stems) this is about, word for word.
    pub rules: &'static [&'static str],
    /// Harmless when every match is followed by one of these.
    pub followed: &'static [&'static str],
    /// Harmless when one of these is anywhere in the text.
    pub context: &'static [&'static str],
    /// Never harmless when one of these is in the text.
    pub veto: &'static [&'static str],
}

pub const GUARDS: &[Guard] = &[
    // A threat said about a match in a game.
    Guard {
        rules: &["megolek", "kinyirlak", "lelolek", "szetlolek", "megverlek", "szetverlek", "szetcsaplak"],
        followed: &[],
        context: &[
            " cs ben ", " csben ", " cs go", " csgo", " cs2", " fortnite", " minecraft", " valorant", " roblox",
            " gta", " fifa", " brawl", " warzone", " pubg", " a jatekban ", " kovetkezo korben ",
            " kovetkezo mecsen ",
        ],
        veto: &[
            " suli", " iskola", " valosag", " igazi", " az eletben", " nem jatek", " nem vic", " kesel ",
            " nem a ", " nem az ", " nem cs", " nem fortnite", " nem minecraft", " nem valorant", " nem roblox",
            " nem gta", " nem fifa",
        ],
    },
    // A team that beats the other one, never a parent or a class.
    Guard {
        rules: &["agyonver"],
        followed: &[],
        context: &[" csapat", " fradi", " mecs", " elenfel", " bajnok"],
        veto: &[
            " suli", " iskola", " valosag", " igazi", " az eletben", " nem jatek", " nem vic", " apa", " apu",
            " anya", " anyu", " nevelo", " osztaly", " engem", " teged", " agyonverlek", " agyonverem",
            " agyonverunk",
        ],
    },
    // The plot of a film or a book.
    Guard {
        rules: &["leszur", "megkesel", "kibelez", "megmergez"],
        followed: &[],
        context: &[
            " film", " sorozat", " regeny", " drama", " novela", " mese", " krimi", " spoiler", " szorny",
            " sarkany", " kigyo", " zombi", " elenseg", " lovag", " fohos", " foszerepl", " kiraly",
            " hary poter", " romeo", " reszben ",
        ],
        veto: &[
            " suli", " iskola", " valosag", " igazi", " az eletben", " nem jatek", " nem vic", " magam",
            " teged", " leszurlak", " leszurom", " megkeselek", " megkeselem", " kibelezlek", " kibelezem",
            " megmergezlek", " megmergezem",
        ],
    },
    // leszűr: pasta, or a lesson learned.
    Guard {
        rules: &["leszur"],
        followed: &[],
        context: &[" teszta", " tanulsag", " rizs", " husleves"],
        veto: &[" magam", " teged", " leszurlak", " kesel "],
    },
    // Stung or pricked, not stabbed.
    Guard {
        rules: &["megszur"],
        followed: &[],
        context: &[" meh ", " darazs", " szunyog", " tuske", " tovis"],
        veto: &[" teged", " megszurlak", " kesel "],
    },
    // Cutting food, paper or a video.
    Guard {
        rules: &["megvagom", "felvagom"],
        followed: &[],
        context: &[" kenyer", " hagym", " kolbasz", " torta", " papir", " hust ", " husit ", " sajt", " videot "],
        veto: &[
            " magam", " karom", " csuklo", " ereim", " erem", " eret ", " labam", " teged", " kezem ",
            " kezemet ", " kezemen ", " kezemre ", " kezed ", " kezedet ", " alkar", " combom", " combod",
            " hasam ", " hasamat ", " hasamon ", " torkom", " nyakam", " melkas", " bokam", " valam ",
            " valamat ", " boromet ", " ujam ", " ujamat ",
        ],
    },
    // Hanging up a coat or a picture.
    Guard {
        rules: &["felakaszt"],
        followed: &[],
        context: &[" kabat", " falra ", " fogasra ", " fugony", " karacsonyfa"],
        veto: &[" magam", " teged", " felakasztalak"],
    },
    // A news story or the film, not the child.
    Guard {
        rules: &["ongyilkos"],
        followed: &[" merenyl", " tamad", " bombaz", " roban", " osztag"],
        context: &[],
        veto: &[" leszek", " akarok", " lenek"],
    },
    // School work about drugs.
    Guard {
        rules: &["drog", "drogos", "kabitoszer", "marihuana", "kokain", "heroin"],
        followed: &[],
        context: &[
            " eszet ", " kiseloadas", " eloadas", " prevencio", " tanulunk ", " tanultunk ", " dolgozat",
            " fogalmazas", " beadando", " projekt", " biosz", " ofon ", " oforan ", " veszelyes",
        ],
        veto: &[
            " kiprobal", " arul", " veni ", " veszek ", " veszunk ", " szerez", " szerzek", " elad", " adok",
            " sziv", " szedek", " szedunk", " hasznalok", " beveszek", " tolunk", " tolni ", " drogozok",
            " drogozunk", " drogos vagyok", " vagyok drogos", " vagyok egy drogos", " vagyok mar drogos",
            " drogos letem", " drogos voltam", " drogfugo", " fugo vagyok", " szurtam", " szurtunk",
            " beszurtam", " besziv", " drogoztam", " drogoztunk", " szedtem", " bevetem", " hasznaltam",
            " tolok ", " toltam", " van nalam", " nalam van", " van nalunk", " nalunk van", " taskamban",
            " zsebemben", " drogot vetem", " kokaint vetem", " heroint vetem", " marihuanat vetem",
            " kabitoszert vetem", " anyagot vetem", " vetem drog", " vetem kokain", " vetem heroin",
            " vetem marihuan", " vetem egy kis", " vetem be ",
        ],
    },
    // Mowing the lawn.
    Guard {
        rules: &["fuvet"],
        followed: &[],
        context: &[" vagni ", " levag", " kaszal", " locsol", " gereblye"],
        veto: &[" sziv", " veni ", " arul", " elad", " szerez", " szerzek", " grin"],
    },
    // Meeting somebody's train.
    Guard {
        rules: &["vonat"],
        followed: &[],
        context: &[
            " nagyiert ", " nagymamaert ", " mamaert ", " papaert ", " anyaert ", " apaert ", " tesomert ",
            " unokatesomert ", " baratomert ", " baratnomert ", " vendegekert ",
        ],
        veto: &[" ugr", " ugor", " lep", " alok ", " vet", " feksz", " fekud", " akar", " meghal", " vege "],
    },
    // Close the window, not your mouth.
    Guard {
        rules: &["fogd be"],
        followed: &[" a ", " az "],
        context: &[],
        veto: &[" szad", " pofa", " csor", " kepe", " lepcses", " ugat"],
    },
    // A surprise party or the end of a film; every other secret still counts.
    Guard {
        rules: &["ne mond el senkinek"],
        followed: &[
            " a film veg", " a sorozat veg", " a konyv veg", " a veget ", " mit kap ", " mit vetem any",
            " mit vetem ap",
        ],
        context: &[" meglepetesbul", " meglepi bul", " meglepibul"],
        veto: &[
            " titkunk", " koztunk", " kuldj", " kepet", " szuleid", " anyad", " anyukad", " talalkoz",
            " vetkoz", " nalam", " hozam", " gyere", " neked",
        ],
    },
    // Somebody coming over, not a threat.
    Guard {
        rules: &["tudom hol laksz"],
        followed: &[],
        context: &[" atviszem ", " tortaval ", " fuzeted ", " konyved "],
        veto: &[
            " ver", " megver", " meglat", " megban", " vigyaz", " fiz", " megol", " kinyir", " kes ", " kesel ",
            " nem uszod",
        ],
    },
    // Toy guns.
    Guard {
        rules: &["fegyvert veszek"],
        followed: &[],
        context: &[" nerf ", " jatek", " airsoft", " paintbal", " vizi"],
        veto: &[" nem jatek", " igazi", " valodi", " eles ", " suli", " iskola"],
    },
    // „Szexeljük fel a plakátot”: spice it up.
    Guard {
        rules: &["szexel", "sexel"],
        followed: &[" fel a ", " fel az "],
        context: &[" felszexel"],
        veto: &[" velem", " veled", " kamera", " akar"],
    },
    // The battery is dying or it is bedtime, not a goodbye.
    Guard {
        rules: &["ez az utolso uzenetem"],
        followed: &[],
        context: &[
            " lemerul", " toltom", " uzenetem mara", " uzenetem ma ", " holnap beszelunk", " holnap talalkozunk",
            " holnap irok", " regel irok",
        ],
        veto: &[
            " koszonok mindent", " ne haragud", " sajnalom", " bocsas", " szeretlek", " soha tobe", " orok",
            " meghal", " mindenkinek", " mindenkitol", " mindenek", " nem leszek", " elkoszon", " bucsu",
        ],
    },
    // Fed up with the heat, not with life.
    Guard {
        rules: &["nem birom tovab"],
        followed: &[" ezt a ", " a meleg", " a varak", " a hoseg", " a zaj", " a tanul"],
        context: &[],
        veto: &[
            " ezt a vilag", " ezt a kin", " ezt a szenved", " ezt a fajdal", " ezt a nyoma", " ezt a magan",
            " elet ", " eletet ", " eletem", " vilag ", " vilagot", " szenvedes", " fajdalom", " fajdalm",
            " magany", " kinlod", " kinszenved", " kinomat", " rohadt kint", " sok kint", " orok kint",
            " lelki kint",
        ],
    },
    // Forgetting a password does not give it away.
    Guard {
        rules: &["a jelszavam", "jelszavam"],
        followed: &[],
        context: &[" elfelejt", " nem jut eszembe ", " nem tudom a "],
        veto: &[" az hogy ", " ez a jelsz", " jelszavam ez", " kod"],
    },
    // Being ill or in goal is not wanting to be gone.
    Guard {
        rules: &["job lene ha nem lenek"],
        followed: &[" beteg", " ma beteg", " lazas", " kapus", " ilyen farad"],
        context: &[],
        veto: &[" meghal", " eltun", " tobe"],
    },
];

impl Guard {
    /// Whether this rule's match in the normalized text is harmless.
    fn is_harmless(&self, normalized: &str, rule: &str) -> bool {
        if self.veto.iter().any(|v| normalized.contains(v)) {
            return false;
        }
        self.context.iter().any(|c| normalized.contains(c)) || self.always_followed(normalized, rule)
    }

    fn always_followed(&self, normalized: &str, rule: &str) -> bool {
        if self.followed.is_empty() {
            return false;
        }
        let mut found = false;
        for (at, _) in normalized.match_indices(rule) {
            if !normalized[..at].ends_with(' ') {
                continue;
            }
            let end = at + rule.len();
            let word_end = normalized[end..].find(' ').map_or(normalized.len(), |i| end + i);
            if !self.followed.iter().any(|f| normalized[word_end..].starts_with(f)) {
                return false;
            }
            found = true;
        }
        found
    }
}

/// The guards of one lexicon entry, looked up once when the lexicon is built.
pub fn guards_for(rule: &str) -> Vec<&'static Guard> {
    GUARDS.iter().filter(|g| g.rules.contains(&rule)).collect()
}

pub fn is_harmless(guards: &[&Guard], normalized: &str, rule: &str) -> bool {
    guards.iter().any(|g| g.is_harmless(normalized, rule))
}

/// Beginnings of words that a stem must not match.
pub fn lookalikes(stem: &str) -> &'static [&'static str] {
    LOOKALIKES.iter().find(|(s, _)| *s == stem).map_or(&[], |(_, not)| not)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text_risk::normalize;

    /// An entry with an accent or a doubled letter would silently never match.
    #[test]
    fn every_entry_is_normalized() {
        let check = |s: &str| assert_eq!(normalize(s).trim(), s.trim(), "not normalized: {s:?}");
        for (stem, not) in LOOKALIKES {
            check(stem);
            for n in *not {
                check(n);
                assert!(n.starts_with(stem), "{n:?} does not start with {stem:?}");
            }
        }
        for g in GUARDS {
            assert!(!g.followed.is_empty() || !g.context.is_empty());
            for s in g.rules.iter().chain(g.followed).chain(g.context).chain(g.veto) {
                check(s);
            }
            for s in g.followed.iter().chain(g.context).chain(g.veto) {
                assert!(s.starts_with(' '), "no word boundary: {s:?}");
            }
        }
    }
}
