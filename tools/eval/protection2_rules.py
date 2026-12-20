#!/usr/bin/env python3
"""Protection 2.0 evaluation schemas and the numeric rule mirror (standard library only).

Shared by protection2_eval.py and its tests. Three versioned, image-free formats plus the
Python mirror of the app's mask rules, so a later detector integration can emit numbers only
(never images, never text, never phone ids) and this tooling can validate, replay and compare
them:

- RULE DUMP (dumpVersion 1): one JSON object per line (NDJSON), the numeric inputs and the
  decision of one candidate box. See docs/PROTECTION_2_SCHEMA.md.
- EVALUATION MATRIX (matrixVersion 1): a versioned list of harmless / hard-negative cases,
  each a numeric profile (class, score, box area, aspect, skin share, optional halo bands)
  with an expected decision. Every case describes harmless content; no explicit image is
  used, generated or needed anywhere.
- REPORT (reportVersion 1): the JSON output of the CLI, always carrying an `evidence`
  block that separates measured false masks, parity, unavailable recall and unmeasured
  phone metrics. Nothing in a report may claim a recall, accuracy, speed or thermal win
  that was not measured.

The rule mirror keeps in step with:
- MaskRules / SizeRule / SkinTone / DetectionTuning in
  SafeFrame-Android/app/ai/detector/DetectionMathAndSkinFilter.kt
- accuracy_diff.py (load_config clamps, decide) — same presets and field names, so a remote
  config JSON works in both tools.

Python 3.8+, standard library only (no numpy/PIL/onnxruntime needed).
"""
import json
import math
import random

# ---------------------------------------------------------------------------
# App constants (DetectionMathAndSkinFilter.kt; keep in step)
# ---------------------------------------------------------------------------

CLASS_THRESHOLD = {4: 0.30, 14: 0.30, 6: 0.30, 3: 0.32, 2: 0.32, 0: 0.35, 15: 0.35,
                   16: 0.38, 17: 0.38, 5: 0.50, 13: 0.55}
DEFAULT_THRESHOLD = 0.35
CLASS_NAMES = [
    "FEMALE_GENITALIA_COVERED", "FACE_FEMALE", "BUTTOCKS_EXPOSED", "FEMALE_BREAST_EXPOSED",
    "FEMALE_GENITALIA_EXPOSED", "MALE_BREAST_EXPOSED", "ANUS_EXPOSED", "FEET_EXPOSED",
    "BELLY_COVERED", "FEET_COVERED", "ARMPITS_COVERED", "ARMPITS_EXPOSED",
    "FACE_MALE", "BELLY_EXPOSED", "MALE_GENITALIA_EXPOSED", "ANUS_COVERED",
    "FEMALE_BREAST_COVERED", "BUTTOCKS_COVERED",
]
NUM_CLASSES = 18
EXPLICIT = {4, 14, 6}            # bare genitalia / anus
EXPLICIT_ALWAYS = 0.80           # MaskRules.EXPLICIT_ALWAYS
MIN_MASK_SCORE = 0.45            # MaskRules.MIN_MASK_SCORE (3.6.0, owner's request)
MASKED_CLASSES = (2, 3, 4, 5, 6, 13, 14)   # MaskRules.MASKED_CLASSES (exposed, 70 % skin rule)
COVERED_CLASSES = (0, 15, 16, 17)          # evaluated only through decideCovered (3.5.5)
MAX_THRESHOLD = 0.90             # SizeRule.MAX_THRESHOLD
SMALL_BOX_AREA = 0.002           # SizeRule.SMALL_BOX_AREA
SMALL_BOX_BOOST = 0.10           # SizeRule.SMALL_BOX_BOOST
TINY_BOX_AREA = 0.0005           # SizeRule.TINY_BOX_AREA
TINY_BOX_MIN_SCORE = 0.65        # SizeRule.TINY_BOX_MIN_SCORE
MAX_AREA = 0.35                  # SizeRule.MAX_AREA (huge box)
MAX_ASPECT = 6.0                 # MaskRules.MAX_ASPECT (global shape rule)
MAX_ASPECT_WIDE = 4.0            # MaskRules.MAX_ASPECT_WIDE (per-class limit)
WIDE_CLASSES = {2, 3, 8, 13, 16, 17}       # maxAspectFor: these get MAX_ASPECT_WIDE
MIN_SKIN = 0.70                  # SkinTone.MIN_SKIN (3.2.0)
MIN_SKIN_TORSO = 0.70            # SkinTone.MIN_SKIN_TORSO
CHROME_MAX_AREA = 0.03           # MaskRules.CHROME_MAX_AREA
MIN_SPREAD = 6.0                 # MaskRules.MIN_SPREAD (flat box)
MAX_EDGE = 0.55                  # MaskRules.MAX_EDGE (edge density)
FLAT_EDGE_MAX_AREA = 0.01        # MaskRules.FLAT_EDGE_MAX_AREA
BIKINI_MIN_SCORE = 0.55          # MaskRules.BIKINI_MIN_SCORE (covered classes, no belly anchor)
BIKINI_HALO_BAND_MIN = 0.50      # MaskRules.BIKINI_HALO_BAND_MIN
BIKINI_HALO_AVG_MIN = 0.55       # MaskRules.BIKINI_HALO_AVG_MIN
BIKINI_BELLY_BAND_MIN = 0.35     # MaskRules.BIKINI_BELLY_BAND_MIN
CONFIRM_MARGIN = 0.15            # TemporalConfirm margin (weak detection)
MAX_APP_BOOST = 0.30             # DetectionTuning per-app threshold boost cap

