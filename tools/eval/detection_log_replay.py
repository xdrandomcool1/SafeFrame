#!/usr/bin/env python3
"""Replays a SafeFrame detection log with the 2.5.0 size rule (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Detection log").

Input: one or more NDJSON files from the relay's detections/ directory
(detections-YYYY-MM-DD.ndjson). Output, per NudeNet class: how many detections the phone masked
with the rules it ran (the `m` field), and how many of those the size rule of 2.5.0 would keep.

The skin filter cannot be replayed: logs from 2.4.0 and older carry no skin share. Lines written by
2.5.0+ do (`k`, `why`); for those the script also shows what the phone itself skipped.

Only numbers are read and printed. Phone ids are never printed. Python 3.8+, standard library only.

    python tools/eval/detection_log_replay.py dist/detections/*.ndjson
    python tools/eval/detection_log_replay.py --app com.instagram.android --no-dedup detections-2026-11-23.ndjson
    python tools/eval/detection_log_replay.py --small-box-boost 0.15 --tiny-box-min-score 0.75 dist/detections/*.ndjson
"""
import argparse
import glob
import json
import sys
from collections import defaultdict

# PreciseSpatialDetector.getPerClassThreshold (unchanged in 2.5.0).
CLASS_THRESHOLD = {4: 0.30, 14: 0.30, 6: 0.30, 3: 0.32, 2: 0.32, 0: 0.35, 15: 0.35, 16: 0.38, 17: 0.38, 5: 0.50, 13: 0.55}
DEFAULT_THRESHOLD = 0.35
CLASS_NAMES = [
    "FEMALE_GENITALIA_COVERED", "FACE_FEMALE", "BUTTOCKS_EXPOSED", "FEMALE_BREAST_EXPOSED",
    "FEMALE_GENITALIA_EXPOSED", "MALE_BREAST_EXPOSED", "ANUS_EXPOSED", "FEET_EXPOSED",
    "BELLY_COVERED", "FEET_COVERED", "ARMPITS_COVERED", "ARMPITS_EXPOSED",
    "FACE_MALE", "BELLY_EXPOSED", "MALE_GENITALIA_EXPOSED", "ANUS_COVERED",
    "FEMALE_BREAST_COVERED", "BUTTOCKS_COVERED",
]
EXPLICIT_EXPOSED = {4, 14, 6}
EXPLICIT_ALWAYS = 0.80
MAX_THRESHOLD = 0.90
# Same box seen again (same phone and class, area within ±2%, inside 10 s): counted once, like the relay summary.
REPEAT_WINDOW_MS = 10_000
REPEAT_AREA_TOLERANCE = 0.02


def size_threshold(class_threshold, area, a):
    """SizeRule.threshold in ai/DetectionMath.kt."""
    if area >= a.small_box_area:
        return class_threshold
    boosted = max(class_threshold, min(class_threshold + a.small_box_boost, MAX_THRESHOLD))
    return max(boosted, a.tiny_box_min_score) if area < a.tiny_box_area else boosted


def keeps_mask(cls, score, area, a):
    """MaskRules.decide without the skin check (the old log has no skin share)."""
    th = CLASS_THRESHOLD.get(cls, DEFAULT_THRESHOLD)
    if score < th:
        return False
    if cls in EXPLICIT_EXPOSED and score >= EXPLICIT_ALWAYS:
        return True
    return score >= size_threshold(th, area, a)


