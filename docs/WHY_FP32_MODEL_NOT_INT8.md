# INT8 decision note (3.4.0, ticket #8)

**For the owner. Verdict: not yet. Keep the FP32 model in 3.4.0.** A static QDQ INT8 build is
31–38 % faster on a PC and less than a third of the size, but its scores drift up to 0.36 from
FP32, and whether it still finds real nudity cannot be measured with the material we are allowed
to use. Nothing in the app changed: same model file, same SHA-256 pin, same licence files.

## What was built

One static QDQ model from the shipped `safeframe_vision_320.onnx` (NudeNet 320n, AGPL-3.0), with
`tools/eval/build_int8_model.py`: onnxruntime 1.31 `quantize_static`, per-channel QInt8 weights, QUInt8
activations, calibrated on 400 tiles of 200 generated harmless screens (seed 4242, never the
evaluation seed), cut exactly as the app cuts them. Five variants, kept out of git in `_tmp_int8/`:

| Variant (kept FP32) | Size | False masks on 150 harmless screens (FP32: 2) | Score drift vs FP32 | PC speed, two tiles in parallel |
| --- | --- | --- | --- | --- |
| none (whole graph INT8) | 3.4 MB | 0 | **every class score 0**: unusable | – |
| decode (box/score decoding) | 3.4 MB | 0 | mean 0.07, max 0.19 | p50 −39 % |
| **last** (decoding + last branch convs) | 3.4 MB | 0 | mean 0.07, max 0.18, top-score max 0.36 | **p50 −31 … −38 %** |
| head (whole detection head) | 5.6 MB | 1 (now strong, 0.63 → 0.85) | mean 0.07–0.09, max 0.22 | p50 −25 % |
| head, percentile calibration | 5.6 MB | 1 | max 0.17, top-score max 0.52 | not measured |

FP32: 12.2 MB. "Score drift" is the score change of the same detection (same class, box IoU ≥ 0.5;
worst box IoU 0.84) on the harmless screens; "top-score" is each tile's highest score per class,
over all 18 classes (`accuracy_diff.py --model-b`). Speed: `onnx_benchmark.py --model-b`, the app's
session options with pinned dims, two sessions in parallel, 200–300 interleaved pairs on this PC
(x86, 2 threads each; onnxruntime 1.31, the PC's): FP32 pair p50 25–28 ms, `last` 12–17 ms (three runs). The CPU-time
column is not usable on Windows (15.6 ms ticks). The best candidate
is `last` (SHA-256 `17e47661…c5bc04`, reproducible byte for byte with the command below).

## Why not yet

1. **Recall cannot be checked.** Calibration and evaluation use harmless screens only (AGENTS.md
   §16). Their activations never reach the range real nudity produces, so the INT8 ranges may clip
   exactly the strong signals the app depends on. A model that masks *fewer* harmless screens may
   also mask fewer real ones; the harmless set cannot tell the two apart.
2. **The drift is the size of our margins.** Weak detections wait for confirmation below 0.75
   (0.60 floor + 0.15), and bare genitalia/anus are masked at once from 0.80. A drift of 0.18–0.36
   moves boxes across both lines, in both directions (one harmless box went from weak 0.63 to a
   strong 0.85 in the `head` variant).
3. **Not measured on a phone.** There is no device here. From 3.4.0 the app runs onnxruntime-android
   1.23.2 (#4) on ARM; QDQ speed-ups there are usually larger than on x86, but the 2.11.0 rule asks for the number,
   not the guess (GEMINI.md §3A).
4. The 2.11.0 conditions are only partly met: one static model and the head kept in FP32 yes;
   real-screenshot calibration (no `tools/eval/screens/` on this PC), per-class agreement with
   FP32 on real content, and an ARM measurement no.

## What would make it a yes

- **Shadow run on a test phone (needs a debug-only app change, owner's call):** the phone runs the
  INT8 candidate next to FP32 on the same tiles and logs only the two scores per detection to the
  detection log (numbers, no image). `accuracy_diff.py` then gives per-class flips on real content.
  Suggested bar: no masked → unmasked flip for exposed classes and |score drift| p99 ≤ 0.05 on
  detections over 0.50.
- The `ORT0`/`ORT1` stage times of `[PerfMetrics]` (#2) on an arm64 and an armv7 phone with
  onnxruntime 1.23.2, FP32 vs the candidate: at least −30 % p90 to be worth a model change.
- Recalibrate with real harmless screenshots (`tools/eval/collect_screens.sh`), still harmless only.

## If the owner says yes later

The INT8 file **replaces** FP32 (never a second file): new SHA-256 pin, `MODEL-NOTICE.txt` names it a
modified AGPL-3.0 work (quantization; source and the build command published), the ONNX metadata
already carries Ultralytics/AGPL plus a `safeframe_modification` entry, the Integrity screen's
attribution, docs/CHANGES and GEMINI.md §3A. Build:

```bash
pip install onnx onnxruntime pillow numpy
python tools/eval/build_int8_model.py --exclude last        # -> _tmp_int8/safeframe_vision_320_qdq_last_minmax.onnx
python tools/eval/accuracy_diff.py --model-b _tmp_int8/safeframe_vision_320_qdq_last_minmax.onnx
python tools/eval/onnx_benchmark.py --model-b _tmp_int8/safeframe_vision_320_qdq_last_minmax.onnx
```

Question for the owner: is any score drift acceptable on the masked classes, and how much?