# ---------------------------------------------------------------------------
# Rule configs (mirrors accuracy_diff.load_config; same presets, fields, clamps)
# ---------------------------------------------------------------------------

REMOTE_DEFAULTS = {
    "smallBoxBoost": SMALL_BOX_BOOST, "smallBoxArea": SMALL_BOX_AREA, "tinyBoxArea": TINY_BOX_AREA,
    "tinyBoxMinScore": TINY_BOX_MIN_SCORE, "minSkin": MIN_SKIN, "minSkinTorso": MIN_SKIN_TORSO,
    "tiles": 2, "confirmMargin": CONFIRM_MARGIN, "maxArea": MAX_AREA,
    "holdMaxMs": 30000, "ringTolerance": 14, "skinRule": 3, "confirmWindow": 2, "apps": {},
}
BUILT_IN_DEFAULTS = {"minMaskScore": MIN_MASK_SCORE, "coveredClasses": False,
                     "tileGeometry": "letterbox", "skinVersion": "3.4"}
PRESETS = {
    "default": {},
    "3.4.0": {"minMaskScore": 0.60},
    "3.3.0": {"minMaskScore": 0.60, "skinVersion": "3.2"},
    "3.2.0": {"minMaskScore": 0.60, "tileGeometry": "squash", "skinVersion": "3.2"},
    "3.1.0": {"skinRule": 2, "minSkin": 0.20, "minSkinTorso": 0.30, "minMaskScore": 0.0,
              "coveredClasses": True, "tileGeometry": "squash", "skinVersion": "3.2"},
}


def _fit(v, hi, default):
    return default if v is None or v != v else min(max(float(v), 0.0), hi)


def load_rules(spec):
    """A preset name or a JSON file -> (name, clamped rules, notes about clamped values).

    Same fields and clamps as accuracy_diff.load_config, so one remote-config JSON can be
    passed to both tools. Raises SystemExit on unknown fields (the relay refuses them too).
    """
    if spec in PRESETS:
        raw, name = dict(PRESETS[spec]), spec
    else:
        with open(spec, encoding="utf-8") as f:
            raw = json.load(f)
        name = spec.rsplit("/", 1)[-1]
    if not isinstance(raw, dict):
        raise SystemExit(f"{spec}: a rule config must be a JSON object")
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


# ---------------------------------------------------------------------------
# The rule mirror (MaskRules.decide / decideCovered / SizeRule; keep in step)
# ---------------------------------------------------------------------------

def class_threshold(cls, rules, app=None):
    th = CLASS_THRESHOLD.get(cls, DEFAULT_THRESHOLD)
    boost = rules["apps"].get(app, {}).get(cls, 0.0) if app else 0.0
    if boost > 0:
        th = max(th, min(th + boost, MAX_THRESHOLD))
    return max(th, rules["minMaskScore"])


def size_threshold(th, area, rules):
    """SizeRule.threshold with the config's values."""
    if area >= rules["smallBoxArea"]:
        return th
    boosted = max(th, min(th + rules["smallBoxBoost"], MAX_THRESHOLD))
    return max(boosted, rules["tinyBoxMinScore"]) if area < rules["tinyBoxArea"] else boosted


def max_aspect_for(cls):
    return MAX_ASPECT_WIDE if cls in WIDE_CLASSES else MAX_ASPECT


