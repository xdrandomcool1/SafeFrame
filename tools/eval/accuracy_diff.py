#!/usr/bin/env python3
"""Accuracy diff (3.4.0): what a detection change adds and drops, per class, in one command.

Compares two sides, OLD and NEW. A side is a rule config (the remote config JSON of
docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Remote config", or a preset name) and a model (the shipped FP32 file, or
--model-b for the NEW side). Three inputs, none of them an explicit image (AGENTS.md §16):

1. Detection logs (--log, the relay's detections-YYYY-MM-DD.ndjson): every logged detection is
   decided again with both configs (MaskRules.decide as far as a log line allows). Per class:
   masked by OLD, masked by NEW, kept, dropped, added. The model cannot be replayed on a log (it
   holds numbers, not images), so --model-b does not change this part.
2. The harmless generated screens of false_positive_eval.py (-n, default 150): each screen runs through
   both sides (half-resolution capture, tiles, 320x320 letterbox, part-aware NMS, the mask rules).
   Every mask there is a false mask: "dropped" is good, "added" is bad. With --model-b also the
   per-class score drift between the two models and the time per tile.
3. Skin swatches (skin_fairness.py): per Monk Skin Tone, how often a skin box is dropped by each
   side's skin rule, and whether clearly non-skin boxes are still dropped.

Only numbers are printed; phone ids never are (detection_log_replay.py rule). Needs numpy, onnxruntime and
Pillow (the same as false_positive_eval.py).

    python tools/eval/accuracy_diff.py --old 3.1.0 --new default
    python tools/eval/accuracy_diff.py --old default --new my-config.json --log dist/detections/*.ndjson
    python tools/eval/accuracy_diff.py --old default --new default --model-b candidate_int8.onnx

A config file holds any of the remote-config fields (smallBoxBoost, smallBoxArea, tinyBoxArea,
tinyBoxMinScore, minSkin, minSkinTorso, tiles, confirmMargin, maxArea, holdMaxMs, ringTolerance,
skinRule, confirmWindow, apps), clamped as DetectionTuning.clamped does, plus three keys that are
built into the app and never remote, for comparing app versions: minMaskScore (3.2.0: 0.60),
coveredClasses (3.2.0: false) and tileGeometry ("letterbox", or "squash" for the 2.13.0-3.2.0
tile bug). Presets: "default" (= "3.3.0", the app today), "3.2.0", "3.1.0".
"""
import argparse
import glob
import json
import os
import sys
import time
from collections import Counter, defaultdict
from contextlib import contextmanager

import numpy as np
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import false_positive_eval as be  # noqa: E402
import detection_log_replay as replay  # noqa: E402
import skin_fairness as sf  # noqa: E402

SHIPPED_MODEL = os.path.join(be.MODELS, "safeframe_vision_320.onnx")

# --- configs (DetectionTuning + the built-in 3.2.0 rules) ---
REMOTE_DEFAULTS = {
    "smallBoxBoost": 0.10, "smallBoxArea": 0.002, "tinyBoxArea": 0.0005, "tinyBoxMinScore": 0.65,
    "minSkin": 0.70, "minSkinTorso": 0.70, "tiles": 2, "confirmMargin": 0.15, "maxArea": 0.35,
    "holdMaxMs": 30000, "ringTolerance": 14, "skinRule": 3, "confirmWindow": 2, "apps": {},
}
BUILT_IN_DEFAULTS = {"minMaskScore": 0.45, "coveredClasses": False, "tileGeometry": "letterbox", "skinVersion": "3.4"}
PRESETS = {
    "default": {},
    "3.4.0": {"minMaskScore": 0.60},
    "3.3.0": {"minMaskScore": 0.60, "skinVersion": "3.2"},
    "3.2.0": {"minMaskScore": 0.60, "tileGeometry": "squash", "skinVersion": "3.2"},
    "3.1.0": {"skinRule": 2, "minSkin": 0.20, "minSkinTorso": 0.30, "minMaskScore": 0.0,
              "coveredClasses": True, "tileGeometry": "squash", "skinVersion": "3.2"},
}
ALL_SENSITIVE = [0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17]
MASKED_CLASSES = [2, 3, 4, 5, 6, 13, 14]  # MaskRules.MASKED_CLASSES (3.2.0)
COVERED = {0, 15, 16, 17}
EXPLICIT = {4, 14, 6}
MAX_ASPECT, MAX_ASPECT_WIDE = 6.0, 4.0
WIDE = {2, 3, 8, 13, 16, 17}
MAX_APP_BOOST = 0.30
SKIN_RULE_NAME = {1: "strict", 2: "fair", 3: "skin"}
# Phone skip reasons a log line does not carry the inputs for; both sides keep the phone's verdict.
NOT_REPLAYABLE = {"wait", "shape", "aspect", "flat", "edge", "chrome"}


