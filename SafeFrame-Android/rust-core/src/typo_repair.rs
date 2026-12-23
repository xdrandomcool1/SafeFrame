//! One typing mistake in a word the rules know ("megvrelek", "hiányznék", "kinyíelak").
//!
//! A word is repaired only when it is one mistake away from a longer word of the lexicon: two
//! letters swapped, one missing, one too many, or one hit next to the right key. The first letter
//! has to be right, a word that only ends early is left alone (it may still be typed), and words in
//! [`REAL_WORDS`] are what they are. The classifier judges the text as typed first; see
//! `text_risk::decide` for when the repaired one counts.
//!
//! Mirrored in `SafeFrame-Android/core/text-safety/TypoRepair.kt`; change both.

use std::collections::HashMap;

/// Shortest lexicon word that is repaired, by kind of mistake.
const MIN_SWAPPED: usize = 5;
/// The same for a lexicon word that is only a beginning: more real words start alike.
const MIN_SWAPPED_OPEN: usize = 6;
const MIN_OTHER: usize = 7;

/// Beginnings of real words that are one mistake away from a lexicon word: "megvédlek" is not
/// "megverlek". Found with `examples/typo_collisions.rs` in real Hungarian text and by hand.
/// The same block is in the Kotlin file; `TextRiskVectorsTest` fails when they differ.
pub const REAL_WORDS: &str = "
ablakin ablakpon ajtosz alatot alomasatol alomasrol altatoit anatol anyagal aterni atmenet atveni
baratom bejelentkezet bejelentkeztet bekosz belefont belepesk belepet beleptet beselj beszelgeteset
beszelhet beszelunk beved bevet birtam bracsak csapatol cserehe cserene csinalunk csoportblo csoportol
csucska csuklojat dolgozak dolgozta dontunk egyesul ekszerdi eladas eleged elegseg elemnek elemnel
elemsz elenorzi eleseg eleszt eletevet elevez elmentsek elmenyek eloenged elotunek elotunik elvar
elveszik elvet elvezuk emelte erdemel eredet erkezes ertekek ertekme ertelem esetenkent eszebe etelek
etelme etezes feladatm felelni felhosz felkelek felkerem felkolt felkosz felnotweb felold felosz felszem
felvar felveszem felvet fizeted fizetesk folyat folyhat forasra fozom fuzetek fuzetem gondolko gondolod
gyakorlo gyaloglo halban hanyat hatos hegyeso hegyeszo helyet helyezt helyzeted helyzeteket helyzetem
hianyzol hibaval hibazhat honapig honapnak honapot honlap igazna jelszokn kameras kapcsolod kapcsolta
kapuhal karacsonyra karater kenyerert kepeklet keresben kereset kereslek kertes kerulte keszitunk ketmin
kezded kezdem kezdet kezelni kihagyom kinyit kitoltotunk kived kivet kizarol konyed konyvar kovetke
kozelbe kulcsar kulcsta labdat laszik lekerul lelok licence linker magaban magahoz magara magarol
magasra magatol magukat maskara matrixa megalt megerek megerin megert megfont meghiba megismetle
megkerek megkeresek megkerlek megkertek megmert megnevet megnezem megold megtalaljak megtelni megtudha
megvar megved megveszlek megvet melyki meregz midnig mindenhol mindenme naplozas nevetek nevezek nevre
nyugat nyugtaro oszeger oszeved oszevet oszgyujt oszver othontol pakolo parolo patkany reszen sarmany
september server seting sirko szalma szamal szamti szefunk szegel szeleit szeleted szelne szelte
szemelyhi szemelyki szemen szerek szerelek szerelem szeretek szeretnek szeretnem szerettek szerverunk
szerze szetlok szetvalunk szetved szetvet szletes szoljunk szolunk szuleinek szulesz szunte szupre
szurol tanterme tanuljunk taplalkoz termeszt testerol testme teszel torlod tukorfe uresek uzeneteiket
uzenetekert uzenetemet uzenetim vagnia valakit valasat valaszat valaszst valtunk vasarlo vilmos viszke
zarolas zarolni
";

const ROWS: [&[u8]; 3] = [b"qwertyuiop", b"asdfghjkl", b"zxcvbnm"];

/// Neighbouring keys, and y/z, which the Hungarian layout swaps.
fn near(a: u8, b: u8) -> bool {
    if matches!((a, b), (b'y', b'z') | (b'z', b'y')) {
        return true;
    }
    let find = |c: u8| ROWS.iter().enumerate().find_map(|(r, keys)| keys.iter().position(|&k| k == c).map(|i| (r, i)));
    match (find(a), find(b)) {
        (Some((r, i)), Some((s, j))) => r.abs_diff(s) <= 1 && i.abs_diff(j) <= 1,
        _ => false,
    }
}

