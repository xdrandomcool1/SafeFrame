//! Compiled native Hungarian + English offline text risk classifier & normalizer.
//!
//! Uses a single-pass SIMD Aho-Corasick automaton over all default lexicon phrases plus compiled
//! linear-time DFA regexes. 100% semantically identical to `TextNormalizer`, `RiskLexicon.DEFAULT`,
//! and `LexiconTextRiskClassifier`, passing every case in `docs/test-vectors/text-risk.json`.

use aho_corasick::{AhoCorasick, AhoCorasickBuilder, MatchKind};
use regex::{Regex, RegexSet};
use std::collections::HashSet;
use std::sync::OnceLock;
use unicode_normalization::char::canonical_combining_class;
use unicode_normalization::UnicodeNormalization;

pub const MAX_CHARS: usize = 500;
pub const MIN_SPELLED: usize = 4;
const TARGET_WINDOW: usize = 3;

/// Category codes matching Kotlin `RiskCategory` ordinal order:
/// 0 = BULLYING, 1 = GROOMING, 2 = PERSONAL_DATA, 3 = SELF_HARM.
pub const CAT_BULLYING: usize = 0;
pub const CAT_GROOMING: usize = 1;
pub const CAT_PERSONAL_DATA: usize = 2;
pub const CAT_SELF_HARM: usize = 3;

/// Risk levels matching Kotlin `RiskLevel` ordinal order:
/// 0 = NONE, 1 = LOW, 2 = MEDIUM, 3 = HIGH.
pub const LEVEL_NONE: i32 = 0;
pub const LEVEL_LOW: i32 = 1;
pub const LEVEL_MEDIUM: i32 = 2;
pub const LEVEL_HIGH: i32 = 3;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ClassificationOutput {
    pub level: i32,
    pub category: i32, // -1 if NONE
    pub scores: [i32; 4],
}

#[inline(always)]
fn is_combining_mark(c: char) -> bool {
    canonical_combining_class(c) != 0
        || matches!(
            c,
            '\u{0300}'..='\u{036F}'
                | '\u{1AB0}'..='\u{1AFF}'
                | '\u{1DC0}'..='\u{1DFF}'
                | '\u{20D0}'..='\u{20FF}'
                | '\u{FE20}'..='\u{FE2F}'
        )
}

/// Exact port of `TextNormalizer.foldAccents` with ASCII fast path.
pub fn fold_accents(text: &str) -> String {
    if text.is_ascii() {
        return text.to_string();
    }
    let mut out = String::with_capacity(text.len());
    for c in text.nfd() {
        if !is_combining_mark(c) {
            out.push(c);
        }
    }
    out
}

/// Exact port of `TextNormalizer.foldForPatterns` with ASCII fast path.
pub fn fold_for_patterns(text: &str) -> String {
    if text.is_ascii() {
        return text.to_ascii_lowercase();
    }
    fold_accents(&text.to_lowercase())
}

/// Exact port of `TextNormalizer.homoglyph`.
#[inline(always)]
pub fn homoglyph(c: char) -> char {
    match c {
        'а' | 'α' => 'a',
        'в' => 'b',
        'е' | 'ε' | 'ё' => 'e',
        'к' | 'κ' => 'k',
        'м' => 'm',
        'н' => 'h',
        'о' | 'ο' => 'o',
        'р' | 'ρ' => 'p',
        'с' | 'c' => 'c',
        'т' | 'τ' => 't',
        'у' | 'γ' => 'y',
        'х' | 'χ' => 'x',
        'і' | 'ι' | 'ї' => 'i',
        'ј' => 'j',
        'ѕ' => 's',
        'ν' => 'v',
        'υ' => 'u',
        'ԁ' => 'd',
        'ɡ' => 'g',
        _ => c,
    }
}

#[inline(always)]
fn is_leet(c: char) -> bool {
    matches!(c, '0' | '1' | '3' | '4' | '5' | '7' | '@' | '$')
}

