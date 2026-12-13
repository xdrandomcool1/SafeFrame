#!/usr/bin/env python3
"""Builds a static QDQ INT8 candidate of the shipped model, for the owner's decision (#8).

Never for the app as it stands: AGENTS.md §3 makes the model an owner decision, and a future INT8
build must be ONE static QDQ model for every phone. The output goes to _tmp_int8/ (git-ignored);
compare it with accuracy_diff.py --model-b and onnx_benchmark.py --model-b, see docs/WHY_FP32_MODEL_NOT_INT8.md.

Calibration uses only the harmless generated screens of false_positive_eval.py, cut into the app's
tiles (half-resolution capture, two overlapping tiles, 320x320 letterbox with gray 114), with a
seed the evaluation does not use. No image is written to disk.

    pip install onnx onnxruntime pillow numpy
    python tools/eval/build_int8_model.py                       # --exclude head, MinMax, 200 screens
    python tools/eval/build_int8_model.py --exclude none --method percentile

--exclude keeps part of the YOLOv8 detection head (/model.22/) in FP32:
  none    every node quantized
  decode  the box/score decoding after the branch convolutions (DFL, anchors, sigmoid, concat)
  last    decode + the last convolution of each box/class branch (cv2.x.2, cv3.x.2)
  head    the whole head (branch convolutions and decoding); backbone and neck INT8

The result keeps the source model's metadata (Ultralytics, AGPL-3.0) and adds what was changed.
"""
import argparse
import os
import sys
import tempfile
import time

import numpy as np
import onnx
from onnxruntime.quantization import (CalibrationDataReader, CalibrationMethod, QuantFormat, QuantType,
                                      quantize_static)
from onnxruntime.quantization.shape_inference import quant_pre_process
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import accuracy_diff as ad  # noqa: E402
import false_positive_eval as be  # noqa: E402

OUT_DIR = os.path.join(be.ROOT, "_tmp_int8")
CALIB_SEED = 4242  # false_positive_eval.py / accuracy_diff.py evaluate on 2026, temporal_confirm_sim.py on 7
LETTERBOX = {"tiles": 2, "tileGeometry": "letterbox"}


class Screens(CalibrationDataReader):
    def __init__(self, n, seed, name):
        self.name = name
        self.tensors = []
        for _, screen in be.screens(n, seed):
            w, h = screen.size
            frame = screen.resize((max(1, w // 2), max(1, h // 2)), Image.BILINEAR)
            self.tensors.extend(t[0] for t in ad.tile_tensors(frame, LETTERBOX))
        self.it = iter(self.tensors)

    def get_next(self):
        x = next(self.it, None)
        return None if x is None else {self.name: x}

    def rewind(self):
        self.it = iter(self.tensors)


def excluded(model, mode):
    head = [n.name for n in model.graph.node if n.name.startswith("/model.22/")]
    branch = [n for n in head if "/cv2." in n or "/cv3." in n]
    if mode == "none":
        return []
    if mode == "decode":
        return [n for n in head if n not in branch]
    if mode == "last":
        last = [n for n in branch if n.endswith(".2/Conv")]
        return [n for n in head if n not in branch] + last
    return head


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0],
                                formatter_class=argparse.RawDescriptionHelpFormatter, epilog=__doc__.split("\n\n", 1)[1])
    p.add_argument("--exclude", choices=["none", "decode", "last", "head"], default="head")
    p.add_argument("--method", choices=["minmax", "percentile", "entropy"], default="minmax")
    p.add_argument("-n", type=int, default=200, help="harmless calibration screens (2 tiles each)")
    p.add_argument("--seed", type=int, default=CALIB_SEED)
    p.add_argument("--out", help="output .onnx (default _tmp_int8/safeframe_vision_320_qdq_<exclude>_<method>.onnx)")
    a = p.parse_args()

    src = ad.SHIPPED_MODEL
    out = os.path.abspath(a.out or os.path.join(OUT_DIR, f"safeframe_vision_320_qdq_{a.exclude}_{a.method}.onnx"))
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    t0 = time.time()
    with tempfile.TemporaryDirectory() as tmp:
        pre = os.path.join(tmp, "pre.onnx")
        quant_pre_process(src, pre, skip_symbolic_shape=True)  # the dims are symbolic (batch, height, width)
        model = onnx.load(pre)
        name = model.graph.input[0].name
        reader = Screens(a.n, a.seed, name)
        keep_fp32 = excluded(model, a.exclude)
        method = {"minmax": CalibrationMethod.MinMax, "percentile": CalibrationMethod.Percentile,
                  "entropy": CalibrationMethod.Entropy}[a.method]
        # onnxruntime writes its shape-inference scratch (sym_shape_infer_temp.onnx, *.data) into the
        # working directory; keep it in the temporary one.
        cwd = os.getcwd()
        os.chdir(tmp)
        try:
            quantize_static(
                pre, out, reader, quant_format=QuantFormat.QDQ, per_channel=True,
                weight_type=QuantType.QInt8, activation_type=QuantType.QUInt8, calibrate_method=method,
                nodes_to_exclude=keep_fp32,
                extra_options={"CalibPercentile": 99.999} if a.method == "percentile" else {},
            )
        finally:
            os.chdir(cwd)
    q = onnx.load(out)
    meta = {p.key: p.value for p in onnx.load(src).metadata_props}
    meta["safeframe_modification"] = (
        f"Static QDQ INT8 of safeframe_vision_320.onnx (NudeNet 320n, AGPL-3.0): onnxruntime "
        f"quantize_static, per-channel QInt8 weights, QUInt8 activations, {a.method} calibration on "
        f"{len(reader.tensors)} tiles of generated harmless screens, head kept FP32: {a.exclude}. Candidate only.")
    del q.metadata_props[:]
    for k, v in meta.items():
        q.metadata_props.add(key=k, value=v)
    onnx.save(q, out)
    print(f"{out}: {os.path.getsize(out) / 1e6:.1f} MB (FP32 {os.path.getsize(src) / 1e6:.1f} MB),"
          f" {len(reader.tensors)} calibration tiles, {len(keep_fp32)} nodes kept FP32,"
          f" {time.time() - t0:.0f} s")


if __name__ == "__main__":
    main()