def read_lines(paths):
    for path in paths:
        with open(path, encoding="utf-8") as f:
            for raw in f:
                raw = raw.strip()
                if not raw:
                    continue
                try:
                    yield json.loads(raw)
                except ValueError:
                    continue


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("files", nargs="+", help=".ndjson files (globs are expanded on Windows too)")
    p.add_argument("--app", help="only this package, e.g. com.instagram.android")
    p.add_argument("--no-dedup", action="store_true", help="count every line, also the same box seen again")
    p.add_argument("--small-box-area", type=float, default=0.01)
    p.add_argument("--small-box-boost", type=float, default=0.20)
    p.add_argument("--tiny-box-area", type=float, default=0.003)
    p.add_argument("--tiny-box-min-score", type=float, default=0.80)
    a = p.parse_args(argv)

    paths = []
    for pattern in a.files:
        found = sorted(glob.glob(pattern))
        paths.extend(found if found else [pattern])

    dets = [l for l in read_lines(paths) if l.get("type") == "det"]
    if a.app:
        dets = [l for l in dets if (l.get("app") or "(unknown)") == a.app]
    dets.sort(key=lambda l: (l.get("d", ""), l.get("t", l.get("rt", 0))))

    recent = defaultdict(list)
    repeats = 0
    per_class = defaultdict(lambda: {"all": 0, "old": 0, "new": 0, "small": 0, "tiny": 0, "skin": 0, "size": 0, "k": 0})
    apps = defaultdict(lambda: [0, 0])
    versions = defaultdict(int)
    for l in dets:
        cls = int(l.get("cls", 0))
        area = float(l.get("a", 0.0))
        score = float(l.get("s", 0.0))
        t = l.get("t", l.get("rt", 0))
        if not a.no_dedup:
            key = (l.get("d", ""), cls)
            seen = [r for r in recent[key] if t - r[0] < REPEAT_WINDOW_MS]
            if any(abs(r[1] - area) <= REPEAT_AREA_TOLERANCE * max(r[1], area) for r in seen):
                recent[key] = seen
                repeats += 1
                continue
            seen.append((t, area))
            recent[key] = seen
        versions[l.get("v", "?")] += 1
        c = per_class[cls]
        c["all"] += 1
        if "k" in l:
            c["k"] += 1
        if l.get("why") in ("skin", "size"):
            c[l["why"]] += 1
        if l.get("m"):
            c["old"] += 1
            if area < a.small_box_area:
                c["small"] += 1
            if area < a.tiny_box_area:
                c["tiny"] += 1
            kept = keeps_mask(cls, score, area, a)
            if kept:
                c["new"] += 1
            app = l.get("app") or "(unknown)"
            apps[app][0] += 1
            apps[app][1] += int(kept)

    total_old = sum(c["old"] for c in per_class.values())
    total_new = sum(c["new"] for c in per_class.values())
    print(f"Files: {len(paths)}, detections: {sum(c['all'] for c in per_class.values())}"
          + ("" if a.no_dedup else f" ({repeats} repeats of the same box within 10 s not counted)"))
    print("App versions in the log: " + ", ".join(f"{v} ({n})" for v, n in sorted(versions.items())))
    print(f"Size rule: boxes under {a.small_box_area:.2%} of the screen need +{a.small_box_boost:.2f} "
          f"(max {MAX_THRESHOLD:.2f}), under {a.tiny_box_area:.2%} at least {a.tiny_box_min_score:.2f}; "
          f"bare genitalia/anus at {EXPLICIT_ALWAYS:.2f}+ always masked.")
    print()
    print(f"{'Class':<26} {'thr':>5} {'all':>6} {'masked':>7} {'<1%':>6} {'<0.3%':>6} {'2.5.0':>6} {'drop':>6}")
    for cls in sorted(per_class):
        c = per_class[cls]
        name = CLASS_NAMES[cls] if 0 <= cls < len(CLASS_NAMES) else str(cls)
        drop = c["old"] - c["new"]
        print(f"{name:<26} {CLASS_THRESHOLD.get(cls, DEFAULT_THRESHOLD):>5.2f} {c['all']:>6} {c['old']:>7} "
              f"{c['small']:>6} {c['tiny']:>6} {c['new']:>6} {drop:>6}")
    pct = f" ({1 - total_new / total_old:.0%} fewer)" if total_old else ""
    print(f"{'TOTAL':<26} {'':>5} {'':>6} {total_old:>7} {'':>6} {'':>6} {total_new:>6} {total_old - total_new:>6}{pct}")
    print()
    print("Per app (masked with the old rules -> with the size rule):")
    for app, (old, new) in sorted(apps.items(), key=lambda kv: -kv[1][0]):
        print(f"  {app:<40} {old:>6} -> {new:<6}")
    print()
    with_k = sum(c["k"] for c in per_class.values())
    if with_k == 0:
        print("Skin filter: NOT estimated. These logs come from 2.4.0 or older and carry no skin share,")
        print("so the effect of the skin filter cannot be replayed. The 2.5.0 column above is the size rule")
        print("alone; with the skin filter the phone will mask the same or fewer. Log a day with 2.5.0 to measure it.")
    else:
        print(f"Skin filter: {with_k} detections carry a skin share (2.5.0+). What those phones skipped themselves:")
        for cls in sorted(per_class):
            c = per_class[cls]
            if c["skin"] or c["size"]:
                name = CLASS_NAMES[cls] if 0 <= cls < len(CLASS_NAMES) else str(cls)
                print(f"  {name:<26} skin {c['skin']:>5}   size {c['size']:>5}")
        print("Lines without a skin share (older app versions) are covered by the size-rule column only.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
