#!/usr/bin/env python3
"""Capture geometry checks (after 3.2.0): plate placement, a turned screen, tall-tile stretch.

Three measurements, each runnable on its own; nothing is written to disk:

  plates     Where the plate lands against where the content is, on four phone profiles, before
             (frame-normalized box drawn under the status bar, scaled to the app area) and after
             CaptureMapping (box mapped back through the mirror's scale and offset, plate on the
             real display). Model of AOSP 14: ContentRecorder.updateMirroredSurface (min scale,
             rounded size, centred with integer division) and an overlay without
             FLAG_LAYOUT_IN_SCREEN fitting the system bars. No model needed. "Before" in landscape
             assumes the service kept its portrait display metrics; if they turn with the screen,
             before covers 33-45 % of a box on average (11-22 % fully) - after is 100 % either way.
  landscape  A turned (landscape) screen is letterboxed into the portrait capture: the content is
             a ~160 px band. Runs the shipped model's FACE classes (1 and 12) - a harmless proxy
             for recall - on the full frame (before) and on the content band (CaptureMapping
             crop), with a resized virtual display as the reference.
  squash     Tall two-tile frames: since 2.13.0 a 360x440 tile is stretched into 320x320
             (FrameTiling.STRETCH_TALL_TILES) instead of letterboxed to 262x320. Same face proxy,
             small and large faces. False masks: false_positive_eval.py --tile-geometry squash|letterbox.

The only photo is scikit-image's "astronaut" (public-domain NASA portrait). Never use or
generate explicit images for this. Requires numpy, pillow, onnxruntime, scikit-image.

    python tools/eval/geometry_eval.py plates
    python tools/eval/geometry_eval.py landscape
    python tools/eval/geometry_eval.py squash
"""
import argparse
import math
import os

import numpy as np
from PIL import Image

import false_positive_eval as be

# --------------------------------------------------------------------------- plates

PROFILES = {
    'A 1080x2400 3 buttons (status 110, nav 126)': (1080, 2400, 110, 126),
    'B 1080x2400 gestures (status 110, nav 63)': (1080, 2400, 110, 63),
    'C 1080x2340 3 buttons (status 66, nav 132)': (1080, 2340, 66, 132),
    'D 720x1600 3 buttons (status 48, nav 96)': (720, 1600, 48, 96),
}