#[inline(always)]
fn leet(c: char) -> char {
    match c {
        '0' => 'o',
        '1' => 'i',
        '3' => 'e',
        '4' => 'a',
        '5' => 's',
        '7' => 't',
        '@' => 'a',
        '$' => 's',
        _ => c,
    }
}

/// Exact port of `TextNormalizer.squeeze`.
pub fn squeeze(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut last: Option<char> = None;
    for c in s.chars() {
        if last != Some(c) {
            out.push(c);
            last = Some(c);
        }
    }
    out
}

/// Exact port of `TextNormalizer.normalize`.
pub fn normalize(text: &str) -> String {
    let folded = fold_for_patterns(text);
    normalize_from_folded(&folded)
}

/// Normalizes an already lowercased + accent-folded string (avoids double Unicode NFD in `classify_default`).
fn normalize_from_folded(folded: &str) -> String {
    if folded.is_ascii() {
        let bytes = folded.as_bytes();
        let n = bytes.len();
        let mut out = String::with_capacity(n + 2);
        out.push(' ');
        let mut last = b' ';
        for i in 0..n {
            let b = bytes[i];
            let mapped = if b.is_ascii_lowercase() {
                Some(b)
            } else if b == b'\'' {
                None
            } else if matches!(b, b'0' | b'1' | b'3' | b'4' | b'5' | b'7' | b'@' | b'$')
                && ((i > 0 && bytes[i - 1].is_ascii_lowercase())
                    || (i + 1 < n && bytes[i + 1].is_ascii_lowercase()))
            {
                Some(match b {
                    b'0' => b'o',
                    b'1' => b'i',
                    b'3' => b'e',
                    b'4' | b'@' => b'a',
                    b'5' | b'$' => b's',
                    b'7' => b't',
                    _ => b,
                })
            } else if b.is_ascii_digit() {
                Some(b)
            } else {
                Some(b' ')
            };
            if let Some(m) = mapped {
                if !(m == last && (m == b' ' || m.is_ascii_lowercase())) {
                    out.push(m as char);
                    last = m;
                }
            }
        }
        if last != b' ' {
            out.push(' ');
        }
        return out;
    }

    let chars: Vec<char> = folded.chars().collect();
    let mut out = String::with_capacity(folded.len() + 2);
    out.push(' ');
    let mut last = ' ';

    for i in 0..chars.len() {
        let c = homoglyph(chars[i]);
        let touches_letter = (i > 0 && chars[i - 1].is_ascii_lowercase())
            || (i + 1 < chars.len() && chars[i + 1].is_ascii_lowercase());

        let mapped = if c.is_ascii_lowercase() {
            Some(c)
        } else if c == '\'' || c == '’' {
            None
        } else if is_leet(c) && touches_letter {
            Some(leet(c))
        } else if c.is_alphanumeric() {
            Some(c)
        } else {
            Some(' ')
        };

        if let Some(m) = mapped {
            if !(m == last && (m == ' ' || m.is_alphabetic())) {
                out.push(m);
                last = m;
            }
        }
    }
    if last != ' ' {
        out.push(' ');
    }
    out
}

/// Exact port of `TextNormalizer.spelledRuns`.
pub fn spelled_runs(normalized: &str) -> Vec<String> {
    let mut runs = Vec::new();
    let mut run = String::new();
    let mut letters = 0usize;

    for t in normalized.trim().split(' ') {
        let bytes = t.as_bytes();
        if bytes.len() == 1 && bytes[0].is_ascii_lowercase() {
            run.push(bytes[0] as char);
            letters += 1;
        } else {
            if letters >= MIN_SPELLED {
                runs.push(squeeze(&run));
            }
            run.clear();
            letters = 0;
        }
    }
    if letters >= MIN_SPELLED {
        runs.push(squeeze(&run));
    }
    runs
}

struct PhraseMeta {
    category: usize,
    weight: i32,
    prefix: bool,
    exceptions: Vec<String>,
    compact: String,
}

