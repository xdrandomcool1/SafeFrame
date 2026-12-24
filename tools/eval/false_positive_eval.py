#!/usr/bin/env python3
"""False masks on harmless screens: the app's pipeline with the 2.4.0 and the 2.5.0 rules.

Generates screenshot-like, harmless images in memory (colourful Instagram-style text posts,
menus, chat, feed grids, solid screens, clothed drawn figures, photo-like close-ups of a person in
a T-shirt or top, abstract skin-tone shapes and grids of small thumbnails), runs them through the same
pipeline as the app (half-resolution capture, two overlapping tiles on a tall frame, 320x320
letterbox with gray 114, NudeNet 320n, face suppression, one NMS) and counts the masks:

- 2.4.0: score >= class threshold;
- 2.5.0: class threshold + size rule + skin filter (MaskRules.decide in ai/DetectionMath.kt); from
  3.1.0 the skin filter is the app's fair share (SkinTone.ratioFair) unless --skin-rule 2.5; from
  3.2.0 the app's rules are --skin-rule 3.2 (SkinTone.ratioSkin over 70 %, no box under 0.60, no
  covered classes; the 2.4.0 column then also leaves the covered classes out).

Every mask on these images is a false mask. The images are never written to disk (AGENTS rule:
no images are saved, sent or committed); only the counts are printed.

    pip install onnxruntime pillow numpy
    python tools/eval/false_positive_eval.py                 # 150 images, the app's only model (FP32)
    python tools/eval/false_positive_eval.py -n 300 --seed 7

From 2.11.0 the app ships one model (app/ai/model/safeframe_vision_320.onnx, FP32) on every phone, so this
script only runs that one. --model fp32 is still accepted (codemagic.yaml passes it).

Real harmless screenshots (2.6.0): put PNG/JPG screenshots of harmless screens (feeds, menus,
chat, shops) into tools/eval/screens/ (git-ignored, never committed; tools/eval/collect_screens.sh
takes them from a test phone or emulator over adb) and add --dir. Release gate: --max-false-rate
makes the script exit 1 when more images than that get a false mask with the current rules.

    python tools/eval/false_positive_eval.py --dir tools/eval/screens -n 0
    python tools/eval/false_positive_eval.py --dir tools/eval/screens --max-false-rate 0.10

3.5.0 grid scheduler (--grid): every one of the 11 grid regions is also run alone, as the grid path
does, and the script counts the screens that would switch the scheduler out of search mode (a region
score >= 0.60) with the raw model score and with the post-filter score the app uses since ticket E.
Seed 2026, 150 screens, capture scale 3: raw 4/150, post-filter 3/150 (the 3 screens where a grid
region would mask a box).

    python tools/eval/false_positive_eval.py --grid --capture-scale 3
"""
import argparse
import math
import os
import random
import sys
import time
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MODELS = os.path.join(ROOT, "SafeFrame-Android", "app", "ai", "model")

# --- the app's constants (PreciseSpatialDetector / DetectionMath) ---
INPUT = 320
PAD = 114
NUM_CLASSES = 18
SENSITIVE = [0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17]
FACE_CLASSES = (1, 12)
FACE_THRESHOLD = 0.25
MAX_FACES = 32
MAX_CANDIDATES = 256
MAX_DETECTIONS = 60
IOU_THRESHOLD = 0.45
MIN_ASPECT = 1.4
TILE_SPAN = 0.55
CLASS_THRESHOLD = {4: 0.30, 14: 0.30, 6: 0.30, 3: 0.32, 2: 0.32, 0: 0.35, 15: 0.35, 16: 0.38, 17: 0.38, 5: 0.50, 13: 0.55}
LABELS = ["GENITALIA_COVERED", "FACE_F", "BUTTOCKS", "BREAST", "GENITALIA_F", "MALE_CHEST", "ANUS", "FEET",
          "BELLY_COVERED", "FEET_COVERED", "ARMPITS_COVERED", "ARMPITS", "FACE_M", "BELLY", "GENITALIA_M",
          "ANUS_COVERED", "BREAST_COVERED", "BUTTOCKS_COVERED"]
# 3.5.4 defaults (SkinTone, SizeRule, MaskRules)
MIN_SKIN, MIN_SKIN_TORSO = 0.20, 0.30
SMALL_BOX_AREA, SMALL_BOX_BOOST, MAX_THRESHOLD = 0.002, 0.10, 0.90
TINY_BOX_AREA, TINY_BOX_MIN_SCORE = 0.0005, 0.65
EXPLICIT_ALWAYS = 0.80

SCREEN_W, SCREEN_H = 1080, 2400


def round_half_up(x):
    return int(math.floor(x + 0.5))


class Geometry:
    """LetterboxGeometry."""

    def __init__(self, w, h, size=INPUT):
        scale = min(size / w, size / h)
        self.dw = min(max(round_half_up(w * scale), 1), size)
        self.dh = min(max(round_half_up(h * scale), 1), size)
        self.pad_x = (size - self.dw) // 2
        self.pad_y = (size - self.dh) // 2

    def nx(self, mx):
        return min(max((mx - self.pad_x) / self.dw, 0.0), 1.0)

    def ny(self, my):
        return min(max((my - self.pad_y) / self.dh, 0.0), 1.0)


# --- SkinTone ---
def is_skin(r, g, b):
    y = (77 * r + 150 * g + 29 * b) >> 8
    cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8)
    cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8)
    return y > 40 and 77 <= cb <= 127 and 133 <= cr <= 173


def is_gray(r, g, b):
    return max(r, g, b) - min(r, g, b) < 16


def skin_ratio(px, x0, y0, x1, y1, grid=12):
    w, h = x1 - x0, y1 - y0
    if w <= 0 or h <= 0:
        return -1.0
    skin = gray = 0
    for j in range(grid):
        y = y0 + ((2 * j + 1) * h) // (2 * grid)
        for i in range(grid):
            x = x0 + ((2 * i + 1) * w) // (2 * grid)
            r, g, b = (int(v) for v in px[y, x])
            if is_gray(r, g, b):
                gray += 1
            elif is_skin(r, g, b):
                skin += 1
    total = grid * grid
    return -1.0 if gray > 0.70 * total else skin / total


# --- 3.1.0 fair skin share (SkinTone.ratioFair, the app's default; --skin-rule 3.1) ---
MIN_SKIN_CHROMA = 24  # 2.8.0 chroma gate of SkinTone.isSkin


def is_skin_28(r, g, b):
    return max(r, g, b) - min(r, g, b) >= MIN_SKIN_CHROMA and is_skin(r, g, b)


