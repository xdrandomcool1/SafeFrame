#!/usr/bin/env python3
"""Skin filter across skin tones (3.1.0): colour swatches only, no model, no image of a person.

The skin filter (SkinTone in ai/DetectionMath.kt) runs only on a box the model already flagged;
when it says "too little skin" the box is NOT masked. So a skin tone the rule does not recognise is
a missed mask. This script measures, per Monk Skin Tone (MST 1..10, Google, CC BY 4.0), how often a
box that is two thirds skin would be dropped, over 6 light levels, 4 colour casts and 10
backgrounds, with sensor-like noise. It also checks that clearly non-skin boxes (coloured shirts)
are still dropped, which is what the filter is for.

    python tools/eval/skin_fairness.py            # 3.0.0 (strict) vs 3.1.0 (fair) rule
    python tools/eval/skin_fairness.py --share 0.5 --min 0.20
    python tools/eval/skin_fairness.py --rules skin --share 0.9 --min 0.70   # 3.2.0 default

Mirrors SkinTone.ratio (RULE_STRICT), SkinTone.ratioFair (RULE_FAIR) and SkinTone.ratioSkin
(RULE_SKIN, 3.2.0) exactly; keep them in step. 3.2.0 also lists skin-coloured fabrics (brown, tan,
beige, pink): every rule counts them as skin, colour alone cannot tell them apart.
"""
import argparse

import numpy as np

MST = ["f6ede4", "f3e7db", "f7ead0", "eadaba", "d7bd96", "a07e56", "825c43", "604134", "3a312a", "292420"]
LIGHT = [0.4, 0.55, 0.7, 0.85, 1.0, 1.15]
CASTS = {"neutral": (1, 1, 1), "warm": (1.0, 0.9, 0.72), "cool": (0.88, 0.96, 1.1), "magenta": (1.08, 0.82, 1.0)}
BACKGROUNDS = {"white": (245, 245, 245), "black": (15, 15, 15), "mid gray": (128, 128, 128), "blue": (40, 80, 200),
               "green": (40, 140, 60), "red": (200, 30, 40), "beige": (225, 205, 175), "wood": (120, 80, 50),
               "navy": (25, 30, 60), "pink": (255, 182, 193)}
NOT_SKIN = {"blue shirt": (30, 60, 160), "red shirt": (220, 20, 20), "orange": (255, 140, 0), "green shirt": (20, 120, 60),
            "purple": (120, 40, 160), "teal": (0, 150, 170), "sky": (120, 200, 255)}
# 3.2.0: fabrics in skin colours; reported, not expected to be dropped by any colour rule.
SKIN_COLOURED_FABRIC = {"brown": (120, 80, 50), "dark brown": (80, 55, 40), "tan": (190, 150, 110),
                        "beige": (225, 205, 175), "pink": (255, 182, 193), "olive": (110, 110, 60), "cream": (240, 230, 210)}
GRID, GRAY_SPREAD, MIN_SKIN_CHROMA, MAX_GRAY = 12, 16, 24, 0.70


def luma(r, g, b):
    return (77 * r + 150 * g + 29 * b) >> 8


def is_skin(r, g, b):
    if max(r, g, b) - min(r, g, b) < MIN_SKIN_CHROMA:
        return False
    cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8)
    cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8)
    return luma(r, g, b) > 40 and 77 <= cb <= 127 and 133 <= cr <= 173


def is_dark_skin(r, g, b):
    if r < g or g < b:
        return False
    y = luma(r, g, b)
    if y < 12 or y >= 100:
        return False
    chroma = r - b
    if chroma < 6 or chroma * 100 < r * 12:
        return False
    return 4 * chroma <= (g - b) * 60 <= 52 * chroma


def is_light_skin(r, g, b):
    if r < g or g < b:
        return False
    chroma = r - b
    if chroma < 8 or chroma >= MIN_SKIN_CHROMA or luma(r, g, b) < 150:
        return False
    return 4 * chroma <= (g - b) * 60 <= 52 * chroma


def is_chromatic_skin(r, g, b):
    """SkinTone.isChromaticSkin (3.4.0): YCbCr with magenta-cast Cb<=140 and bright pale MST 3-4."""
    chroma = max(r, g, b) - min(r, g, b)
    if chroma < MIN_SKIN_CHROMA:
        return False
    y = luma(r, g, b)
    cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8)
    cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8)
    if y > 35 and 77 <= cb <= 140 and 133 <= cr <= 173:
        return True
    return y >= 160 and r + 5 >= g and g >= b and r - b >= 20 and 77 <= cb <= 127 and 129 <= cr <= 173


def is_denoised_skin(r, g, b):
    """SkinTone.isDenoisedSkin (3.4.0): tested on a luma-bucket average in ratioSkin."""
    if is_chromatic_skin(r, g, b):
        return True
    y = luma(r, g, b)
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


