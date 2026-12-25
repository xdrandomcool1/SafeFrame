# Tools (`tools/`)

Offline scripts for evaluating `SafeFrame Vision` accuracy/speed and capturing app screenshots.

## `tools/eval/` — AI Accuracy, Skin Fairness & Benchmarks

| File | Purpose |
| :--- | :--- |
| `false_positive_eval.py` | Evaluates false-positive rate on harmless synthetic or collected screens; `--grid` adds the live 11-square path, per screen type |
| `grid_eval.py` | The live 11-square path as the app sees it (640 px capture, shipped Rust engine): false masks before/after `CrossScaleCheck`, faces it would lose (`--faces`), steps until new content is looked at (`--order`), screens for `GridPipelineTest` (`--export`) |
| `accuracy_diff.py` | Compares two configs or models side-by-side on harmless screens, swatches, and logs |
| `test_accuracy_diff.py` | Unit tests for `accuracy_diff.py` |
| `skin_fairness.py` | Tests skin-tone filtering across Monk Skin Tone swatches (light to dark) |
| `detection_log_replay.py` | Replays anonymised detection logs to test threshold/size rules |
| `temporal_confirm_sim.py` | Simulates temporal confirmation windows ("2 of last 3 frames") |
| `tile_reuse_sim.py` | Simulates skipping unchanged screen tiles |
| `geometry_eval.py` | Checks screen capture mapping, landscape bands, and tile stretching |
| `onnx_benchmark.py` | Benchmarks ONNX Runtime latency and thread/EP settings |
| `build_int8_model.py` | Experimental static QDQ INT8 model builder (see `docs/WHY_FP32_MODEL_NOT_INT8.md`) |
| `collect_screens.sh` | Captures harmless screenshots from a test phone/emulator into `tools/eval/screens/` |
| `protection2_eval.py` | Protection 2.0 CLI (stdlib only, JSON): versioned harmless/hard-negative matrix, rule-dump validation, numeric-only shadow replay, MST 1–10 fairness, geometry/temporal sims, same-phone PerfMetrics canary comparison — see `docs/PROTECTION_2_EVAL.md` |
| `protection2_rules.py` | Rule mirror (MaskRules/SizeRule/decideCovered), reason catalog, dump/matrix/report schemas + validation, deterministic case generation (shared by the CLI and its tests) |
| `protection2_matrix.json` | Curated starter evaluation matrix (matrixVersion 1): 25 behavior-pinning harmless/hard-negative numeric cases |
| `text_risk_eval.py` | Measures the Hungarian text risk classifier (the phone's Rust engine) on the team's own blind-labelled sentences: recall, false alarms, 95 % intervals, agreement, frozen test sets — see `docs/TEXT_RISK_EVAL.md` |
| `text_risk_bench.py` | 10 000 generated Hungarian sentences (frames in `text_risk_bench_frames.txt`) through the same engine, with a log of every rule behind every decision; `--mondat "…"` explains one sentence. For development, not a citable accuracy |
| `text_risk_bench_fresh.txt` | Control sentences written before the rules for indirect wording; run with `text_risk_bench.py --friss`, never edit afterwards |
| `test_text_risk_eval.py` | Unit tests for `text_risk_eval.py` and `text_risk_bench.py` (stdlib only; one test builds the Rust engine) |
| `test_protection2_eval.py` | Unit tests for `protection2_eval.py` / `protection2_rules.py` (54 tests, stdlib only) |

## `tools/screens/` — Automated UI Screenshots

| File | Purpose |
| :--- | :--- |
| `capture_android_screenshots.py` | Captures Android UI screenshots from an emulator/device |
| `capture_ios_screenshots.py` | Captures iOS Parent app screenshots from the iOS Simulator (used in CI) |