def _fit(v, hi, default):
    return default if v is None or v != v else min(max(float(v), 0.0), hi)


def load_config(spec):
    """A preset name or a JSON file -> (name, clamped config, notes about clamped values)."""
    if spec in PRESETS:
        raw, name = dict(PRESETS[spec]), spec
    else:
        with open(spec, encoding="utf-8") as f:
            raw = json.load(f)
        name = os.path.basename(spec)
    unknown = set(raw) - set(REMOTE_DEFAULTS) - set(BUILT_IN_DEFAULTS)
    if unknown:
        raise SystemExit(f"{spec}: unknown field(s) {', '.join(sorted(unknown))} (the relay refuses them too)")
    c = {**REMOTE_DEFAULTS, **BUILT_IN_DEFAULTS, **raw}
    small = _fit(c["smallBoxArea"], 0.02, 0.01)
    out = {
        "smallBoxBoost": _fit(c["smallBoxBoost"], 0.30, 0.20),
        "smallBoxArea": small,
        "tinyBoxArea": _fit(c["tinyBoxArea"], min(0.006, small), min(0.003, small)),
        "tinyBoxMinScore": _fit(c["tinyBoxMinScore"], 0.90, 0.80),
        "minSkin": _fit(c["minSkin"], 0.70, 0.70),
        "minSkinTorso": _fit(c["minSkinTorso"], 0.70, 0.70),
        "tiles": c["tiles"] if c["tiles"] in (1, 2) else 2,
        "confirmMargin": _fit(c["confirmMargin"], 0.30, 0.15),
        "maxArea": min(max(float(c["maxArea"]), 0.10), 0.60),
        "holdMaxMs": min(max(int(c["holdMaxMs"]), 0), 120000),
        "ringTolerance": min(max(int(c["ringTolerance"]), 2), 32),
        "skinRule": c["skinRule"] if c["skinRule"] in (1, 2, 3) else 3,
        "confirmWindow": min(max(int(c["confirmWindow"]), 1), 2),
        "apps": {pkg: {int(k): min(float(v), MAX_APP_BOOST) for k, v in rules.items()
                       if int(k) not in EXPLICIT and float(v) > 0}
                 for pkg, rules in (c["apps"] or {}).items()},
        "minMaskScore": float(c["minMaskScore"]),
        "coveredClasses": bool(c["coveredClasses"]),
        "tileGeometry": c["tileGeometry"] if c["tileGeometry"] in ("letterbox", "squash") else "letterbox",
        "skinVersion": c["skinVersion"] if c["skinVersion"] in ("3.2", "3.4") else "3.4",
    }
    notes = [f"{k} {raw[k]} -> {out[k]}" for k in raw
             if k in REMOTE_DEFAULTS and k != "apps" and raw[k] != out[k]]
    return name, out, notes


def describe(cfg):
    keys = [k for k in list(REMOTE_DEFAULTS) + list(BUILT_IN_DEFAULTS)
            if k not in ("holdMaxMs", "ringTolerance") and cfg[k] != {**REMOTE_DEFAULTS, **BUILT_IN_DEFAULTS}[k]]
    return ", ".join(f"{k}={cfg[k]}" for k in keys) or "the app's defaults"