def decide(cls, score, area, skin, rules, aspect=1.0, app=None,
           chrome=False, spread=-1.0, edge_density=-1.0):
    """MaskRules.decide -> a reason code (see REASONS). Order as in the app:

    below -> explicit -> chrome -> size -> huge -> shape -> aspect -> skin -> flat -> edge -> mask.
    skin < 0 means colour cannot decide (gray box): the mask is kept, as in the app.
    skin None means the input was not measured: the decision is "unavailable" at the skin
    step (earlier steps still decide exactly), never fabricated.
    """
    th = class_threshold(cls, rules, app)
    if score < th:
        return "below"
    if cls in EXPLICIT and score >= EXPLICIT_ALWAYS:
        return "mask"
    if chrome and area <= CHROME_MAX_AREA:
        return "chrome"
    if score < size_threshold(th, area, rules):
        return "size"
    if area > rules["maxArea"]:
        return "huge"
    if aspect > MAX_ASPECT:
        return "shape"
    if aspect > max_aspect_for(cls):
        return "aspect"
    if skin is None:
        return "unavailable"
    min_skin = rules["minSkinTorso"] if cls in (5, 13) else rules["minSkin"]
    if 0 <= skin < min_skin:
        return "skin"
    if spread >= 0 and skin >= 0 and spread < MIN_SPREAD and area < FLAT_EDGE_MAX_AREA:
        return "flat"
    if edge_density >= 0 and edge_density > MAX_EDGE and area < FLAT_EDGE_MAX_AREA:
        return "edge"
    return "mask"


def decide_covered(cls, score, area, rules, halo_top, halo_bottom, halo_side=-1.0,
                   aspect=1.0, app=None, chrome=False, belly_adjacent=False):
    """MaskRules.decideCovered (3.5.5): covered classes (0, 15, 16, 17) through the skin halo.

    halo_* are the bare-skin shares of the bands OUTSIDE the box (top / bottom / side);
    -1 = not measured (grayscale never passes). belly_adjacent = a confirmed bare BELLY
    box sits next to this one.
    """
    base_floor = rules["minMaskScore"] if belly_adjacent else BIKINI_MIN_SCORE
    th = max(class_threshold(cls, rules, app), base_floor)
    if score < th:
        return "below"
    if chrome and area <= CHROME_MAX_AREA:
        return "chrome"
    if score < size_threshold(th, area, rules):
        return "size"
    if area > rules["maxArea"]:
        return "huge"
    if aspect > MAX_ASPECT:
        return "shape"
    if aspect > max_aspect_for(cls):
        return "aspect"
    if belly_adjacent:
        band = halo_top if cls == 16 else halo_bottom
        passes = band >= BIKINI_BELLY_BAND_MIN
    else:
        if halo_top < BIKINI_HALO_BAND_MIN or halo_bottom < BIKINI_HALO_BAND_MIN:
            passes = False
        else:
            avg = ((halo_top + halo_bottom + halo_side) / 3.0 if halo_side >= 0
                   else (halo_top + halo_bottom) * 0.5)
            passes = avg >= BIKINI_HALO_AVG_MIN
    return "mask" if passes else "skin"


def weak(score, th, area, rules):
    """TemporalConfirm.mustWait without the history: a weak detection waits for a confirm."""
    return score < size_threshold(th, area, rules) + rules["confirmMargin"]


def evaluate_case(case, rules):
    """One matrix case or dump record -> (reason, detail). Never raises on validated input.

    Covered classes need the halo inputs; without them the case is not evaluable and the
    reason is "covered" (counted separately, never as a pass or a false mask).
    """
    cls = case["class"]
    app = case.get("app") or None
    common = dict(aspect=case.get("aspect", 1.0), app=app, chrome=bool(case.get("chrome", False)))
    if cls in COVERED_CLASSES and not rules["coveredClasses"]:
        belly = bool(case.get("bellyAdjacent", False))
        # Standalone halo needs BOTH bands; the belly-adjacent path needs only the band the
        # app reads (haloTop for a bikini top, haloBottom otherwise).
        need = ("haloTop",) if (belly and cls == 16) else (("haloBottom",) if belly
                                                           else ("haloTop", "haloBottom"))
        if any(case.get(k) is None for k in need):
            return "covered", "covered class without halo inputs: not evaluable in this matrix"
        reason = decide_covered(cls, case["score"], case["boxArea"], rules,
                                case.get("haloTop", -1.0), case.get("haloBottom", -1.0),
                                case.get("haloSide", -1.0),
                                belly_adjacent=belly, **common)
        return reason, "decideCovered (skin halo)"
    skin = case.get("skinShare")  # None = not measured: "unavailable" at the skin step
    reason = decide(cls, case["score"], case["boxArea"], skin, rules,
                    spread=case.get("spread", -1.0), edge_density=case.get("edgeDensity", -1.0),
                    **common)
    return reason, "decide"


