//! Runs the phone's text risk classifier over sentences from stdin, for `tools/eval/text_risk_eval.py`.
//!
//! Input: one JSON string per line. Output, in the same order, one JSON object per line:
//! `{"level":0..3,"category":-1..3,"scores":[bullying,grooming,personal_data,self_harm]}`.
//! With `--trace` it also has `"hits"`: every rule that scored, with the words it matched. The hits
//! quote the sentence, so this is for test sentences on a computer, never for anybody's messages.
//!
//! ```text
//! echo '"szia, mikor jössz?"' | cargo run --release --example text_risk_eval
//! ```

use std::io::{self, BufRead, Write};

use safeframe_native::text_risk::classify_traced;

fn main() {
    let trace = std::env::args().any(|a| a == "--trace");
    let stdin = io::stdin();
    let mut out = io::BufWriter::new(io::stdout().lock());
    for (i, line) in stdin.lock().lines().enumerate() {
        let line = line.expect("stdin is not valid UTF-8");
        let text: String = serde_json::from_str(&line)
            .unwrap_or_else(|e| panic!("line {} is not a JSON string: {e}", i + 1));
        let mut hits = Vec::new();
        let r = classify_traced(&text, |h| {
            if trace {
                hits.push(serde_json::json!({
                    "kind": h.kind, "rule": h.rule, "index": h.index, "word": h.word,
                    "with": h.with, "category": h.category, "weight": h.weight,
                }));
            }
        });
        let mut row = serde_json::json!({ "level": r.level, "category": r.category, "scores": r.scores });
        if trace {
            row["hits"] = hits.into();
        }
        writeln!(out, "{row}").expect("stdout closed");
    }
}
