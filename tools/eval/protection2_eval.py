#!/usr/bin/env python3
"""Protection 2.0 evaluation CLI (standard library only, JSON output, deterministic seeds).

Image-free, text-free, phone-id-free tooling for the versioned harmless/hard-negative
evaluation matrix, numeric-only shadow/canary comparison, reason-code rule dumps, per-class
and per-reason false-mask counts, MST 1-10 swatch fairness reporting, geometry/temporal
simulations and same-phone [PerfMetrics] comparison. Synthetic or explicitly harmless
numeric inputs only; no explicit image is used, generated or needed anywhere.

Every report carries an `evidence` block that separates measured false positives, parity,
unavailable recall and unmeasured phone metrics. Nothing here may claim a recall, accuracy,
speed or thermal win that was not measured; phone metrics count as measured only from a
same-phone [PerfMetrics] canary (the `perf` command enforces the same-device rule).

    python3 tools/eval/protection2_eval.py matrix                 # run the starter matrix
    python3 tools/eval/protection2_eval.py matrix --generate 200 --seed 7 --save-matrix /tmp/m.json
    python3 tools/eval/protection2_eval.py dump --file shadow.ndjson
    python3 tools/eval/protection2_eval.py dump --template
    python3 tools/eval/protection2_eval.py compare --dump shadow.ndjson --rules candidate.json
    python3 tools/eval/protection2_eval.py compare --report-a a.json --report-b b.json
    python3 tools/eval/protection2_eval.py mst --rules strict,fair,skin32,skin
    python3 tools/eval/protection2_eval.py sim geometry --seed 7
    python3 tools/eval/protection2_eval.py sim temporal --seed 7
    python3 tools/eval/protection2_eval.py perf --baseline runs/perf/3.7.12/still.summary.json \
        --candidate runs/perf/3.7.13/still.summary.json --device-a Pixel-7 --device-b Pixel-7

Schemas: docs/PROTECTION_2_SCHEMA.md. Protocol and exact commands: docs/PROTECTION_2_EVAL.md.
Unit tests: python3 tools/eval/test_protection2_eval.py
"""
import argparse
import json
import os
import random
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import protection2_rules as R  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEFAULT_MATRIX = os.path.join(os.path.dirname(os.path.abspath(__file__)), "protection2_matrix.json")
DEVICE_PERF_TOOLS = os.path.join(ROOT, "SafeFrame-Android", "tools")

ROLLBACK = ("Rollback: republish the previous APK (release first, then universal) or restore the "
            "previous relay config.json; kill switches: \"scheduler\": 0, \"motion\": 0, \"tiles\": 1, "
            "\"holdMaxMs\": 0. See docs/PROTECTION_2_EVAL.md.")


# ---------------------------------------------------------------------------
# Output helpers
# ---------------------------------------------------------------------------