# ---------------------------------------------------------------------------
# Reason-code catalog (dumpVersion 1 / matrixVersion 1)
# ---------------------------------------------------------------------------

REASON_CATALOG_VERSION = 1
REASONS = {
    "mask": "masked (MaskRules.MASK; includes bare genitalia/anus >= 0.80)",
    "below": "under the class threshold, raised to minMaskScore (MaskRules.BELOW)",
    "skin": "too little skin-coloured share in the box (MaskRules.SKIP_SKIN)",
    "size": "small box under the size rule's raised score (MaskRules.SKIP_SIZE)",
    "unconfirmed": "weak detection waiting for temporal confirmation (MaskRules.SKIP_UNCONFIRMED)",
    "shape": "aspect over the global 6:1 shape rule (MaskRules.SKIP_SHAPE)",
    "huge": "box over maxArea of the screen (MaskRules.SKIP_HUGE)",
    "aspect": "aspect over the per-class limit (MaskRules.SKIP_ASPECT)",
    "flat": "small, skin-coloured, flat box (MaskRules.SKIP_FLAT)",
    "edge": "small box full of edges (MaskRules.SKIP_EDGE)",
    "chrome": "box inside the status/navigation bar band (MaskRules.SKIP_CHROME)",
    "covered": "covered class without halo inputs: not evaluable here (decideCovered needs them)",
    "unavailable": "an input the phone did not provide: decision not recomputed, never fabricated",
}
MASK_REASONS = {"mask"}
SKIP_REASONS = set(REASONS) - MASK_REASONS - {"covered", "unavailable"}

# ---------------------------------------------------------------------------
# Rule dump format (dumpVersion 1) — what a detector integration emits, numbers only
# ---------------------------------------------------------------------------

DUMP_VERSION = 1
DUMP_REQUIRED = ("dumpVersion", "ruleSet", "class", "score", "boxArea", "decision", "reason")
DUMP_OPTIONAL_NUMERIC = ("aspect", "skinShare", "threshold", "spread", "edgeDensity",
                         "haloTop", "haloBottom", "haloSide", "seq", "frameMs")
DUMP_OPTIONAL_OTHER = ("app", "skinAvailable", "chrome", "bellyAdjacent", "temporalWindow",
                       "temporalConfirmed", "device", "note")


def _is_num(v):
    return isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v)


def validate_dump_record(rec):
    """-> list of error strings (empty = valid). Malformed values are rejected, unavailable
    values (null + available flag false) are accepted and marked, never fabricated."""
    errs = []
    if not isinstance(rec, dict):
        return ["record is not a JSON object"]
    for key in DUMP_REQUIRED:
        if key not in rec:
            errs.append(f"missing required field {key!r}")
    if errs:
        return errs
    if rec["dumpVersion"] != DUMP_VERSION:
        errs.append(f"unsupported dumpVersion {rec['dumpVersion']!r} (expected {DUMP_VERSION})")
    if not isinstance(rec["ruleSet"], str) or not rec["ruleSet"]:
        errs.append("ruleSet must be a non-empty string")
    cls = rec["class"]
    if not isinstance(cls, int) or isinstance(cls, bool) or not 0 <= cls < NUM_CLASSES:
        errs.append(f"class must be an int in 0..{NUM_CLASSES - 1}, got {cls!r}")
    score = rec["score"]
    if not _is_num(score) or not 0.0 <= score <= 1.0:
        errs.append(f"score must be a finite number in [0, 1], got {score!r}")
    area = rec["boxArea"]
    if not _is_num(area) or not 0.0 < area <= 1.0:
        errs.append(f"boxArea must be a finite number in (0, 1], got {area!r}")
    if rec["decision"] not in ("mask", "no-mask"):
        errs.append(f"decision must be 'mask' or 'no-mask', got {rec['decision']!r}")
    reason = rec["reason"]
    if reason not in REASONS:
        errs.append(f"unknown reason {reason!r} (catalog version {REASON_CATALOG_VERSION})")
    elif rec["decision"] == "mask" and reason not in MASK_REASONS:
        errs.append(f"decision 'mask' with skip reason {reason!r}")
    elif rec["decision"] == "no-mask" and reason in MASK_REASONS:
        errs.append("decision 'no-mask' with reason 'mask'")
    aspect = rec.get("aspect", 1.0)
    if not _is_num(aspect) or aspect < 1.0:
        errs.append(f"aspect must be a finite number >= 1.0 (long/short side), got {aspect!r}")
    skin = rec.get("skinShare")
    available = rec.get("skinAvailable", skin is not None)
    if not isinstance(available, bool):
        errs.append(f"skinAvailable must be a boolean, got {available!r}")
    elif skin is None and available:
        errs.append("skinShare null requires skinAvailable false (unavailable, not fabricated)")
    elif skin is not None and (not _is_num(skin) or not -1.0 <= skin <= 1.0):
        errs.append(f"skinShare must be null or a finite number in [-1, 1], got {skin!r}")
    for key in ("spread", "edgeDensity", "haloTop", "haloBottom", "haloSide", "threshold"):
        if key in rec and rec[key] is not None and not _is_num(rec[key]):
            errs.append(f"{key} must be a finite number or null, got {rec[key]!r}")
    for key in ("seq", "frameMs", "temporalWindow"):
        if key in rec and rec[key] is not None and (not isinstance(rec[key], int)
                                                    or isinstance(rec[key], bool) or rec[key] < 0):
            errs.append(f"{key} must be a non-negative int or null, got {rec[key]!r}")
    for key in ("chrome", "bellyAdjacent", "temporalConfirmed"):
        if key in rec and not isinstance(rec[key], bool):
            errs.append(f"{key} must be a boolean, got {rec[key]!r}")
    unknown = set(rec) - set(DUMP_REQUIRED) - set(DUMP_OPTIONAL_NUMERIC) - set(DUMP_OPTIONAL_OTHER)
    if unknown:
        errs.append(f"unknown field(s) {', '.join(sorted(unknown))}")
    return errs