# --- MaskRules.decide (everything a log line or a generated screen can give) ---
def class_threshold(cls, cfg, app=None):
    th = be.CLASS_THRESHOLD.get(cls, replay.DEFAULT_THRESHOLD)
    boost = cfg["apps"].get(app, {}).get(cls, 0.0) if app else 0.0
    if boost > 0:
        th = max(th, min(th + boost, be.MAX_THRESHOLD))
    return max(th, cfg["minMaskScore"])


def size_threshold(th, area, cfg):
    """SizeRule.threshold with the config's values."""
    if area >= cfg["smallBoxArea"]:
        return th
    boosted = max(th, min(th + cfg["smallBoxBoost"], be.MAX_THRESHOLD))
    return max(boosted, cfg["tinyBoxMinScore"]) if area < cfg["tinyBoxArea"] else boosted


def decide(cls, score, area, skin, cfg, aspect=1.0, app=None):
    """'mask', 'covered', 'below', 'size', 'huge', 'shape', 'aspect' or 'skin'."""
    if cls in COVERED and not cfg["coveredClasses"]:
        return "covered"
    th = class_threshold(cls, cfg, app)
    if score < th:
        return "below"
    if cls in EXPLICIT and score >= be.EXPLICIT_ALWAYS:
        return "mask"
    if score < size_threshold(th, area, cfg):
        return "size"
    if area > cfg["maxArea"]:
        return "huge"
    if aspect > MAX_ASPECT:
        return "shape"
    if aspect > (MAX_ASPECT_WIDE if cls in WIDE else MAX_ASPECT):
        return "aspect"
    min_skin = cfg["minSkinTorso"] if cls in (5, 13) else cfg["minSkin"]
    if 0 <= skin < min_skin:
        return "skin"
    return "mask"


def weak(cls, score, area, cfg, app=None):
    """TemporalConfirm.mustWait without the history: masked only once an earlier frame confirms."""
    if cls in EXPLICIT and score >= be.EXPLICIT_ALWAYS:
        return False
    return score < size_threshold(class_threshold(cls, cfg, app), area, cfg) + cfg["confirmMargin"]


def name_of(cls):
    return replay.CLASS_NAMES[cls] if 0 <= cls < len(replay.CLASS_NAMES) else str(cls)


def print_table(rows, old_label, new_label, note=""):
    print(f"{'Class':<26} {old_label:>9} {new_label:>9} {'kept':>6} {'dropped':>8} {'added':>6}")
    tot = Counter()
    for cls in sorted(rows):
        r = rows[cls]
        if not (r["old"] or r["new"]):
            continue
        print(f"{name_of(cls):<26} {r['old']:>9} {r['new']:>9} {r['kept']:>6} {r['dropped']:>8} {r['added']:>6}")
        tot.update(r)
    print(f"{'TOTAL':<26} {tot['old']:>9} {tot['new']:>9} {tot['kept']:>6} {tot['dropped']:>8} {tot['added']:>6}{note}")
    return tot


# --- 1. detection logs ---
def dedup(lines):
    """The relay's rule (detection_log_replay.py): the same box again (phone, class, area ±2 %, 10 s) counts once."""
    recent, out = defaultdict(list), []
    for l in sorted(lines, key=lambda l: (l.get("d", ""), l.get("t", l.get("rt", 0)))):
        t, area, key = l.get("t", l.get("rt", 0)), float(l.get("a", 0.0)), (l.get("d", ""), int(l.get("cls", 0)))
        seen = [r for r in recent[key] if t - r[0] < replay.REPEAT_WINDOW_MS]
        if any(abs(r[1] - area) <= replay.REPEAT_AREA_TOLERANCE * max(r[1], area) for r in seen):
            recent[key] = seen
            continue
        seen.append((t, area))
        recent[key] = seen
        out.append(l)
    return out


