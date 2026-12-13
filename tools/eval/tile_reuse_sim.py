#!/usr/bin/env python3
"""Tile reuse (after 3.2.0): model runs saved on harmless synthetic screen sequences.

Replays the cascade's frame gate (ChangeDetector 64x36, 8x8 blocks, 0.8 / 2.5, forced rescan
every 4 s, 2 / 5 / 8 FPS) on generated screens (false_positive_eval's feed, chat and grid pages, coloured
shapes as a "video", a keyboard being typed on) and counts tile model runs:

  today  : every analysed two-tile frame runs both tiles;
  reuse  : TileReuse.pick - a lane keeps its candidates when its tile (low-res rows grown by one
           pixel) did not change by 2.5 against the frame its lane last ran on, its cache is
           younger than 4 s, and the other lane does run (never both kept).

No image is written and nothing explicit is used or generated. Example:

    python tools/eval/tile_reuse_sim.py
"""
import random

import numpy as np
from PIL import Image, ImageDraw

import false_positive_eval as be

LW, LH, BC, BR = 64, 36, 8, 8
SKIP = 2.5
CHANGE = 0.8
MAX_AGE_MS = 4000
COL = np.array([c * BC // LW for c in range(LW)])
ROW = np.array([r * BR // LH for r in range(LH)])
BLK = ROW[:, None] * BC + COL[None, :]
PER_BLOCK = LW * LH // (BC * BR)
CAP_W, CAP_H = 360, 800


def lowres(frame):
    a = np.asarray(Image.fromarray(frame).resize((LW, LH), Image.BILINEAR), dtype=np.int32)
    return (306 * a[..., 0] + 601 * a[..., 1] + 117 * a[..., 2]) >> 10


def frame_score(cur, prev):
    """ChangeDetector.evaluatePixels: the most-changed block's average luma delta."""
    s = np.bincount(BLK.ravel(), weights=np.abs(cur - prev).ravel(), minlength=BC * BR)
    return (s / PER_BLOCK).max()


def region_changed(cur, key, top, bottom):
    """ChangeDetector.changedSince for a full-width tile [top, bottom) of the capture (pixels)."""
    y0 = max(0, int(top / CAP_H * LH) - 1)
    y1 = min(LH, int(np.ceil(bottom / CAP_H * LH)) + 1)
    d = np.abs(cur - key)[y0:y1]
    b = BLK[y0:y1]
    s = np.bincount(b.ravel(), weights=d.ravel(), minlength=BC * BR)
    n = np.bincount(b.ravel(), minlength=BC * BR)
    ok = n >= 4
    if not ok.any():
        return True
    return bool((s[ok] / n[ok]).max() >= SKIP)


TILES = ((0, 440), (360, 800))   # FrameTiling: two tiles of 55 % of the 800 px long side


def run(frames, reuse):
    prev = None
    static = 0
    last_scan = -1e9
    last_proc = -1e9
    t = 0
    analysed = runs = kept = 0
    key = [None, None]
    key_t = [0, 0]
    for f, dt in frames:
        t += dt
        fps = 2 if static > 10 else (5 if static > 3 else 8)
        if t - last_proc < 1000 / fps:
            continue
        last_proc = t
        lr = lowres(f)
        score = 100.0 if prev is None else frame_score(lr, prev)
        prev = lr
        static = 0 if score >= CHANGE else static + 1
        if score < SKIP and t - last_scan < 4000:
            continue                      # the cascade reuses the whole previous result
        analysed += 1
        last_scan = t
        pick = -1
        if reuse:
            keep = [key[i] is not None and t - key_t[i] < MAX_AGE_MS and
                    not region_changed(lr, key[i], *TILES[i]) for i in (0, 1)]
            if keep[0] != keep[1]:
                pick = 0 if keep[0] else 1
        for i in (0, 1):
            if i == pick:
                kept += 1
                continue
            runs += 1
            key[i] = lr
            key_t[i] = t
    return analysed, runs, kept


def scenarios():
    rng = random.Random(4)
    page = Image.new('RGB', (1080, 2400 * 4))
    for i, fn in enumerate((be.instagram_post, be.feed_grid, be.chat, be.instagram_post)):
        page.paste(fn(rng), (0, 2400 * i))

    def cap(img):
        return np.asarray(img.resize((CAP_W, CAP_H), Image.BILINEAR), dtype=np.uint8)

    def video(region, n=500):
        base = page.crop((0, 0, 1080, 2400))
        out = []
        top, bottom = region
        mid, amp = (top + bottom) // 2, (bottom - top) // 2 - 100
        for i in range(n):
            im = base.copy()
            d = ImageDraw.Draw(im)
            d.rectangle((0, top, 1080, bottom), fill=(20, 20, 30))
            for k in range(6):
                x = int(540 + 400 * np.sin(i * 0.05 + k))
                y = int(mid + amp * np.cos(i * 0.07 + k * 2))
                d.ellipse((x - 90, y - 90, x + 90, y + 90), fill=(int(120 + 100 * np.sin(k)), 150, 200 - 20 * k))
            out.append((cap(im), 40))
        return out

    yield 'still', [(cap(page.crop((0, 0, 1080, 2400))), 40)] * 750
    for name, speed in (('scroll_fast', 1500), ('scroll_slow', 60), ('scroll_very_slow', 25)):
        n = 500 if speed > 100 else 750
        yield name, [(cap(page.crop((0, y, 1080, y + 2400))), 40)
                     for y in (int(speed * i * 0.04) % (2400 * 3) for i in range(n))]
    yield 'video_top', video((200, 808))
    yield 'video_middle', video((800, 1600))
    base = page.crop((0, 2400, 1080, 4800))
    typing = []
    for i in range(500):
        im = base.copy()
        d = ImageDraw.Draw(im)
        d.rectangle((0, 1440, 1080, 2400), fill=(230, 230, 235))
        for k in range(30):
            d.rounded_rectangle((20 + (k % 10) * 106, 1480 + (k // 10) * 150, 110 + (k % 10) * 106, 1610 + (k // 10) * 150), 12, fill=(255, 255, 255))
        j = (i // 4) % 30
        d.rounded_rectangle((20 + (j % 10) * 106, 1480 + (j // 10) * 150, 110 + (j % 10) * 106, 1610 + (j // 10) * 150), 12, fill=(160, 190, 255))
        d.text((40, 1360), 'x' * ((i // 4) % 40), fill=(0, 0, 0), font=be.font(40))
        typing.append((cap(im), 40))
    yield 'typing', typing


def main():
    print('scenario          analysed  runs today  runs reuse  kept  saved')
    for name, frames in scenarios():
        a, r0, _ = run(frames, False)
        b, r1, k = run(frames, True)
        assert a == b
        saved = 100.0 * (r0 - r1) / r0 if r0 else 0.0
        print(f'{name:16s}  {a:8d}  {r0:10d}  {r1:10d}  {k:4d}  {saved:4.0f} %', flush=True)


if __name__ == '__main__':
    main()
