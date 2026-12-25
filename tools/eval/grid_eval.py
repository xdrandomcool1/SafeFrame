#!/usr/bin/env python3
"""False masks and recall of the live 11-square path, on what the app really sees (4.3.5).

false_positive_eval.py scales screens to a 360 or 540 px capture; the app captures 640 px. This tool
scales to 640x1424 and lets the phone's own Rust engine cut, pack and collect
(rust-core/examples/grid_eval_bridge.rs). Only the last step, MaskRules and CrossScaleCheck, is the
Python mirror (protection2_rules.py and `supported` below).

    python3 tools/eval/grid_eval.py -n 250 --seed 301            # false masks, 4.3.4 and 4.3.5 rules
    python3 tools/eval/grid_eval.py --photos DIR -n 150          # real people-free photos as screens
    python3 tools/eval/grid_eval.py --emoji -n 60                # chats full of emoji (needs a colour font)
    python3 tools/eval/grid_eval.py --faces -n 150 [--hard]      # does the check lose real things? (faces)
    python3 tools/eval/grid_eval.py --order -n 100               # steps until a new picture is looked at
    python3 tools/eval/grid_eval.py --export DIR -n 60           # capture-sized PNGs for GridPipelineTest

Harmless pictures only (AGENTS.md rule 16): faces stand in for body parts, because the check depends
on scale, not on the class. A face says nothing about how well the model knows other body parts.
Needs: cargo, `pip install onnxruntime==1.23.2 numpy pillow` (and scikit-image for --faces/--order).
"""
import argparse
import collections
import json
import math
import os
import random
import struct
import subprocess
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import false_positive_eval as F  # noqa: E402
import protection2_rules as R  # noqa: E402

W, H = F.SCREEN_W, F.SCREEN_H
CW, CH = 640, 1424  # ScreenFrameProcessor.TARGET_SHORT_SIDE_PX, long side up to a multiple of 8
SQUARES = [F.grid_rect(r, CW, CH) for r in range(F.GRID_COUNT)]
RECTS = np.array([(a / CW, b / CH, c / CW, d / CH) for a, b, c, d in SQUARES])
BIG = range(F.GRID_BIG_COUNT)
RUST = os.path.join(F.ROOT, "SafeFrame-Android", "rust-core")
FACES = list(F.FACE_CLASSES)

# CrossScaleCheck.kt, keep in step.
STRONG_SCORE, SUPPORT_SCORE, SAME_PART_SCORE, MIN_BIG_PX = 0.80, 0.25, 0.10, 32
MIN_IOU, MIN_INSIDE, MIN_VISIBLE = 0.30, 0.60, 0.80
CHECKED = (2, 3, 5, 13)
DETECTED = [0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17]
# TemporalConfirm.part; both face classes are one part here.
PARTS = {1: (3, 16), 2: (2, 17), 3: (0, 4), 4: (14,), 5: (6, 15), 6: (5,), 7: (8, 13), "face": F.FACE_CLASSES}
PART = {c: p for p, classes in PARTS.items() for c in classes}