def floor8(v):
    return max(8, (v // 8) * 8)


def capture_size(w, h):
    """ScreenFrameProcessor: a third of the app area (at least 360 short side), multiple of 8."""
    d = 3
    while d > 1 and min(w, h) // d < 360:
        d -= 1
    while max(w, h) // d > 1600 and min(w, h) // (d + 1) >= 360:
        d += 1
    return floor8(w // d), floor8(h // d)


def mirror(cw, ch, w, h):
    """ContentRecorder.updateMirroredSurface: (scale, left, top) of the display in the capture."""
    s = min(cw / w, ch / h)
    sw, sh = round(s * w), round(s * h)
    return s, (cw - sw) // 2 if sw != cw else 0, (ch - sh) // 2 if sh != ch else 0


def place(nbox, wmap, hmap, origin_y, pad_share=0.20, minp=0.02, maxp=0.08, padpx=60, mx=20, my=24):
    """PolicyEngine padding + SafetyOverlayManager margins, in window pixels."""
    nl, nt, nr, nb = nbox
    px = min(max((nr - nl) * pad_share, minp), maxp)
    py = min(max((nb - nt) * pad_share, minp), maxp)
    return ((nl - px) * wmap - padpx - mx, (nt - py) * hmap - padpx - my + origin_y,
            (nr + px) * wmap + padpx + mx, (nb + py) * hmap + padpx + my + origin_y)


def plate_before(box, prof, land, **kw):
    w, h, status, nav = prof
    wm, hm = w, h - nav
    cw, ch = capture_size(wm, hm)
    wr, hr = (h, w) if land else (w, h)
    s, ox, oy = mirror(cw, ch, wr, hr)
    l, t, r, b = box
    n = ((ox + s * l) / cw, (oy + s * t) / ch, (ox + s * r) / cw, (oy + s * b) / ch)
    return place(n, wm, hm, 0 if land else status, **kw)


def plate_after(box, prof, land, **kw):
    w, h, status, nav = prof
    wr, hr = (h, w) if land else (w, h)
    cw, ch = capture_size(w, h - nav)
    s, ox, oy = mirror(cw, ch, wr, hr)
    l, t, r, b = box
    n = ((ox + s * l) / cw, (oy + s * t) / ch, (ox + s * r) / cw, (oy + s * b) / ch)
    inv = lambda v, o, c, d: ((v * c - o) / s) / d   # CaptureMapping.displayX / displayY
    nd = (inv(n[0], ox, cw, wr), inv(n[1], oy, ch, hr), inv(n[2], ox, cw, wr), inv(n[3], oy, ch, hr))
    return place(nd, wr, hr, 0, **kw)


def covered(box, plate, wr, hr):
    l, t, r, b = box
    pl, pt, pr, pb = max(plate[0], 0), max(plate[1], 0), min(plate[2], wr), min(plate[3], hr)
    iw = max(0, min(r, pr) - max(l, pl))
    ih = max(0, min(b, pb) - max(t, pt))
    return iw * ih / ((r - l) * (b - t))


def plates(_):
    rng = np.random.default_rng(1)
    print('profile | orientation | before: mean cover, boxes not fully covered, centre error | after: same')
    for name, prof in PROFILES.items():
        for land in (False, True):
            w, h = prof[0], prof[1]
            wr, hr = (h, w) if land else (w, h)
            res = {'before': ([], []), 'after': ([], [])}
            for _ in range(4000):
                bw, bh = rng.uniform(0.08, 0.35) * wr, rng.uniform(0.05, 0.25) * hr
                l, t = rng.uniform(0, wr - bw), rng.uniform(0, hr - bh)
                box = (l, t, l + bw, t + bh)
                for key, fn in (('before', plate_before), ('after', plate_after)):
                    p = fn(box, prof, land)
                    res[key][0].append(covered(box, p, wr, hr))
                    res[key][1].append(math.hypot((p[0] + p[2]) / 2 - (l + bw / 2), (p[1] + p[3]) / 2 - (t + bh / 2)))
            row = []
            for key in ('before', 'after'):
                c, e = np.array(res[key][0]), np.array(res[key][1])
                row.append(f'{c.mean():.3f} {np.mean(c < 0.999):6.1%} {e.mean():5.1f} px')
            print(f"{name} | {'landscape' if land else 'portrait '} | {row[0]} | {row[1]}")
    print('small box (5 % x 3 % of the screen) in the top 15 % of a portrait screen, the share plate padding:')
    for name, prof in PROFILES.items():
        w, h = prof[0], prof[1]
        res = {'before': [], 'after': []}
        for _ in range(2000):
            bw, bh = 0.05 * w, 0.03 * h
            l, t = rng.uniform(0, w - bw), rng.uniform(0, 0.15 * h)
            box = (l, t, l + bw, t + bh)
            kw = dict(pad_share=0.12, minp=0.02, maxp=0.06, padpx=24)
            res['before'].append(covered(box, plate_before(box, prof, False, **kw), w, h))
            res['after'].append(covered(box, plate_after(box, prof, False, **kw), w, h))
        print(f"{name} | before mean {np.mean(res['before']):.3f} min {np.min(res['before']):.2f}, "
              f"not fully {np.mean(np.array(res['before']) < 0.999):.1%} | after mean {np.mean(res['after']):.3f} "
              f"min {np.min(res['after']):.2f}")

# --------------------------------------------------------------------------- model helpers

_DET = None


def detector():
    global _DET
    if _DET is None:
        _DET = be.Detector(os.path.join(be.MODELS, 'safeframe_vision_320.onnx'))
    return _DET


class Squash:
    """2.13.0 tall-tile geometry: the tile is scaled to fill 320x320 (no gray bars)."""
    def __init__(self, w, h, size=320):
        self.dw = self.dh = size
        self.pad_x = self.pad_y = 0
    nx = be.Geometry.nx
    ny = be.Geometry.ny


def best_face(frame, region=None, squash=False):
    """The app's tiling over [region] (frame px) -> (best face score, frame-normalized box)."""
    w, h = frame.size
    rx0, ry0, rx1, ry1 = region or (0, 0, w, h)
    rw, rh = rx1 - rx0, ry1 - ry0
    tiles = 2 if max(rw, rh) / max(min(rw, rh), 1) >= be.MIN_ASPECT else 1
    vertical = rh >= rw
    long_side = rh if vertical else rw
    tl = min(max(be.round_half_up(long_side * be.TILE_SPAN), 1), long_side)
    det = detector()
    best = (0.0, None)
    for i in range(tiles):
        if tiles == 1:
            rect = (rx0, ry0, rx1, ry1)
        elif vertical:
            top = ry0 + (0 if i == 0 else rh - tl)
            rect = (rx0, top, rx1, top + tl)
        else:
            left = rx0 + (0 if i == 0 else rw - tl)
            rect = (left, ry0, left + tl, ry1)
        tw, th = rect[2] - rect[0], rect[3] - rect[1]
        g = Squash(tw, th) if (squash and tiles == 2 and vertical) else be.Geometry(tw, th)
        px = np.asarray(frame.crop(rect).resize((g.dw, g.dh), Image.BILINEAR), dtype=np.uint8)
        cv = np.full((320, 320, 3), 114, np.uint8)
        cv[g.pad_y:g.pad_y + g.dh, g.pad_x:g.pad_x + g.dw] = px
        out = det.session.run(None, {det.input_name: (cv.astype(np.float32) / 255).transpose(2, 0, 1)[None]})[0][0]
        fs = np.maximum(out[5], out[16])          # FACE_FEMALE, FACE_MALE
        c = int(np.argmax(fs))
        if fs[c] > best[0]:
            cx, cy, bw, bh = out[0:4, c]
            best = (float(fs[c]), (rect[0] / w + g.nx(cx - bw / 2) * tw / w, rect[1] / h + g.ny(cy - bh / 2) * th / h,
                                   rect[0] / w + g.nx(cx + bw / 2) * tw / w, rect[1] / h + g.ny(cy + bh / 2) * th / h))
    return best


def astronaut():
    import skimage.data
    return Image.fromarray(skimage.data.astronaut())

# --------------------------------------------------------------------------- landscape


def landscape(a):
    ph = astronaut()
    ref = best_face(ph)[1]
    rng = np.random.default_rng(5)
    W, H, CW, CH = 2400, 1080, 360, 752
    res = {k: ([], []) for k in ('before', 'after', 'resized VD')}
    for _ in range(a.trials):
        hh = int(H * rng.uniform(0.3, 1.0))
        ww = int(ph.width * hh / ph.height)
        scr = Image.new('RGB', (W, H), tuple(int(v) for v in rng.integers(0, 60, 3)))
        x0, y0 = int(rng.uniform(0, W - ww)), int(rng.uniform(0, H - hh))
        scr.paste(ph.resize((ww, hh), Image.BICUBIC), (x0, y0))
        truth = ((x0 + ref[0] * ww) / W, (y0 + ref[1] * hh) / H, (x0 + ref[2] * ww) / W, (y0 + ref[3] * hh) / H)
        s, ox, oy = mirror(CW, CH, W, H)
        sw, sh = round(s * W), round(s * H)
        frame = Image.new('RGB', (CW, CH))
        frame.paste(scr.resize((sw, sh), Image.BILINEAR), (ox, oy))
        content = (ox, oy, ox + sw, oy + sh)

        def to_display(b):
            return ((b[0] * CW - ox) / sw, (b[1] * CH - oy) / sh, (b[2] * CW - ox) / sw, (b[3] * CH - oy) / sh)

        for key, (score, box) in (('before', best_face(frame)), ('after', best_face(frame, content)),
                                  ('resized VD', best_face(scr.resize((800, 360), Image.BILINEAR)))):
            shown = box if key == 'resized VD' or box is None else to_display(box)
            res[key][0].append(score)
            res[key][1].append(score >= 0.25 and shown is not None and be.iou(shown, truth) >= 0.3)
    print(f'landscape 2400x1080 in a {CW}x{CH} capture, {a.trials} placements of the astronaut photo')
    for key, (sc, hit) in res.items():
        print(f'{key:11s} median face score {np.median(sc):.2f}  found (score >= 0.25, IoU >= 0.3) {np.mean(hit):.1%}')

# --------------------------------------------------------------------------- squash


def squash(a):
    ph = astronaut()
    ref = best_face(ph)[1]
    rng = np.random.default_rng(21)
    W, H = 1080, 2400
    for lo, hi, label in ((0.12, 0.3, 'small (12-30 % of width)'), (0.3, 1.0, 'large (30-100 %)')):
        sc = {True: [], False: []}
        io = {True: [], False: []}
        for _ in range(a.trials):
            ww = int(rng.uniform(lo, hi) * W)
            scr = Image.new('RGB', (W, H), tuple(int(v) for v in rng.integers(0, 256, 3)))
            x0, y0 = int(rng.uniform(0, W - ww)), int(rng.uniform(0, H - ww))
            scr.paste(ph.resize((ww, ww), Image.BICUBIC), (x0, y0))
            truth = ((x0 + ref[0] * ww) / W, (y0 + ref[1] * ww) / H, (x0 + ref[2] * ww) / W, (y0 + ref[3] * ww) / H)
            frame = scr.resize((360, 800), Image.BILINEAR)
            for sq in (True, False):
                s, b = best_face(frame, squash=sq)
                sc[sq].append(s)
                io[sq].append(be.iou(b, truth) if b else 0.0)
        for sq in (True, False):
            print(f"{label:24s} {'stretch (ships)' if sq else 'letterbox      '}: face score mean {np.mean(sc[sq]):.3f}, "
                  f"found (>= 0.25) {np.mean(np.array(sc[sq]) >= 0.25):.1%}, box IoU mean {np.mean(io[sq]):.3f}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('check', choices=('plates', 'landscape', 'squash'))
    ap.add_argument('--trials', type=int, default=150)
    a = ap.parse_args()
    {'plates': plates, 'landscape': landscape, 'squash': squash}[a.check](a)


if __name__ == '__main__':
    main()
