#!/usr/bin/env python3
"""3.1.0 "2 of the last 3" confirmation (TemporalConfirm window 2) vs the 3.0.0 previous frame.

Two parts, no explicit image anywhere:

1. False plates: harmless generated screens (false_positive_eval.py) scrolled frame by frame (random 0..45
   px per frame, sensor noise), each frame through the app pipeline (two tiles, 320x320 letterbox,
   the fair skin share, the mask rules), then the temporal check with window 1 and window 2.
   Counts frames that show a plate. Every plate here is a false plate.
2. Latency and coverage (Monte Carlo): a weak true detection that the model sees on an analysed
   frame with probability p. Median / p90 time to the first plate and the share of time covered,
   at 5 FPS with 700 ms plate persistence (GEMINI.md §3C, §6). Strong detections (score >=
   threshold + 0.15) and bare genitalia/anus >= 0.80 are masked at once in both rules.

    python tools/eval/temporal_confirm_sim.py              # 150 sequences x 8 frames + the Monte Carlo
    python tools/eval/temporal_confirm_sim.py -n 0         # Monte Carlo only (no model)
"""
import argparse
import os
import random
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import false_positive_eval as be  # noqa: E402

PART = {3: 1, 16: 1, 2: 2, 17: 2, 0: 3, 4: 3, 14: 4, 6: 5, 15: 5, 5: 6, 13: 7}
MARGIN, MATCH_IOU = 0.15, 0.30


def frame_boxes(det, frame):
    """(cls, score, area, skin, box) after the part-aware NMS, with the fair skin share."""
    cands = []
    w, h = frame.size
    orig_finish = be.Detector._finish
    be.Detector._finish = staticmethod(lambda c: c)
    try:
        cands, _ = det.detect(frame)
    finally:
        be.Detector._finish = orig_finish
    kept = []
    for s, cls, b, skin in sorted(cands, key=lambda c: -c[0]):
        if all(PART[cls] != PART[k[0]] or be.iou(k[4], b) <= be.IOU_THRESHOLD for k in kept):
            kept.append((cls, s, (b[2] - b[0]) * (b[3] - b[1]), skin, b))
    return kept


def plates(seq, window):
    hist, shown_frames = [], 0
    for dets in seq:
        cur, shown = [], False
        for cls, s, area, skin, box in dets:
            why = be.decide_250(cls, s, area, skin)
            if why != "below":
                cur.append((PART[cls], box))
            if why != "mask":
                continue
            th = be.size_threshold(be.CLASS_THRESHOLD[cls], area)
            if (cls in (4, 14, 6) and s >= be.EXPLICIT_ALWAYS) or s >= th + MARGIN:
                shown = True
                continue
            if any(p == PART[cls] and be.iou(b, box) >= MATCH_IOU for prev in hist[-window:] for p, b in prev):
                shown = True
        shown_frames += shown
        hist.append(cur)
    return shown_frames


def false_plates(n, frames, seed):
    from PIL import Image
    det = be.Detector(os.path.join(be.MODELS, "safeframe_vision_320.onnx"))
    rng, nrng = random.Random(seed), np.random.default_rng(seed)
    totals = {1: [0, 0], 2: [0, 0]}
    for _, img in be.screens(n, seed):
        W, H = img.size
        ext = Image.new("RGB", (W, H + 400), (255, 255, 255))
        ext.paste(img, (0, 0))
        ext.paste(img.crop((0, 0, W, 400)), (0, H))
        step = rng.randint(0, 45)
        seq = []
        for k in range(frames):
            fr = ext.crop((0, k * step, W, k * step + H)).resize((W // 2, H // 2), Image.BILINEAR)
            a = np.asarray(fr, dtype=np.float32) + nrng.normal(0, 2.0, (H // 2, W // 2, 3))
            seq.append(frame_boxes(det, Image.fromarray(np.clip(a, 0, 255).astype(np.uint8))))
        for win in (1, 2):
            p = plates(seq, win)
            totals[win][0] += p
            totals[win][1] += p > 0
    for win in (1, 2):
        name = "3.0.0 previous frame" if win == 1 else "3.1.0 2 of last 3  "
        print(f"{name}: false plates on {totals[win][0]}/{n * frames} frames ({totals[win][0] / (n * frames):.2%}),"
              f" sequences with a plate {totals[win][1]}/{n}")


def monte_carlo(trials=20000, fps=5, persist_ms=700, frames=50, seed=1):
    print(f"\nWeak true detection seen with probability p per analysed frame ({fps} FPS, {persist_ms} ms persistence):")
    print("p     3.0.0 first plate median/p90, covered | 3.1.0 first plate median/p90, covered")
    dt = 1000 / fps
    for p in (0.3, 0.5, 0.7, 0.9, 1.0):
        out = []
        for win in (1, 2):
            rng = random.Random(seed)
            first, cover = [], 0.0
            for _ in range(trials):
                hits = [rng.random() < p for _ in range(frames)]
                last, f, cov = -1e9, None, 0
                for k in range(frames):
                    if hits[k] and any(hits[max(0, k - win):k]):
                        last = k * dt
                        f = k * dt if f is None else f
                    cov += k * dt - last <= persist_ms
                if f is not None:
                    first.append(f)
                cover += cov / frames
            first.sort()
            out.append(f"{first[len(first) // 2]:5.0f}/{first[int(len(first) * 0.9)]:5.0f} ms, {cover / trials:5.1%}")
        print(f"{p:.1f}   {out[0]}            | {out[1]}")


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("-n", type=int, default=150, help="harmless sequences (0 = Monte Carlo only)")
    p.add_argument("--frames", type=int, default=8)
    p.add_argument("--seed", type=int, default=7)
    a = p.parse_args()
    if a.n > 0:
        false_plates(a.n, a.frames, a.seed)
    monte_carlo()


if __name__ == "__main__":
    main()