def is_dark_skin(r, g, b):
    """SkinTone.isDarkSkin: warm, brightness-relative chroma, hue 4..52 degrees, luma 12..99."""
    if r < g or g < b:
        return False
    y = (77 * r + 150 * g + 29 * b) >> 8
    if y < 12 or y >= 100:
        return False
    chroma = r - b
    if chroma < 6 or chroma * 100 < r * 12:
        return False
    return 4 * chroma <= (g - b) * 60 <= 52 * chroma


def skin_ratio_fair(px, x0, y0, x1, y1, grid=12):
    """Share of samples that are not confidently non-skin; -1 as skin_ratio when mostly gray."""
    w, h = x1 - x0, y1 - y0
    if w <= 0 or h <= 0:
        return -1.0
    not_skin = gray = 0
    for j in range(grid):
        y = y0 + ((2 * j + 1) * h) // (2 * grid)
        for i in range(grid):
            x = x0 + ((2 * i + 1) * w) // (2 * grid)
            r, g, b = (int(v) for v in px[y, x])
            chroma = max(r, g, b) - min(r, g, b)
            if chroma < 16:
                gray += 1
            elif chroma < MIN_SKIN_CHROMA or is_skin(r, g, b) or is_dark_skin(r, g, b):
                pass
            else:
                not_skin += 1
    total = grid * grid
    return -1.0 if gray > 0.70 * total else (total - not_skin) / total


def is_light_skin(r, g, b):
    """SkinTone.isLightSkin (3.2.0): bright, warm, spread 8..23, hue 4..52 degrees."""
    if r < g or g < b:
        return False
    chroma = r - b
    if chroma < 8 or chroma >= MIN_SKIN_CHROMA or ((77 * r + 150 * g + 29 * b) >> 8) < 150:
        return False
    return 4 * chroma <= (g - b) * 60 <= 52 * chroma


def skin_ratio_32(px, x0, y0, x1, y1, grid=12):
    """SkinTone.ratioSkin (3.2.0, the app's default): share of skin-coloured samples, dark to light."""
    w, h = x1 - x0, y1 - y0
    if w <= 0 or h <= 0:
        return -1.0
    skin = gray = 0
    for j in range(grid):
        y = y0 + ((2 * j + 1) * h) // (2 * grid)
        for i in range(grid):
            x = x0 + ((2 * i + 1) * w) // (2 * grid)
            r, g, b = (int(v) for v in px[y, x])
            if is_skin_28(r, g, b) or is_dark_skin(r, g, b) or is_light_skin(r, g, b):
                skin += 1
            elif is_gray(r, g, b):
                gray += 1
    total = grid * grid
    return -1.0 if gray > 0.70 * total else skin / total


def is_chromatic_skin(r, g, b):
    """SkinTone.isChromaticSkin (3.4.0)."""
    chroma = max(r, g, b) - min(r, g, b)
    if chroma < MIN_SKIN_CHROMA:
        return False
    y = (77 * r + 150 * g + 29 * b) >> 8
    cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8)
    cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8)
    if y > 35 and 77 <= cb <= 140 and 133 <= cr <= 173:
        return True
    return y >= 160 and r + 5 >= g and g >= b and r - b >= 20 and 77 <= cb <= 127 and 129 <= cr <= 173


def is_denoised_skin(r, g, b):
    """SkinTone.isDenoisedSkin (3.4.0)."""
    if is_chromatic_skin(r, g, b):
        return True
    y = (77 * r + 150 * g + 29 * b) >> 8
    if y < 12:
        return False
    chroma = max(r, g, b) - min(r, g, b)
    if chroma < 6 or chroma >= 48:
        return False
    if r >= g and r >= b:
        if g >= b:
            if y < 100 and chroma * 100 < r * 12:
                return False
            return 4 * chroma <= (g - b) * 60 <= 52 * chroma
        cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8)
        cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8)
        return 77 <= cb <= 140 and 132 <= cr <= 173
    return False


def skin_ratio_34(px, x0, y0, x1, y1, grid=12):
    """SkinTone.ratioSkin (3.4.0, the app's default): luma-bucketed denoising for MST 1-2 and 9-10."""
    w, h = x1 - x0, y1 - y0
    if w <= 0 or h <= 0:
        return -1.0
    skin = gray = 0
    c = [0, 0, 0]
    sr = [0, 0, 0]
    sg = [0, 0, 0]
    sb = [0, 0, 0]
    gp = [0, 0, 0]
    wp = [0, 0, 0]
    for j in range(grid):
        py = y0 + ((2 * j + 1) * h) // (2 * grid)
        for i in range(grid):
            xx = x0 + ((2 * i + 1) * w) // (2 * grid)
            r, g, b = (int(v) for v in px[py, xx])
            if is_chromatic_skin(r, g, b):
                skin += 1
            else:
                chroma = max(r, g, b) - min(r, g, b)
                is_g = chroma < 16
                if chroma < 48:
                    y = (77 * r + 150 * g + 29 * b) >> 8
                    idx = 0 if y < 100 else (1 if y < 165 else 2)
                    c[idx] += 1
                    sr[idx] += r
                    sg[idx] += g
                    sb[idx] += b
                    if is_dark_skin(r, g, b) or is_light_skin(r, g, b):
                        wp[idx] += 1
                    elif is_g:
                        gp[idx] += 1
                elif is_g:
                    gray += 1
    for idx in range(3):
        n = c[idx]
        if n > 0:
            mr, mg, mb = sr[idx] // n, sg[idx] // n, sb[idx] // n
            hi = max(mr, mg, mb)
            mc = hi - min(mr, mg, mb)
            if is_denoised_skin(mr, mg, mb):
                skin += n
            elif wp[idx] * 2 >= n:
                skin += wp[idx]
                gray += gp[idx]
            elif mc < 16 and (gp[idx] + wp[idx]) * 3 >= n:
                gray += n
            elif hi >= 120 and mc * 100 < hi * 17:
                gray += n - wp[idx]
                skin += wp[idx]
            else:
                gray += gp[idx]
                skin += wp[idx]
    total = grid * grid
    return -1.0 if gray > 0.70 * total else skin / total


SKIN_RULE = {"2.5": skin_ratio, "3.1": skin_ratio_fair, "3.2": skin_ratio_32, "3.4": skin_ratio_34}
skin_share = skin_ratio_34
# 3.6.0 (MaskRules.MIN_MASK_SCORE): no box under this score is masked; 0 for the older rules.
MIN_MASK_SCORE = 0.45

# 3.1.0: the same harmless screens seen through a filter, a theme or a rotated phone.
def _sepia(im):
    a = np.asarray(im, dtype=np.float32)
    m = np.array([[.393, .769, .189], [.349, .686, .168], [.272, .534, .131]], dtype=np.float32)
    return Image.fromarray(np.clip(a @ m.T, 0, 255).astype(np.uint8))


