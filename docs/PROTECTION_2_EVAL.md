# Protection 2.0 evaluation tooling

Image-free, text-free, phone-id-free evaluation tooling for the detection/mask rule layer.
Standard library only (Python 3.8+; no numpy/PIL/onnxruntime needed), JSON output,
deterministic seeds. **Synthetic or explicitly harmless numeric inputs only — no explicit
image is used, generated or needed anywhere in this tooling.**

Files:

| File | Purpose |
| :--- | :--- |
| `tools/eval/protection2_eval.py` | the CLI (`matrix`, `dump`, `compare`, `mst`, `sim`, `perf`) |
| `tools/eval/protection2_rules.py` | rule mirror (MaskRules/SizeRule/decideCovered), reason catalog, dump/matrix/report schemas + validation, deterministic case generation |
| `tools/eval/protection2_matrix.json` | the curated starter matrix (matrixVersion 1), 25 behavior-pinning cases |
| `tools/eval/test_protection2_eval.py` | 54 unit tests |
| `docs/PROTECTION_2_SCHEMA.md` | the machine-readable schemas for detector integrators |

Every report carries an `evidence` block that separates four things and never blurs them:

- `measuredFalsePositives`: `measured` only when the numbers come from a real model run on
  harmless screens or detection logs (`false_positive_eval.py`, `accuracy_diff.py --log`);
  `synthetic-only` for numeric profiles through the Python rule mirror.
- `parity`: `not-compared`, or measured on the compared records/reports.
- `recall`: always `unavailable` here — no explicit/true-positive input exists in this
  tooling, so no recall or accuracy number may be claimed from it.
- `phoneMetrics`: `unmeasured` unless a same-phone `[PerfMetrics]` canary was captured and
  compared with `perf` (which enforces the same-device rule); even then it is a single-phone
  canary, not a fleet claim.

## Exact commands

```bash
# 1. Run the curated starter matrix (regression baseline; exit 0, 0 false masks expected)
python3 tools/eval/protection2_eval.py matrix

# 2. Gate: exit 1 when false masks appear (CI-style release gate)
python3 tools/eval/protection2_eval.py matrix --max-false-masks 0

# 3. Generate a deterministic boundary-exploration matrix and save it
python3 tools/eval/protection2_eval.py matrix --generate 200 --seed 7 --save-matrix /tmp/m.json

# 4. Run a matrix against a candidate rule config (preset or remote-config JSON)
python3 tools/eval/protection2_eval.py matrix --file /tmp/m.json --rules candidate-config.json

# 5. Diff two matrix reports (rule-change parity check)
python3 tools/eval/protection2_eval.py matrix --out /tmp/base.json
python3 tools/eval/protection2_eval.py matrix --rules 3.4.0 --out /tmp/cand.json
python3 tools/eval/protection2_eval.py compare --report-a /tmp/base.json --report-b /tmp/cand.json

# 6. Rule dump: template for integrators, then validate/summarize a real dump
python3 tools/eval/protection2_eval.py dump --template
python3 tools/eval/protection2_eval.py dump --file shadow.ndjson     # exit 1 on malformed lines

# 7. Numeric-only shadow replay: re-decide a dump's inputs through candidate rules
python3 tools/eval/protection2_eval.py compare --dump shadow.ndjson --rules candidate-config.json
python3 tools/eval/protection2_eval.py compare --dump shadow.ndjson --rules candidate.json --gate-added

# 8. MST 1-10 swatch fairness (numeric colour math; skin_fairness.py remains the numpy reference)
python3 tools/eval/protection2_eval.py mst --rules strict,fair,skin32,skin

# 9. Geometry / temporal simulations (deterministic seeds)
python3 tools/eval/protection2_eval.py sim geometry --seed 7
python3 tools/eval/protection2_eval.py sim temporal --seed 7

# 10. Same-phone [PerfMetrics] canary comparison (raw logs or device_perf_capture summaries)
python3 tools/eval/protection2_eval.py perf \
    --baseline runs/perf/3.7.12/still.summary.json \
    --candidate runs/perf/3.7.13/still.summary.json \
    --device-a Pixel-7 --device-b Pixel-7 \
    --version-code-a 105 --version-code-b 106 --gate-regressions

# Tests
python3 tools/eval/test_protection2_eval.py
```

All commands print one JSON document on stdout; `--out PATH` additionally writes it to a file.
Exit codes: `0` ok, `1` validation errors / gate tripped / same-phone violation, `2` usage error.

## What each command measures (and what it does not)

- `matrix` runs every case through the Python mirror of `MaskRules.decide` /
  `decideCovered` and counts, per class and per reason: matches, **false masks** (expect
  `no-mask`, rules masked), **missed covers** (expect `mask`, rules did not mask) and
  **notEvaluable** (covered class without halo inputs, or an unavailable skin share — never
  counted as pass or fail, never fabricated). The curated starter matrix pins the owner's
  documented intents (rule 17 swimwear/T-shirt boundary, the gray-box and EXPLICIT_ALWAYS
  fail-safes, the inclusive 0.45 floor). A *generated* matrix explores the boundary profile
  space; its false-mask count measures how much of that synthetic space the rule layer masks,
  **not** model false positives on screens — those are measured by `false_positive_eval.py`
  with the real model.