/// How many letters of `typed` stand for all of `word`, if exactly one mistake explains it.
fn typed_for(typed: &[u8], word: &[u8], open: bool) -> Option<usize> {
    let at = typed.iter().zip(word).position(|(a, b)| a != b)?;
    let (n, long) = (word.len(), word.len() >= MIN_OTHER);
    if at == 0 {
        return None;
    }
    if n >= if open { MIN_SWAPPED_OPEN } else { MIN_SWAPPED }
        && at + 1 < n
        && typed.len() >= n
        && typed[at] == word[at + 1]
        && typed[at + 1] == word[at]
        && typed[at + 2..].starts_with(&word[at + 2..])
    {
        return Some(n);
    }
    if long && at + 2 < n && typed[at..].starts_with(&word[at + 1..]) {
        return Some(n - 1);
    }
    // The key next to the right one, hit together with it.
    if long && (near(typed[at], word[at]) || near(typed[at], word[at - 1])) && typed[at + 1..].starts_with(&word[at..]) {
        return Some(n + 1);
    }
    if long && at + 1 < n && near(typed[at], word[at]) && typed[at + 1..].starts_with(&word[at + 1..]) {
        return Some(n);
    }
    None
}

/// The words of the lexicon, by first letter.
#[derive(Default)]
pub struct Vocabulary {
    /// The word, and whether anything may follow it.
    words: HashMap<u8, Vec<(String, bool)>>,
    real: Vec<&'static str>,
}

impl Vocabulary {
    /// Adds the words of a normalized entry; `open` when its last word is only a beginning.
    pub fn add(&mut self, entry: &str, open: bool) {
        let mut words = entry.split_ascii_whitespace().peekable();
        while let Some(word) = words.next() {
            if word.len() < MIN_SWAPPED || !word.bytes().all(|b| b.is_ascii_lowercase()) {
                continue;
            }
            let open = open && words.peek().is_none();
            let list = self.words.entry(word.as_bytes()[0]).or_default();
            match list.iter_mut().find(|(w, _)| w == word) {
                Some(known) => known.1 |= open,
                None => list.push((word.to_string(), open)),
            }
        }
    }

    /// Longest first, so the first repair found is the most specific one.
    pub fn finish(mut self) -> Self {
        self.real = REAL_WORDS.split_ascii_whitespace().collect();
        for list in self.words.values_mut() {
            list.sort_by(|a, b| b.0.len().cmp(&a.0.len()).then_with(|| a.0.cmp(&b.0)));
        }
        self
    }

    /// Every word with whether anything may follow it, for `examples/typo_collisions.rs`.
    pub fn all(&self) -> impl Iterator<Item = (&str, bool)> {
        self.words.values().flatten().map(|(w, open)| (w.as_str(), *open))
    }

    fn repair(&self, typed: &str) -> Option<String> {
        self.explain(typed).map(|(word, used)| format!("{word}{}", &typed[used..]))
    }

    /// The lexicon word meant by `typed`, and how many of its letters stand for that word.
    pub fn explain(&self, typed: &str) -> Option<(&str, usize)> {
        if typed.len() < MIN_SWAPPED || self.real.iter().any(|w| typed.starts_with(w)) {
            return None;
        }
        let words = self.words.get(&typed.as_bytes()[0])?;
        if words.iter().any(|(word, _)| typed == word) {
            return None;
        }
        for (word, open) in words {
            if *open && typed.starts_with(word.as_str()) {
                return None; // already the longest word it can be
            }
            if let Some(used) = typed_for(typed.as_bytes(), word.as_bytes(), *open) {
                if typed.is_char_boundary(used) && (*open || used == typed.len()) {
                    return Some((word, used));
                }
            }
        }
        None
    }

    /// The (normalized) text with its mistyped words repaired, or `None` when there is none.
    pub fn repaired(&self, normalized: &str) -> Option<String> {
        let mut changed = false;
        let mut out = String::with_capacity(normalized.len() + 8);
        out.push(' ');
        for word in normalized.split_ascii_whitespace() {
            match self.repair(word) {
                Some(better) => {
                    changed = true;
                    out.push_str(&better);
                }
                None => out.push_str(word),
            }
            out.push(' ');
        }
        changed.then_some(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vocabulary() -> Vocabulary {
        let mut v = Vocabulary::default();
        v.add(" megverlek", true);
        v.add(" nem hianyoznek ", false);
        v.finish()
    }

    #[test]
    fn repairs_one_mistake_of_each_kind() {
        let v = vocabulary();
        for typed in ["megvrelek", "megvelek", "megvwerlek", "megvwrlek", "megvrelek"] {
            assert_eq!(v.repair(typed).as_deref(), Some("megverlek"), "{typed}");
        }
        assert_eq!(v.repair("megvreleketek").as_deref(), Some("megverleketek"));
        assert_eq!(v.repair("hianyoznke").as_deref(), Some("hianyoznek"));
    }

    #[test]
    fn leaves_everything_else() {
        let v = vocabulary();
        // Right, still being typed, wrong first letter, two mistakes, far key, not the whole word.
        for typed in ["megverlek", "megverle", "negverlek", "mgevrelek", "megvplek", "hianyoznkem", "nme"] {
            assert_eq!(v.repair(typed), None, "{typed}");
        }
        assert_eq!(v.repair("megvedlek"), None);
        assert_eq!(v.repaired(" szia megverlek "), None);
        assert_eq!(v.repaired(" szia megvrelek ma ").as_deref(), Some(" szia megverlek ma "));
    }
}