class Engine:
    """One screen in, per square the app's candidates and the raw (box, class scores) out."""

    def __init__(self, threads=2):
        subprocess.run(["cargo", "build", "--release", "-q", "--example", "grid_eval_bridge"], cwd=RUST, check=True)
        exe = os.path.join(RUST, "target", "release", "examples", "grid_eval_bridge")
        self.pipe = subprocess.Popen([exe], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        o = F.ort.SessionOptions()
        o.intra_op_num_threads = threads
        self.model = F.ort.InferenceSession(os.path.join(F.MODELS, "safeframe_vision_320.onnx"), o,
                                            providers=["CPUExecutionProvider"])
        self.input = self.model.get_inputs()[0].name

    def run(self, screen):
        frame = capture(screen).convert("RGBA")
        rects = [(a, b, c - a, d - b) for a, b, c, d in SQUARES]
        i, o = self.pipe.stdin, self.pipe.stdout
        i.write(struct.pack("<3I", CW, CH, len(rects)) + b"".join(struct.pack("<4I", *r) for r in rects) + frame.tobytes())
        i.flush()
        outs = []
        for _ in rects:
            x = np.frombuffer(o.read(3 * 320 * 320 * 4), dtype="<f4").reshape(1, 3, 320, 320)
            outs.append(self.model.run(None, {self.input: x})[0][0])
        i.write(b"".join(out.astype("<f4").tobytes() for out in outs))
        i.flush()
        cands = json.loads(o.read(struct.unpack("<I", o.read(4))[0]))
        raw = []
        for (x, y, w, h), out in zip(rects, outs):
            keep = np.nonzero(out[[4 + c for c in DETECTED + FACES]].max(0) >= 0.10)[0]
            cx, cy, bw, bh = out[:4, keep]
            box = np.stack([(x + (cx - bw / 2) * w / 320) / CW, (y + (cy - bh / 2) * h / 320) / CH,
                            (x + (cx + bw / 2) * w / 320) / CW, (y + (cy + bh / 2) * h / 320) / CH], 1)
            raw.append((box, out[4:22, keep].T))
        return cands, raw


def capture(screen):
    return screen.convert("RGB").resize((CW, CH), Image.BILINEAR)


def inter(a, b):
    return (np.clip(np.minimum(a[2], b[:, 2]) - np.maximum(a[0], b[:, 0]), 0, None)
            * np.clip(np.minimum(a[3], b[:, 3]) - np.maximum(a[1], b[:, 1]), 0, None))


def area(b):
    return (b[..., 2] - b[..., 0]) * (b[..., 3] - b[..., 1])


def big_px(box):
    """Shorter side of the box in a big square's 320 px input."""
    return min((box[2] - box[0]) * CW, (box[3] - box[1]) * CH) * 320 / (SQUARES[0][2] - SQUARES[0][0])


def supported(box, raw, part, classes=DETECTED):
    """CrossScaleCheck.verdict on a still picture: False = a big square shows the box and found nothing."""
    box = np.asarray(box, dtype=float)
    own, viewed = area(box), False
    for q in BIG:
        if inter(box, RECTS[q][None])[0] < MIN_VISIBLE * own:
            continue
        viewed = True
        boxes, scores = raw[q]
        if len(boxes):
            both = inter(box, boxes)
            same = (both >= MIN_INSIDE * own) | (both >= MIN_IOU * (own + area(boxes) - both))
            best = scores[:, classes].max(1)
            own_part = np.array([PART[classes[i]] == part for i in scores[:, classes].argmax(1)])
            if (same & ((best >= SUPPORT_SCORE) | (own_part & (best >= SAME_PART_SCORE)))).any():
                return True
    return not viewed


def adjacent_belly(c, b, below):
    """MaskRules.isAdjacentBelly."""
    if min(c[2], b[2]) - max(c[0], b[0]) <= 0.15 * min(c[2] - c[0], b[2] - b[0]):
        return False
    gap = 0.75 * max(c[3] - c[1], b[3] - b[1])
    return (c[1] <= b[1] <= c[3] + gap and b[3] > c[3]) if below else (c[1] - gap <= b[3] <= c[3] and b[1] < c[1])


def masks(cands, raw, rules):
    """(square, class, score, box, kept by CrossScaleCheck) for every box the mask rules mask."""
    out, bellies = [], []
    for covered in (False, True):
        for g, found in enumerate(cands):
            for c in found:
                cls, score, box = int(c[0]), c[1], c[2:6]
                if (cls in R.COVERED_CLASSES) != covered:
                    continue
                w, h = (box[2] - box[0]) * CW, (box[3] - box[1]) * CH
                own = (box[2] - box[0]) * (box[3] - box[1])
                aspect = max(w, h) / max(min(w, h), 1e-6)
                chrome = (box[1] >= 0 and box[3] <= 0.06) or (box[1] >= 0.92 and box[3] <= 1)
                if covered:
                    why = R.decide_covered(cls, score, own, rules, c[7], c[8], c[9], aspect=aspect, chrome=chrome,
                                           belly_adjacent=any(adjacent_belly(box, b, cls == 16) for b in bellies))
                else:
                    why = R.decide(cls, score, own, c[6], rules, aspect=aspect, chrome=chrome, spread=c[10],
                                   edge_density=c[11])
                    if why == "mask" and cls == 13:
                        bellies.append(box)
                if why == "mask":
                    checked = (g not in BIG and cls in CHECKED and score < STRONG_SCORE and big_px(box) >= MIN_BIG_PX)
                    out.append((g, cls, score, box, not checked or supported(box, raw, PART[cls])))
    return out


# --- screens ---

def cover(im, w, h):
    k = max(w / im.width, h / im.height)
    im = im.convert("RGB").resize((max(w, round(im.width * k)), max(h, round(im.height * k))), Image.LANCZOS)
    x, y = (im.width - w) // 2, (im.height - h) // 2
    return im.crop((x, y, x + w, y + h))


def photo_screens(folder, n, seed):
    """Each photo full screen, in a feed, and in a grid of thumbnails."""
    files = sorted(os.path.join(folder, f) for f in os.listdir(folder) if f.lower().endswith((".jpg", ".jpeg", ".png")))
    rng = random.Random(seed)
    rng.shuffle(files)
    for i in range(n):
        if i % 3 == 0:
            yield "photo_full", cover(Image.open(files[(i // 3) % len(files)]), W, H)
            continue
        im = Image.new("RGB", (W, H), (255, 255, 255))
        if i % 3 == 1:
            d, y = ImageDraw.Draw(im), 180
            for _ in range(2):
                d.ellipse((30, y, 120, y + 90), fill=(200, 200, 205))
                d.text((150, y + 20), F.sentence(rng, 2), font=F.font(40), fill=(0, 0, 0))
                h = rng.choice([810, 1080, 1080])
                im.paste(cover(Image.open(rng.choice(files)), W, h), (0, y + 120))
                d.text((40, y + 150 + h), F.sentence(rng, 5), font=F.font(36), fill=(30, 30, 30))
                y += h + 240
            yield "photo_feed", im
        else:
            cols, gap, y = rng.choice([2, 3, 4]), 6, 220
            side = (W - (cols - 1) * gap) // cols
            while y < H:
                for q in range(cols):
                    im.paste(cover(Image.open(rng.choice(files)), side, side), (q * (side + gap), y))
                y += side + gap
            yield "photo_grid", im


HANDS = [0x1F44D, 0x1F44A, 0x1F44F, 0x1F64F, 0x1F4AA, 0x1F9B5, 0x1F9B6, 0x1F442, 0x1F443, 0x270B, 0x270C, 0x1F448, 0x1F446,
         0x1F590, 0x1F926, 0x1F937, 0x1F466, 0x1F467, 0x1F476, 0x1F474, 0x1F3C3, 0x1F6B6, 0x1F483, 0x1F57A]
OTHER = [0x1F600 + i for i in range(68)] + [0x1F351, 0x1F34C, 0x1F346, 0x1F34E, 0x1F354, 0x1F355, 0x1F36A, 0x1F950, 0x1F95A,
                                            0x1F436, 0x1F431, 0x1F43B, 0x1F437, 0x1F9C1, 0x1F369, 0x1F95C, 0x1F360]


def emoji_screens(n, seed):
    """Chats with emoji of every skin tone, small to sticker size."""
    paths = ["/System/Library/Fonts/Apple Color Emoji.ttc", "/usr/share/fonts/truetype/noto/NotoColorEmoji.ttf"]
    path = next((p for p in paths if os.path.exists(p)), None)
    if path is None:
        raise SystemExit("no colour emoji font on this computer")
    fnt = ImageFont.truetype(path, 160 if "Apple" in path else 109)
    rng = random.Random(seed)
    for _ in range(n):
        dark = rng.random() < 0.4
        im = Image.new("RGB", (W, H), (17, 20, 24) if dark else rng.choice([(255, 255, 255), (236, 229, 221), (245, 245, 247)]))
        d, y = ImageDraw.Draw(im), 230
        while y < H - 260:
            mine = rng.random() < 0.5
            if rng.random() < 0.5:
                k = rng.randint(1, 5)
                size = rng.choice([60, 90, 160, 240, 360] if k < 3 else [60, 90, 160])
                x = W - 40 - k * int(size * 1.15) if mine else 40
                for _ in range(k):
                    text = (chr(rng.choice(HANDS)) + chr(0x1F3FB + rng.randrange(5)) if rng.random() < 0.55
                            else chr(rng.choice(OTHER)))
                    glyph = Image.new("RGBA", (210, 210), (0, 0, 0, 0))
                    ImageDraw.Draw(glyph).text((10, 10), text, font=fnt, embedded_color=True)
                    glyph = glyph.resize((int(size * 1.3),) * 2, Image.LANCZOS)
                    im.paste(glyph, (x, y), glyph)
                    x += int(size * 1.15)
                y += int(size * 1.3) + 30
            else:
                w = rng.randint(300, 760)
                x = W - 40 - w if mine else 40
                fill = ((0, 120, 90) if dark else (217, 253, 211)) if mine else ((32, 44, 51) if dark else (255, 255, 255))
                d.rounded_rectangle((x, y, x + w, y + 110), 32, fill=fill)
                d.text((x + 30, y + 30), F.sentence(rng, 3)[:34], font=F.font(40), fill=(235, 235, 235) if dark else (20, 20, 20))
                y += 140
        yield "emoji_chat", im


def screens(a):
    if a.photos:
        return photo_screens(a.photos, a.n, a.seed)
    return emoji_screens(a.n, a.seed) if a.emoji else F.screens(a.n, a.seed)


# --- a real face (NASA portrait, scikit-image) on those screens ---

FACE = (170, 60, 285, 215)


def face_screens(a, chat=False):
    """(screen, face box): the portrait cropped anywhere between whole and close-up, at many sizes."""
    import skimage.data
    portrait = Image.fromarray(skimage.data.astronaut())
    rng = random.Random(a.seed)
    a.seed += 50
    for _, background in screens(a):
        t = rng.random() * (0.8 if chat else 1)
        box = [int(FACE[k] * t + (0, 0, 512, 512)[k] * (1 - t)) for k in range(4)]
        im = portrait.crop(box)
        f = [FACE[k] - box[k % 2] for k in range(4)]
        if not chat:
            low, high = ((0.12, 0.6), (1, 9)) if a.hard else ((0.5, 1.3), (0.1, 3))
            im = ImageEnhance.Brightness(im).enhance(rng.uniform(*low))
            im = ImageEnhance.Contrast(im).enhance(rng.uniform(0.25, 0.8) if a.hard else rng.uniform(0.6, 1.3))
            im = im.filter(ImageFilter.GaussianBlur(rng.uniform(*high)))
            if a.hard:
                im = im.rotate(rng.uniform(-60, 60), Image.BICUBIC)
        k = 2 ** rng.uniform(7.2, 9.6) / im.width if chat else 2 ** rng.uniform(6.2, 9.6) / (f[2] - f[0])
        im = im.resize((max(8, int(im.width * k)), max(8, int(im.height * k))), Image.LANCZOS)
        f = [v * k for v in f]
        if chat:
            x, y = rng.randint(20, max(21, 1060 - im.width)), rng.randint(200, max(201, 2250 - im.height))
        else:
            x = rng.randint(-int(f[0]), max(1 - int(f[0]), 1080 - int(f[2])))
            y = rng.randint(150 - int(f[1]), max(151 - int(f[1]), 2250 - int(f[3])))
        screen = background.copy()
        screen.paste(im, (x, y))
        yield screen, np.array([(x + f[0]) / W, (y + f[1]) / H, (x + f[2]) / W, (y + f[3]) / H])


def face_hits(face, raw, square, min_iou, inside):
    """Boxes of this square's face hits (score as for a mask) on the known face."""
    boxes, scores = raw[square]
    if not len(boxes):
        return boxes, np.zeros(0)
    s = scores[:, FACES].max(1)
    both = inter(face, boxes)
    ok = (both >= min_iou * (area(face) + area(boxes) - both)) | ((both >= 0.6 * area(boxes)) if inside else False)
    return boxes, np.where(ok & (s >= R.MIN_MASK_SCORE), s, 0)


def run_faces(engine, a):
    checked = refuted = lost = 0
    for screen, face in face_screens(a):
        _, raw = engine.run(screen)
        # What stays covered anyway: a big square's own mask over the face.
        own = [face_hits(face, raw, q, 0.4, False)[1].max(initial=0) > 0 for q in BIG]
        for g in range(F.GRID_BIG_COUNT, F.GRID_COUNT):
            boxes, s = face_hits(face, raw, g, 0.2, True)
            if len(s) and 0 < s.max() < STRONG_SCORE and big_px(boxes[s.argmax()]) >= MIN_BIG_PX:
                checked += 1
                if not supported(boxes[s.argmax()], raw, "face", FACES):
                    refuted += 1
                    lost += not any(own)
    print(f"face hits of small squares that were checked: {checked}; refuted: {refuted}; "
          f"of those not covered by a big square's own mask, so lost: {lost}")


def skin_counts(screen):
    """SkinFirstOrder.measure."""
    px = np.asarray(capture(screen)).astype(int)[4::8, 4::8]
    skin = np.array([[F.is_chromatic_skin(*p) or F.is_dark_skin(*p) or F.is_light_skin(*p) for p in row] for row in px.tolist()])
    luma = (77 * px[..., 0] + 150 * px[..., 1] + 29 * px[..., 2]) >> 8
    differs = np.zeros_like(skin)
    differs[:, :-1] |= abs(luma[:, :-1] - luma[:, 1:]) >= 2
    differs[:-1] |= abs(luma[:-1] - luma[1:]) >= 2
    hit = skin & differs
    return [int(hit[b // 8:(d + 7) // 8, x // 8:(c + 7) // 8].sum()) for x, b, c, d in SQUARES]


def order_slots(counts):
    """GridScheduler.nextPair after a change: fixed order (None) or skin first."""
    if counts is None:
        return [(0, 1), (2, 3), (4, 5), (6, 7), (8, 9), (10,)]
    big = sorted(BIG, key=lambda r: (-counts[r], r))
    small = sorted(range(F.GRID_BIG_COUNT, F.GRID_COUNT), key=lambda r: (-counts[r], r))
    return list(zip(big, small)) + [tuple(small[i:i + 2]) for i in range(3, 8, 2)]


def run_order(engine, a):
    first = collections.defaultdict(list)
    for screen, face in face_screens(a, chat=True):
        _, raw = engine.run(screen)
        sees = [face_hits(face, raw, g, 0.4, False)[1].max(initial=0) > 0 for g in range(F.GRID_COUNT)]
        if any(sees):
            for name, slots in (("fixed", order_slots(None)), ("skin first", order_slots(skin_counts(screen)))):
                step = next(i + 1 for i, s in enumerate(slots) if any(sees[r] for r in s))
                first[name].append(step)
                if not any(sees[:F.GRID_BIG_COUNT]):
                    first[name + ", small squares only"].append(step)
    for name, v in first.items():
        print(f"{name:32} pictures {len(v):3}  mean step {np.mean(v):.2f}  in the first step {np.mean(np.array(v) == 1):.0%}  worst {max(v)}")


def wilson(k, n, z=1.96):
    p, d = k / n, 1 + z * z / n
    m, h = (p + z * z / 2 / n) / d, z * math.sqrt(p * (1 - p) / n + z * z / 4 / n / n) / d
    return f"{p:.1%} ({max(0, m - h):.1%}-{m + h:.1%})"


def run_masks(engine, a):
    rules = R.load_rules("default")[1]
    n, old, new = collections.Counter(), collections.Counter(), collections.Counter()
    for kind, screen in screens(a):
        found = masks(*engine.run(screen), rules)
        n[kind] += 1
        old[kind] += bool(found)
        new[kind] += any(m[4] for m in found)
    total = sum(n.values())
    print(f"{total} harmless screens, seed {a.seed}, 640x1424 capture; every mask is a false one")
    for kind in n:
        print(f"  {kind:<18} {n[kind]:>4}   4.3.4 rules {old[kind]:>4}   with CrossScaleCheck {new[kind]:>4}")
    print(f"  {'TOTAL':<18} {total:>4}   4.3.4 rules {sum(old.values()):>4}   with CrossScaleCheck {sum(new.values()):>4}")
    print(f"  {wilson(sum(old.values()), total)} -> {wilson(sum(new.values()), total)}")
    if a.json:
        with open(a.json, "w", encoding="utf-8") as f:
            json.dump({"n": n, "before": old, "after": new}, f)


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("-n", type=int, default=150)
    p.add_argument("--seed", type=int, default=2026)
    p.add_argument("--photos", help="folder of real, people-free photos")
    p.add_argument("--emoji", action="store_true")
    p.add_argument("--faces", action="store_true", help="recall stand-in: face hits the check would lose")
    p.add_argument("--hard", action="store_true", help="with --faces: dark, blurred, low-contrast, tilted")
    p.add_argument("--order", action="store_true", help="steps until a new picture is looked at, by scan order")
    p.add_argument("--export", help="write the screens as capture-sized PNGs instead of measuring")
    p.add_argument("--json", help="also write the counts per screen type here")
    a = p.parse_args()
    if a.export:
        os.makedirs(a.export, exist_ok=True)
        for i, (kind, screen) in enumerate(screens(a)):
            capture(screen).save(os.path.join(a.export, f"{kind}_{a.seed}{i:04}.png"))
        return
    engine = Engine()
    (run_faces if a.faces else run_order if a.order else run_masks)(engine, a)


if __name__ == "__main__":
    main()