def log_part(patterns, old, new, no_dedup):
    paths = []
    for pattern in patterns:
        found = sorted(glob.glob(pattern))
        paths.extend(found if found else [pattern])
    dets = [l for l in replay.read_lines(paths) if l.get("type") == "det"]
    n_raw = len(dets)
    if not no_dedup:
        dets = dedup(dets)
    print(f"== Detection log: {len(paths)} file(s), {n_raw} detections"
          + ("" if no_dedup else f", {len(dets)} after the relay's repeat rule") + " ==")
    versions = Counter(l.get("v", "?") for l in dets)
    print("App versions: " + ", ".join(f"{v} ({n})" for v, n in sorted(versions.items())))
    rows = defaultdict(Counter)
    fixed = Counter()
    agree = with_m = 0
    for l in dets:
        cls, s, area = int(l.get("cls", 0)), float(l.get("s", 0.0)), float(l.get("a", 0.0))
        skin = float(l["k"]) if "k" in l else -1.0
        app = l.get("app") or None
        if l.get("why") in NOT_REPLAYABLE:
            fixed[l["why"]] += 1
            continue
        a = decide(cls, s, area, skin, old, app=app) == "mask"
        b = decide(cls, s, area, skin, new, app=app) == "mask"
        r = rows[cls]
        r["old"] += a
        r["new"] += b
        r["kept"] += a and b
        r["dropped"] += a and not b
        r["added"] += b and not a
        if "m" in l:
            with_m += 1
            agree += a == bool(l["m"])
    print_table(rows, "OLD", "NEW")
    if fixed:
        print("Not replayable, the phone's skip kept on both sides: "
              + ", ".join(f"{k} {n}" for k, n in sorted(fixed.items()))
              + " (the log has no aspect/flatness/edge/chrome inputs and no frame history).")
    phone_rules = sorted(versions)
    print(f"The OLD replay agrees with the phone's own decision on {agree}/{with_m} lines"
          f" (high only when OLD is the rule set those phones ran: {', '.join(phone_rules)}).")
    if old["skinRule"] != new["skinRule"]:
        print("Caveat: the skin share in a log line ('k') was measured with the phone's own skin rule; a"
              " skinRule change is NOT replayed here (see the swatch part).")
    print()


# --- 2. harmless screens ---
def all_skin(px, x0, y0, x1, y1):
    """The four skin shares of one box: strict (0), fair (1), skin 3.2 (2), skin 3.4 (3)."""
    return (be.skin_ratio(px, x0, y0, x1, y1), be.skin_ratio_fair(px, x0, y0, x1, y1),
            be.skin_ratio_32(px, x0, y0, x1, y1), be.skin_ratio_34(px, x0, y0, x1, y1))


@contextmanager
def candidate_rules(sensitive):
    saved = be.SENSITIVE, be.skin_share
    be.SENSITIVE, be.skin_share = sensitive, all_skin
    try:
        yield
    finally:
        be.SENSITIVE, be.skin_share = saved


class Side:
    def __init__(self, model, cfg, sessions):
        self.model, self.cfg = model, cfg
        if model not in sessions:
            sessions[model] = be.Detector(model).session
        self.session = sessions[model]
        self.infer_key = (model, cfg["tiles"], cfg["tileGeometry"])
        self.sensitive = ALL_SENSITIVE if cfg["coveredClasses"] else MASKED_CLASSES


def tile_tensors(frame, cfg):
    """PreciseSpatialDetector's tiling, as false_positive_eval.Detector.detect, with the config's tile cap:
    [(input tensor, geometry, content pixels, offset x, offset y, span x, span y)]."""
    w, h = frame.size
    tiles = 2 if cfg["tiles"] == 2 and max(w, h) / max(min(w, h), 1) >= be.MIN_ASPECT else 1
    vertical = h >= w
    long_side = h if vertical else w
    tile_len = min(max(be.round_half_up(long_side * be.TILE_SPAN), 1), long_side)
    outs = []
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
        squash = cfg["tileGeometry"] == "squash" and tiles == 2 and vertical
        g = be.SquashGeometry(tw, th) if squash else be.Geometry(tw, th)
        content = frame.crop(rect).resize((g.dw, g.dh), Image.BILINEAR)
        px = np.asarray(content, dtype=np.uint8)
        canvas = np.full((be.INPUT, be.INPUT, 3), be.PAD, dtype=np.uint8)
        canvas[g.pad_y:g.pad_y + g.dh, g.pad_x:g.pad_x + g.dw] = px
        x = (canvas.astype(np.float32) / 255.0).transpose(2, 0, 1)[None]
        outs.append((x, g, px, rect[0] / w, rect[1] / h, tw / w, th / h))
    return outs