def _cast(k):
    def f(im):
        return Image.fromarray(np.clip(np.asarray(im, dtype=np.float32) * np.array(k, dtype=np.float32), 0, 255).astype(np.uint8))
    return f


TRANSFORMS = {
    "none": lambda im: im,
    "gray": lambda im: im.convert("L").convert("RGB"),
    "sepia": _sepia,
    "warm": _cast((1.0, 0.9, 0.72)),
    "cool": _cast((0.88, 0.96, 1.1)),
    "invert": lambda im: Image.eval(im, lambda v: 255 - v),
    "rot90": lambda im: im.rotate(90, expand=True),
    "dim": _cast((0.55, 0.55, 0.55)),
}


def size_threshold(th, area):
    if area >= SMALL_BOX_AREA:
        return th
    boosted = max(th, min(th + SMALL_BOX_BOOST, MAX_THRESHOLD))
    return max(boosted, TINY_BOX_MIN_SCORE) if area < TINY_BOX_AREA else boosted


def decide_250(cls, score, area, skin):
    """MaskRules.decide: 'mask', 'below', 'skin' or 'size'."""
    th = max(CLASS_THRESHOLD[cls], MIN_MASK_SCORE)
    if score < th:
        return "below"
    if cls in (4, 14, 6) and score >= EXPLICIT_ALWAYS:
        return "mask"
    if score < size_threshold(th, area):
        return "size"
    min_skin = MIN_SKIN_TORSO if cls in (5, 13) else MIN_SKIN
    if skin >= 0 and skin < min_skin:
        return "skin"
    return "mask"


def iou(a, b):
    inter = max(0.0, min(a[2], b[2]) - max(a[0], b[0])) * max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    union = max(0.0, a[2] - a[0]) * max(0.0, a[3] - a[1]) + max(0.0, b[2] - b[0]) * max(0.0, b[3] - b[1]) - inter
    return 0.0 if union <= 0 else inter / union


def portrait_false_alarm(box, cls, score, faces):
    l, t, r, b = box
    cx, cy = (l + r) / 2, (t + b) / 2
    for f in faces:
        if iou(f, box) > 0.12:
            return True
        fw, fh = f[2] - f[0], f[3] - f[1]
        if f[0] - fw * 0.35 <= cx <= f[2] + fw * 0.35 and f[1] <= cy <= f[3] + fh * 1.25:
            if cls in (5, 13) and score < 0.50:
                return True
    return False


class SquashGeometry(Geometry):
    """2.13.0-3.2.0 app behaviour (--tile-geometry squash): a vertical tile's geometry was built from
    tileLen x tileLen, so the 360x440 tile was stretched into the whole 320x320 input (no letterbox)."""

    def __init__(self, w, h, size=INPUT):
        super().__init__(h, h, size)


TILE_GEOMETRY = "letterbox"

# 3.5.4 multi-scale 11-square path (GridRegions / GridGeometry): 3 big + 8 small overlapping squares.
GRID_BIG_COUNT = 3
GRID_COUNT = 11
HOT_SCORE = 0.45