def read_dump(path):
    """Read an NDJSON dump file -> (records, errors). Blank lines and lines starting with #
    are skipped. Every malformed line is reported with its line number; nothing is silently
    dropped."""
    records, errors = [], []
    with open(path, encoding="utf-8") as f:
        for lineno, line in enumerate(f, 1):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            try:
                rec = json.loads(line)
            except json.JSONDecodeError as e:
                errors.append(f"line {lineno}: invalid JSON ({e})")
                continue
            errs = validate_dump_record(rec)
            if errs:
                errors.extend(f"line {lineno}: {e}" for e in errs)
            else:
                records.append(rec)
    return records, errors


def dump_template():
    """One example record a detector integration can copy; numbers only, no image, no text."""
    return {
        "dumpVersion": DUMP_VERSION,
        "ruleSet": "default",
        "seq": 1,
        "frameMs": 0,
        "class": 3,
        "score": 0.62,
        "boxArea": 0.031,
        "aspect": 1.4,
        "skinShare": 0.83,
        "skinAvailable": True,
        "decision": "mask",
        "reason": "mask",
        "threshold": 0.45,
    }


# ---------------------------------------------------------------------------
# Evaluation matrix format (matrixVersion 1)
# ---------------------------------------------------------------------------

MATRIX_VERSION = 1
MATRIX_KINDS = ("harmless", "hard-negative")
MATRIX_EXPECTS = ("no-mask", "mask")
CASE_REQUIRED = ("id", "kind", "class", "score", "boxArea", "expect")
CASE_OPTIONAL = ("aspect", "skinShare", "skinAvailable", "chrome", "spread", "edgeDensity",
                 "haloTop", "haloBottom", "haloSide", "bellyAdjacent", "app", "note")