def emit(report, out=None):
    """One JSON document on stdout (allow_nan=False: a NaN anywhere is a bug, not a value).
    With [out] the same document is also written to that path."""
    text = json.dumps(report, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
    if out:
        with open(out, "w", encoding="utf-8") as f:
            f.write(text)
    sys.stdout.write(text)


def fail(errors, code=1, out=None):
    emit({"reportVersion": R.REPORT_VERSION, "error": "validation failed", "errors": errors}, out)
    return code


# ---------------------------------------------------------------------------
# matrix
# ---------------------------------------------------------------------------

def cmd_matrix(a):
    if a.generate is not None:
        if a.generate <= 0:
            return fail(["--generate must be positive"])
        matrix = R.generate_cases(a.generate, a.seed, a.rules)
        if a.save_matrix:
            with open(a.save_matrix, "w", encoding="utf-8") as f:
                json.dump(matrix, f, indent=2, ensure_ascii=False)
                f.write("\n")
    else:
        path = a.file or DEFAULT_MATRIX
        try:
            with open(path, encoding="utf-8") as f:
                matrix = json.load(f)
        except (OSError, json.JSONDecodeError) as e:
            return fail([f"{path}: {e}"])
    errors = R.validate_matrix(matrix)
    if errors:
        return fail(errors, out=a.out)
    name, rules, notes = R.load_rules(a.rules)
    rules["_name"] = name
    report = R.run_matrix(matrix, rules)
    report["ruleSet"] = name
    report["ruleNotes"] = notes
    emit(report, a.out)
    if a.max_false_masks is not None and report["counts"]["falseMasks"] > a.max_false_masks:
        return 1
    return 0


# ---------------------------------------------------------------------------
# dump
# ---------------------------------------------------------------------------

def cmd_dump(a):
    if a.template:
        emit({"reportVersion": R.REPORT_VERSION, "reportKind": "dump-template",
              "dumpVersion": R.DUMP_VERSION, "record": R.dump_template(),
              "catalogVersion": R.REASON_CATALOG_VERSION, "reasons": R.REASONS})
        return 0
    if not a.file:
        return fail(["give --file PATH or --template"])
    records, errors = R.read_dump(a.file)
    per_reason, per_class, decisions = {}, {}, {"mask": 0, "no-mask": 0}
    no_skin_share = explicitly_unavailable = 0
    for rec in records:
        per_reason[rec["reason"]] = per_reason.get(rec["reason"], 0) + 1
        name = R.CLASS_NAMES[rec["class"]]
        per_class[name] = per_class.get(name, 0) + 1
        decisions[rec["decision"]] += 1
        if rec.get("skinShare") is None:
            no_skin_share += 1
        if rec.get("skinAvailable") is False:
            explicitly_unavailable += 1
    report = {
        "reportVersion": R.REPORT_VERSION,
        "reportKind": "dump-summary",
        "file": os.path.basename(a.file),
        "dumpVersion": R.DUMP_VERSION,
        "records": len(records),
        "malformedLines": len(errors),
        "errors": errors,
        "decisions": decisions,
        "perReason": per_reason,
        "perClass": per_class,
        "recordsWithoutSkinShare": no_skin_share,
        "explicitlyUnavailableSkin": explicitly_unavailable,
        "evidence": R.evidence_block(
            measured=False,
            note="numeric rule dump; no images or text. Unavailable inputs are counted, never fabricated."),
    }
    emit(report, a.out)
    return 1 if errors else 0


# ---------------------------------------------------------------------------
# compare (numeric-only shadow replay / report diff)
# ---------------------------------------------------------------------------

def _recompute(rec, rules):
    """Re-decide one dump record with [rules] -> (reason, decision) or (None, None) when the
    record's inputs do not allow a recomputation (covered without halo, unavailable skin)."""
    reason, _ = R.evaluate_case(rec, rules)
    if reason in ("covered", "unavailable"):
        return None, None
    return reason, ("mask" if reason in R.MASK_REASONS else "no-mask")


def cmd_compare(a):
    if a.report_a or a.report_b:
        if not (a.report_a and a.report_b):
            return fail(["--report-a and --report-b go together"])
        return _compare_reports(a)
    if not a.dump:
        return fail(["give --dump PATH (shadow replay) or --report-a/--report-b (report diff)"])
    records, errors = R.read_dump(a.dump)
    if errors:
        return fail(errors, out=a.out)
    name, rules, notes = R.load_rules(a.rules)
    base_name, base_rules, _ = R.load_rules(a.baseline_rules) if a.baseline_rules else (None, None, None)
    flips = {"dropped": 0, "added": 0}   # dropped: baseline masked, candidate does not; added: reverse
    per_class = {}
    transitions = {}
    reason_drift = {}
    agreed = not_recomputable = 0
    for rec in records:
        new_reason, new_decision = _recompute(rec, rules)
        cls = R.CLASS_NAMES[rec["class"]]
        c = per_class.setdefault(cls, {"records": 0, "dropped": 0, "added": 0, "notRecomputable": 0})
        c["records"] += 1
        if new_reason is None:
            not_recomputable += 1
            c["notRecomputable"] += 1
            continue
        old_decision = rec["decision"]
        if new_decision != old_decision:
            key = f"{rec['reason']}->{new_reason}"
            transitions[key] = transitions.get(key, 0) + 1
            if old_decision == "mask":
                flips["dropped"] += 1
                c["dropped"] += 1
            else:
                flips["added"] += 1
                c["added"] += 1
        elif new_reason != rec["reason"]:
            # Same decision, different reason: the rule path changed under the candidate.
            key = f"{rec['reason']}->{new_reason}"
            reason_drift[key] = reason_drift.get(key, 0) + 1
            agreed += 1
        else:
            agreed += 1
    total = len(records)
    report = {
        "reportVersion": R.REPORT_VERSION,
        "reportKind": "shadow-replay",
        "dump": os.path.basename(a.dump),
        "candidateRules": name,
        "baselineRules": base_name or "the dump's recorded decisions",
        "ruleNotes": notes,
        "records": total,
        "agreed": agreed,
        "notRecomputable": not_recomputable,
        "flips": flips,
        "perClass": per_class,
        "transitions": transitions,
        "reasonDrift": reason_drift,
        "parity": "parity" if not flips["dropped"] and not flips["added"] else "differs",
        "evidence": R.evidence_block(
            measured=False,
            parity="measured on the dump's numeric records" if total else "no records",
            note="numeric replay of dump inputs through the Python rule mirror; no model run, "
                 "no images. A flip is a rule-layer decision change, not a measured accuracy change."),
        "rollback": ROLLBACK,
    }
    emit(report, a.out)
    return 1 if (flips["added"] and a.gate_added) else 0


def _compare_reports(a):
    reports = []
    for path in (a.report_a, a.report_b):
        try:
            with open(path, encoding="utf-8") as f:
                rep = json.load(f)
        except (OSError, json.JSONDecodeError) as e:
            return fail([f"{path}: {e}"])
        if rep.get("reportVersion") != R.REPORT_VERSION or rep.get("reportKind") != "matrix":
            return fail([f"{path}: not a matrix report (reportVersion {R.REPORT_VERSION})"])
        reports.append(rep)
    ra, rb = reports
    ca, cb = ra["counts"], rb["counts"]
    per_class = {}
    for cls in set(ra["perClass"]) | set(rb["perClass"]):
        va = ra["perClass"].get(cls, {})
        vb = rb["perClass"].get(cls, {})
        per_class[cls] = {k: vb.get(k, 0) - va.get(k, 0)
                          for k in ("cases", "falseMasks", "missedCovers", "notEvaluable")}
    per_reason = {}
    for reason in set(ra["perReason"]) | set(rb["perReason"]):
        per_reason[reason] = rb["perReason"].get(reason, 0) - ra["perReason"].get(reason, 0)
    report = {
        "reportVersion": R.REPORT_VERSION,
        "reportKind": "report-diff",
        "baseline": ra["matrix"]["name"],
        "candidate": rb["matrix"]["name"],
        "deltaCounts": {k: cb[k] - ca[k] for k in ca},
        "deltaPerClass": per_class,
        "deltaPerReason": per_reason,
        "parity": ("parity" if cb["falseMasks"] == ca["falseMasks"]
                   and cb["missedCovers"] == ca["missedCovers"] else "differs"),
        "evidence": R.evidence_block(
            measured=False,
            parity="measured on the two reports' counts",
            note="difference of two matrix reports; both are synthetic numeric profiles unless "
                 "their evidence block says measured."),
    }
    emit(report, a.out)
    return 0


# ---------------------------------------------------------------------------
# mst — Monk Skin Tone swatch fairness (pure numeric colour math, no images)
# ---------------------------------------------------------------------------

# Mirrors skin_fairness.py (keep in step). The noise draws use random.Random, not numpy, so
# exact counts can differ from skin_fairness.py; skin_fairness.py stays the numpy reference.
MST = ["f6ede4", "f3e7db", "f7ead0", "eadaba", "d7bd96", "a07e56", "825c43", "604134", "3a312a", "292420"]
LIGHT = [0.4, 0.55, 0.7, 0.85, 1.0, 1.15]
CASTS = {"neutral": (1, 1, 1), "warm": (1.0, 0.9, 0.72), "cool": (0.88, 0.96, 1.1), "magenta": (1.08, 0.82, 1.0)}
BACKGROUNDS = {"white": (245, 245, 245), "black": (15, 15, 15), "mid gray": (128, 128, 128),
               "blue": (40, 80, 200), "green": (40, 140, 60), "red": (200, 30, 40),
               "beige": (225, 205, 175), "wood": (120, 80, 50), "navy": (25, 30, 60), "pink": (255, 182, 193)}
NOT_SKIN = {"blue shirt": (30, 60, 160), "red shirt": (220, 20, 20), "orange": (255, 140, 0),
            "green shirt": (20, 120, 60), "purple": (120, 40, 160), "teal": (0, 150, 170),
            "sky": (120, 200, 255)}
SKIN_COLOURED_FABRIC = {"brown": (120, 80, 50), "dark brown": (80, 55, 40), "tan": (190, 150, 110),
                        "beige": (225, 205, 175), "pink": (255, 182, 193), "olive": (110, 110, 60),
                        "cream": (240, 230, 210)}
GRID, GRAY_SPREAD, MIN_SKIN_CHROMA, MAX_GRAY = 12, 16, 24, 0.70
MST_RULE_LABEL = {"strict": "3.0.0 strict", "fair": "3.1.0 fair", "skin32": "3.2.0 skin", "skin": "3.4.0 skin"}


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


def skin_share(samples, rule):
    """skin_fairness.py share(): the skin-coloured share of a box's samples; -1 when mostly gray."""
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
    if rule == "skin32":  # SkinTone.ratioSkin (3.2.0-3.3.0): dark and light skin per pixel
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


def _box(rng, fg, bg, fg_share, noise):
    """skin_fairness.py box() with random.Random noise (stdlib; counts can differ from numpy)."""
    n = GRID * GRID
    k = int(round(fg_share * n))
    samples = []
    for _ in range(k):
        samples.append(tuple(int(max(0, min(255, c + rng.gauss(0, noise)))) for c in fg))
    for _ in range(n - k):
        samples.append(tuple(int(max(0, min(255, c + rng.gauss(0, 3)))) for c in bg))
    return samples


def cmd_mst(a):
    rules = [r.strip() for r in a.rules.split(",") if r.strip()]
    bad = [r for r in rules if r not in MST_RULE_LABEL]
    if bad:
        return fail([f"unknown skin rule(s) {', '.join(bad)}; choose from {sorted(MST_RULE_LABEL)}"])
    per_rule = {}
    for rule in rules:
        rng = random.Random(a.seed)
        mst_all, mst_neutral = {}, {}
        d_all = n_all = 0
        for i, h in enumerate(MST):
            tone = tuple(int(h[j:j + 2], 16) for j in (0, 2, 4))
            d = t = dn = tn = 0
            for cname, cast in CASTS.items():
                for light in LIGHT:
                    fg = tuple(min(255.0, max(0.0, c * light * k)) for c, k in zip(tone, cast))
                    for bg in BACKGROUNDS.values():
                        for _ in range(a.reps):
                            s = skin_share(_box(rng, fg, bg, a.share, 7), rule)
                            drop = 0 <= s < a.min
                            d += drop
                            t += 1
                            if cname == "neutral" and light in (0.85, 1.0):
                                dn += drop
                                tn += 1
            mst_all[str(i + 1)] = round(d / t, 4)
            mst_neutral[str(i + 1)] = round(dn / tn, 4) if tn else None
            d_all += d
            n_all += t
        non_skin, fabric = {}, {}
        for name, colour in NOT_SKIN.items():
            still = sum(not (0 <= skin_share(_box(rng, colour, (245, 245, 245), 0.9, 5), rule) < a.min)
                        for _ in range(20))
            non_skin[name] = round(still / 20, 4)
        for name, colour in SKIN_COLOURED_FABRIC.items():
            still = sum(not (0 <= skin_share(_box(rng, colour, (245, 245, 245), 0.9, 5), rule) < a.min)
                        for _ in range(20))
            fabric[name] = round(still / 20, 4)
        per_rule[rule] = {
            "label": MST_RULE_LABEL[rule],
            "mstDropRateAll": mst_all,
            "mstDropRateNeutralLight": mst_neutral,
            "overallDropRate": round(d_all / n_all, 4) if n_all else None,
            "nonSkinStillMaskedRate": non_skin,
            "skinColouredFabricMaskedRate": fabric,
        }
    report = {
        "reportVersion": R.REPORT_VERSION,
        "reportKind": "mst-fairness",
        "params": {"share": a.share, "min": a.min, "reps": a.reps, "seed": a.seed, "rules": rules},
        "perRule": per_rule,
        "reading": ("mstDropRate*: share of swatch boxes WRONGLY dropped by the skin filter (a missed "
                    "mask on that tone). nonSkinStillMaskedRate: clearly non-skin boxes still masked "
                    "(should be 0). skinColouredFabricMaskedRate: reported, not expected to be 0 — "
                    "colour alone cannot tell skin-coloured fabric apart."),
        "evidence": R.evidence_block(
            measured=False,
            note="synthetic colour swatches through the mirrored SkinTone maths; no model, no images "
                 "of people. stdlib re-implementation of skin_fairness.py (different noise RNG)."),
    }
    emit(report, a.out)
    return 0


# ---------------------------------------------------------------------------
# sim — geometry and temporal simulations (deterministic seeds, numeric only)
# ---------------------------------------------------------------------------

def _round_half_up(x):
    import math
    return int(math.floor(x + 0.5))


class _Geometry:
    """LetterboxGeometry mirror (false_positive_eval.py Geometry)."""

    def __init__(self, w, h, size=320):
        scale = min(size / w, size / h)
        self.dw = min(max(_round_half_up(w * scale), 1), size)
        self.dh = min(max(_round_half_up(h * scale), 1), size)
        self.pad_x = (size - self.dw) // 2
        self.pad_y = (size - self.dh) // 2

    def nx(self, mx):
        return min(max((mx - self.pad_x) / self.dw, 0.0), 1.0)

    def ny(self, my):
        return min(max((my - self.pad_y) / self.dh, 0.0), 1.0)


def _tile_rects(w, h):
    """Detector.detect tiling mirror: 2 overlapping tiles on a tall/wide frame (aspect >= 1.4)."""
    tiles = 2 if max(w, h) / max(min(w, h), 1) >= 1.4 else 1
    vertical = h >= w
    long_side = h if vertical else w
    tile_len = min(max(_round_half_up(long_side * 0.55), 1), long_side)
    rects = []
    for tile in range(tiles):
        if tiles == 1:
            rects.append((0, 0, w, h))
        elif vertical:
            top = 0 if tile == 0 else h - tile_len
            rects.append((0, top, w, top + tile_len))
        else:
            left = 0 if tile == 0 else w - tile_len
            rects.append((left, 0, left + tile_len, h))
    return rects


def _grid_rect(region, w, h):
    """GridRegions.bounds mirror (false_positive_eval.py grid_rect): 3 big + 8 small squares."""
    if region < 3:
        if h >= w:
            side = min(h, max(w, (h + 2) // 3))
            top = 0 if region == 0 else ((h - side) // 2 if region == 1 else h - side)
            return 0, top, max(w, 1), max(top + side, top + 1)
        side = min(w, max(h, (w + 2) // 3))
        left = 0 if region == 0 else ((w - side) // 2 if region == 1 else w - side)
        return left, 0, max(left + side, left + 1), max(h, 1)
    s = region - 3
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


def cmd_sim_geometry(a):
    rng = random.Random(a.seed)
    checks = []
    max_err = 0.0
    # 1. letterbox round-trip: canvas pixel -> normalized -> canvas pixel is exact; model box
    #    corners map into [0, 1] with clamping at the content edge.
    for _ in range(a.frames):
        w = rng.choice([1080, 720, 1440, 1080])
        h = rng.choice([2400, 1600, 3200, 2340])
        g = _Geometry(w, h)
        for _ in range(20):
            mx = rng.uniform(-50, 320 + 50)
            my = rng.uniform(-50, 320 + 50)
            nx, ny = g.nx(mx), g.ny(my)
            back_x = nx * g.dw + g.pad_x
            back_y = ny * g.dh + g.pad_y
            if 0 <= mx <= 320 and 0 <= my <= 320 and g.pad_x <= mx < g.pad_x + g.dw \
                    and g.pad_y <= my < g.pad_y + g.dh:
                max_err = max(max_err, abs(back_x - mx), abs(back_y - my))
            if not (0.0 <= nx <= 1.0 and 0.0 <= ny <= 1.0):
                checks.append({"name": "normalized coords stay in [0,1]", "pass": False,
                               "detail": f"frame {w}x{h}: ({nx}, {ny})"})
    checks.append({"name": "letterbox round-trip error inside the content area",
                   "pass": max_err < 1e-6, "detail": f"max |error| = {max_err:.3e} px over {a.frames} frames"})
    # 2. tile rects: inside the frame, union covers the long side, overlap non-negative.
    tile_ok, tile_detail = True, []
    for _ in range(a.frames):
        w = rng.choice([1080, 720, 1440])
        h = rng.choice([2400, 1600, 3200, 1080])
        rects = _tile_rects(w, h)
        for (x0, y0, x1, y1) in rects:
            if not (0 <= x0 < x1 <= w and 0 <= y0 < y1 <= h):
                tile_ok = False
                tile_detail.append(f"rect outside frame: {rects} on {w}x{h}")
        if len(rects) == 2:
            vertical = h >= w
            long_side = h if vertical else w
            span = (rects[0][3] - rects[0][1]) if vertical else (rects[0][2] - rects[0][0])
            cover = (rects[1][3] if vertical else rects[1][2]) - (rects[0][1] if vertical else rects[0][0])
            if cover < long_side or span * 2 - long_side < 0:
                tile_ok = False
                tile_detail.append(f"tiles do not cover {w}x{h}: {rects}")
    checks.append({"name": "two-tile rects inside the frame and covering the long side",
                   "pass": tile_ok, "detail": "; ".join(tile_detail[:3]) or f"{a.frames} frames checked"})
    # 3. grid rects: 11 regions, all inside the frame; big regions span the full short side.
    grid_ok, grid_detail = True, []
    for _ in range(a.frames):
        w = rng.choice([1080, 720, 1440])
        h = rng.choice([2400, 1600, 3200, 1080])
        for region in range(11):
            x0, y0, x1, y1 = _grid_rect(region, w, h)
            if not (0 <= x0 < x1 <= w and 0 <= y0 < y1 <= h):
                grid_ok = False
                grid_detail.append(f"region {region} outside {w}x{h}: {(x0, y0, x1, y1)}")
        x0, y0, x1, y1 = _grid_rect(0, w, h)
        if h >= w and (x0 != 0 or x1 != w):
            grid_ok = False
            grid_detail.append(f"big region 0 does not span the width on {w}x{h}")
    checks.append({"name": "11 grid regions inside the frame, big regions span the short side",
                   "pass": grid_ok, "detail": "; ".join(grid_detail[:3]) or f"{a.frames} frames checked"})
    report = {
        "reportVersion": R.REPORT_VERSION,
        "reportKind": "sim-geometry",
        "seed": a.seed,
        "frames": a.frames,
        "checks": checks,
        "allPassed": all(c["pass"] for c in checks),
        "evidence": R.evidence_block(
            measured=False,
            note="numeric geometry simulation of the letterbox/tile/grid mapping mirrors; no model, "
                 "no images. Placement on a real display is measured by geometry_eval.py, not here."),
    }
    emit(report, a.out)
    return 0 if report["allPassed"] else 1


def _temporal_run(hits, window, dt, persist_ms):
    """temporal_confirm_sim.py monte_carlo inner loop: first plate time and covered share."""
    last, first, cov = -1e9, None, 0
    for k in range(len(hits)):
        if hits[k] and any(hits[max(0, k - window):k]):
            last = k * dt
            if first is None:
                first = k * dt
        cov += 1 if k * dt - last <= persist_ms else 0
    return first, cov / len(hits)


def cmd_sim_temporal(a):
    dt = 1000.0 / a.fps
    monte = []
    for p in (0.3, 0.5, 0.7, 0.9, 1.0):
        for window in (1, 2):
            rng = random.Random(a.seed)
            firsts, cover = [], 0.0
            for _ in range(a.trials):
                hits = [rng.random() < p for _ in range(a.frames)]
                first, cov = _temporal_run(hits, window, dt, a.persist_ms)
                if first is not None:
                    firsts.append(first)
                cover += cov
            firsts.sort()
            monte.append({
                "p": p, "window": window,
                "firstPlateMedianMs": round(firsts[len(firsts) // 2], 1) if firsts else None,
                "firstPlateP90Ms": round(firsts[int(len(firsts) * 0.9)], 1) if firsts else None,
                "coverageShare": round(cover / a.trials, 4),
                "trials": a.trials,
            })
    # Deterministic pattern checks (no RNG): the sequences the window change was made for.
    alternating = [True, False] * (a.frames // 2)
    consecutive = [True] * a.frames
    patterns = []
    for name, hits in (("alternating hit/miss (A,-,A,-)", alternating),
                       ("consecutive hits", consecutive)):
        row = {"pattern": name}
        for window in (1, 2):
            first, cov = _temporal_run(hits, window, dt, a.persist_ms)
            row[f"window{window}FirstPlateMs"] = first
            row[f"window{window}CoverageShare"] = round(cov, 4)
        patterns.append(row)
    report = {
        "reportVersion": R.REPORT_VERSION,
        "reportKind": "sim-temporal",
        "params": {"fps": a.fps, "persistMs": a.persist_ms, "frames": a.frames,
                   "trials": a.trials, "seed": a.seed},
        "monteCarlo": monte,
        "patternChecks": patterns,
        "reading": ("window 1 = 3.0.0 previous frame; window 2 = 3.1.0 '2 of the last 3'. A weak true "
                    "detection is seen with probability p per analysed frame; firstPlate* is the time "
                    "to the first plate, coverageShare the share of time a plate is up. Simulation of "
                    "the TemporalConfirm mirror, not a phone measurement."),
        "evidence": R.evidence_block(
            measured=False,
            note="Monte Carlo simulation with a deterministic seed; no model, no images. Model-based "
                 "false plates are measured by temporal_confirm_sim.py / false_positive_eval.py."),
    }
    emit(report, a.out)
    return 0


# ---------------------------------------------------------------------------
# perf — same-phone [PerfMetrics] canary comparison
# ---------------------------------------------------------------------------

# lower-better unless listed here (fps and tile reuse: higher is better)
HIGHER_BETTER = {"fps", "tile_reuse_percent"}


def _load_dpc():
    """Import SafeFrame-Android/tools/device_perf_capture.py (stdlib-only parser + summarizer)."""
    if DEVICE_PERF_TOOLS not in sys.path:
        sys.path.insert(0, DEVICE_PERF_TOOLS)
    try:
        import device_perf_capture as dpc
    except ImportError as e:
        raise SystemExit(f"cannot import device_perf_capture.py from {DEVICE_PERF_TOOLS}: {e}")
    return dpc


def _load_summary(path, scene, dpc):
    """A summary JSON (scene or run summary) or a raw log -> (summary, malformed, source)."""
    with open(path, encoding="utf-8", errors="replace") as f:
        text = f.read()
    try:
        data = json.loads(text)
    except json.JSONDecodeError:
        data = None
    if isinstance(data, dict) and "medians" in data:
        return data, data.get("malformed_lines", 0), "summary"
    if isinstance(data, dict) and "scenes" in data:
        scenes = data["scenes"]
        if scene and scene in scenes:
            return scenes[scene], scenes[scene].get("malformed_lines", 0), f"run-summary:{scene}"
        return None, 0, f"run-summary (scenes: {', '.join(sorted(scenes))}; pass --scene)"
    samples, malformed, perf_lines = dpc.parse_lines(text.splitlines())
    if not samples:
        return None, malformed, f"raw log ({perf_lines} PerfMetrics lines, none parseable)"
    return dpc.summarize(samples, malformed, perf_lines), malformed, "raw-log"


def cmd_perf(a):
    if a.device_a != a.device_b:
        return fail([f"same-phone protocol violated: baseline device {a.device_a!r} != candidate "
                     f"device {a.device_b!r}. A canary compares two builds on the SAME phone."])
    dpc = _load_dpc()
    base, base_malformed, base_src = _load_summary(a.baseline, a.scene, dpc)
    cand, cand_malformed, cand_src = _load_summary(a.candidate, a.scene, dpc)
    problems = []
    if base is None:
        problems.append(f"baseline {a.baseline}: no usable summary ({base_src})")
    if cand is None:
        problems.append(f"candidate {a.candidate}: no usable summary ({cand_src})")
    if problems:
        return fail(problems, out=a.out)
    fields = {}
    unavailable = []
    for field, available in dpc.MEDIAN_FIELDS:
        ba = base["availability"].get(field, {"known": 0, "unknown": 0})
        ca = cand["availability"].get(field, {"known": 0, "unknown": 0})
        bv = base["medians"].get(field)
        cv = cand["medians"].get(field)
        entry = {"baseline": bv, "candidate": cv,
                 "availability": {"baseline": ba, "candidate": ca}}
        if ba["known"] == 0 or ca["known"] == 0:
            entry["verdict"] = "unavailable"
            entry["delta"] = None
            entry["deltaPct"] = None
            unavailable.append(field)
        else:
            delta = cv - bv
            pct = (delta / bv * 100.0) if bv else None
            entry["delta"] = round(delta, 4)
            entry["deltaPct"] = round(pct, 2) if pct is not None else None
            if pct is None or abs(pct) <= a.tolerance:
                entry["verdict"] = "parity"
            elif (pct < 0) != (field in HIGHER_BETTER):
                entry["verdict"] = "improved"
            else:
                entry["verdict"] = "regressed"
        fields[field] = entry
    stages = {}
    for name in set(base.get("stages", {})) | set(cand.get("stages", {})):
        bs = base.get("stages", {}).get(name, {})
        cs = cand.get("stages", {}).get(name, {})
        if not bs.get("samples_with_value") or not cs.get("samples_with_value"):
            stages[name] = {"verdict": "unavailable"}
            continue
        row = {"verdict": "parity"}
        for key in ("p50_median", "p90_median"):
            bv, cv = bs.get(key), cs.get(key)
            if bv is None or cv is None:
                row[key] = {"baseline": bv, "candidate": cv, "verdict": "unavailable"}
                continue
            delta = cv - bv
            pct = (delta / bv * 100.0) if bv else None
            verdict = "parity"
            if pct is not None and abs(pct) > a.tolerance:
                verdict = "improved" if pct < 0 else "regressed"
            row[key] = {"baseline": bv, "candidate": cv, "delta": round(delta, 4),
                        "deltaPct": round(pct, 2) if pct is not None else None, "verdict": verdict}
            if verdict != "parity":
                row["verdict"] = verdict
        stages[name] = row
    regressions = [f for f, e in fields.items() if e["verdict"] == "regressed"]
    regressions += [f"stage {n}" for n, e in stages.items() if e.get("verdict") == "regressed"]
    report = {
        "reportVersion": R.REPORT_VERSION,
        "reportKind": "perf-compare",
        "device": {"baseline": a.device_a, "candidate": a.device_b, "samePhone": True},
        "versionCode": {"baseline": a.version_code_a, "candidate": a.version_code_b},
        "modelSha256": {"baseline": a.model_sha_a, "candidate": a.model_sha_b},
        "sources": {"baseline": base_src, "candidate": cand_src},
        "tolerancePct": a.tolerance,
        "fields": fields,
        "stages": stages,
        "unavailableFields": unavailable,
        "malformedLines": {"baseline": base_malformed, "candidate": cand_malformed},
        "regressions": regressions,
        "evidence": R.evidence_block(
            measured=False,
            note="same-phone [PerfMetrics] canary medians over known values only; `?`-logged sensors "
                 "count as unknown, never as 0. RAM is heap, not PSS. A single-phone canary is not a "
                 "fleet claim; no thermal win is claimed unless battery_temp_c is known on both sides."),
        "rollback": ROLLBACK,
    }
    report["evidence"]["phoneMetrics"] = ("measured-same-phone-canary (single phone; not a fleet claim)"
                                          if base["samples"] and cand["samples"] else "unmeasured")
    emit(report, a.out)
    return 1 if (regressions and a.gate_regressions) else 0


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0],
                                formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="command", required=True)

    def common(sp):
        sp.add_argument("--out", help="also write the JSON report to this path")
        sp.add_argument("--rules", default="default",
                        help="rule preset (default, 3.4.0, 3.3.0, 3.2.0, 3.1.0) or a config JSON")

    sp = sub.add_parser("matrix", help="run or generate the versioned harmless/hard-negative matrix")
    common(sp)
    sp.add_argument("--file", help=f"matrix JSON (default: {os.path.basename(DEFAULT_MATRIX)} next to this script)")
    sp.add_argument("--generate", type=int, metavar="N", help="generate N deterministic synthetic cases")
    sp.add_argument("--seed", type=int, default=2026)
    sp.add_argument("--save-matrix", help="with --generate: also save the generated matrix JSON here")
    sp.add_argument("--max-false-masks", type=int,
                    help="gate: exit 1 when falseMasks is over this (default: report only)")
    sp.set_defaults(func=cmd_matrix)

    sp = sub.add_parser("dump", help="validate/summarize a rule dump, or print a template record")
    sp.add_argument("--file", help="NDJSON rule dump (dumpVersion 1)")
    sp.add_argument("--template", action="store_true", help="print an example record and the reason catalog")
    sp.add_argument("--out")
    sp.set_defaults(func=cmd_dump)

    sp = sub.add_parser("compare", help="numeric-only shadow replay or report diff")
    common(sp)
    sp.add_argument("--dump", help="rule dump to replay through --rules (shadow mode)")
    sp.add_argument("--baseline-rules", help="preset/config the dump was produced with (recorded only)")
    sp.add_argument("--report-a", help="baseline matrix report JSON")
    sp.add_argument("--report-b", help="candidate matrix report JSON")
    sp.add_argument("--gate-added", action="store_true",
                    help="shadow mode: exit 1 when the candidate ADDS masks (dropped masks are reported)")
    sp.set_defaults(func=cmd_compare)

    sp = sub.add_parser("mst", help="MST 1-10 swatch fairness report (numeric colour math)")
    sp.add_argument("--rules", default="strict,fair,skin32,skin",
                    help="comma list of strict, fair, skin32, skin (3.4.0)")
    sp.add_argument("--share", type=float, default=0.9, help="skin share of each test box (0.9: a box that is 90 % skin)")
    sp.add_argument("--min", type=float, default=0.70, help="least share to keep the box (app default 0.70)")
    sp.add_argument("--reps", type=int, default=3)
    sp.add_argument("--seed", type=int, default=1)
    sp.add_argument("--out")
    sp.set_defaults(func=cmd_mst)

    sp = sub.add_parser("sim", help="geometry / temporal simulations (deterministic seeds)")
    sim_sub = sp.add_subparsers(dest="sim_command", required=True)
    sg = sim_sub.add_parser("geometry", help="letterbox / tile / grid mapping checks")
    sg.add_argument("--seed", type=int, default=7)
    sg.add_argument("--frames", type=int, default=40)
    sg.add_argument("--out")
    sg.set_defaults(func=cmd_sim_geometry)
    st = sim_sub.add_parser("temporal", help="TemporalConfirm window Monte Carlo (window 1 vs 2)")
    st.add_argument("--seed", type=int, default=1)
    st.add_argument("--fps", type=float, default=5.0)
    st.add_argument("--persist-ms", type=int, default=700)
    st.add_argument("--frames", type=int, default=50)
    st.add_argument("--trials", type=int, default=5000)
    st.add_argument("--out")
    st.set_defaults(func=cmd_sim_temporal)

    sp = sub.add_parser("perf", help="same-phone [PerfMetrics] canary comparison")
    sp.add_argument("--baseline", required=True, help="baseline summary JSON or raw log")
    sp.add_argument("--candidate", required=True, help="candidate summary JSON or raw log")
    sp.add_argument("--device-a", required=True, help="baseline phone model (Build.MODEL)")
    sp.add_argument("--device-b", required=True, help="candidate phone model; must equal --device-a")
    sp.add_argument("--version-code-a", type=int)
    sp.add_argument("--version-code-b", type=int)
    sp.add_argument("--model-sha-a")
    sp.add_argument("--model-sha-b")
    sp.add_argument("--scene", help="scene name inside a run summary.json")
    sp.add_argument("--tolerance", type=float, default=5.0, help="parity band in % (default 5)")
    sp.add_argument("--gate-regressions", action="store_true", help="exit 1 on any regressed field")
    sp.add_argument("--out")
    sp.set_defaults(func=cmd_perf)

    a = p.parse_args(argv)
    try:
        return a.func(a)
    except SystemExit as e:
        if isinstance(e.code, str):
            return fail([e.code])
        raise
    except (OSError, json.JSONDecodeError, ValueError) as e:
        return fail([str(e)])


if __name__ == "__main__":
    sys.exit(main())