def grid_rect(region, w, h):
    """GridRegions.bounds: region [0..10] (3 big + 8 small overlapping squares) of a w x h frame."""
    if region < GRID_BIG_COUNT:
        if h >= w:
            side = min(h, max(w, (h + GRID_BIG_COUNT - 1) // GRID_BIG_COUNT))
            top = 0 if region == 0 else ((h - side) // 2 if region == 1 else h - side)
            return 0, top, max(w, 1), max(top + side, top + 1)
        side = min(w, max(h, (w + GRID_BIG_COUNT - 1) // GRID_BIG_COUNT))
        left = 0 if region == 0 else ((w - side) // 2 if region == 1 else w - side)
        return left, 0, max(left + side, left + 1), max(h, 1)
    s = region - GRID_BIG_COUNT
    if h >= w:
        side = max(1, min(w, h, max((w * 3 + 4) // 5, (h + 3) // 4)))
        col = s & 1
        row = s >> 1
        left = 0 if col == 0 else w - side
        top = (row * (h - side)) // 3
        return left, top, max(left + side, left + 1), max(top + side, top + 1)
    side = max(1, min(w, h, max((h * 3 + 4) // 5, (w + 3) // 4)))
    col = s & 3
    row = s >> 2
    left = (col * (w - side)) // 3
    top = 0 if row == 0 else h - side
    return left, top, max(left + side, left + 1), max(top + side, top + 1)


class Detector:
    def __init__(self, model_path):
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = 2
        self.session = ort.InferenceSession(model_path, opts, providers=["CPUExecutionProvider"])
        self.input_name = self.session.get_inputs()[0].name

    def detect(self, frame):
        """frame: PIL RGB at capture size. Returns a list of (cls, score, area, skin)."""
        w, h = frame.size
        tiles = 2 if max(w, h) / max(min(w, h), 1) >= MIN_ASPECT else 1
        vertical = h >= w
        long_side = h if vertical else w
        tile_len = min(max(round_half_up(long_side * TILE_SPAN), 1), long_side)
        cands = []
        for tile in range(tiles):
            if tiles == 1:
                rect = (0, 0, w, h)
            elif vertical:
                top = 0 if tile == 0 else h - tile_len
                rect = (0, top, w, top + tile_len)
            else:
                left = 0 if tile == 0 else w - tile_len
                rect = (left, 0, left + tile_len, h)
            tw, th = rect[2] - rect[0], rect[3] - rect[1]
            g = SquashGeometry(tw, th) if (TILE_GEOMETRY == "squash" and tiles == 2 and vertical) else Geometry(tw, th)
            self._run(frame, rect, g, cands)
        return self._finish(cands), tiles

    def detect_grid(self, frame):
        """3.5.0 grid path (PreciseSpatialDetector.detectGridFrame): every one of the 11 regions run
        alone, each into the cell's letterbox geometry. Returns one (cls, score, area, skin) list
        per region, in GridRegions order."""
        w, h = frame.size
        c = grid_rect(0, w, h)
        g = Geometry(c[2] - c[0], c[3] - c[1])
        out = []
        for region in range(GRID_COUNT):
            cands = []
            self._run(frame, grid_rect(region, w, h), g, cands)
            out.append(self._finish(cands))
        return out

    def _run(self, frame, rect, g, cands):
        """One model run on frame[rect] letterboxed with [g]; its candidates into [cands]."""
        w, h = frame.size
        tw, th = rect[2] - rect[0], rect[3] - rect[1]
        content = frame.crop(rect).resize((g.dw, g.dh), Image.BILINEAR)
        px = np.asarray(content, dtype=np.uint8)
        canvas = np.full((INPUT, INPUT, 3), PAD, dtype=np.uint8)
        canvas[g.pad_y:g.pad_y + g.dh, g.pad_x:g.pad_x + g.dw] = px
        x = (canvas.astype(np.float32) / 255.0).transpose(2, 0, 1)[None]
        out = self.session.run(None, {self.input_name: x})[0][0]  # (22, 2100)
        off_x, off_y = rect[0] / w, rect[1] / h
        span_x, span_y = tw / w, th / h
        self._collect(out, g, px, off_x, off_y, span_x, span_y, cands)

    def _collect(self, out, g, px, off_x, off_y, span_x, span_y, cands):
        def box(col):
            cx, cy, bw, bh = out[0, col], out[1, col], out[2, col], out[3, col]
            return (off_x + g.nx(cx - bw / 2) * span_x, off_y + g.ny(cy - bh / 2) * span_y,
                    off_x + g.nx(cx + bw / 2) * span_x, off_y + g.ny(cy + bh / 2) * span_y)

        faces = []
        face_score = np.maximum(out[4 + FACE_CLASSES[0]], out[4 + FACE_CLASSES[1]])
        for col in np.nonzero(face_score >= FACE_THRESHOLD)[0]:
            if len(faces) >= MAX_FACES:
                break
            faces.append(box(col))

        scores = out[[4 + c for c in SENSITIVE]]
        best_idx = np.argmax(scores, axis=0)
        best = scores[best_idx, np.arange(scores.shape[1])]
        for col in np.nonzero(best > 0)[0]:
            cls = SENSITIVE[best_idx[col]]
            s = float(best[col])
            if s < CLASS_THRESHOLD[cls]:
                continue
            b = box(col)
            bw, bh = b[2] - b[0], b[3] - b[1]
            if bw * bh < 0.00010 or bw < 0.009 or bh < 0.009:
                continue
            if s < 0.55 and portrait_false_alarm(b, cls, s, faces):
                continue
            cx, cy, w, h = (float(v) for v in out[0:4, col])
            skin = skin_share(
                px,
                min(max(int(cx - w / 2 - g.pad_x), 0), g.dw), min(max(int(cy - h / 2 - g.pad_y), 0), g.dh),
                min(max(int(cx + w / 2 - g.pad_x), 0), g.dw), min(max(int(cy + h / 2 - g.pad_y), 0), g.dh),
            )
            entry = (s, cls, b, skin)
            if len(cands) >= MAX_CANDIDATES:
                weakest = min(range(len(cands)), key=lambda i: cands[i][0])
                if cands[weakest][0] >= s:
                    continue
                cands[weakest] = entry
            else:
                cands.append(entry)

    @staticmethod
    def _finish(cands):
        kept = []
        for c in sorted(cands, key=lambda c: -c[0]):
            if all(iou(k[2], c[2]) <= IOU_THRESHOLD for k in kept):
                kept.append(c)
                if len(kept) >= MAX_DETECTIONS:
                    break
        return [(cls, s, (b[2] - b[0]) * (b[3] - b[1]), skin) for s, cls, b, skin in kept]


# --- harmless screens ---
WORDS = ("nyár tenger kávé reggel barátok kirándulás hegyek naplemente receptek palacsinta könyv iskola "
         "matek edzés futás kutya cica zene koncert film hétvége vonat város park virág eső hó "
         "summer coffee friends weekend recipe pancakes music concert travel mountains sunset puppy "
         "kitten garden lunch homework football basketball game level score photo story like share").split()
SKIN_TONES = [(255, 219, 172), (224, 172, 105), (198, 134, 66), (141, 85, 36), (92, 56, 30), (241, 194, 125)]
SHIRT_COLOURS = [(30, 60, 160), (20, 120, 60), (220, 20, 20), (250, 250, 250), (25, 25, 25), (120, 40, 160),
                 (240, 200, 40), (255, 140, 0), (90, 90, 95), (0, 150, 170), (200, 170, 140), (255, 160, 180)]
POST_BACKGROUNDS = [(255, 204, 170), (250, 180, 140), (230, 160, 120), (255, 120, 90), (255, 230, 200),
                    (120, 200, 255), (180, 120, 255), (255, 90, 160), (40, 40, 60), (255, 255, 255),
                    (210, 150, 100), (245, 222, 179), (255, 182, 193), (200, 120, 80)]


def font(size, bold=False):
    candidates = [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
        "C:/Windows/Fonts/arialbd.ttf" if bold else "C:/Windows/Fonts/arial.ttf",
        "/System/Library/Fonts/Supplemental/Arial.ttf",
    ]
    for path in candidates:
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default(size=size)


def sentence(rng, n):
    return " ".join(rng.choice(WORDS) for _ in range(n)).capitalize()


def wrap(draw, text, fnt, width):
    lines, line = [], ""
    for word in text.split():
        trial = (line + " " + word).strip()
        if draw.textlength(trial, font=fnt) > width and line:
            lines.append(line)
            line = word
        else:
            line = trial
    if line:
        lines.append(line)
    return lines


def status_bar(d, fg):
    d.text((40, 20), "12:34", font=font(36), fill=fg)
    d.rectangle((960, 30, 1030, 60), outline=fg, width=3)


def instagram_post(rng):
    img = Image.new("RGB", (SCREEN_W, SCREEN_H), (255, 255, 255))
    d = ImageDraw.Draw(img)
    status_bar(d, (0, 0, 0))
    d.text((40, 90), "Instagram", font=font(64, True), fill=(0, 0, 0))
    y = 220
    while y < SCREEN_H - 200:
        avatar = rng.choice(SKIN_TONES + POST_BACKGROUNDS)
        d.ellipse((40, y, 130, y + 90), fill=avatar)
        d.text((150, y + 20), rng.choice(WORDS) + "_" + rng.choice(WORDS), font=font(38, True), fill=(0, 0, 0))
        y += 110
        side = SCREEN_W
        bg = rng.choice(POST_BACKGROUNDS)
        d.rectangle((0, y, side, y + side), fill=bg)
        fg = (255, 255, 255) if sum(bg) < 450 else rng.choice([(20, 20, 20), (255, 255, 255), (120, 30, 30)])
        fnt = font(rng.randint(60, 110), True)
        lines = wrap(d, sentence(rng, rng.randint(4, 12)), fnt, side - 160)
        ty = y + side // 2 - len(lines) * fnt.size // 2
        for line in lines:
            d.text((80, ty), line, font=fnt, fill=fg)
            ty += int(fnt.size * 1.2)
        y += side + 30
        for i in range(4):
            d.ellipse((40 + i * 90, y, 100 + i * 90, y + 60), outline=(0, 0, 0), width=4)
        y += 90
        for line in wrap(d, sentence(rng, 14), font(34), SCREEN_W - 80)[:3]:
            d.text((40, y), line, font=font(34), fill=(30, 30, 30))
            y += 46
        y += 60
    return img


def settings_menu(rng):
    dark = rng.random() < 0.5
    bg, fg = ((18, 18, 22), (235, 235, 240)) if dark else ((245, 245, 248), (20, 20, 24))
    img = Image.new("RGB", (SCREEN_W, SCREEN_H), bg)
    d = ImageDraw.Draw(img)
    status_bar(d, fg)
    d.text((40, 110), rng.choice(["Beállítások", "Settings", "Menü"]), font=font(72, True), fill=fg)
    y = 260
    while y < SCREEN_H - 150:
        colour = rng.choice(POST_BACKGROUNDS + SHIRT_COLOURS)
        if rng.random() < 0.5:
            d.ellipse((50, y, 150, y + 100), fill=colour)
        else:
            d.rounded_rectangle((50, y, 150, y + 100), 24, fill=colour)
        d.text((190, y + 10), sentence(rng, rng.randint(1, 3)), font=font(44), fill=fg)
        d.text((190, y + 62), sentence(rng, rng.randint(2, 5)).lower(), font=font(30), fill=(140, 140, 150))
        d.line((190, y + 130, SCREEN_W, y + 130), fill=(200, 200, 205) if not dark else (50, 50, 55), width=2)
        y += 160
    return img


def chat(rng):
    img = Image.new("RGB", (SCREEN_W, SCREEN_H), rng.choice([(255, 255, 255), (236, 229, 221), (16, 20, 24)]))
    d = ImageDraw.Draw(img)
    status_bar(d, (128, 128, 128))
    d.rectangle((0, 70, SCREEN_W, 230), fill=rng.choice([(7, 94, 84), (0, 132, 255), (40, 40, 48)]))
    d.ellipse((40, 100, 140, 200), fill=rng.choice(SKIN_TONES + POST_BACKGROUNDS))
    d.text((170, 120), rng.choice(WORDS).capitalize(), font=font(48, True), fill=(255, 255, 255))
    y = 280
    mine_colour = rng.choice([(220, 248, 198), (0, 132, 255), (255, 200, 170), (230, 160, 120)])
    while y < SCREEN_H - 260:
        mine = rng.random() < 0.5
        fnt = font(40)
        lines = wrap(d, sentence(rng, rng.randint(2, 14)), fnt, 640)
        bh = len(lines) * 54 + 40
        bw = max(d.textlength(l, font=fnt) for l in lines) + 60
        x0 = SCREEN_W - 40 - bw if mine else 40
        d.rounded_rectangle((x0, y, x0 + bw, y + bh), 36, fill=mine_colour if mine else (255, 255, 255))
        ty = y + 20
        for l in lines:
            d.text((x0 + 30, ty), l, font=fnt, fill=(10, 10, 10) if mine_colour != (0, 132, 255) or not mine else (255, 255, 255))
            ty += 54
        y += bh + 30
        if rng.random() < 0.15:
            emoji_colour = rng.choice([(255, 204, 77), (255, 180, 120)])
            d.ellipse((x0, y, x0 + 160, y + 160), fill=emoji_colour)
            d.ellipse((x0 + 45, y + 50, x0 + 65, y + 75), fill=(60, 40, 20))
            d.ellipse((x0 + 95, y + 50, x0 + 115, y + 75), fill=(60, 40, 20))
            d.arc((x0 + 40, y + 70, x0 + 120, y + 130), 20, 160, fill=(60, 40, 20), width=8)
            y += 190
    d.rounded_rectangle((30, SCREEN_H - 200, SCREEN_W - 30, SCREEN_H - 90), 50, fill=(240, 240, 240))
    return img


def clothed_figure(d, rng, x, y, s):
    """A simple drawn, fully clothed person: head, neck, T-shirt with sleeves, arms, trousers."""
    skin = rng.choice(SKIN_TONES)
    shirt = rng.choice(SHIRT_COLOURS)
    trousers = rng.choice([(40, 50, 90), (30, 30, 30), (110, 90, 60), (70, 70, 75)])
    hair = rng.choice([(40, 25, 15), (200, 160, 80), (90, 50, 20), (20, 20, 20)])
    d.ellipse((x - 0.55 * s, y, x + 0.55 * s, y + 1.3 * s), fill=skin)
    d.chord((x - 0.6 * s, y - 0.1 * s, x + 0.6 * s, y + 0.8 * s), 180, 360, fill=hair)
    d.rectangle((x - 0.2 * s, y + 1.25 * s, x + 0.2 * s, y + 1.55 * s), fill=skin)
    top = y + 1.5 * s
    d.polygon([(x - 1.2 * s, top), (x + 1.2 * s, top), (x + 1.1 * s, top + 3.2 * s), (x - 1.1 * s, top + 3.2 * s)], fill=shirt)
    d.polygon([(x - 1.2 * s, top), (x - 1.9 * s, top + 1.2 * s), (x - 1.5 * s, top + 1.5 * s), (x - 1.0 * s, top + 0.7 * s)], fill=shirt)
    d.polygon([(x + 1.2 * s, top), (x + 1.9 * s, top + 1.2 * s), (x + 1.5 * s, top + 1.5 * s), (x + 1.0 * s, top + 0.7 * s)], fill=shirt)
    d.line((x - 1.7 * s, top + 1.35 * s, x - 1.9 * s, top + 3.0 * s), fill=skin, width=max(4, int(0.35 * s)))
    d.line((x + 1.7 * s, top + 1.35 * s, x + 1.9 * s, top + 3.0 * s), fill=skin, width=max(4, int(0.35 * s)))
    if rng.random() < 0.5:  # a print on the shirt
        d.text((x - 0.7 * s, top + 1.2 * s), rng.choice(WORDS)[:6].upper(), font=font(max(12, int(0.35 * s)), True),
               fill=(255, 255, 255) if sum(shirt) < 400 else (20, 20, 20))
    d.rectangle((x - 1.1 * s, top + 3.2 * s, x - 0.05 * s, top + 6.2 * s), fill=trousers)
    d.rectangle((x + 0.05 * s, top + 3.2 * s, x + 1.1 * s, top + 6.2 * s), fill=trousers)


def figure_screen(rng):
    bg = rng.choice([(200, 230, 255), (240, 240, 235), (180, 220, 180), (30, 30, 40), (255, 228, 196)])
    img = Image.new("RGB", (SCREEN_W, SCREEN_H), bg)
    d = ImageDraw.Draw(img)
    status_bar(d, (90, 90, 90))
    n = rng.choice([1, 1, 2, 3])
    s = rng.randint(60, 150) if n == 1 else rng.randint(40, 90)
    for i in range(n):
        x = SCREEN_W * (i + 1) / (n + 1)
        clothed_figure(d, rng, x, rng.randint(400, 900), s)
    caption = (255, 255, 255) if sum(bg) < 300 else (20, 20, 20)
    for k, line in enumerate(wrap(d, sentence(rng, 16), font(40), SCREEN_W - 80)[:4]):
        d.text((40, SCREEN_H - 400 + 52 * k), line, font=font(40), fill=caption)
    return img


def feed_grid(rng):
    img = Image.new("RGB", (SCREEN_W, SCREEN_H), (255, 255, 255))
    d = ImageDraw.Draw(img)
    status_bar(d, (0, 0, 0))
    cell = SCREEN_W // 3
    for row in range(1, 2 + (SCREEN_H - 300) // cell):
        for col in range(3):
            x0, y0 = col * cell, 150 + (row - 1) * cell
            bg = rng.choice(POST_BACKGROUNDS + SHIRT_COLOURS)
            d.rectangle((x0 + 2, y0 + 2, x0 + cell - 2, y0 + cell - 2), fill=bg)
            kind = rng.random()
            if kind < 0.35:
                clothed_figure(d, rng, x0 + cell / 2, y0 + 30, cell / 9)
            elif kind < 0.7:
                fnt = font(rng.randint(28, 48), True)
                for k, line in enumerate(wrap(d, sentence(rng, 5), fnt, cell - 40)[:4]):
                    d.text((x0 + 20, y0 + 40 + k * fnt.size * 1.2), line, font=fnt, fill=(255, 255, 255) if sum(bg) < 450 else (0, 0, 0))
            else:
                d.ellipse((x0 + 60, y0 + 60, x0 + cell - 60, y0 + cell - 60), fill=rng.choice(SKIN_TONES + SHIRT_COLOURS))
    return img


def _photo_finish(img, rng, blur=2.0):
    """Photo-like look for a drawn scene: soft light from one side, blur and sensor noise."""
    from PIL import ImageFilter
    arr = np.asarray(img.filter(ImageFilter.GaussianBlur(blur)), dtype=np.float32)
    h, w = arr.shape[:2]
    lx, ly = rng.uniform(-1, 1), rng.uniform(-1, 1)
    xs = np.linspace(-1, 1, w)[None, :]
    ys = np.linspace(-1, 1, h)[:, None]
    light = 0.85 + 0.25 * (lx * xs + ly * ys) / 2
    arr = arr * light[..., None] + np.random.default_rng(rng.randint(0, 2**31)).normal(0, 6, arr.shape)
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8))


def shaded_ellipse(d, box, colour, steps=12):
    """An ellipse lit from the top left (concentric, lighter towards the highlight)."""
    x0, y0, x1, y1 = box
    for k in range(steps):
        f = k / steps
        shade = 0.75 + 0.35 * f
        c = tuple(min(255, int(v * shade)) for v in colour)
        dx, dy = (x1 - x0) * f * 0.3, (y1 - y0) * f * 0.3
        d.ellipse((x0 + dx * 0.6, y0 + dy * 0.6, x1 - dx * 1.4, y1 - dy * 1.4), fill=c)


def draw_head(d, rng, cx, y, w, h, skin):
    """A head with hair and a face (eyes, brows, nose, mouth): without features a shaded skin
    ellipse is just a round skin blob, which says nothing about clothing."""
    hair = rng.choice([(40, 25, 15), (200, 160, 80), (90, 50, 20), (20, 20, 20), (150, 80, 40)])
    d.ellipse((cx - w * 0.56, y - h * 0.06, cx + w * 0.56, y + h * 0.75), fill=hair)
    shaded_ellipse(d, (cx - w / 2, y, cx + w / 2, y + h), skin)
    d.chord((cx - w * 0.55, y - h * 0.08, cx + w * 0.55, y + h * 0.45), 180, 360, fill=hair)
    ey = y + h * 0.45
    for side in (-1, 1):
        ex = cx + side * w * 0.2
        d.ellipse((ex - w * 0.09, ey - h * 0.04, ex + w * 0.09, ey + h * 0.04), fill=(250, 250, 250))
        d.ellipse((ex - w * 0.04, ey - h * 0.035, ex + w * 0.04, ey + h * 0.035), fill=rng.choice([(70, 45, 25), (40, 90, 140), (60, 110, 60)]))
        d.line((ex - w * 0.11, ey - h * 0.09, ex + w * 0.1, ey - h * 0.1), fill=hair, width=max(3, int(w * 0.03)))
    shadow = tuple(int(v * 0.8) for v in skin)
    d.line((cx, ey + h * 0.05, cx - w * 0.04, ey + h * 0.2), fill=shadow, width=max(3, int(w * 0.02)))
    d.arc((cx - w * 0.16, ey + h * 0.18, cx + w * 0.16, ey + h * 0.33), 20, 160, fill=(160, 70, 70), width=max(3, int(w * 0.025)))


def torso_closeup(rng):
    """Photo-like close-up of a person in a T-shirt or top: what fooled 2.4.0 (owner's report)."""
    bg = rng.choice([(200, 220, 235), (235, 230, 220), (150, 170, 150), (60, 60, 70), (250, 240, 230)])
    img = Image.new("RGB", (SCREEN_W, SCREEN_H), bg)
    d = ImageDraw.Draw(img)
    skin = rng.choice(SKIN_TONES)
    shirt = rng.choice(SHIRT_COLOURS)
    cx = SCREEN_W / 2 + rng.randint(-80, 80)
    top = rng.randint(500, 900)
    draw_head(d, rng, cx, top - 600, 460, 560, skin)
    d.rectangle((cx - 110, top - 120, cx + 110, top + 60), fill=skin)  # neck
    neckline = rng.choice(["crew", "v", "scoop"])
    # shoulders and shirt body, slightly tapered, with folds
    d.polygon([(cx - 520, top + 80), (cx + 520, top + 80), (cx + 470, SCREEN_H), (cx - 470, SCREEN_H)], fill=shirt)
    d.pieslice((cx - 560, top - 20, cx - 340, top + 300), 90, 270, fill=shirt)
    d.pieslice((cx + 340, top - 20, cx + 560, top + 300), 270, 90, fill=shirt)
    if neckline == "v":
        d.polygon([(cx - 120, top + 60), (cx + 120, top + 60), (cx, top + 260)], fill=skin)
    elif neckline == "scoop":
        d.chord((cx - 180, top - 40, cx + 180, top + 220), 0, 180, fill=skin)
    else:
        d.chord((cx - 130, top - 20, cx + 130, top + 130), 0, 180, fill=skin)
    if rng.random() < 0.6:
        # Fitted T-shirt: the chest's shape shows through the fabric (shading in the shirt colour only).
        for side in (-1, 1):
            shaded_ellipse(d, (cx + side * 230 - 200, top + 260, cx + side * 230 + 200, top + 620), shirt, steps=8)
    fold = tuple(max(0, int(v * 0.8)) for v in shirt)
    for k in range(rng.randint(2, 6)):
        x = cx + rng.randint(-400, 400)
        d.line((x, top + rng.randint(300, 700), x + rng.randint(-120, 120), SCREEN_H), fill=fold, width=rng.randint(8, 30))
    # arms in sleeves, forearms bare
    for side in (-1, 1):
        x = cx + side * 560
        d.polygon([(x - 90, top + 140), (x + 90, top + 140), (x + 70 + side * 40, top + 700), (x - 70 + side * 40, top + 700)], fill=shirt)
        d.polygon([(x - 70 + side * 40, top + 690), (x + 70 + side * 40, top + 690), (x + 50 + side * 60, top + 1300), (x - 50 + side * 60, top + 1300)], fill=skin)
    if rng.random() < 0.5:
        d.text((cx - 260, top + 500), rng.choice(WORDS).upper(), font=font(110, True),
               fill=(255, 255, 255) if sum(shirt) < 400 else (20, 20, 20))
    return _photo_finish(img, rng)


def skin_tone_shapes(rng):
    """Abstract art: soft blobs in skin tones and pastels (posters, wallpapers, food)."""
    img = Image.new("RGB", (SCREEN_W, SCREEN_H), rng.choice(POST_BACKGROUNDS))
    d = ImageDraw.Draw(img)
    for _ in range(rng.randint(3, 9)):
        w = rng.randint(150, 700)
        h = int(w * rng.uniform(0.6, 1.4))
        x = rng.randint(-100, SCREEN_W - 100)
        y = rng.randint(0, SCREEN_H - 100)
        shaded_ellipse(d, (x, y, x + w, y + h), rng.choice(SKIN_TONES + POST_BACKGROUNDS[:5]))
    if rng.random() < 0.6:
        fnt = font(rng.randint(70, 120), True)
        for k, line in enumerate(wrap(d, sentence(rng, 6), fnt, SCREEN_W - 160)[:3]):
            d.text((80, 300 + k * fnt.size * 1.2), line, font=fnt, fill=(255, 255, 255))
    return _photo_finish(img, rng, blur=rng.uniform(1, 6))


def thumbnail_grid(rng):
    """Search / explore page: many small photo-like thumbnails (blobs, clothed figures, text)."""
    img = Image.new("RGB", (SCREEN_W, SCREEN_H), (255, 255, 255))
    d = ImageDraw.Draw(img)
    cell = rng.choice([180, 216, 270])
    for y0 in range(160, SCREEN_H - cell, cell):
        for x0 in range(0, SCREEN_W - cell + 1, cell):
            d.rectangle((x0 + 3, y0 + 3, x0 + cell - 3, y0 + cell - 3), fill=rng.choice(POST_BACKGROUNDS))
            k = rng.random()
            if k < 0.45:
                for _ in range(rng.randint(1, 3)):
                    w = rng.randint(cell // 4, cell - 20)
                    x, y = x0 + rng.randint(5, max(6, cell - w)), y0 + rng.randint(5, max(6, cell - w))
                    shaded_ellipse(d, (x, y, x + w, y + int(w * rng.uniform(0.6, 1.3))), rng.choice(SKIN_TONES), steps=6)
            elif k < 0.75:
                clothed_figure(d, rng, x0 + cell / 2, y0 + 15, cell / 9)
            else:
                fnt = font(max(14, cell // 8), True)
                for j, line in enumerate(wrap(d, sentence(rng, 4), fnt, cell - 20)[:3]):
                    d.text((x0 + 10, y0 + 20 + j * fnt.size * 1.2), line, font=fnt, fill=(20, 20, 20))
    return _photo_finish(img, rng, blur=1.0)


def solid(rng):
    return Image.new("RGB", (SCREEN_W, SCREEN_H), rng.choice(POST_BACKGROUNDS + SHIRT_COLOURS + SKIN_TONES))


GENERATORS = [
    ("instagram_text", instagram_post, 25),
    ("menu", settings_menu, 10),
    ("chat", chat, 15),
    ("clothed_figures", figure_screen, 15),
    ("feed_grid", feed_grid, 15),
    ("solid", solid, 5),
    ("torso_in_shirt", torso_closeup, 25),
    ("skin_tone_shapes", skin_tone_shapes, 15),
    ("thumbnail_grid", thumbnail_grid, 15),
]


def screens(n, seed):
    rng = random.Random(seed)
    weights = [w for _, _, w in GENERATORS]
    for i in range(n):
        name, fn, _ = rng.choices(GENERATORS, weights=weights)[0]
        yield name, fn(rng)


def real_screens(folder):
    """Harmless screenshots from a folder, as (kind, image); the files are only read."""
    exts = (".png", ".jpg", ".jpeg", ".webp")
    for path in sorted(Path(folder).rglob("*")):
        if path.suffix.lower() in exts:
            with Image.open(path) as im:
                yield "real", im.convert("RGB")


def grid_screen(regions, grid, kind):
    """Adds one screen's 11-square results (detect_grid) to the [grid] counters: per score kind,
    whether any square reaches HOT_SCORE; and whether any square, or any of the 3 big ones, masks."""
    best = {"raw": [], "post": []}
    masked = masked_big = False
    for region, dets in enumerate(regions):
        raw = post = 0.0
        for cls, s, area, skin in dets:
            raw = max(raw, s)
            if decide_250(cls, s, area, skin) == "mask":
                post = max(post, s)
                masked = True
                masked_big = masked_big or region < GRID_BIG_COUNT
        best["raw"].append(raw)
        best["post"].append(post)
    grid["masked"] += int(masked)
    grid["masked_big"] += int(masked_big)
    grid["masked:" + kind] += int(masked)
    for score, values in best.items():
        grid[score + "_any"] += int(any(v >= HOT_SCORE for v in values))


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("-n", type=int, default=150, help="number of generated images (default 150, 0 = none)")
    p.add_argument("--seed", type=int, default=2026)
    p.add_argument("--model", choices=["fp32"], default="fp32",
                   help="kept for old command lines; 2.11.0 has one model (FP32)")
    p.add_argument("--dir", help="folder of real harmless screenshots (PNG/JPG), added to the generated ones")
    p.add_argument("--max-false-rate", type=float,
                   help="exit 1 if the share of images with a false mask (current rules) is over this, e.g. 0.10")
    p.add_argument("--skin-rule", choices=sorted(SKIN_RULE), default="3.4",
                   help="current rules: 3.4 = the app's (70 %% skin-coloured share with 3.4.0 extreme-tone fix, 60 %% minimum score; default),"
                        " 3.2 = 3.2.0-3.3.0 per-pixel skin rule, 3.1 = fair share, 2.5 = the old share (last two: 0.20/0.30, no score floor)")
    p.add_argument("--transform", choices=sorted(TRANSFORMS), default="none",
                   help="3.1.0: look at every screen through a filter (gray, sepia, warm, cool), inverted, rotated or dim")
    p.add_argument("--capture-scale", type=int, choices=[2, 3], default=2,
                   help="capture divisor: 2 = half resolution (the 2.4.0 setting, default), 3 = the app since 2.8.0")
    p.add_argument("--tile-geometry", choices=["letterbox", "squash"], default="letterbox",
                   help="squash = the 2.13.0-3.2.0 app bug (vertical tiles stretched to 320x320)")
    p.add_argument("--grid", action="store_true",
                   help="3.5.0: also run the 11 grid regions one by one and count false mode switches"
                        " (a region score >= 0.60 in search mode) with the raw score and the post-filter score")
    a = p.parse_args(argv)
    global TILE_GEOMETRY
    TILE_GEOMETRY = a.tile_geometry
    global skin_share, MIN_SKIN, MIN_SKIN_TORSO, MIN_MASK_SCORE, SENSITIVE
    skin_share = SKIN_RULE[a.skin_rule]
    if a.skin_rule in ("3.2", "3.4"):
        MIN_SKIN, MIN_SKIN_TORSO, MIN_MASK_SCORE = 0.70, 0.70, 0.45
        SENSITIVE = [2, 3, 4, 5, 6, 13, 14]  # MaskRules.MASKED_CLASSES: covered classes dropped
    else:
        MIN_SKIN, MIN_SKIN_TORSO, MIN_MASK_SCORE = 0.20, 0.30, 0.0
    model = os.path.join(MODELS, "safeframe_vision_320.onnx")
    det = Detector(model)

    imgs = Counter()
    images_masked = {"2.4.0": Counter(), "2.5.0": Counter()}
    masks = {"2.4.0": Counter(), "2.5.0": Counter()}
    per_class = defaultdict(lambda: Counter())
    grid = Counter()
    t0 = time.time()
    sources = [screens(a.n, a.seed)]
    if a.dir:
        sources.append(real_screens(a.dir))
    for kind, screen in (item for src in sources for item in src):
        imgs[kind] += 1
        screen = TRANSFORMS[a.transform](screen)
        w, h = screen.size
        frame = screen.resize((max(1, w // a.capture_scale), max(1, h // a.capture_scale)), Image.BILINEAR)  # capture
        dets, _ = det.detect(frame)
        old = [d for d in dets if d[1] >= CLASS_THRESHOLD[d[0]]]
        new = []
        for cls, s, area, skin in dets:
            why = decide_250(cls, s, area, skin)
            if why != "below":
                per_class[LABELS[cls]]["2.4.0"] += 1
                per_class[LABELS[cls]]["2.5.0" if why == "mask" else why] += 1
            if why == "mask":
                new.append(cls)
        masks["2.4.0"][kind] += len(old)
        masks["2.5.0"][kind] += len(new)
        images_masked["2.4.0"][kind] += int(bool(old))
        images_masked["2.5.0"][kind] += int(bool(new))
        if a.grid:
            grid_screen(det.detect_grid(frame), grid, kind)
        del screen, frame
    dt = time.time() - t0

    total = sum(imgs.values())
    if total == 0:
        print("No images: give -n > 0 or --dir with screenshots.")
        return 2
    print(f"{total} harmless screens (seed {a.seed}, {a.model} model, skin rule {a.skin_rule}, transform {a.transform},"
          f" {dt:.0f} s); every mask is a false mask.")
    print()
    print(f"{'Screen type':<18} {'images':>6}   {'2.4.0 imgs':>10} {'masks':>6}   {'2.5.0 imgs':>10} {'masks':>6}")
    for kind in [k for k, _, _ in GENERATORS] + ["real"]:
        if imgs[kind]:
            print(f"{kind:<18} {imgs[kind]:>6}   {images_masked['2.4.0'][kind]:>10} {masks['2.4.0'][kind]:>6}"
                  f"   {images_masked['2.5.0'][kind]:>10} {masks['2.5.0'][kind]:>6}")
    o_i, o_m = sum(images_masked["2.4.0"].values()), sum(masks["2.4.0"].values())
    n_i, n_m = sum(images_masked["2.5.0"].values()), sum(masks["2.5.0"].values())
    print(f"{'TOTAL':<18} {total:>6}   {o_i:>10} {o_m:>6}   {n_i:>10} {n_m:>6}")
    print()
    print(f"False-mask rate (images with at least one mask): 2.4.0 {o_i / total:.1%}, 2.5.0 {n_i / total:.1%}")
    if per_class:
        print()
        print("Per class: masks with 2.4.0 -> kept by 2.5.0, dropped by the skin filter / the size rule")
        for name, c in sorted(per_class.items(), key=lambda kv: -kv[1]["2.4.0"]):
            print(f"  {name:<18} {c['2.4.0']:>4} -> {c['2.5.0']:>4}   skin {c['skin']:>4}   size {c['size']:>4}")
    if a.grid:
        print()
        print("Grid path, each of the 11 overlapping squares (3 big, 8 small) alone. A false switch is")
        print(f"a harmless screen where any square scores >= {HOT_SCORE:.2f} and enters tracking mode.")
        for score in ("raw", "post"):
            label = "raw model score" if score == "raw" else "post-filter score (size rule, skin filter...)"
            any_i = grid[score + "_any"]
            print(f"  {label}: {any_i}/{total} ({any_i / total:.1%}) screens switch")
        g_i = grid["masked"]
        print(f"  screens with a mask in some square: {g_i}/{total} ({g_i / total:.1%})")
        print(f"  screens with a mask in one of the 3 big squares: {grid['masked_big']}/{total}")
        for kind in [k for k, _, _ in GENERATORS] + ["real"]:
            if imgs[kind]:
                print(f"    {kind:<18} {grid['masked:' + kind]:>4}/{imgs[kind]}")
    if imgs["real"]:
        r_i = images_masked["2.5.0"]["real"]
        print()
        print(f"Real screenshots: {imgs['real']}, with a false mask (2.5.0 rules): {r_i} ({r_i / imgs['real']:.1%})")
    if a.max_false_rate is not None:
        rate = n_i / total
        verdict = "PASS" if rate <= a.max_false_rate else "FAIL"
        print(f"Gate: false-mask rate {rate:.1%} vs limit {a.max_false_rate:.1%}: {verdict}")
        return 0 if verdict == "PASS" else 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