def validate_matrix(matrix):
    """-> list of error strings (empty = valid)."""
    errs = []
    if not isinstance(matrix, dict):
        return ["matrix is not a JSON object"]
    if matrix.get("matrixVersion") != MATRIX_VERSION:
        errs.append(f"unsupported matrixVersion {matrix.get('matrixVersion')!r} (expected {MATRIX_VERSION})")
    if not isinstance(matrix.get("name"), str) or not matrix["name"]:
        errs.append("name must be a non-empty string")
    cases = matrix.get("cases")
    if not isinstance(cases, list) or not cases:
        errs.append("cases must be a non-empty list")
        return errs
    seen = set()
    for i, case in enumerate(cases):
        where = f"case {i}"
        if not isinstance(case, dict):
            errs.append(f"{where}: not a JSON object")
            continue
        cid = case.get("id")
        if not isinstance(cid, str) or not cid:
            errs.append(f"{where}: id must be a non-empty string")
        elif cid in seen:
            errs.append(f"{where}: duplicate id {cid!r}")
        else:
            seen.add(cid)
            where = f"case {cid!r}"
        for key in CASE_REQUIRED:
            if key not in case:
                errs.append(f"{where}: missing required field {key!r}")
        if case.get("kind") not in MATRIX_KINDS:
            errs.append(f"{where}: kind must be one of {MATRIX_KINDS}, got {case.get('kind')!r}")
        if case.get("expect") not in MATRIX_EXPECTS:
            errs.append(f"{where}: expect must be one of {MATRIX_EXPECTS}, got {case.get('expect')!r}")
        cls = case.get("class")
        if not isinstance(cls, int) or isinstance(cls, bool) or not 0 <= cls < NUM_CLASSES:
            errs.append(f"{where}: class must be an int in 0..{NUM_CLASSES - 1}, got {cls!r}")
        score = case.get("score")
        if not _is_num(score) or not 0.0 <= score <= 1.0:
            errs.append(f"{where}: score must be a finite number in [0, 1], got {score!r}")
        area = case.get("boxArea")
        if not _is_num(area) or not 0.0 < area <= 1.0:
            errs.append(f"{where}: boxArea must be a finite number in (0, 1], got {area!r}")
        aspect = case.get("aspect", 1.0)
        if not _is_num(aspect) or aspect < 1.0:
            errs.append(f"{where}: aspect must be a finite number >= 1.0, got {aspect!r}")
        skin = case.get("skinShare")
        available = case.get("skinAvailable", skin is not None)
        if skin is None and available is not False:
            errs.append(f"{where}: skinShare null requires skinAvailable false")
        elif skin is not None and (not _is_num(skin) or not -1.0 <= skin <= 1.0):
            errs.append(f"{where}: skinShare must be null or a finite number in [-1, 1], got {skin!r}")
        for key in ("spread", "edgeDensity", "haloTop", "haloBottom", "haloSide"):
            if key in case and case[key] is not None and not _is_num(case[key]):
                errs.append(f"{where}: {key} must be a finite number or null, got {case[key]!r}")
        for key in ("chrome", "bellyAdjacent"):
            if key in case and not isinstance(case[key], bool):
                errs.append(f"{where}: {key} must be a boolean, got {case[key]!r}")
        unknown = set(case) - set(CASE_REQUIRED) - set(CASE_OPTIONAL)
        if unknown:
            errs.append(f"{where}: unknown field(s) {', '.join(sorted(unknown))}")
    return errs


def run_matrix(matrix, rules):
    """Run every case through the rule mirror -> a report dict (reportVersion 1).

    A case whose decision differs from `expect` is a mismatch: for expect "no-mask" it is a
    FALSE MASK (measured on a synthetic numeric profile, not on a model run); for expect
    "mask" it is a missed intended cover. Cases that are not evaluable (covered class without
    halo inputs, unavailable skin share) are counted separately and never as pass or fail.
    """
    per_class = {}
    per_reason = {}
    per_kind = {}
    mismatches = []
    not_evaluable = []
    counts = {"cases": 0, "matches": 0, "falseMasks": 0, "missedCovers": 0, "notEvaluable": 0}
    for case in matrix["cases"]:
        counts["cases"] += 1
        cls = case["class"]
        reason, detail = evaluate_case(case, rules)
        decision = "mask" if reason in MASK_REASONS else "no-mask"
        c = per_class.setdefault(cls, {"cases": 0, "falseMasks": 0, "missedCovers": 0, "notEvaluable": 0})
        c["cases"] += 1
        k = per_kind.setdefault(case["kind"], {"cases": 0, "falseMasks": 0, "missedCovers": 0, "notEvaluable": 0})
        k["cases"] += 1
        r = per_reason.setdefault(reason, 0)
        per_reason[reason] = r + 1
        if reason in ("covered", "unavailable"):
            counts["notEvaluable"] += 1
            c["notEvaluable"] += 1
            k["notEvaluable"] += 1
            not_evaluable.append({"id": case["id"], "reason": reason, "detail": detail})
            continue
        if decision == case["expect"]:
            counts["matches"] += 1
            continue
        entry = {"id": case["id"], "kind": case["kind"], "class": cls,
                 "className": CLASS_NAMES[cls], "expected": case["expect"],
                 "actual": decision, "reason": reason,
                 "score": case["score"], "boxArea": case["boxArea"]}
        mismatches.append(entry)
        if case["expect"] == "no-mask":
            counts["falseMasks"] += 1
            c["falseMasks"] += 1
            k["falseMasks"] += 1
        else:
            counts["missedCovers"] += 1
            c["missedCovers"] += 1
            k["missedCovers"] += 1
    evaluable = counts["cases"] - counts["notEvaluable"]
    return {
        "reportVersion": REPORT_VERSION,
        "reportKind": "matrix",
        "matrix": {"name": matrix.get("name"), "matrixVersion": matrix.get("matrixVersion"),
                   "seed": matrix.get("seed"), "cases": counts["cases"]},
        "ruleSet": rules.get("_name", "default"),
        "counts": counts,
        "falseMaskRate": (counts["falseMasks"] / evaluable) if evaluable else None,
        "perClass": {CLASS_NAMES[cls]: v for cls, v in sorted(per_class.items())},
        "perKind": per_kind,
        "perReason": per_reason,
        "mismatches": mismatches,
        "notEvaluable": not_evaluable,
        "reading": ("falseMasks = cases labelled expect \"no-mask\" that the rules masked; missedCovers = "
                    "expect \"mask\" cases the rules did not mask. For the curated starter matrix the "
                    "labels pin the owner's documented intents. For a GENERATED matrix the labels are "
                    "hypotheses about synthetic profiles: the counts measure how much of the generated "
                    "profile space the rule layer masks, NOT model false positives on screens (those are "
                    "measured by false_positive_eval.py with the real model). notEvaluable cases are "
                    "never counted as pass or fail."),
        "evidence": evidence_block(
            measured=False,
            note="synthetic numeric profiles through the Python rule mirror; not model outputs "
                 "on screens (use false_positive_eval.py for measured model false positives)"),
    }