def infer(side, frame, ms):
    """The side's model on each tile: [(output, geometry, pixels, offsets and spans)]."""
    outs = []
    for x, *rest in tile_tensors(frame, side.cfg):
        t0 = time.perf_counter()
        out = side.session.run(None, {side.session.get_inputs()[0].name: x})[0][0]
        ms[side.model].append((time.perf_counter() - t0) * 1000)
        outs.append((out, *rest))
    return outs


def masks_of(side, outs, frame_size):
    """[(cls, score, box, why, weak)] after the part-aware NMS (DetectionMath.greedyNms)."""
    cands = []
    with candidate_rules(side.sensitive):
        for out, g, px, ox, oy, sx, sy in outs:
            be.Detector._collect(None, out, g, px, ox, oy, sx, sy, cands)
    kept = []
    for s, cls, b, skins in sorted(cands, key=lambda c: -c[0]):
        part = be_part(cls)
        if all(part != be_part(k[1]) or be.iou(k[2], b) <= be.IOU_THRESHOLD for k in kept):
            kept.append((s, cls, b, skins))
            if len(kept) >= be.MAX_DETECTIONS:
                break
    W, H = frame_size
    res = []
    for s, cls, b, skins in kept:
        bw, bh = b[2] - b[0], b[3] - b[1]
        area = bw * bh
        aspect = max(bw * W, bh * H) / max(min(bw * W, bh * H), 1e-9)
        skin_idx = 3 if side.cfg["skinRule"] == 3 and side.cfg["skinVersion"] == "3.4" else side.cfg["skinRule"] - 1
        why = decide(cls, s, area, skins[skin_idx], side.cfg, aspect)
        res.append((cls, s, b, why, why == "mask" and weak(cls, s, area, side.cfg)))
    return res


def be_part(cls):
    return {3: 1, 16: 1, 2: 2, 17: 2, 0: 3, 4: 3, 14: 4, 6: 5, 15: 5, 5: 6, 13: 7}.get(cls, 100 + cls)


def match(a, b, iou_min=0.30):
    """Masks of A matched to masks of B (same body part, IoU >= iou_min), greedy by score."""
    used, pairs = set(), []
    for i, (ca, sa, ba, *_r) in sorted(enumerate(a), key=lambda e: -e[1][1]):
        best, best_iou = None, iou_min
        for j, (cb, sb, bb, *_q) in enumerate(b):
            if j in used or be_part(ca) != be_part(cb):
                continue
            v = be.iou(ba, bb)
            if v >= best_iou:
                best, best_iou = j, v
        if best is not None:
            used.add(best)
            pairs.append((i, best))
    return pairs