- `dump` validates a rule dump (dumpVersion 1, see the schema doc): malformed values
  (score outside [0,1], NaN, negative area, unknown reason, decision/reason mismatch,
  unknown fields, wrong version) are rejected with line numbers; unavailable values
  (`skinShare: null` + `skinAvailable: false`) are accepted and counted, never fabricated.
- `compare --dump` is the numeric-only shadow comparison: it re-decides each dump record's
  numeric inputs through the candidate rules and reports decision flips (`dropped` /
  `added`), reason drift (same decision, different reason path), per-class counts and
  transitions. No model run, no images. `--gate-added` exits 1 when the candidate adds masks.
- `mst` reports, per skin rule (strict / fair / skin32 / skin 3.4.0) and per Monk Skin Tone
  1-10, the share of swatch boxes wrongly dropped by the skin filter, over 6 light levels,
  4 casts, 10 backgrounds, with sensor-like noise (deterministic seed). It also reports
  clearly non-skin boxes still masked (should be 0) and skin-coloured fabric (reported, not
  expected to be 0). It is a stdlib re-implementation of `skin_fairness.py`'s colour maths
  (different noise RNG, so exact counts can differ); keep both in step.
- `sim geometry` checks the letterbox round-trip, the two-tile rects and the 11 grid region
  rects numerically. `sim temporal` runs the TemporalConfirm Monte Carlo (window 1 vs
  window 2, "2 of the last 3") plus deterministic pattern checks (alternating hit/miss:
  window 1 never plates, window 2 plates from the second hit; consecutive hits: both plate
  at the same frame). Simulations, not phone measurements.
- `perf` compares two `[PerfMetrics]` captures **on the same phone** (it refuses different
  `--device-a`/`--device-b`). Medians are computed over known values only; `?`-logged
  sensors count as unknown, never as 0; RAM is heap, not PSS. Fields with no known sample on
  either side are `unavailable` and never compared. Verdicts are `improved` / `regressed` /
  `parity` (within `--tolerance` %, default 5) / `unavailable`, per field and per pipeline
  stage (p50/p90). Malformed PerfMetrics lines are counted, not silently dropped.

## Shadow/canary protocol (required before claiming any win)

1. **Shadow first, numeric only.** Emit a rule dump from the candidate build on harmless
   screens (dumpVersion 1 records: class, score, boxArea, aspect, skinShare + availability,
   decision, reason — no images, no text, no phone ids). Replay it through the baseline and
   candidate rules with `compare --dump`. Any `added` flip is a new mask on recorded input:
   investigate before canary. Any `dropped` flip on an expect-mask pattern is a coverage
   regression.
2. **Matrix parity.** Run the starter matrix under both rule sets (`matrix --rules …` +
   `compare --report-a/--report-b`). The curated cases must stay at 0 false masks / 0 missed
   covers; a delta is a rule-behavior change and must be explained in the changelog.
3. **Measured false positives.** Run `false_positive_eval.py` (generated harmless screens,
   real model) and, when available, `accuracy_diff.py --log` on detection logs. These are
   the only measured false-positive numbers; the matrix and dump numbers are synthetic /
   numeric replays and must be labeled as such.
4. **Same-phone canary.** Capture `[PerfMetrics]` on one physical phone with
   `SafeFrame-Android/tools/device_perf_capture.py` for the baseline build, then the
   candidate build, same scenes, same tail lines. Compare with `perf` (same `--device-a` /
   `--device-b`, record `--version-code-a/b` and the model SHA-256). Availability flags
   must be read honestly: a `?`-logged sensor is unknown, never 0; no thermal or speed win
   may be claimed from unavailable sensors or from a different phone.
5. **Rollback.** Every compare/perf report carries a `rollback` pointer: republish the
   previous APK (release first, then universal) or restore the previous relay `config.json`;
   kill switches `"scheduler": 0`, `"motion": 0`, `"tiles": 1`, `"holdMaxMs": 0`. A canary
   with any `regressed` field beyond tolerance rolls back first, investigates second.
6. **Honesty in reports and changelogs.** Distinguish always: measured false positives
   (model on harmless screens/logs), parity (numeric replay / report diff), unavailable
   recall (no true-positive inputs exist here), unmeasured phone metrics (no same-phone
   canary). Never write a recall, accuracy, speed or thermal win that was not measured.

## Keeping the mirrors in step

`protection2_rules.py` mirrors `MaskRules` / `SizeRule` / `SkinTone` / `DetectionTuning`
in `SafeFrame-Android/app/ai/detector/DetectionMathAndSkinFilter.kt` and the config clamps
of `accuracy_diff.py` (same presets and field names, so one remote-config JSON works in
both). When the app's rules change, update the mirror, the reason catalog version, the
starter matrix expectations and the tests in the same change. The MST colour maths mirrors
`skin_fairness.py`; `perf` reuses `SafeFrame-Android/tools/device_perf_capture.py`'s parser
and summarizer rather than re-implementing them.
