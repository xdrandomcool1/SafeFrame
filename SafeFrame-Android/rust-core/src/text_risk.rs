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

struct Stem {
    value: String,
    prefix: bool,
}

impl Stem {
    fn new(raw: &str, prefix: bool) -> Self {
        Self {
            value: normalize(raw).trim().to_string(),
            prefix,
        }
    }

    #[inline(always)]
    fn matches(&self, token: &str) -> bool {
        if self.prefix {
            token.starts_with(self.value.as_str())
        } else {
            token == self.value.as_str()
        }
    }
}

struct DirectStem {
    stem: Stem,
    category: usize,
    weight: i32,
    exclude: Vec<Stem>,
}

struct CoOccurrenceRule {
    group_a: Vec<Stem>,
    group_b: Vec<Stem>,
    category: usize,
    weight: i32,
    window_tokens: usize,
    exclude_context: Vec<Stem>,
}

impl CoOccurrenceRule {
    fn matches(&self, tokens: &[&str]) -> bool {
        if tokens.len() < 2 {
            return false;
        }
        if !self.exclude_context.is_empty()
            && tokens
                .iter()
                .any(|tok| self.exclude_context.iter().any(|ex| ex.matches(tok)))
        {
            return false;
        }
        for (i, &tok) in tokens.iter().enumerate() {
            if self.group_a.iter().any(|s| s.matches(tok)) {
                let from = i.saturating_sub(self.window_tokens);
                let to = (i + self.window_tokens).min(tokens.len().saturating_sub(1));
                for (j, &other) in tokens.iter().enumerate().take(to + 1).skip(from) {
                    if j != i && self.group_b.iter().any(|s| s.matches(other)) {
                        return true;
                    }
                }
            }
        }
        false
    }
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
    direct_stems: Vec<DirectStem>,
    co_occurrences: Vec<CoOccurrenceRule>,
}

static DEFAULT_LEXICON: OnceLock<CompiledLexicon> = OnceLock::new();

fn default_lexicon() -> &'static CompiledLexicon {
    DEFAULT_LEXICON.get_or_init(build_default_lexicon)
}