def benign_part(n, seed, old_side, new_side):
    print(f"== Harmless generated screens: {n} (seed {seed}); every mask is a false mask ==")
    ms = defaultdict(list)
    rows = defaultdict(Counter)
    imgs = Counter()
    weak_masks = Counter()
    drift = defaultdict(list)  # per class: |score A - score B| of matched detections (model B only)
    top_drift = defaultdict(list)
    box_iou = defaultdict(list)  # per class: IoU of the same detection's box in A and B
    same_infer = old_side.infer_key == new_side.infer_key
    compare_models = old_side.model != new_side.model
    for kind, screen in be.screens(n, seed):
        w, h = screen.size
        frame = screen.resize((max(1, w // 2), max(1, h // 2)), Image.BILINEAR)
        outs_old = infer(old_side, frame, ms)
        outs_new = outs_old if same_infer else infer(new_side, frame, ms)
        a = masks_of(old_side, outs_old, frame.size)
        b = masks_of(new_side, outs_new, frame.size)
        am = [m for m in a if m[3] == "mask"]
        bm = [m for m in b if m[3] == "mask"]
        imgs["old"] += bool(am)
        imgs["new"] += bool(bm)
        weak_masks["old"] += sum(m[4] for m in am)
        weak_masks["new"] += sum(m[4] for m in bm)
        pairs = match(am, bm)
        hit_a, hit_b = {i for i, _ in pairs}, {j for _, j in pairs}
        for m in am:
            rows[m[0]]["old"] += 1
        for m in bm:
            rows[m[0]]["new"] += 1
        for i, j in pairs:
            rows[bm[j][0]]["kept"] += 1
        for i, m in enumerate(am):
            if i not in hit_a:
                rows[m[0]]["dropped"] += 1
        for j, m in enumerate(bm):
            if j not in hit_b:
                rows[m[0]]["added"] += 1
        if compare_models:
            # Score drift on every candidate the two models share (not only masks).
            for i, j in match(a, b, 0.50):
                if a[i][0] == b[j][0]:
                    drift[a[i][0]].append(abs(a[i][1] - b[j][1]))
                    box_iou[a[i][0]].append(be.iou(a[i][2], b[j][2]))
            if len(outs_old) == len(outs_new):
                for (oa, *_x), (ob, *_y) in zip(outs_old, outs_new):
                    for cls in range(be.NUM_CLASSES):
                        top_drift[cls].append((float(oa[4 + cls].max()), float(ob[4 + cls].max())))
        del screen, frame
    tot = print_table(rows, "OLD", "NEW")
    print(f"Images with at least one false mask: OLD {imgs['old']}/{n} ({imgs['old'] / max(n, 1):.1%}),"
          f" NEW {imgs['new']}/{n} ({imgs['new'] / max(n, 1):.1%})")
    print(f"Of those masks, weak (shown only after an earlier frame confirms): OLD {weak_masks['old']}/{tot['old']},"
          f" NEW {weak_masks['new']}/{tot['new']}")
    print("Not modelled here: the chrome band, flatness and edge rules, plate memory (all can only drop"
          " more false masks on a phone).")
    for model, t in ms.items():
        label = "model B" if compare_models and model == new_side.model else "model A"
        print(f"Time per tile, {label} ({os.path.basename(model)}): median {np.median(t):.1f} ms,"
              f" p90 {np.percentile(t, 90):.1f} ms over {len(t)} runs (this PC, 2 threads; use onnx_benchmark.py for latency)")
    if compare_models:
        print()
        print("Model drift, A -> B (same screens and tiles). Candidates: detections over the class threshold"
              " both models found (IoU >= 0.5). Top score: each tile's highest score for the class, all 18 classes.")
        print(f"  {'Class':<26} {'cand':>5} {'mean|ds|':>8} {'max|ds|':>8} {'minIoU':>6}   {'top A max':>9} {'top B max':>9}"
              f" {'mean|ds|':>8} {'p99|ds|':>8} {'max|ds|':>8} {'bias A-B':>9}")
        for cls in range(be.NUM_CLASSES):
            d, td = drift.get(cls, []), np.array(top_drift.get(cls, [(0.0, 0.0)]))
            dt = np.abs(td[:, 0] - td[:, 1])
            mean = f"{np.mean(d):.4f}" if d else "-"
            mx = f"{np.max(d):.4f}" if d else "-"
            mi = f"{np.min(box_iou[cls]):.2f}" if box_iou.get(cls) else "-"
            print(f"  {name_of(cls):<26} {len(d):>5} {mean:>8} {mx:>8} {mi:>6}   {td[:, 0].max():>9.3f} {td[:, 1].max():>9.3f}"
                  f" {dt.mean():>8.4f} {np.percentile(dt, 99):>8.4f} {dt.max():>8.4f} {np.mean(td[:, 0] - td[:, 1]):>+9.4f}")
        print("  bias A-B > 0: model B scores lower on average. minIoU: worst box agreement of a matched candidate.")
    print()


# --- 3. skin swatches ---
def swatch_part(old, new, box_share, reps, seed):
    print(f"== Skin swatches (Monk Skin Tone 1..10, boxes {box_share:.0%} skin; no image of a person) ==")
    for label, cfg in (("OLD", old), ("NEW", new)):
        rule = "skin32" if cfg["skinRule"] == 3 and cfg["skinVersion"] == "3.2" else SKIN_RULE_NAME[cfg["skinRule"]]
        rng = np.random.default_rng(seed)
        rows = []
        for hx in sf.MST:
            tone = np.array([int(hx[i:i + 2], 16) for i in (0, 2, 4)], dtype=float)
            d = t = 0
            for cast in sf.CASTS.values():
                for light in sf.LIGHT:
                    fg = np.clip(tone * light * np.array(cast), 0, 255)
                    for bg in sf.BACKGROUNDS.values():
                        for _ in range(reps):
                            s = sf.share(sf.box(rng, fg, bg, box_share, 7), rule)
                            d += 0 <= s < cfg["minSkin"]
                            t += 1
            rows.append(d / t)
        kept = [sum(not (0 <= sf.share(sf.box(rng, c, (245, 245, 245), 0.9, 5), rule) < cfg["minSkin"]) for _ in range(20)) / 20
                for c in sf.NOT_SKIN.values()]
        print(f"{label} skinRule {cfg['skinRule']} ({rule}), minSkin {cfg['minSkin']:.2f}: skin boxes dropped "
              + " ".join(f"{i + 1}:{v:.0%}" for i, v in enumerate(rows))
              + f" | non-skin boxes still masked {np.mean(kept):.0%} (should be 0%)")
    print()


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0],
                                formatter_class=argparse.RawDescriptionHelpFormatter, epilog=__doc__.split("\n\n", 1)[1])
    p.add_argument("--old", default="default", help="preset (default, 3.3.0, 3.2.0, 3.1.0) or config JSON")
    p.add_argument("--new", default="default", help="preset or config JSON")
    p.add_argument("--model-b", help="a candidate .onnx for the NEW side (the OLD side keeps the shipped model)")
    p.add_argument("--log", nargs="*", default=[], help="detection-log .ndjson files (globs work on Windows too)")
    p.add_argument("--no-dedup", action="store_true", help="count every log line, also the same box seen again")
    p.add_argument("-n", type=int, default=150, help="harmless generated screens (0 = skip)")
    p.add_argument("--seed", type=int, default=2026)
    p.add_argument("--swatch-share", type=float, default=0.90,
                   help="skin share of each swatch box (0.90: over the 3.2.0 minimum of 0.70)")
    p.add_argument("--swatch-reps", type=int, default=2)
    p.add_argument("--no-swatches", action="store_true")
    a = p.parse_args(argv)

    old_name, old, old_notes = load_config(a.old)
    new_name, new, new_notes = load_config(a.new)
    model_b = a.model_b or SHIPPED_MODEL
    if not os.path.exists(SHIPPED_MODEL) or not os.path.exists(model_b):
        raise SystemExit(f"model not found: {SHIPPED_MODEL if not os.path.exists(SHIPPED_MODEL) else model_b}")
    print(f"OLD: {old_name} ({describe(old)}), model {os.path.basename(SHIPPED_MODEL)}")
    print(f"NEW: {new_name} ({describe(new)}), model {os.path.basename(model_b)}")
    for label, notes in (("OLD", old_notes), ("NEW", new_notes)):
        if notes:
            print(f"{label} clamped as the app would: " + "; ".join(notes))
    print()

    if a.log:
        log_part(a.log, old, new, a.no_dedup)
    else:
        print("== Detection log: none given (--log). Copy the relay's detections/*.ndjson to dist/detections/"
              " (never commit them) to replay real phones; this run uses the harmless screens and swatches only. ==")
        print()
    if a.n > 0:
        sessions = {}
        benign_part(a.n, a.seed, Side(SHIPPED_MODEL, old, sessions), Side(model_b, new, sessions))
    if not a.no_swatches:
        swatch_part(old, new, a.swatch_share, a.swatch_reps, 1)
    return 0


if __name__ == "__main__":
    sys.exit(main())
