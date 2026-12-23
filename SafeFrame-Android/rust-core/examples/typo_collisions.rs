//! Which correctly spelled words would the typo repair change? One word per line on stdin; prints
//! `word<TAB>letters taken<TAB>lexicon word` for each. The second column of what this finds in real Hungarian text belongs in
//! `REAL_WORDS` (`src/typo_repair.rs`), see docs/TEXT_RISK_EVAL.md. `--words` prints
//! the lexicon words instead.

use std::io::{self, BufRead, Write};

fn main() {
    if std::env::args().any(|a| a == "--words") {
        for word in safeframe_native::text_risk::vocabulary_for_tools() {
            println!("{word}");
        }
        return;
    }
    let mut out = io::BufWriter::new(io::stdout().lock());
    for line in io::stdin().lock().lines() {
        let word = line.expect("stdin is not valid UTF-8");
        if let Some((taken, meant)) = safeframe_native::text_risk::repair_for_tools(&word) {
            writeln!(out, "{word}\t{taken}\t{meant}").expect("stdout closed");
        }
    }
}