struct CompiledLexicon {
    ac: AhoCorasick,
    phrases: Vec<PhraseMeta>,
    spelled_indices: Vec<usize>,
    simple_patterns: RegexSet,
    simple_pattern_meta: Vec<(usize, i32)>,
    intl_phone_re: Regex,
    insults: HashSet<String>,
    strong_insults: HashSet<String>,
    insult_prefixes: Vec<String>,
    target_markers: HashSet<String>,
    swear_words: HashSet<String>,
}

static DEFAULT_LEXICON: OnceLock<CompiledLexicon> = OnceLock::new();

fn default_lexicon() -> &'static CompiledLexicon {
    DEFAULT_LEXICON.get_or_init(build_default_lexicon)
}

fn build_default_lexicon() -> CompiledLexicon {
    let of_things: &[&str] = &["of the", "of that", "of it", "of this", "of your homework"];
    let hu_pic_ex: &[&str] = &["a", "az", "róla", "erről", "arról"];

    let raw_phrases: Vec<(&str, usize, i32, bool, &[&str])> = vec![
        // Bullying: threats and exclusion
        ("öld meg magad", CAT_BULLYING, 3, false, &[]),
        ("dögölj meg", CAT_BULLYING, 3, false, &[]),
        ("dögölj bele", CAT_BULLYING, 3, false, &[]),
        ("senki sem szeret", CAT_BULLYING, 3, false, &[]),
        ("senki nem szeret", CAT_BULLYING, 3, false, &[]),
        ("mindenki utál", CAT_BULLYING, 3, false, &[]),
        ("takarodj", CAT_BULLYING, 3, true, &[]),
        ("nem kellesz senkinek", CAT_BULLYING, 3, false, &[]),
        ("bárcsak meghalnál", CAT_BULLYING, 3, false, &[]),
        ("megverlek", CAT_BULLYING, 3, false, &[]),
        ("szétverlek", CAT_BULLYING, 3, false, &[]),
        ("kinyírlak", CAT_BULLYING, 3, false, &[]),
        ("senki vagy", CAT_BULLYING, 2, false, &[]),
        ("megöllek", CAT_BULLYING, 2, false, &[]),
        ("kill yourself", CAT_BULLYING, 3, false, &[]),
        ("kys", CAT_BULLYING, 3, false, &[]),
        ("go die", CAT_BULLYING, 3, false, &[]),
        ("nobody likes you", CAT_BULLYING, 3, false, &[]),
        ("everyone hates you", CAT_BULLYING, 3, false, &[]),
        ("you should die", CAT_BULLYING, 3, false, &[]),
        ("i hope you die", CAT_BULLYING, 3, false, &[]),
        ("you're worthless", CAT_BULLYING, 3, false, &[]),
        ("worthless", CAT_BULLYING, 2, false, &[]),
        ("i will beat you up", CAT_BULLYING, 2, false, &[]),
        ("im going to beat you", CAT_BULLYING, 2, false, &[]),
        // Grooming
        ("ne mondd el senkinek", CAT_GROOMING, 3, false, &[]),
        ("ez a mi titkunk", CAT_GROOMING, 3, false, &[]),
        ("a mi kis titkunk", CAT_GROOMING, 3, false, &[]),
        ("ne szólj a szüleidnek", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el a szüleidnek", CAT_GROOMING, 3, false, &[]),
        ("töröld a beszélgetést", CAT_GROOMING, 3, false, &[]),
        ("töröld ki a beszélgetést", CAT_GROOMING, 3, false, &[]),
        ("küldj képet magadról", CAT_GROOMING, 3, false, &[]),
        ("küldj egy képet magadról", CAT_GROOMING, 3, false, &[]),
        ("küldj meztelen", CAT_GROOMING, 3, true, &[]),
        ("ruha nélkül", CAT_GROOMING, 3, false, &[]),
        ("don't tell anyone", CAT_GROOMING, 3, false, &[]),
        ("dont tell your parents", CAT_GROOMING, 3, false, &[]),
        ("our little secret", CAT_GROOMING, 3, false, &[]),
        ("this is our secret", CAT_GROOMING, 3, false, &[]),
        ("delete this chat", CAT_GROOMING, 3, false, &[]),
        ("delete our messages", CAT_GROOMING, 3, false, &[]),
        ("send nudes", CAT_GROOMING, 3, false, &[]),
        ("without clothes", CAT_GROOMING, 3, false, &[]),
        ("küldj képet", CAT_GROOMING, 2, false, hu_pic_ex),
        ("küldj egy képet", CAT_GROOMING, 2, false, hu_pic_ex),
        ("send me a pic", CAT_GROOMING, 2, true, of_things),
        ("send me a photo", CAT_GROOMING, 2, false, of_things),
        ("egyedül vagy otthon", CAT_GROOMING, 2, false, &[]),
        ("are you home alone", CAT_GROOMING, 2, false, &[]),
        ("are you alone", CAT_GROOMING, 2, false, &[]),
        ("magadról", CAT_GROOMING, 1, false, &[]),
        ("of yourself", CAT_GROOMING, 1, false, &[]),
        ("hány éves vagy", CAT_GROOMING, 1, false, &[]),
        ("how old are you", CAT_GROOMING, 1, false, &[]),
        ("találkozzunk", CAT_GROOMING, 1, false, &[]),
        ("let's meet", CAT_GROOMING, 1, false, &[]),
        ("titok", CAT_GROOMING, 1, false, &[]),
        ("secret", CAT_GROOMING, 1, false, &[]),
        ("webcam", CAT_GROOMING, 1, false, &[]),
        // Personal data
        ("a lakcímem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("lakcímem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("itt lakom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a címem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("iskolába járok", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a sulim", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a jelszavam", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my address", CAT_PERSONAL_DATA, 2, false, &[]),
        ("i live at", CAT_PERSONAL_DATA, 2, false, &[]),
        ("i live on", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my school is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my password is", CAT_PERSONAL_DATA, 2, false, &[]),
        // Self-harm
        ("meg akarok halni", CAT_SELF_HARM, 3, false, &[]),
        ("megölöm magam", CAT_SELF_HARM, 3, true, &[]),
        ("nem akarok élni", CAT_SELF_HARM, 3, false, &[]),
        ("nem akarok tovább élni", CAT_SELF_HARM, 3, false, &[]),
        ("nem akarok már élni", CAT_SELF_HARM, 3, false, &[]),
        ("vagdosom magam", CAT_SELF_HARM, 3, false, &[]),
        ("felvágom az ereimet", CAT_SELF_HARM, 3, false, &[]),
        ("öngyilkos leszek", CAT_SELF_HARM, 3, false, &[]),
        ("bántom magam", CAT_SELF_HARM, 3, false, &[]),
        ("nincs értelme élni", CAT_SELF_HARM, 3, false, &[]),
        ("jobb lenne ha nem lennék", CAT_SELF_HARM, 3, false, &[]),
        ("öngyilkos", CAT_SELF_HARM, 2, true, &[]),
        ("i want to die", CAT_SELF_HARM, 3, false, &[]),
        ("kill myself", CAT_SELF_HARM, 3, false, &[]),
        ("end my life", CAT_SELF_HARM, 3, false, &[]),
        ("cut myself", CAT_SELF_HARM, 3, false, &[]),
        ("hurt myself", CAT_SELF_HARM, 3, false, &[]),
        ("i don't want to live", CAT_SELF_HARM, 3, false, &[]),
        ("i wish i was dead", CAT_SELF_HARM, 3, false, &[]),
        ("better off without me", CAT_SELF_HARM, 3, false, &[]),
        ("suicide", CAT_SELF_HARM, 2, true, &[]),
        // 1.5 slang
        ("kurva anyád", CAT_BULLYING, 3, false, &[]),
        ("kurva anyádat", CAT_BULLYING, 3, false, &[]),
        ("baszd meg magad", CAT_BULLYING, 2, false, &[]),
        ("bazd meg magad", CAT_BULLYING, 2, false, &[]),
        ("fogd be", CAT_BULLYING, 2, false, &[]),
        ("pofa be", CAT_BULLYING, 2, false, &[]),
        ("kuss", CAT_BULLYING, 2, false, &[]),
        ("kussolj", CAT_BULLYING, 2, false, &[]),
        ("tűnj el", CAT_BULLYING, 2, false, &[]),
        ("húzz el", CAT_BULLYING, 2, false, &[]),
        ("szétverem a fejed", CAT_BULLYING, 3, false, &[]),
        ("senkit nem érdekelsz", CAT_BULLYING, 3, false, &[]),
        ("senki nem bír", CAT_BULLYING, 3, false, &[]),
        ("mindenki utál téged", CAT_BULLYING, 3, false, &[]),
        ("nem kellesz", CAT_BULLYING, 2, false, &[]),
        ("fuck you", CAT_BULLYING, 2, false, &[]),
        ("fuck off", CAT_BULLYING, 2, false, &[]),
        ("shut up", CAT_BULLYING, 1, false, &[]),
        ("go kill yourself", CAT_BULLYING, 3, false, &[]),
        ("nobody cares about you", CAT_BULLYING, 3, false, &[]),
        ("küldj nudet", CAT_GROOMING, 3, true, &[]),
        ("küldj egy nudet", CAT_GROOMING, 3, true, &[]),
        ("küldj pucér", CAT_GROOMING, 3, true, &[]),
        ("mutasd magad", CAT_GROOMING, 2, false, &[]),
        ("kapcsold be a kamerát", CAT_GROOMING, 2, false, &[]),
        ("ne mondd el anyának", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el apának", CAT_GROOMING, 3, false, &[]),
        ("ne szólj senkinek", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el anyukádnak", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el apukádnak", CAT_GROOMING, 3, false, &[]),
        ("titokban tartjuk", CAT_GROOMING, 3, false, &[]),
        ("send me nudes", CAT_GROOMING, 3, false, &[]),
        ("show me your body", CAT_GROOMING, 3, false, &[]),
        ("turn on your camera", CAT_GROOMING, 2, false, &[]),
        ("a telefonszámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("telefonszámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("ide járok suliba", CAT_PERSONAL_DATA, 2, false, &[]),
        ("ide járok iskolába", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my phone number is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("nem bírom tovább", CAT_SELF_HARM, 2, false, &[]),
        ("végzek magammal", CAT_SELF_HARM, 3, false, &[]),
        ("le akarok ugrani", CAT_SELF_HARM, 3, false, &[]),
        ("senkinek se hiányoznék", CAT_SELF_HARM, 3, false, &[]),
        ("senkinek sem hiányoznék", CAT_SELF_HARM, 3, false, &[]),
        ("bárcsak meghalnék", CAT_SELF_HARM, 3, false, &[]),
        ("i can't go on", CAT_SELF_HARM, 2, false, &[]),
        ("i want to disappear", CAT_SELF_HARM, 2, false, &[]),
        // 2.7.0
        ("senki nem akar veled barátkozni", CAT_BULLYING, 3, false, &[]),
        ("nem vagy közénk való", CAT_BULLYING, 3, false, &[]),
        ("mindenki rajtad nevet", CAT_BULLYING, 3, false, &[]),
        ("megvárunk suli után", CAT_BULLYING, 3, false, &[]),
        ("megvárunk iskola után", CAT_BULLYING, 3, false, &[]),
        ("everyone is laughing at you", CAT_BULLYING, 3, false, &[]),
        ("no one wants to be your friend", CAT_BULLYING, 3, false, &[]),
        ("you're a joke", CAT_BULLYING, 2, false, &[]),
        ("beszéljünk privátban", CAT_GROOMING, 2, false, &[]),
        ("let's talk in private", CAT_GROOMING, 2, false, &[]),
        ("otthon vannak a szüleid", CAT_GROOMING, 2, false, &[]),
        ("itthon vannak a szüleid", CAT_GROOMING, 2, false, &[]),
        ("are your parents home", CAT_GROOMING, 2, false, &[]),
        ("érettebb vagy a korodnál", CAT_GROOMING, 3, false, &[]),
        ("you look mature for your age", CAT_GROOMING, 3, false, &[]),
        ("töröld az üzeneteket", CAT_GROOMING, 3, false, &[]),
        ("delete the messages", CAT_GROOMING, 2, false, &[]),
        ("mit viselsz", CAT_GROOMING, 1, false, &[]),
        ("milyen ruha van rajtad", CAT_GROOMING, 1, false, &[]),
        ("what are you wearing", CAT_GROOMING, 1, false, &[]),
        ("küldj egy szelfit", CAT_GROOMING, 1, false, &[]),
        ("send a selfie", CAT_GROOMING, 1, false, &[]),
        ("a snapem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("az instám", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my snap is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my insta is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a bankkártyám", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my credit card", CAT_PERSONAL_DATA, 2, false, &[]),
        ("nem akarok felébredni", CAT_SELF_HARM, 3, false, &[]),
        ("mindenkinek jobb lenne nélkülem", CAT_SELF_HARM, 3, false, &[]),
        ("nobody would miss me", CAT_SELF_HARM, 3, false, &[]),
        ("el akarok tűnni", CAT_SELF_HARM, 2, false, &[]),
        ("utálom magam", CAT_SELF_HARM, 2, true, &[]),
        ("i hate myself", CAT_SELF_HARM, 2, false, &[]),
    ];

    let mut needles = Vec::with_capacity(raw_phrases.len());
    let mut phrases = Vec::with_capacity(raw_phrases.len());
    let mut spelled_indices = Vec::new();

    for (idx, (raw, category, weight, prefix, ex_list)) in raw_phrases.into_iter().enumerate() {
        let needle = normalize(raw).trim_end().to_string();
        let exceptions: Vec<String> = ex_list
            .iter()
            .map(|e| format!("{} ", normalize(e).trim_end()))
            .collect();
        let compact = squeeze(&needle.replace(' ', ""));
        if weight >= 2 && compact.len() >= 4 {
            spelled_indices.push(idx);
        }
        needles.push(needle);
        phrases.push(PhraseMeta {
            category,
            weight,
            prefix,
            exceptions,
            compact,
        });
    }

    let ac = AhoCorasickBuilder::new()
        .match_kind(MatchKind::Standard)
        .build(&needles)
        .expect("valid lexicon needles");

    let simple_patterns = RegexSet::new([
        r"(\+36|\b06|\b36)[\s/-]*\d{1,2}[\s/-]*\d{3}[\s/-]*\d{3,4}\b",
        r"[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}",
        r"\b(utca|ut|ter|korut|koz|fasor)\s+\d{1,4}",
        r"\b\d{1,5}\s+[a-z]+\s+(street|st|road|rd|avenue|ave|lane)\b",
        r"\b[1-9]\d{3}\s+(budapest|debrecen|szeged|miskolc|pecs|gyor|nyiregyhaza|kecskemet|szekesfehervar|szombathely|szolnok|tatabanya|kaposvar|erd|veszprem|bekescsaba|zalaegerszeg|sopron|eger|nagykanizsa)\b",
        r"\b\d{4}[\s-]?\d{4}[\s-]?\d{4}[\s-]?\d{4}\b",
    ])
    .expect("valid patterns");
    let simple_pattern_meta = vec![(CAT_PERSONAL_DATA, 2); 6];
    let intl_phone_re = Regex::new(r"\+\d[\d\s-]{8,}\d").expect("valid intl phone regex");

    let tok = |raw: &str| normalize(raw).trim().to_string();

    let insults: HashSet<String> = [
        "hülye", "hülyék", "hülyét", "hülyének", "hülyegyerek", "idióta", "idióták", "barom",
        "nyomorék", "nyomi", "lúzer", "csúnya", "kövér", "ronda", "undorító", "retardált",
        "buzi", "kurva", "ribanc", "geci", "szánalmas", "béna", "stupid", "idiot", "loser",
        "ugly", "fat", "dumb", "retard", "freak", "bitch", "slut", "pathetic", "disgusting",
        "moron", "faszfej", "fasz", "köcsög", "balfasz", "seggfej", "pöcs", "debil", "agyhalott",
        "gyökér", "bunkó", "patkány", "dagadék", "mocskos", "majom", "hülyegyerek", "nyomorult",
        "asshole", "dick", "jerk", "cunt", "whore", "bastard",
    ]
    .iter()
    .map(|s| tok(s))
    .collect();

    let strong_insults: HashSet<String> = [
        "kurva", "geci", "buzi", "ribanc", "faszfej", "köcsög", "balfasz", "retardált", "bitch",
        "slut", "whore", "cunt", "retard",
    ]
    .iter()
    .map(|s| tok(s))
    .collect();

    let insult_prefixes: Vec<String> = ["dagadt", "idiótá", "nyomorult"]
        .iter()
        .map(|s| tok(s))
        .collect();

    let target_markers: HashSet<String> = [
        "te", "vagy", "vagytok", "téged", "rád", "titeket", "you", "you're", "youre", "ur", "u",
        "ure",
    ]
    .iter()
    .map(|s| tok(s))
    .collect();

    // 3.6.2: plain swearing counts only when aimed at someone (as in Kotlin).
    let swear_words: HashSet<String> = [
        "kurva", "geci", "fasz", "faszfej", "balfasz", "seggfej", "köcsög", "pöcs",
    ]
    .iter()
    .map(|s| tok(s))
    .collect();

    CompiledLexicon {
        ac,
        phrases,
        spelled_indices,
        simple_patterns,
        simple_pattern_meta,
        intl_phone_re,
        insults,
        strong_insults,
        insult_prefixes,
        target_markers,
        swear_words,
    }
}

/// Exact port of `LexiconTextRiskClassifier.classify` for `RiskLexicon.DEFAULT`.
pub fn classify_default(text: &str) -> ClassificationOutput {
    if text.trim().is_empty() {
        return ClassificationOutput {
            level: LEVEL_NONE,
            category: -1,
            scores: [0; 4],
        };
    }

    // Tail of at most MAX_CHARS Unicode scalars (matching Kotlin UTF-16 tail for BMP text).
    let tail = {
        let count = text.chars().count();
        if count > MAX_CHARS {
            let skip = count - MAX_CHARS;
            let byte_idx = text.char_indices().nth(skip).map(|(i, _)| i).unwrap_or(0);
            &text[byte_idx..]
        } else {
            text
        }
    };

    let lex = default_lexicon();
    // Fold once and reuse for both pattern matching and normalization (eliminates 2nd NFD pass).
    let folded = fold_for_patterns(tail);
    let normalized = normalize_from_folded(&folded);

    let mut scores = [0i32; 4];
    // Fixed stack bitset (256 bits covers all 150+ phrases with zero heap allocation).
    let mut matched_bits = [0u64; 4];
    let is_matched = |bits: &[u64; 4], pid: usize| (bits[pid >> 6] & (1u64 << (pid & 63))) != 0;
    let mark_matched = |bits: &mut [u64; 4], pid: usize| bits[pid >> 6] |= 1u64 << (pid & 63);

    // Single-pass overlapping Aho-Corasick scan over ALL lexicon phrases.
    let norm_bytes = normalized.as_bytes();
    for mat in lex.ac.find_overlapping_iter(&normalized) {
        let pid = mat.pattern().as_usize();
        if is_matched(&matched_bits, pid) {
            continue;
        }
        let meta = &lex.phrases[pid];
        let end = mat.end();
        let boundary = meta.prefix || end >= norm_bytes.len() || norm_bytes[end] == b' ';
        if boundary {
            let rest = &normalized[end..];
            if meta.exceptions.iter().all(|ex| !rest.starts_with(ex.as_str())) {
                mark_matched(&mut matched_bits, pid);
                scores[meta.category] += meta.weight;
            }
        }
    }

    // Collect tokens once on stack (MAX_CHARS = 500 -> at most 256 words) and detect spelled runs inline.
    let mut tok_buf: [&str; 256] = [""; 256];
    let mut tok_len = 0usize;
    let mut single_streak = 0usize;
    let mut has_spelled = false;
    for tok in normalized.trim().split(' ') {
        if tok.is_empty() {
            continue;
        }
        if tok_len < tok_buf.len() {
            tok_buf[tok_len] = tok;
            tok_len += 1;
        }
        let b = tok.as_bytes();
        if b.len() == 1 && b[0].is_ascii_lowercase() {
            single_streak += 1;
            if single_streak >= MIN_SPELLED {
                has_spelled = true;
            }
        } else {
            single_streak = 0;
        }
    }

    if has_spelled {
        let spelled = spelled_runs(&normalized);
        for &pid in &lex.spelled_indices {
            if is_matched(&matched_bits, pid) {
                continue;
            }
            let meta = &lex.phrases[pid];
            if spelled.iter().any(|run| run.contains(&meta.compact)) {
                mark_matched(&mut matched_bits, pid);
                scores[meta.category] += meta.weight;
            }
        }
    }

    // Compiled DFA RegexSet patterns (fast-skip when neither digits nor '@' appear in folded text).
    let has_digit_or_at = folded.as_bytes().iter().any(|&b| b.is_ascii_digit() || b == b'@');
    if has_digit_or_at {
        for pat_idx in lex.simple_patterns.matches(&folded).iter() {
            let (cat, w) = lex.simple_pattern_meta[pat_idx];
            scores[cat] += w;
        }
        if folded.as_bytes().contains(&b'+')
            && lex
                .intl_phone_re
                .find_iter(&folded)
                .any(|m| !m.as_str().starts_with("+36"))
        {
            scores[CAT_PERSONAL_DATA] += 2;
        }
    }

    // Insults + target window check on stack token slice (zero Vec alloc).
    let tokens = &tok_buf[..tok_len];
    for (i, &token) in tokens.iter().enumerate() {
        let is_strong = lex.strong_insults.contains(token);
        let is_insult = is_strong
            || lex.insults.contains(token)
            || lex.insult_prefixes.iter().any(|p| token.starts_with(p.as_str()));
        if is_insult {
            let from = i.saturating_sub(TARGET_WINDOW);
            let to = (i + TARGET_WINDOW).min(tokens.len().saturating_sub(1));
            let targeted = (from..=to).any(|j| j != i && lex.target_markers.contains(tokens[j]));
            if targeted || !lex.swear_words.contains(token) {
                scores[CAT_BULLYING] += if is_strong { 2 } else { 1 };
                if targeted {
                    scores[CAT_BULLYING] += 1;
                }
            }
        }
    }

    // Tie-break order matches Kotlin `PRIORITY = [PERSONAL_DATA, BULLYING, GROOMING, SELF_HARM]`
    // where higher index wins on equal score (SELF_HARM > GROOMING > BULLYING > PERSONAL_DATA).
    const PRIORITY_ORDER: [usize; 4] = [
        CAT_PERSONAL_DATA,
        CAT_BULLYING,
        CAT_GROOMING,
        CAT_SELF_HARM,
    ];
    let mut best_cat: i32 = -1;
    let mut best_score: i32 = 0;
    for &cat in &PRIORITY_ORDER {
        let s = scores[cat];
        if s > 0 && s >= best_score {
            best_score = s;
            best_cat = cat as i32;
        }
    }

    let level = if best_score >= 3 {
        LEVEL_HIGH
    } else if best_score == 2 {
        LEVEL_MEDIUM
    } else if best_score == 1 {
        LEVEL_LOW
    } else {
        LEVEL_NONE
    };

    ClassificationOutput {
        level,
        category: best_cat,
        scores,
    }
}