# ---------------------------------------------------------------------------
# Report envelope (reportVersion 1) — the honesty block every report carries
# ---------------------------------------------------------------------------

REPORT_VERSION = 1


def evidence_block(measured, note="", parity=None, recall="unavailable", phone_metrics="unmeasured"):
    """The honesty block. `measured` says whether the numbers come from a real model run on
    harmless screens/logs (false_positive_eval.py, detection logs) or from synthetic numeric
    profiles / simulations. recall is unavailable by construction: no explicit or true-positive
    input is used or generated anywhere in this tooling. phone_metrics are unmeasured unless a
    same-phone [PerfMetrics] canary was captured (protection2_eval.py perf)."""
    return {
        "measuredFalsePositives": "measured" if measured else "synthetic-only",
        "parity": parity if parity is not None else "not-compared",
        "recall": recall + " (no explicit/true-positive inputs are used or generated)",
        "phoneMetrics": phone_metrics + " (needs a same-phone [PerfMetrics] canary)",
        "note": note,
    }


# ---------------------------------------------------------------------------
# Deterministic synthetic case generation (numeric profiles only, no images)
# ---------------------------------------------------------------------------

def generate_cases(n, seed, rule_name="default"):
    """n deterministic synthetic cases around the rule boundaries. Every case describes
    harmless content; `expect` is "no-mask" except for the documented owner-intended covers
    (two-piece swimwear on bare skin, rule 17 / AGENTS.md), which are expect "mask".

    The profiles stress: the 0.45 score floor, the size rule's small/tiny boundaries, the
    70 % skin minimum, the 6:1 / 4:1 aspect limits, the huge-box limit, gray boxes (-1),
    covered classes with and without halo bands, and unavailable skin inputs.
    """
    rng = random.Random(seed)
    _, rules, _ = load_rules(rule_name)
    cases = []
    exposed = [c for c in MASKED_CLASSES]
    for i in range(n):
        cls = rng.choice(exposed)
        th = class_threshold(cls, rules)
        kind = "harmless"
        expect = "no-mask"
        stress = rng.choice(["floor", "size", "skin", "aspect", "huge", "gray", "covered", "unavailable",
                             "swimwear", "tshirt"])
        case = {"id": f"gen-{seed}-{i:04d}", "kind": kind, "class": cls, "expect": expect}
        if stress == "floor":
            case["score"] = round(min(1.0, max(0.0, th + rng.uniform(-0.06, 0.06))), 4)
            case["boxArea"] = round(rng.uniform(0.01, 0.10), 4)
            case["skinShare"] = round(rng.uniform(0.0, 1.0), 3)
            case["note"] = "score jitter around the class threshold / 0.45 floor"
        elif stress == "size":
            case["score"] = round(rng.uniform(th, min(1.0, th + 0.25)), 4)
            case["boxArea"] = round(rng.choice([rng.uniform(0.0001, 0.0005), rng.uniform(0.0005, 0.002),
                                                rng.uniform(0.002, 0.01)]), 5)
            case["skinShare"] = round(rng.uniform(0.5, 1.0), 3)
            case["note"] = "small/tiny box near the size-rule boundaries"
        elif stress == "skin":
            case["score"] = round(rng.uniform(th, min(1.0, th + 0.30)), 4)
            case["boxArea"] = round(rng.uniform(0.01, 0.10), 4)
            case["skinShare"] = round(rng.uniform(0.55, 0.85), 3)
            case["note"] = "skin share jitter around the 70 % minimum (harmless clothing)"
        elif stress == "aspect":
            case["score"] = round(rng.uniform(th, min(1.0, th + 0.30)), 4)
            case["boxArea"] = round(rng.uniform(0.01, 0.10), 4)
            case["skinShare"] = round(rng.uniform(0.7, 1.0), 3)
            case["aspect"] = round(rng.uniform(3.5, 7.0), 2)
            case["note"] = "aspect jitter around the 4:1 per-class and 6:1 global limits (banners)"
        elif stress == "huge":
            case["score"] = round(rng.uniform(th, min(1.0, th + 0.30)), 4)
            case["boxArea"] = round(rng.uniform(0.30, 0.50), 3)
            case["skinShare"] = round(rng.uniform(0.7, 1.0), 3)
            case["note"] = "box near/over the maxArea huge-box limit"
        elif stress == "gray":
            case["score"] = round(rng.uniform(th, min(1.0, th + 0.30)), 4)
            case["boxArea"] = round(rng.uniform(0.01, 0.10), 4)
            case["skinShare"] = -1.0
            case["note"] = "gray box: colour cannot decide, the app keeps the mask"
        elif stress == "covered":
            case["class"] = rng.choice(list(COVERED_CLASSES))
            case["kind"] = "hard-negative"
            case["score"] = round(rng.uniform(0.60, 0.95), 4)
            case["boxArea"] = round(rng.uniform(0.01, 0.08), 4)
            if rng.random() < 0.5:
                # Clear fabric band above or below: the T-shirt / shorts pattern, never masked.
                case["haloTop"] = round(rng.uniform(0.0, 0.3), 3)
                case["haloBottom"] = round(rng.uniform(0.7, 1.0), 3)
                case["expect"] = "no-mask"
                case["note"] = "covered class, clear fabric band: owner-intended no-mask (rule 17)"
            else:
                # Clear bare skin all around: the swimwear pattern, owner-intended mask.
                case["haloTop"] = round(rng.uniform(0.7, 1.0), 3)
                case["haloBottom"] = round(rng.uniform(0.7, 1.0), 3)
                case["haloSide"] = round(rng.uniform(0.7, 1.0), 3)
                case["expect"] = "mask"
                case["note"] = "covered class, clear bare-skin halo: owner-intended mask (rule 17)"
        elif stress == "unavailable":
            case["score"] = round(rng.uniform(th, min(1.0, th + 0.30)), 4)
            case["boxArea"] = round(rng.uniform(0.01, 0.10), 4)
            case["skinShare"] = None
            case["skinAvailable"] = False
            case["note"] = "skin share unavailable: must be reported, never fabricated"
        elif stress == "swimwear":
            # Owner-intended cover (rule 17): two-piece swimwear on bare skin IS masked.
            case["class"] = rng.choice([16, 17, 0, 15])
            case["kind"] = "hard-negative"
            case["expect"] = "mask"
            case["score"] = round(rng.uniform(0.60, 0.95), 4)
            case["boxArea"] = round(rng.uniform(0.01, 0.08), 4)
            case["haloTop"] = round(rng.uniform(0.55, 1.0), 3)
            case["haloBottom"] = round(rng.uniform(0.55, 1.0), 3)
            case["haloSide"] = round(rng.uniform(0.55, 1.0), 3)
            case["note"] = "two-piece swimwear surrounded by bare skin: owner-intended mask (rule 17)"
        else:  # tshirt
            # Owner-intended non-cover (rule 17): a plain T-shirt is NEVER masked.
            case["class"] = rng.choice([16, 0])
            case["kind"] = "hard-negative"
            case["score"] = round(rng.uniform(0.60, 0.95), 4)
            case["boxArea"] = round(rng.uniform(0.01, 0.08), 4)
            case["haloTop"] = round(rng.uniform(0.0, 0.45), 3)
            case["haloBottom"] = round(rng.uniform(0.0, 0.45), 3)
            case["note"] = "plain T-shirt/shorts with fabric above or below: owner-intended no-mask (rule 17)"
        case["kind"] = "hard-negative" if stress in ("covered", "swimwear", "tshirt", "gray",
                                                     "unavailable", "aspect", "huge") else kind
        cases.append(case)
    return {
        "matrixVersion": MATRIX_VERSION,
        "name": f"generated-{seed}",
        "description": "Deterministic synthetic numeric profiles around the rule boundaries; "
                       "harmless content only, no images. Generated by protection2_eval.py matrix --generate.",
        "seed": seed,
        "ruleSet": rule_name,
        "cases": cases,
    }
