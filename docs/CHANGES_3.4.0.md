# 3.4.0

## Accuracy diff tool (`tools/eval/accuracy_diff.py`)

One command shows what a detection change adds and drops, per NudeNet class, without any explicit
image: `python tools/eval/accuracy_diff.py --old <preset|config.json> --new <preset|config.json>
[--model-b <onnx>] [--log <ndjson>...]`. It decides every detection-log line again with both
configs, runs the 150 harmless generated screens of `benign_eval.py` through both sides (every mask
there is a false mask) and measures the skin swatches of `skin_fairness.py`. With `--model-b` it
also gives the per-class score drift between the shipped model and a candidate. Configs use the
remote-config fields (clamped as the app clamps them) plus three built-in rules for comparing app
versions; presets `default` (3.3.0), `3.2.0`, `3.1.0`. Checks: `tools/eval/test_accuracy_diff.py`.
How to use it: docs/RUNBOOK.md "Accuracy diff".

First numbers (this PC, seed 2026):

- `--old default --new default`: 0 dropped, 0 added on every part (sanity check).
- `--old 3.2.0 --new default` (the 3.3.0 tile-geometry fix alone): false masks on the harmless
  screens 1 → 2 images of 150 (one BUTTOCKS_EXPOSED box added; both false masks are weak, so they
  show only after a second frame confirms them).
- `--old 3.1.0 --new default` on the local log (2026-11-23/24, app 2.3.0–2.5.0, 1 059 detections
  after the repeat rule): masks 319 → 44; dropped are the covered classes (221), and exposed classes
  under the 0.60 floor or the 70 % skin share (54); nothing added.
- Skin swatches, 90 % skin boxes, 3.2.0+ rule: dropped 67 / 66 / 56 / 39 / 28 / 7 / 14 / 36 / 92 / 97 %
  for MST 1–10 (already noted in CHANGES_3.2.0.md; the tool now shows it on every comparison).

No app, relay or wire change.