def share(samples, rule):
    if rule == "skin":  # SkinTone.ratioSkin (3.4.0): luma-bucketed denoising for extreme tones
        skin = gray = 0
        c = [0, 0, 0]
        sr = [0, 0, 0]
        sg = [0, 0, 0]
        sb = [0, 0, 0]
        gp = [0, 0, 0]
        wp = [0, 0, 0]
        for r, g, b in samples:
            if is_chromatic_skin(r, g, b):
                skin += 1
            else:
                chroma = max(r, g, b) - min(r, g, b)
                is_g = chroma < GRAY_SPREAD
                if chroma < 48:
                    y = luma(r, g, b)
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
                elif mc < GRAY_SPREAD and (gp[idx] + wp[idx]) * 3 >= n:
                    gray += n
                elif hi >= 120 and mc * 100 < hi * 17:
                    gray += n - wp[idx]
                    skin += wp[idx]
                else:
                    gray += gp[idx]
                    skin += wp[idx]
        return -1.0 if gray > MAX_GRAY * len(samples) else skin / len(samples)
    if rule == "skin32":  # SkinTone.ratioSkin (3.2.0-3.3.0): dark and light skin tested per pixel
        skin = gray = 0
        for r, g, b in samples:
            if is_skin(r, g, b) or is_dark_skin(r, g, b) or is_light_skin(r, g, b):
                skin += 1
            elif max(r, g, b) - min(r, g, b) < GRAY_SPREAD:
                gray += 1
        return -1.0 if gray > MAX_GRAY * len(samples) else skin / len(samples)
    skin = gray = not_skin = 0
    for r, g, b in samples:
        chroma = max(r, g, b) - min(r, g, b)
        if chroma < GRAY_SPREAD:
            gray += 1
        elif rule == "strict":
            skin += is_skin(r, g, b)
        elif chroma >= MIN_SKIN_CHROMA and not (is_skin(r, g, b) or is_dark_skin(r, g, b)):
            not_skin += 1
    total = len(samples)
    if gray > MAX_GRAY * total:
        return -1.0
    return skin / total if rule == "strict" else (total - not_skin) / total


def box(rng, fg, bg, fg_share, noise):
    n = GRID * GRID
    k = int(round(fg_share * n))
    a = np.clip(np.asarray(fg, dtype=float)[None, :] + rng.normal(0, noise, (k, 3)), 0, 255)
    b = np.clip(np.asarray(bg, dtype=float)[None, :] + rng.normal(0, 3, (n - k, 3)), 0, 255)
    return [tuple(int(v) for v in p) for p in np.vstack([a, b])]


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("--share", type=float, default=0.65, help="skin share of each test box (default 0.65)")
    p.add_argument("--min", type=float, default=0.30, help="least share to keep the box (0.30 torso, 0.20 others)")
    p.add_argument("--reps", type=int, default=3)
    p.add_argument("--seed", type=int, default=1)
    p.add_argument("--rules", default="strict,fair", help="comma list of strict, fair, skin (3.2.0)")
    a = p.parse_args()
    for rule in a.rules.split(","):
        rng = np.random.default_rng(a.seed)
        rows, neutral, n_all, d_all = [], [], 0, 0
        for h in MST:
            tone = np.array([int(h[i:i + 2], 16) for i in (0, 2, 4)], dtype=float)
            d = t = dn = tn = 0
            for cname, cast in CASTS.items():
                for light in LIGHT:
                    fg = np.clip(tone * light * np.array(cast), 0, 255)
                    for bg in BACKGROUNDS.values():
                        for _ in range(a.reps):
                            s = share(box(rng, fg, bg, a.share, 7), rule)
                            drop = 0 <= s < a.min
                            d += drop
                            t += 1
                            if cname == "neutral" and light in (0.85, 1.0):
                                dn += drop
                                tn += 1
            rows.append(d / t)
            neutral.append(dn / tn)
            n_all += t
            d_all += d
        label = {"strict": "3.0.0 strict", "fair": "3.1.0 fair  ", "skin32": "3.2.0 skin  ", "skin": "3.4.0 skin  "}[rule]
        print(f"{label} boxes wrongly dropped, all light/casts: "
              + " ".join(f"MST{i + 1} {v:4.0%}" for i, v in enumerate(rows)) + f" | all {d_all / n_all:.1%}")
        print(f"{label} neutral light (0.85, 1.0) only:      "
              + " ".join(f"MST{i + 1} {v:4.0%}" for i, v in enumerate(neutral)))
        kept = []
        for name, c in NOT_SKIN.items():
            m = sum(not (0 <= share(box(rng, c, (245, 245, 245), 0.9, 5), rule) < a.min) for _ in range(20))
            kept.append(f"{name} {m / 20:.0%}")
        print(f"{label} clearly non-skin boxes still masked (should be 0%): " + ", ".join(kept))
        fabric = []
        for name, c in SKIN_COLOURED_FABRIC.items():
            m = sum(not (0 <= share(box(rng, c, (245, 245, 245), 0.9, 5), rule) < a.min) for _ in range(20))
            fabric.append(f"{name} {m / 20:.0%}")
        print(f"{label} skin-coloured fabric masked: " + ", ".join(fabric))
        print()


if __name__ == "__main__":
    main()