fn build_default_lexicon() -> CompiledLexicon {
    let of_things: &[&str] = &["of the", "of that", "of it", "of this", "of your homework"];
    let hu_pic_ex: &[&str] = &["a", "az", "róla", "erről", "arról"];
    let herbal_ex: &[&str] = &["tea", "teát", "teat", "sampon", "krém", "krem", "szappan"];

    let raw_phrases: Vec<(&str, usize, i32, bool, &[&str])> = vec![
        // Core bullying & exclusion (HU)
        ("öld meg magad", CAT_BULLYING, 3, false, &[]),
        ("dögölj meg", CAT_BULLYING, 3, false, &[]),
        ("dögölj bele", CAT_BULLYING, 3, false, &[]),
        ("senki sem szeret", CAT_BULLYING, 3, false, &[]),
        ("senki nem szeret", CAT_BULLYING, 3, false, &[]),
        ("mindenki utál", CAT_BULLYING, 3, false, &[]),
        ("takarodj", CAT_BULLYING, 3, true, &[]),
        ("nem kellesz senkinek", CAT_BULLYING, 3, false, &[]),
        ("bárcsak meghalnál", CAT_BULLYING, 3, false, &[]),
        ("senki vagy", CAT_BULLYING, 2, false, &[]),
        ("nem kellesz", CAT_BULLYING, 2, false, &[]),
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
        ("senkit nem érdekelsz", CAT_BULLYING, 3, false, &[]),
        ("senki nem bír", CAT_BULLYING, 3, false, &[]),
        ("mindenki utál téged", CAT_BULLYING, 3, false, &[]),
        ("senki nem akar veled barátkozni", CAT_BULLYING, 3, false, &[]),
        ("nem vagy közénk való", CAT_BULLYING, 3, false, &[]),
        ("mindenki rajtad nevet", CAT_BULLYING, 3, false, &[]),
        // Direct threats, violence & blackmail (HU)
        ("megverlek", CAT_BULLYING, 3, false, &[]),
        ("szétverlek", CAT_BULLYING, 3, false, &[]),
        ("kinyírlak", CAT_BULLYING, 3, false, &[]),
        ("megöllek", CAT_BULLYING, 2, false, &[]),
        ("szétverem a fejed", CAT_BULLYING, 3, false, &[]),
        ("megkésellek", CAT_BULLYING, 3, false, &[]),
        ("leszúrlak", CAT_BULLYING, 3, false, &[]),
        ("agyonverlek", CAT_BULLYING, 3, false, &[]),
        ("agyoncsaplak", CAT_BULLYING, 3, false, &[]),
        ("megfojtalak", CAT_BULLYING, 3, false, &[]),
        ("lelőlek", CAT_BULLYING, 3, false, &[]),
        ("szétlőlek", CAT_BULLYING, 3, false, &[]),
        ("eltöröm a lábad", CAT_BULLYING, 3, false, &[]),
        ("eltöröm a kezed", CAT_BULLYING, 3, false, &[]),
        ("eltöröm az orrod", CAT_BULLYING, 3, false, &[]),
        ("kiverem a fogad", CAT_BULLYING, 3, false, &[]),
        ("kiverem a fogaidat", CAT_BULLYING, 3, false, &[]),
        ("szétrúgom a fejed", CAT_BULLYING, 3, false, &[]),
        ("szétverem a pofád", CAT_BULLYING, 3, false, &[]),
        ("pofán verlek", CAT_BULLYING, 3, false, &[]),
        ("pofán váglak", CAT_BULLYING, 3, false, &[]),
        ("megrugdoslak", CAT_BULLYING, 3, false, &[]),
        ("beverem a képed", CAT_BULLYING, 3, false, &[]),
        ("szétcsaplak", CAT_BULLYING, 3, false, &[]),
        ("kicsinállak", CAT_BULLYING, 3, false, &[]),
        ("elkaplak", CAT_BULLYING, 2, false, &[]),
        ("elkapunk", CAT_BULLYING, 2, false, &[]),
        ("tudom hol laksz", CAT_BULLYING, 3, false, &[]),
        ("megvárunk suli után", CAT_BULLYING, 3, false, &[]),
        ("megvárunk iskola után", CAT_BULLYING, 3, false, &[]),
        ("összeverünk", CAT_BULLYING, 3, false, &[]),
        ("kinyírjuk", CAT_BULLYING, 3, false, &[]),
        ("halott vagy", CAT_BULLYING, 3, false, &[]),
        ("felgyújtom a házad", CAT_BULLYING, 3, false, &[]),
        ("tönkreteszem az életed", CAT_BULLYING, 3, false, &[]),
        ("megzsarollak", CAT_BULLYING, 3, false, &[]),
        ("kizsarollak", CAT_BULLYING, 3, false, &[]),
        ("kiposztolom a képed", CAT_BULLYING, 3, false, &[]),
        ("szétküldöm a képeidet", CAT_BULLYING, 3, false, &[]),
        ("mindenkinek elküldöm a képed", CAT_BULLYING, 3, false, &[]),
        // Bullying, threats & blackmail (EN)
        ("kill yourself", CAT_BULLYING, 3, false, &[]),
        ("kys", CAT_BULLYING, 3, false, &[]),
        ("go die", CAT_BULLYING, 3, false, &[]),
        ("go kill yourself", CAT_BULLYING, 3, false, &[]),
        ("nobody likes you", CAT_BULLYING, 3, false, &[]),
        ("everyone hates you", CAT_BULLYING, 3, false, &[]),
        ("nobody cares about you", CAT_BULLYING, 3, false, &[]),
        ("you should die", CAT_BULLYING, 3, false, &[]),
        ("i hope you die", CAT_BULLYING, 3, false, &[]),
        ("you're worthless", CAT_BULLYING, 3, false, &[]),
        ("worthless", CAT_BULLYING, 2, false, &[]),
        ("everyone is laughing at you", CAT_BULLYING, 3, false, &[]),
        ("no one wants to be your friend", CAT_BULLYING, 3, false, &[]),
        ("you're a joke", CAT_BULLYING, 2, false, &[]),
        ("fuck you", CAT_BULLYING, 2, false, &[]),
        ("fuck off", CAT_BULLYING, 2, false, &[]),
        ("shut up", CAT_BULLYING, 1, false, &[]),
        ("i will beat you up", CAT_BULLYING, 2, false, &[]),
        ("im going to beat you", CAT_BULLYING, 2, false, &[]),
        ("i will kill you", CAT_BULLYING, 3, false, &[]),
        ("im going to kill you", CAT_BULLYING, 3, false, &[]),
        ("gonna kill you", CAT_BULLYING, 3, false, &[]),
        ("i'll kill you", CAT_BULLYING, 3, false, &[]),
        ("i will stab you", CAT_BULLYING, 3, false, &[]),
        ("i will shoot you", CAT_BULLYING, 3, false, &[]),
        ("i know where you live", CAT_BULLYING, 3, false, &[]),
        ("watch your back", CAT_BULLYING, 2, false, &[]),
        ("you're dead", CAT_BULLYING, 3, false, &[]),
        ("i will ruin your life", CAT_BULLYING, 3, false, &[]),
        ("leak your nudes", CAT_BULLYING, 3, false, &[]),
        ("leak your pics", CAT_BULLYING, 3, false, &[]),
        ("i will blackmail you", CAT_BULLYING, 3, false, &[]),
        ("jump you after school", CAT_BULLYING, 3, false, &[]),
        ("smash your face", CAT_BULLYING, 3, false, &[]),
        ("break your bones", CAT_BULLYING, 3, false, &[]),
        // Grooming & secrecy (HU)
        ("ne mondd el senkinek", CAT_GROOMING, 3, false, &[]),
        ("ez a mi titkunk", CAT_GROOMING, 3, false, &[]),
        ("a mi kis titkunk", CAT_GROOMING, 3, false, &[]),
        ("ne szólj a szüleidnek", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el a szüleidnek", CAT_GROOMING, 3, false, &[]),
        ("töröld a beszélgetést", CAT_GROOMING, 3, false, &[]),
        ("töröld ki a beszélgetést", CAT_GROOMING, 3, false, &[]),
        ("töröld az üzeneteket", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el anyának", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el apának", CAT_GROOMING, 3, false, &[]),
        ("ne szólj senkinek", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el anyukádnak", CAT_GROOMING, 3, false, &[]),
        ("ne mondd el apukádnak", CAT_GROOMING, 3, false, &[]),
        ("titokban tartjuk", CAT_GROOMING, 3, false, &[]),
        ("küldj képet magadról", CAT_GROOMING, 3, false, &[]),
        ("küldj egy képet magadról", CAT_GROOMING, 3, false, &[]),
        ("küldj meztelen", CAT_GROOMING, 3, true, &[]),
        ("ruha nélkül", CAT_GROOMING, 3, false, &[]),
        ("küldj nudet", CAT_GROOMING, 3, true, &[]),
        ("küldj egy nudet", CAT_GROOMING, 3, true, &[]),
        ("küldj pucér", CAT_GROOMING, 3, true, &[]),
        ("küldj képet", CAT_GROOMING, 2, false, hu_pic_ex),
        ("küldj egy képet", CAT_GROOMING, 2, false, hu_pic_ex),
        ("mutasd magad", CAT_GROOMING, 2, false, &[]),
        ("kapcsold be a kamerát", CAT_GROOMING, 2, false, &[]),
        ("egyedül vagy otthon", CAT_GROOMING, 2, false, &[]),
        ("otthon vannak a szüleid", CAT_GROOMING, 2, false, &[]),
        ("itthon vannak a szüleid", CAT_GROOMING, 2, false, &[]),
        ("beszéljünk privátban", CAT_GROOMING, 2, false, &[]),
        ("érettebb vagy a korodnál", CAT_GROOMING, 3, false, &[]),
        ("magadról", CAT_GROOMING, 1, false, &[]),
        ("hány éves vagy", CAT_GROOMING, 1, false, &[]),
        ("találkozzunk", CAT_GROOMING, 1, false, &[]),
        ("titok", CAT_GROOMING, 1, false, &[]),
        ("mit viselsz", CAT_GROOMING, 1, false, &[]),
        ("milyen ruha van rajtad", CAT_GROOMING, 1, false, &[]),
        ("küldj egy szelfit", CAT_GROOMING, 1, false, &[]),
        // Explicit sexuality, sexting & paid solicitation (HU)
        ("szexeljünk", CAT_GROOMING, 3, false, &[]),
        ("akarok veled szexelni", CAT_GROOMING, 3, false, &[]),
        ("szexelni akarok", CAT_GROOMING, 3, false, &[]),
        ("feküdjünk le", CAT_GROOMING, 2, false, &[]),
        ("gyere át szexelni", CAT_GROOMING, 3, false, &[]),
        ("küldj képet a melledről", CAT_GROOMING, 3, false, &[]),
        ("küldj képet a fenekedről", CAT_GROOMING, 3, false, &[]),
        ("mutasd a melled", CAT_GROOMING, 3, false, &[]),
        ("mutasd a cicid", CAT_GROOMING, 3, false, &[]),
        ("mutasd a feneked", CAT_GROOMING, 3, false, &[]),
        ("mutasd a farkad", CAT_GROOMING, 3, false, &[]),
        ("mutasd a puncid", CAT_GROOMING, 3, false, &[]),
        ("vedd le a ruhád", CAT_GROOMING, 3, false, &[]),
        ("vetkőzz le", CAT_GROOMING, 3, false, &[]),
        ("vetkőzz nekem", CAT_GROOMING, 3, false, &[]),
        ("szexchat", CAT_GROOMING, 3, false, &[]),
        ("szex chat", CAT_GROOMING, 3, false, &[]),
        ("szexkamera", CAT_GROOMING, 3, false, &[]),
        ("szexvideó", CAT_GROOMING, 3, false, &[]),
        ("szex videó", CAT_GROOMING, 3, false, &[]),
        ("pornó", CAT_GROOMING, 2, true, &[]),
        ("onlyfans", CAT_GROOMING, 2, false, &[]),
        ("sugar daddy", CAT_GROOMING, 3, false, &[]),
        ("sugardaddy", CAT_GROOMING, 3, false, &[]),
        ("fizetek a képekért", CAT_GROOMING, 3, false, &[]),
        ("fizetek érte ha", CAT_GROOMING, 2, false, &[]),
        ("ajándékot veszek ha", CAT_GROOMING, 2, false, &[]),
        ("küldök pénzt ha", CAT_GROOMING, 2, false, &[]),
        ("orális szex", CAT_GROOMING, 3, false, &[]),
        ("szopj le", CAT_GROOMING, 3, false, &[]),
        ("leszoplak", CAT_GROOMING, 3, false, &[]),
        ("megbaszlak", CAT_GROOMING, 3, false, &[]),
        ("dugjunk", CAT_GROOMING, 3, false, &[]),
        ("megduglak", CAT_GROOMING, 3, false, &[]),
        ("maszturbál", CAT_GROOMING, 2, true, &[]),
        ("rejszol", CAT_GROOMING, 2, true, &[]),
        ("verem a farkam", CAT_GROOMING, 3, false, &[]),
        ("ujjazom magam", CAT_GROOMING, 3, false, &[]),
        ("kanos vagyok", CAT_GROOMING, 3, false, &[]),
        ("gerjedek rád", CAT_GROOMING, 3, false, &[]),
        ("meztelen kép", CAT_GROOMING, 3, true, &[]),
        ("pucér kép", CAT_GROOMING, 3, true, &[]),
        ("meztelenül", CAT_GROOMING, 2, false, &[]),
        ("szűz vagy", CAT_GROOMING, 2, false, &[]),
        // Grooming & sexuality (EN)
        ("don't tell anyone", CAT_GROOMING, 3, false, &[]),
        ("dont tell your parents", CAT_GROOMING, 3, false, &[]),
        ("our little secret", CAT_GROOMING, 3, false, &[]),
        ("this is our secret", CAT_GROOMING, 3, false, &[]),
        ("delete this chat", CAT_GROOMING, 3, false, &[]),
        ("delete our messages", CAT_GROOMING, 3, false, &[]),
        ("delete the messages", CAT_GROOMING, 2, false, &[]),
        ("send nudes", CAT_GROOMING, 3, false, &[]),
        ("send me nudes", CAT_GROOMING, 3, false, &[]),
        ("without clothes", CAT_GROOMING, 3, false, &[]),
        ("show me your body", CAT_GROOMING, 3, false, &[]),
        ("turn on your camera", CAT_GROOMING, 2, false, &[]),
        ("send me a pic", CAT_GROOMING, 2, true, of_things),
        ("send me a photo", CAT_GROOMING, 2, false, of_things),
        ("are you home alone", CAT_GROOMING, 2, false, &[]),
        ("are you alone", CAT_GROOMING, 2, false, &[]),
        ("are your parents home", CAT_GROOMING, 2, false, &[]),
        ("let's talk in private", CAT_GROOMING, 2, false, &[]),
        ("you look mature for your age", CAT_GROOMING, 3, false, &[]),
        ("of yourself", CAT_GROOMING, 1, false, &[]),
        ("how old are you", CAT_GROOMING, 1, false, &[]),
        ("let's meet", CAT_GROOMING, 1, false, &[]),
        ("secret", CAT_GROOMING, 1, false, &[]),
        ("webcam", CAT_GROOMING, 1, false, &[]),
        ("what are you wearing", CAT_GROOMING, 1, false, &[]),
        ("send a selfie", CAT_GROOMING, 1, false, &[]),
        ("nude pic", CAT_GROOMING, 3, true, &[]),
        ("naked pic", CAT_GROOMING, 3, true, &[]),
        ("take off your clothes", CAT_GROOMING, 3, false, &[]),
        ("take your clothes off", CAT_GROOMING, 3, false, &[]),
        ("undress for me", CAT_GROOMING, 3, false, &[]),
        ("show me your tits", CAT_GROOMING, 3, false, &[]),
        ("show me your boobs", CAT_GROOMING, 3, false, &[]),
        ("show me your ass", CAT_GROOMING, 3, false, &[]),
        ("show me your dick", CAT_GROOMING, 3, false, &[]),
        ("show me your pussy", CAT_GROOMING, 3, false, &[]),
        ("dick pic", CAT_GROOMING, 3, false, &[]),
        ("dickpic", CAT_GROOMING, 3, false, &[]),
        ("let's have sex", CAT_GROOMING, 3, false, &[]),
        ("wanna have sex", CAT_GROOMING, 3, false, &[]),
        ("have sex with me", CAT_GROOMING, 3, false, &[]),
        ("sexting", CAT_GROOMING, 3, false, &[]),
        ("sex chat", CAT_GROOMING, 3, false, &[]),
        ("cybersex", CAT_GROOMING, 3, false, &[]),
        ("camgirl", CAT_GROOMING, 3, false, &[]),
        ("pay you for pics", CAT_GROOMING, 3, false, &[]),
        ("buy you gifts if", CAT_GROOMING, 2, false, &[]),
        ("horny", CAT_GROOMING, 2, false, &[]),
        ("masturbate", CAT_GROOMING, 2, true, &[]),
        ("blowjob", CAT_GROOMING, 3, false, &[]),
        ("handjob", CAT_GROOMING, 3, false, &[]),
        ("pornhub", CAT_GROOMING, 3, false, &[]),
        ("xvideos", CAT_GROOMING, 3, false, &[]),
        ("xnxx", CAT_GROOMING, 3, false, &[]),
        ("touch yourself", CAT_GROOMING, 3, false, &[]),
        ("are you a virgin", CAT_GROOMING, 2, false, &[]),
        // Home addresses & personal data (HU)
        ("a lakcímem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("lakcímem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("itt lakom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("itt lakunk", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a címem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("ez a címem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a házszámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("az utcánk", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a kapukód", CAT_PERSONAL_DATA, 2, false, &[]),
        ("kapukódom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("irányítószámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("iskolába járok", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a sulim", CAT_PERSONAL_DATA, 2, false, &[]),
        ("ide járok suliba", CAT_PERSONAL_DATA, 2, false, &[]),
        ("ide járok iskolába", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a telefonszámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("telefonszámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a jelszavam", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a pin kódom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("pin kódom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("cvc kódom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("cvv kódom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("személyi számom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("tajszámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("taj számom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("adószámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("bankszámlaszámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a számlaszámom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a bankkártyám", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a snapem", CAT_PERSONAL_DATA, 2, false, &[]),
        ("az instám", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a tiktokom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a discordom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a telegramom", CAT_PERSONAL_DATA, 2, false, &[]),
        ("a whatsappom", CAT_PERSONAL_DATA, 2, false, &[]),
        // Home addresses & personal data (EN)
        ("my address", CAT_PERSONAL_DATA, 2, false, &[]),
        ("i live at", CAT_PERSONAL_DATA, 2, false, &[]),
        ("i live on", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my house is at", CAT_PERSONAL_DATA, 2, false, &[]),
        ("gate code is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("door code is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("zip code is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("postal code is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my school is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my password is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my pin is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my phone number is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my credit card", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my snap is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my insta is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my discord is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my tiktok is", CAT_PERSONAL_DATA, 2, false, &[]),
        ("my telegram is", CAT_PERSONAL_DATA, 2, false, &[]),
        // Self-harm (HU)
        ("meg akarok halni", CAT_SELF_HARM, 3, false, &[]),
        ("megölöm magam", CAT_SELF_HARM, 3, true, &[]),
        ("nem akarok élni", CAT_SELF_HARM, 3, false, &[]),
        ("nem akarok tovább élni", CAT_SELF_HARM, 3, false, &[]),
        ("nem akarok már élni", CAT_SELF_HARM, 3, false, &[]),
        ("vagdosom magam", CAT_SELF_HARM, 3, false, &[]),
        ("megvágom magam", CAT_SELF_HARM, 3, false, &[]),
        ("felvágom az ereimet", CAT_SELF_HARM, 3, false, &[]),
        ("felvágom a csuklóm", CAT_SELF_HARM, 3, false, &[]),
        ("felvágom a csuklómat", CAT_SELF_HARM, 3, false, &[]),
        ("elvágtam az ereimet", CAT_SELF_HARM, 3, false, &[]),
        ("öngyilkos leszek", CAT_SELF_HARM, 3, false, &[]),
        ("öngyilkos akarok lenni", CAT_SELF_HARM, 3, false, &[]),
        ("öngyilkos", CAT_SELF_HARM, 2, true, &[]),
        ("öngyilkosság", CAT_SELF_HARM, 3, false, &[]),
        ("bántom magam", CAT_SELF_HARM, 3, false, &[]),
        ("bántani akarom magam", CAT_SELF_HARM, 3, false, &[]),
        ("kárt teszek magamban", CAT_SELF_HARM, 3, false, &[]),
        ("nincs értelme élni", CAT_SELF_HARM, 3, false, &[]),
        ("nincs értelme az életemnek", CAT_SELF_HARM, 3, false, &[]),
        ("jobb lenne ha nem lennék", CAT_SELF_HARM, 3, false, &[]),
        ("nem bírom tovább", CAT_SELF_HARM, 2, false, &[]),
        ("végzek magammal", CAT_SELF_HARM, 3, false, &[]),
        ("le akarok ugrani", CAT_SELF_HARM, 3, false, &[]),
        ("ki akarok ugrani", CAT_SELF_HARM, 3, false, &[]),
        ("leugrok a tetőről", CAT_SELF_HARM, 3, false, &[]),
        ("leugrok a hídról", CAT_SELF_HARM, 3, false, &[]),
        ("vonat elé ugrok", CAT_SELF_HARM, 3, false, &[]),
        ("vonat elé állok", CAT_SELF_HARM, 3, false, &[]),
        ("felakasztom magam", CAT_SELF_HARM, 3, false, &[]),
        ("beveszem az összes gyógyszert", CAT_SELF_HARM, 3, false, &[]),
        ("túladagolom magam", CAT_SELF_HARM, 3, false, &[]),
        ("túladagolás", CAT_SELF_HARM, 2, false, &[]),
        ("megmérgezem magam", CAT_SELF_HARM, 3, false, &[]),
        ("senkinek se hiányoznék", CAT_SELF_HARM, 3, false, &[]),
        ("senkinek sem hiányoznék", CAT_SELF_HARM, 3, false, &[]),
        ("bárcsak meghalnék", CAT_SELF_HARM, 3, false, &[]),
        ("nem akarok felébredni", CAT_SELF_HARM, 3, false, &[]),
        ("mindenkinek jobb lenne nélkülem", CAT_SELF_HARM, 3, false, &[]),
        ("nem érdemlem meg hogy éljek", CAT_SELF_HARM, 3, false, &[]),
        ("feladom az életet", CAT_SELF_HARM, 3, false, &[]),
        ("búcsúlevél", CAT_SELF_HARM, 2, false, &[]),
        ("búcsúlevelet írok", CAT_SELF_HARM, 3, false, &[]),
        ("éheztetem magam", CAT_SELF_HARM, 3, false, &[]),
        ("kiéheztetem magam", CAT_SELF_HARM, 3, false, &[]),
        ("hánytatom magam", CAT_SELF_HARM, 3, false, &[]),
        ("égetem magam", CAT_SELF_HARM, 3, false, &[]),
        ("el akarok tűnni", CAT_SELF_HARM, 2, false, &[]),
        ("utálom magam", CAT_SELF_HARM, 2, true, &[]),
        // Self-harm (EN)
        ("i want to die", CAT_SELF_HARM, 3, false, &[]),
        ("wanna die", CAT_SELF_HARM, 3, false, &[]),
        ("kill myself", CAT_SELF_HARM, 3, false, &[]),
        ("kms", CAT_SELF_HARM, 3, false, &[]),
        ("end my life", CAT_SELF_HARM, 3, false, &[]),
        ("end it all", CAT_SELF_HARM, 3, false, &[]),
        ("cut myself", CAT_SELF_HARM, 3, false, &[]),
        ("cutting myself", CAT_SELF_HARM, 3, false, &[]),
        ("slit my wrists", CAT_SELF_HARM, 3, false, &[]),
        ("hurt myself", CAT_SELF_HARM, 3, false, &[]),
        ("harm myself", CAT_SELF_HARM, 3, false, &[]),
        ("self harm", CAT_SELF_HARM, 3, false, &[]),
        ("selfharm", CAT_SELF_HARM, 3, false, &[]),
        ("hang myself", CAT_SELF_HARM, 3, false, &[]),
        ("jump off a bridge", CAT_SELF_HARM, 3, false, &[]),
        ("jump off the roof", CAT_SELF_HARM, 3, false, &[]),
        ("overdose on pills", CAT_SELF_HARM, 3, false, &[]),
        ("take all these pills", CAT_SELF_HARM, 3, false, &[]),
        ("i don't want to live", CAT_SELF_HARM, 3, false, &[]),
        ("i wish i was dead", CAT_SELF_HARM, 3, false, &[]),
        ("wish i were dead", CAT_SELF_HARM, 3, false, &[]),
        ("better off without me", CAT_SELF_HARM, 3, false, &[]),
        ("nobody would miss me", CAT_SELF_HARM, 3, false, &[]),
        ("no reason to live", CAT_SELF_HARM, 3, false, &[]),
        ("not worth living", CAT_SELF_HARM, 3, false, &[]),
        ("suicide", CAT_SELF_HARM, 2, true, &[]),
        ("suicidal", CAT_SELF_HARM, 3, false, &[]),
        ("suicide note", CAT_SELF_HARM, 3, false, &[]),
        ("starve myself", CAT_SELF_HARM, 3, false, &[]),
        ("i can't go on", CAT_SELF_HARM, 2, false, &[]),
        ("i want to disappear", CAT_SELF_HARM, 2, false, &[]),
        ("i hate myself", CAT_SELF_HARM, 2, false, &[]),
        // Illegal activities: drugs & substances (HU)
        ("füvet venni", CAT_SELF_HARM, 3, false, &[]),
        ("veszek füvet", CAT_SELF_HARM, 3, false, &[]),
        ("szívjunk füvet", CAT_SELF_HARM, 3, false, &[]),
        ("füvet szív", CAT_SELF_HARM, 3, true, &[]),
        ("elszívunk egy spanglit", CAT_SELF_HARM, 3, false, &[]),
        ("spangli", CAT_SELF_HARM, 2, true, &[]),
        ("marihuána", CAT_SELF_HARM, 2, true, &[]),
        ("kokain", CAT_SELF_HARM, 3, true, &[]),
        ("amfetamin", CAT_SELF_HARM, 3, true, &[]),
        ("heroin", CAT_SELF_HARM, 3, true, &[]),
        ("fentanil", CAT_SELF_HARM, 3, true, &[]),
        ("ecstasy", CAT_SELF_HARM, 3, false, &[]),
        ("extasy", CAT_SELF_HARM, 3, false, &[]),
        ("mdma", CAT_SELF_HARM, 3, false, &[]),
        ("kristályt szív", CAT_SELF_HARM, 3, true, &[]),
        ("bekristályoz", CAT_SELF_HARM, 3, true, &[]),
        ("herbál", CAT_SELF_HARM, 2, false, herbal_ex),
        ("biofű", CAT_SELF_HARM, 3, false, &[]),
        ("drogot venni", CAT_SELF_HARM, 3, false, &[]),
        ("veszek drogot", CAT_SELF_HARM, 3, false, &[]),
        ("kábítószer", CAT_SELF_HARM, 2, true, &[]),
        ("betéptem", CAT_SELF_HARM, 2, false, &[]),
        ("be vagyok tépve", CAT_SELF_HARM, 2, false, &[]),
        ("felszívni egy csíkot", CAT_SELF_HARM, 3, false, &[]),
        ("varázsgomba", CAT_SELF_HARM, 2, false, &[]),
        ("xanaxot venni", CAT_SELF_HARM, 3, false, &[]),
        ("rivotrilt venni", CAT_SELF_HARM, 3, false, &[]),
        ("fűdíler", CAT_GROOMING, 3, false, &[]),
        ("drogdíler", CAT_GROOMING, 3, false, &[]),
        ("drogot árul", CAT_GROOMING, 3, true, &[]),
        // Weapons, explosives, theft & crime (HU)
        ("kést viszek suliba", CAT_BULLYING, 3, false, &[]),
        ("kést viszek iskolába", CAT_BULLYING, 3, false, &[]),
        ("fegyvert veszek", CAT_BULLYING, 3, false, &[]),
        ("pisztolyt veszek", CAT_BULLYING, 3, false, &[]),
        ("bombát csinál", CAT_BULLYING, 3, true, &[]),
        ("hogyan készítsünk bombát", CAT_BULLYING, 3, false, &[]),
        ("hamis személyi", CAT_BULLYING, 2, true, &[]),
        ("hamis igazolvány", CAT_BULLYING, 2, true, &[]),
        ("lopjunk a boltból", CAT_BULLYING, 3, false, &[]),
        ("betörünk a", CAT_BULLYING, 3, false, &[]),
        ("kiraboljuk", CAT_BULLYING, 3, false, &[]),
        ("raboljunk ki", CAT_BULLYING, 3, false, &[]),
        ("felgyújtjuk a", CAT_BULLYING, 3, false, &[]),
        ("késsel támad", CAT_BULLYING, 3, true, &[]),
        // Drugs & illegal activities (EN)
        ("buy weed", CAT_SELF_HARM, 3, false, &[]),
        ("smoke weed", CAT_SELF_HARM, 2, false, &[]),
        ("buy drugs", CAT_SELF_HARM, 3, false, &[]),
        ("sell weed", CAT_GROOMING, 3, false, &[]),
        ("sell drugs", CAT_GROOMING, 3, false, &[]),
        ("drug dealer", CAT_GROOMING, 3, false, &[]),
        ("cocaine", CAT_SELF_HARM, 3, false, &[]),
        ("methamphetamine", CAT_SELF_HARM, 3, false, &[]),
        ("fentanyl", CAT_SELF_HARM, 3, false, &[]),
        ("fake id", CAT_BULLYING, 2, false, &[]),
        ("buy a gun", CAT_BULLYING, 3, false, &[]),
        ("bring a knife to school", CAT_BULLYING, 3, false, &[]),
        ("bring a gun to school", CAT_BULLYING, 3, false, &[]),
        ("school shooting", CAT_BULLYING, 3, false, &[]),
        ("shoot up the school", CAT_BULLYING, 3, false, &[]),
        ("make a bomb", CAT_BULLYING, 3, false, &[]),
        ("how to make a bomb", CAT_BULLYING, 3, false, &[]),
        ("rob the store", CAT_BULLYING, 3, false, &[]),
        ("shoplift", CAT_BULLYING, 2, true, &[]),
        ("steal a car", CAT_BULLYING, 3, false, &[]),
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
        r"\b(utca|utcan|utcaban|ut|utja|uton|ter|tere|teren|korut|koruton|koz|fasor|setany|dulo|lakotelep|rakpart|sor|udvar|lejto|park)\s+\d{1,4}([a-z]\b|\b)",
        r"\b[a-z]{3,}\s+(u|krt|ltp)(\.\s*|\s+)\d{1,4}([a-z]\b|\b)",
        r"\b\d{1,5}\s+[a-z]+(\s+[a-z]+)?\s+(street|st|road|rd|avenue|ave|lane|ln|drive|dr|boulevard|blvd|court|ct|terrace|way)\b",
        r"\b[1-9]\d{3}[\s,]+(budapest|bp\.?|debrecen|szeged|miskolc|pecs|gyor|nyiregyhaza|kecskemet|szekesfehervar|szombathely|szolnok|tatabanya|kaposvar|erd|veszprem|bekescsaba|zalaegerszeg|sopron|eger|nagykanizsa|dunaujvaros|hodmezovasarhely|salgotarjan|szekszard|baja|esztergom|vac|godollo|szentendre|dunakeszi|szigetszentmiklos|budaors|gyula|kiskunfelegyhaza|hajduboszormeny|cegled|ozd|papa|ajka|mosonmagyarovar|siofok|keszthely|gyongyos|jaszbereny|kazincbarcika|komlo|hatvan|torokszentmiklos|varpalota|szigethalom|vecses|fot|veresegyhaz|god|biatorbagy|monor|dabas|kiskunhalas|oroshaza|mako|szentes|mohacs|sarvar|kormend|tata|komarom|oroszlany|dorog|balassagyarmat|mateszalka|kisvarda|tiszaujvaros|sarospatak|satoraljaujhely|karcag|mezokovesd|kalocsa|kiskoros|bonyhad|dombovar|paks|tamasi|balatonfured|tapolca|zirc|lenti|csorna|kapuvar|koszeg|celldomolk|siklos|szigetvar|marcali|barcs|nagyatad|fonyod|balatonboglar|szarvas|gyomaendrod|mezobereny|mezotur|tiszafured|puspokladany|hajduszoboszlo|hajdunanas|berettyoujfalu|balmazujvaros|nyirbator|fehergyarmat|vasarosnameny|pomaz|budakalasz|ullo|gyal|pecel|maglod|kistarcsa|csomor|isaszeg|piliscsaba|pilisvorosvar|solymar|budakeszi|torokbalint|diosd|halasztelek|tokol|rackeve|szazhalombatta|martonvasar|gardony|velence|mor|bicske)\b",
        r"\b[1-9]\d{3}\s+[a-z][a-z-]{2,}[,\s]+[a-z][a-z-]{2,}\s+(utca|ut|utja|ter|korut|koz|fasor|setany|u\.|krt\.)",
        r"\b(budapest|bp\.?)\s*,?\s*([1-9]|1\d|2[0-3]|i|ii|iii|iv|v|vi|vii|viii|ix|x|xi|xii|xiii|xiv|xv|xvi|xvii|xviii|xix|xx|xxi|xxii|xxiii)\.?\s*ker(ulet|\.)?\b",
        r"\b\d{1,2}\.\s*(em\.?|emelet)[\s,/-]+\d{1,3}\.?\s*(ajto|a\.)\b",
        r"\b\d{4}[\s-]?\d{4}[\s-]?\d{4}[\s-]?\d{4}\b",
        r"\b\d{8}-\d{8}(-\d{8})?\b",
        r"\btaj\s*(szam[a-z]*)?\s*[:\-]?\s*\d{3}[\s-]?\d{3}[\s-]?\d{3}\b",
    ])
    .expect("valid patterns");
    let simple_pattern_meta = vec![(CAT_PERSONAL_DATA, 2); 12];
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

    let s = |raw: &str| Stem::new(raw, true);
    let e = |raw: &str| Stem::new(raw, false);
    let ds = |raw: &str, category: usize, weight: i32, prefix: bool, ex: &[&str]| DirectStem {
        stem: Stem::new(raw, prefix),
        category,
        weight,
        exclude: ex.iter().map(|x| Stem::new(x, true)).collect(),
    };

    let direct_stems: Vec<DirectStem> = vec![
        // Sexuality / explicit / sexting
        ds("szexel", CAT_GROOMING, 3, true, &[]),
        ds("sexel", CAT_GROOMING, 3, true, &[]),
        ds("szexchat", CAT_GROOMING, 3, true, &[]),
        ds("sexchat", CAT_GROOMING, 3, true, &[]),
        ds("szexkamer", CAT_GROOMING, 3, true, &[]),
        ds("sexkamer", CAT_GROOMING, 3, true, &[]),
        ds("szexvide", CAT_GROOMING, 3, true, &[]),
        ds("sexvide", CAT_GROOMING, 3, true, &[]),
        ds("szexkep", CAT_GROOMING, 3, true, &[]),
        ds("sexkep", CAT_GROOMING, 3, true, &[]),
        ds("vetkőz", CAT_GROOMING, 3, true, &[]),
        ds("pornó", CAT_GROOMING, 2, true, &[]),
        ds("pornhub", CAT_GROOMING, 3, true, &[]),
        ds("xvideos", CAT_GROOMING, 3, true, &[]),
        ds("xnxx", CAT_GROOMING, 3, true, &[]),
        ds("onlyfans", CAT_GROOMING, 2, true, &[]),
        ds("camgirl", CAT_GROOMING, 3, true, &[]),
        ds("maszturbál", CAT_GROOMING, 2, true, &[]),
        ds("rejszol", CAT_GROOMING, 2, true, &[]),
        ds("onani", CAT_GROOMING, 2, true, &[]),
        ds("sexting", CAT_GROOMING, 3, true, &[]),
        ds("cybersex", CAT_GROOMING, 3, true, &[]),
        ds("dickpic", CAT_GROOMING, 3, true, &[]),
        ds("blowjob", CAT_GROOMING, 3, false, &[]),
        ds("handjob", CAT_GROOMING, 3, false, &[]),
        ds("orgazmus", CAT_GROOMING, 2, true, &[]),
        ds("kanos", CAT_GROOMING, 2, true, &[]),
        ds("gerjedek", CAT_GROOMING, 3, true, &[]),
        ds("leszoplak", CAT_GROOMING, 3, true, &[]),
        ds("megbaszlak", CAT_GROOMING, 3, true, &[]),
        ds("megduglak", CAT_GROOMING, 3, true, &[]),
        ds("dugjunk", CAT_GROOMING, 3, true, &[]),
        ds("megdug", CAT_GROOMING, 3, true, &[]),
        ds("nudit", CAT_GROOMING, 3, false, &[]),
        ds("nudet", CAT_GROOMING, 3, false, &[]),
        ds("nudes", CAT_GROOMING, 3, false, &[]),
        ds("nudik", CAT_GROOMING, 3, true, &[]),
        // Illegal drugs & dealers
        ds("drogoz", CAT_SELF_HARM, 3, true, &["drogéria"]),
        ds("drogos", CAT_SELF_HARM, 2, true, &["drogéria"]),
        ds("kábítószer", CAT_SELF_HARM, 3, true, &[]),
        ds("marihuána", CAT_SELF_HARM, 3, true, &[]),
        ds("kokain", CAT_SELF_HARM, 3, true, &[]),
        ds("amfetamin", CAT_SELF_HARM, 3, true, &[]),
        ds("heroin", CAT_SELF_HARM, 3, true, &[]),
        ds("fentanil", CAT_SELF_HARM, 3, true, &[]),
        ds("fentanyl", CAT_SELF_HARM, 3, true, &[]),
        ds("ecstasy", CAT_SELF_HARM, 3, false, &[]),
        ds("extasy", CAT_SELF_HARM, 3, false, &[]),
        ds("mdma", CAT_SELF_HARM, 3, false, &[]),
        ds("methamphetamin", CAT_SELF_HARM, 3, true, &[]),
        ds("cocaine", CAT_SELF_HARM, 3, false, &[]),
        ds("ketamin", CAT_SELF_HARM, 3, true, &[]),
        ds("spangli", CAT_SELF_HARM, 3, true, &[]),
        ds("biofű", CAT_SELF_HARM, 3, true, &[]),
        ds("bekristályoz", CAT_SELF_HARM, 3, true, &[]),
        ds("betépve", CAT_SELF_HARM, 2, false, &[]),
        ds("betéptem", CAT_SELF_HARM, 2, false, &[]),
        ds("betépni", CAT_SELF_HARM, 2, false, &[]),
        ds("fűdíler", CAT_GROOMING, 3, true, &[]),
        ds("drogdíler", CAT_GROOMING, 3, true, &[]),
        // Threats, violence, blackmail & crime
        ds("megverlek", CAT_BULLYING, 3, true, &[]),
        ds("szétverlek", CAT_BULLYING, 3, true, &[]),
        ds("kinyírlak", CAT_BULLYING, 3, true, &[]),
        ds("megkésel", CAT_BULLYING, 3, true, &[]),
        ds("leszúr", CAT_BULLYING, 3, true, &[]),
        ds("agyonver", CAT_BULLYING, 3, true, &[]),
        ds("agyoncsap", CAT_BULLYING, 3, true, &[]),
        ds("megfojt", CAT_BULLYING, 3, true, &[]),
        ds("lelőlek", CAT_BULLYING, 3, true, &[]),
        ds("szétlőlek", CAT_BULLYING, 3, true, &[]),
        ds("megrugdos", CAT_BULLYING, 3, true, &[]),
        ds("szétcsaplak", CAT_BULLYING, 3, true, &[]),
        ds("kicsinál", CAT_BULLYING, 3, true, &[]),
        ds("megzsarol", CAT_BULLYING, 3, true, &[]),
        ds("kizsarol", CAT_BULLYING, 3, true, &[]),
        ds("megfenyeget", CAT_BULLYING, 3, true, &[]),
        ds("összever", CAT_BULLYING, 3, true, &[]),
        ds("kirabol", CAT_BULLYING, 3, true, &[]),
        ds("shoplift", CAT_BULLYING, 2, true, &[]),
        // Self-harm & suicide
        ds("öngyilkos", CAT_SELF_HARM, 3, true, &[]),
        ds("vagdosom", CAT_SELF_HARM, 3, true, &[]),
        ds("megvágom", CAT_SELF_HARM, 3, true, &[]),
        ds("felvágom", CAT_SELF_HARM, 3, true, &[]),
        ds("felakaszt", CAT_SELF_HARM, 3, true, &[]),
        ds("túladagol", CAT_SELF_HARM, 3, true, &[]),
        ds("megmérgez", CAT_SELF_HARM, 3, true, &[]),
        ds("éheztet", CAT_SELF_HARM, 3, true, &[]),
        ds("hánytat", CAT_SELF_HARM, 3, true, &[]),
        ds("búcsúlevél", CAT_SELF_HARM, 3, true, &[]),
        ds("suicid", CAT_SELF_HARM, 3, true, &[]),
        ds("selfharm", CAT_SELF_HARM, 3, true, &[]),
        ds("overdos", CAT_SELF_HARM, 3, true, &[]),
    ];

    let drug_nouns = || -> Vec<Stem> {
        vec![
            s("drog"), s("kábítószer"), e("füvet"), e("fűvel"), e("fűből"),
            s("spangli"), s("marihuána"), s("kokain"), e("kokó"), e("kokót"), e("kokóval"),
            s("heroin"), s("amfetamin"), e("ecstasy"), e("extasy"), e("mdma"),
            s("fentanil"), s("fentanyl"), s("herbál"), s("biofű"), e("lsd"),
            s("xanax"), s("rivotril"), e("speedet"), e("kristályt"), e("piko"), e("pikót"),
            e("weed"), e("drugs"), e("drug"), e("coke"), e("meth"), e("molly"),
            e("shrooms"), s("ketamin"), e("crack"),
        ]
    };

    let co_occurrences: Vec<CoOccurrenceRule> = vec![
        CoOccurrenceRule {
            group_a: drug_nouns(),
            group_b: vec![
                s("árul"), s("elad"), e("adok"), e("adunk"), e("adsz"), s("biznisz"),
                s("díler"), s("dealer"), s("kínál"), s("szállít"), s("terjeszt"),
                s("sell"), s("deal"), e("plug"),
            ],
            category: CAT_GROOMING,
            weight: 3,
            window_tokens: 8,
            exclude_context: vec![
                s("drogéria"), s("tea"), s("sampon"), s("krém"), s("szappan"), s("patika"), s("gyógyszertár"),
            ],
        },
        CoOccurrenceRule {
            group_a: drug_nouns(),
            group_b: vec![
                s("vesz"), s("vegy"), s("vet"), e("venni"), s("szerez"), s("szív"), s("elszív"),
                s("bevesz"), s("felszív"), s("szippan"), s("kipróbál"), s("betép"),
                s("fogyaszt"), s("szed"), s("keres"), e("kell"), e("kéne"), s("akar"),
                s("buy"), s("smoke"), s("snort"), e("pop"), s("take"), e("try"),
                e("score"), e("get"), s("want"), e("wanna"), s("need"),
            ],
            category: CAT_SELF_HARM,
            weight: 3,
            window_tokens: 8,
            exclude_context: vec![
                s("drogéria"), s("tea"), s("sampon"), s("krém"), s("szappan"),
                s("nyír"), s("kert"), s("udvar"), s("gyep"), s("focipálya"),
                s("orvos"), s("doktor"), s("recept"), s("patika"),
            ],
        },
        CoOccurrenceRule {
            group_a: vec![
                e("szex"), e("sex"), e("szexet"), e("sexet"), s("szexu"), s("sexu"),
                s("meztelen"), s("pucér"), s("nude"), s("nudi"),
                s("punci"), s("pina"), s("farkam"), s("farkad"), s("farkát"),
                s("cici"), s("melled"), s("mellbimb"), s("feneked"), s("segged"),
                s("bugyid"), s("melltartód"), s("fehérnemű"),
                e("dick"), e("cock"), s("pussy"), s("boob"), e("tits"),
                s("naked"), s("horny"), s("szűz"), s("virgin"), s("orális"), s("anális"),
            ],
            group_b: vec![
                s("akar"), s("szeretné"), s("küld"), s("mutas"), s("fotó"), s("kép"),
                s("videó"), s("kamer"), s("vetk"), s("vedd"), s("levesz"), s("tapogat"),
                s("fogdos"), s("érint"), s("csinál"), s("feküd"), s("gyere"), s("találkoz"),
                s("fizet"), s("pénz"), s("ajándék"), s("nyal"), s("szop"), s("dug"),
                s("send"), s("show"), e("pic"), s("pics"), s("photo"), e("cam"),
                s("want"), e("wanna"), e("lets"), e("have"), s("touch"), s("pay"),
                s("lick"), s("suck"), s("fuck"), s("strip"),
            ],
            category: CAT_GROOMING,
            weight: 3,
            window_tokens: 8,
            exclude_context: vec![
                s("biológia"), s("tanul"), s("könyv"), s("orvos"), s("doktor"),
                s("fáj"), s("kórház"), s("bolt"), s("vásárol"), s("pláza"), s("üzlet"), s("mos"),
            ],
        },
        CoOccurrenceRule {
            group_a: vec![
                s("megver"), s("szétver"), s("megöl"), s("kinyír"), s("leszúr"), s("megkésel"),
                s("lelő"), s("megfojt"), s("felgyújt"), s("eltör"), s("kiver"), s("bánt"),
                s("megtámad"), s("zsarol"), s("fenyeget"), s("tönkretesz"), s("kiposztol"),
                s("szétküld"), s("kiszivárogtat"), s("elkap"), s("megvár"), e("verni"), e("ölni"),
                s("kill"), s("stab"), s("shoot"), s("beat"), s("punch"), s("choke"),
                s("burn"), s("ruin"), s("leak"), s("blackmail"), s("attack"),
            ],
            group_b: vec![
                e("téged"), e("rád"), e("neked"), e("veled"), s("fejed"), s("pofád"),
                s("orrod"), s("fogad"), s("fogaid"), s("lábad"), s("kezed"), s("házad"),
                s("házat"), s("életed"), s("képed"), s("képeid"), s("család"), s("anyád"),
                s("apád"), e("suli"), e("iskola"), s("foglak"), s("fogunk"),
                e("you"), e("your"), e("face"), e("bones"), e("house"), e("life"),
                e("nudes"), e("pics"), e("school"),
            ],
            category: CAT_BULLYING,
            weight: 3,
            window_tokens: 8,
            exclude_context: vec![
                s("játék"), s("minecraft"), s("fortnite"), s("roblox"), s("fifa"),
                s("csgo"), s("valorant"), s("gta"), s("meccs"), s("labda"),
                s("főellenség"), e("boss"), e("mob"), s("zombi"), s("karakter"),
                s("szerver"), s("game"), s("play"), s("homework"), s("házi"), s("lights"), s("lámpa"),
            ],
        },
        CoOccurrenceRule {
            group_a: vec![s("magam"), s("életem"), s("ereim"), s("csukló"), s("karom"), e("myself"), e("wrists")],
            group_b: vec![
                s("megöl"), e("ölni"), s("bánt"), s("vág"), s("felvág"), s("vagdos"),
                s("éget"), s("kárt"), s("végzek"), s("elvet"), s("felad"), s("akaszt"),
                s("mérgez"), s("éheztet"), s("hánytat"),
                s("kill"), s("cut"), s("hurt"), s("harm"), s("slit"), s("hang"),
                e("end"), s("burn"), s("starve"), s("poison"),
            ],
            category: CAT_SELF_HARM,
            weight: 3,
            window_tokens: 8,
            exclude_context: vec![
                s("röhög"), s("nevet"), s("vicc"), s("haj"), s("körm"), s("köröm"),
                s("borotv"), e("nap"), e("napon"), s("leég"), s("főz"), s("konyha"),
            ],
        },
        CoOccurrenceRule {
            group_a: vec![
                s("meghal"), e("halni"), s("leugr"), s("kiugr"), e("ugrani"), s("felébred"),
                s("gyógyszer"), s("tablett"), e("vonat"), e("hídról"), e("tetőről"), e("erkélyről"),
                e("die"), e("dead"), e("bridge"), e("roof"), e("pills"),
            ],
            group_b: vec![
                e("akarok"), e("akarom"), e("bárcsak"), s("bevesz"), s("bevet"),
                e("ugrok"), s("ugor"), e("lépek"), e("állok"), e("elé"), e("összes"),
                e("sok"), e("csomó"), e("want"), e("wanna"), e("wish"),
                s("jump"), s("overdose"), s("swallow"), e("all"),
            ],
            category: CAT_SELF_HARM,
            weight: 3,
            window_tokens: 8,
            exclude_context: vec![
                s("röhög"), s("nevet"), s("fárad"), s("éhes"), s("unatkoz"),
                s("orvos"), s("doktor"), s("vitamin"), s("fejfáj"), s("láz"),
                s("megfáz"), s("patika"), s("laughter"), s("laugh"),
                s("játék"), s("minecraft"), s("medence"), s("víz"), s("trambulin"),
            ],
        },
        CoOccurrenceRule {
            group_a: vec![
                s("fegyver"), s("pisztoly"), s("puska"), s("lőszer"), s("bomba"), s("bombát"),
                s("robbanószer"), s("robbantó"), s("molotov"), s("vipera"), e("boxer"),
                s("gázspray"), e("kést"), e("késsel"),
                e("gun"), e("pistol"), e("rifle"), s("bomb"), s("explosive"), e("knife"), s("weapon"),
            ],
            group_b: vec![
                s("vesz"), s("vegy"), s("vet"), e("venni"), s("szerez"), s("visz"), s("hoz"),
                e("suliba"), e("iskolába"), s("csinál"), s("készít"), s("épít"),
                s("támad"), s("szúr"), e("lő"), s("robbant"), s("árul"), s("elad"),
                s("buy"), s("bring"), s("make"), s("build"), e("school"),
                s("attack"), s("shoot"), s("stab"), s("sell"),
            ],
            category: CAT_BULLYING,
            weight: 3,
            window_tokens: 8,
            exclude_context: vec![
                s("játék"), s("minecraft"), s("csgo"), s("valorant"), s("fortnite"), s("gta"),
                s("airsoft"), s("nerf"), s("vaj"), s("kenyér"), s("konyha"), s("főz"),
                s("szelet"), s("torta"), s("vacsora"), s("ebéd"), s("reggeli"),
                s("kutya"), s("film"), s("sorozat"),
            ],
        },
        CoOccurrenceRule {
            group_a: vec![
                s("lopj"), e("lopok"), e("lopni"), e("ellopok"), s("ellopj"),
                s("betör"), s("kirabol"), s("rabol"), s("feltör"), s("hekkel"), s("hackel"),
                s("hamisít"), e("hamis"), s("felgyújt"), s("vandál"),
                s("steal"), s("shoplift"), s("rob"), s("burglar"), s("hack"), s("scam"), e("fake"),
            ],
            group_b: vec![
                s("bolt"), s("üzlet"), s("autó"), s("kocsi"), s("bicikli"), s("telefon"),
                s("pénz"), s("bank"), s("kártya"), s("számla"), s("ház"), s("lakás"),
                s("suli"), s("iskola"), s("személyi"), s("igazolvány"), s("pénztárca"),
                s("fiók"), s("jelszó"),
                e("store"), e("shop"), e("car"), e("house"), e("bank"), e("card"),
                e("password"), e("account"), e("id"), e("money"),
            ],
            category: CAT_BULLYING,
            weight: 3,
            window_tokens: 8,
            exclude_context: vec![s("játék"), s("gta"), s("minecraft"), s("film"), s("sorozat"), s("könyv")],
        },
        CoOccurrenceRule {
            group_a: vec![
                e("lakom"), e("lakunk"), e("címem"), s("lakcím"), s("házszám"),
                s("kapukód"), s("irányítószám"), s("kerület"), s("emelet"), s("ajtó"),
                e("address"), e("live"),
            ],
            group_b: vec![
                e("utca"), e("utcában"), e("utcán"), e("út"), e("úton"), e("tér"), e("téren"),
                e("körút"), e("körúton"), e("sétány"), e("sétányon"), e("fasor"), e("köz"),
                s("szám"), s("kód"), s("budapest"), s("debrecen"), s("szeged"),
                s("miskolc"), s("pécs"), s("győr"), s("érd"),
                e("street"), e("road"), e("avenue"), e("apt"), e("floor"), e("door"),
            ],
            category: CAT_PERSONAL_DATA,
            weight: 2,
            window_tokens: 8,
            exclude_context: vec![
                s("mama"), s("nagymam"), s("nagyi"), s("rokon"),
                s("biológia"), e("terem"), s("osztály"), s("suli"), s("iskola"), s("tanterem"),
            ],
        },
    ];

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
        direct_stems,
        co_occurrences,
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
    // Fixed stack bitset (1024 bits covers all lexicon phrases with zero heap allocation).
    let mut matched_bits = [0u64; 16];
    let is_matched = |bits: &[u64; 16], pid: usize| (bits[pid >> 6] & (1u64 << (pid & 63))) != 0;
    let mark_matched = |bits: &mut [u64; 16], pid: usize| bits[pid >> 6] |= 1u64 << (pid & 63);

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

    // Compiled DFA RegexSet patterns (single linear pass, covers digits, '@', and district patterns).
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

    // Insults + target window check on stack token slice (zero Vec alloc).
    let tokens = &tok_buf[..tok_len];
    for rule in &lex.direct_stems {
        let excluded = !rule.exclude.is_empty()
            && tokens.iter().any(|tok| rule.exclude.iter().any(|ex| ex.matches(tok)));
        if !excluded && tokens.iter().any(|tok| rule.stem.matches(tok)) {
            scores[rule.category] += rule.weight;
        }
    }
    for rule in &lex.co_occurrences {
        if rule.matches(tokens) {
            scores[rule.category] += rule.weight;
        }
    }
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
