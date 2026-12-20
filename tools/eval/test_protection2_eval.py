#!/usr/bin/env python3
"""Unit tests for protection2_rules.py and protection2_eval.py (standard library only).

    python3 tools/eval/test_protection2_eval.py
"""
import io
import json
import os
import sys
import tempfile
import unittest
from contextlib import redirect_stdout

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import protection2_rules as R  # noqa: E402
import protection2_eval as pe  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
STARTER_MATRIX = os.path.join(HERE, "protection2_matrix.json")


def rules(spec="default", **over):
    if not over:
        return R.load_rules(spec)[1]
    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8") as f:
        json.dump(over, f)
    try:
        return R.load_rules(f.name)[1]
    finally:
        os.unlink(f.name)


def run_cli(argv):
    """Run the CLI main() -> (exit code, parsed JSON stdout)."""
    out = io.StringIO()
    with redirect_stdout(out):
        code = pe.main(argv)
    return code, json.loads(out.getvalue())


def write_tmp(text, suffix=".json"):
    f = tempfile.NamedTemporaryFile("w", suffix=suffix, delete=False, encoding="utf-8")
    f.write(text)
    f.close()
    return f.name


# ---------------------------------------------------------------------------
# Rule mirror
# ---------------------------------------------------------------------------

class LoadRulesTest(unittest.TestCase):
    def test_clamps_like_detection_tuning(self):
        c = rules(smallBoxBoost=0.9, minSkin=0.95, tiles=3, confirmWindow=5, maxArea=0.01, skinRule=7)
        self.assertEqual(c["smallBoxBoost"], 0.30)
        self.assertEqual(c["minSkin"], 0.70)
        self.assertEqual(c["tiles"], 2)
        self.assertEqual(c["confirmWindow"], 2)
        self.assertEqual(c["maxArea"], 0.10)
        self.assertEqual(c["skinRule"], 3)

    def test_app_boost_never_for_bare_genitalia_or_anus(self):
        c = rules(apps={"x": {"4": 0.2, "16": 0.5}})
        self.assertEqual(c["apps"]["x"], {16: 0.30})

    def test_unknown_field_is_refused(self):
        with self.assertRaises(SystemExit):
            rules(threshold=0.9)

    def test_presets(self):
        self.assertEqual(rules("default")["minMaskScore"], 0.45)
        self.assertEqual(rules("3.4.0")["minMaskScore"], 0.60)
        self.assertEqual(rules("3.1.0")["minSkin"], 0.20)
        self.assertTrue(rules("3.1.0")["coveredClasses"])


class DecideTest(unittest.TestCase):
    def setUp(self):
        self.c = rules()

    def test_floor_and_explicit(self):
        self.assertEqual(R.decide(3, 0.44, 0.05, 0.9, self.c), "below")   # under the 0.45 floor
        self.assertEqual(R.decide(3, 0.45, 0.05, 0.9, self.c), "mask")    # floor is inclusive
        self.assertEqual(R.decide(4, 0.79, 0.05, 0.0, self.c), "skin")     # under EXPLICIT_ALWAYS
        self.assertEqual(R.decide(4, 0.80, 0.0001, 0.0, self.c), "mask")  # explicit: any size/skin

    def test_size_huge_shape_aspect_skin(self):
        self.assertEqual(R.decide(3, 0.50, 0.001, 0.9, self.c), "size")   # small box needs 0.55
        self.assertEqual(R.decide(3, 0.60, 0.0003, 0.9, self.c), "size")  # tiny box needs 0.65
        self.assertEqual(R.decide(3, 0.70, 0.40, 0.9, self.c), "huge")
        self.assertEqual(R.decide(3, 0.70, 0.05, 0.9, self.c, aspect=7), "shape")
        self.assertEqual(R.decide(3, 0.70, 0.05, 0.9, self.c, aspect=5), "aspect")  # wide class 4:1
        self.assertEqual(R.decide(5, 0.70, 0.05, 0.9, self.c, aspect=5), "mask")    # class 5 limit is 6:1
        self.assertEqual(R.decide(5, 0.70, 0.05, 0.9, self.c, aspect=7), "shape")
        self.assertEqual(R.decide(3, 0.70, 0.05, 0.5, self.c), "skin")
        self.assertEqual(R.decide(3, 0.70, 0.05, -1.0, self.c), "mask")   # gray keeps the mask

    def test_chrome_flat_edge(self):
        self.assertEqual(R.decide(3, 0.80, 0.02, 0.9, self.c, chrome=True), "chrome")
        self.assertEqual(R.decide(3, 0.80, 0.05, 0.9, self.c, chrome=True), "mask")  # over 3 %
        self.assertEqual(R.decide(3, 0.80, 0.005, 0.9, self.c, spread=2.0), "flat")
        self.assertEqual(R.decide(3, 0.80, 0.005, 0.9, self.c, edge_density=0.8), "edge")

    def test_unavailable_skin_decides_only_at_the_skin_step(self):
        self.assertEqual(R.decide(3, 0.44, 0.05, None, self.c), "below")   # earlier step decides
        self.assertEqual(R.decide(4, 0.85, 0.05, None, self.c), "mask")    # explicit fail-safe
        self.assertEqual(R.decide(3, 0.80, 0.05, None, self.c), "unavailable")

    def test_weak(self):
        th = R.class_threshold(3, self.c)
        self.assertTrue(R.weak(0.50, th, 0.05, self.c))
        self.assertFalse(R.weak(0.80, th, 0.05, self.c))


class DecideCoveredTest(unittest.TestCase):
    def setUp(self):
        self.c = rules()

    def test_swimwear_halo_masks(self):
        self.assertEqual(R.decide_covered(16, 0.70, 0.03, self.c, 0.8, 0.8, 0.8), "mask")
        self.assertEqual(R.decide_covered(17, 0.70, 0.03, self.c, 0.7, 0.7, -1.0), "mask")

    def test_tshirt_and_shorts_never_mask(self):
        self.assertEqual(R.decide_covered(16, 0.70, 0.03, self.c, 0.8, 0.1), "skin")  # fabric below
        self.assertEqual(R.decide_covered(0, 0.70, 0.03, self.c, 0.1, 0.8), "skin")   # fabric above

    def test_grayscale_halo_never_passes(self):
        self.assertEqual(R.decide_covered(16, 0.90, 0.03, self.c, -1.0, -1.0), "skin")

    def test_belly_adjacent_band(self):
        # Bikini top above a confirmed bare belly: collarbone band decides.
        self.assertEqual(R.decide_covered(16, 0.50, 0.03, self.c, 0.5, -1.0, belly_adjacent=True), "mask")
        self.assertEqual(R.decide_covered(16, 0.50, 0.03, self.c, 0.2, -1.0, belly_adjacent=True), "skin")
        # Bottom below a bare belly: the thigh band decides.
        self.assertEqual(R.decide_covered(17, 0.50, 0.03, self.c, -1.0, 0.5, belly_adjacent=True), "mask")

    def test_bikini_min_score(self):
        self.assertEqual(R.decide_covered(16, 0.50, 0.03, self.c, 0.9, 0.9, 0.9), "below")  # under 0.55

    def test_floor_uses_the_config_constant(self):
        c = rules("3.4.0")  # minMaskScore 0.60 that version
        self.assertEqual(R.decide_covered(16, 0.50, 0.03, c, 0.5, -1.0, belly_adjacent=True), "below")


class EvaluateCaseTest(unittest.TestCase):
    def setUp(self):
        self.c = rules()

    def test_covered_without_halo_is_not_evaluable(self):
        reason, _ = R.evaluate_case({"class": 15, "score": 0.9, "boxArea": 0.05}, self.c)
        self.assertEqual(reason, "covered")

    def test_covered_with_halo(self):
        reason, detail = R.evaluate_case({"class": 16, "score": 0.7, "boxArea": 0.03,
                                         "haloTop": 0.8, "haloBottom": 0.8}, self.c)
        self.assertEqual(reason, "mask")
        self.assertIn("decideCovered", detail)

    def test_belly_adjacent_needs_only_its_band(self):
        reason, _ = R.evaluate_case({"class": 16, "score": 0.5, "boxArea": 0.03,
                                     "bellyAdjacent": True, "haloTop": 0.5}, self.c)
        self.assertEqual(reason, "mask")

    def test_unavailable_skin(self):
        reason, _ = R.evaluate_case({"class": 3, "score": 0.8, "boxArea": 0.05,
                                     "skinShare": None, "skinAvailable": False}, self.c)
        self.assertEqual(reason, "unavailable")


# ---------------------------------------------------------------------------
# Dump format validation
# ---------------------------------------------------------------------------

class DumpValidationTest(unittest.TestCase):
    def test_template_is_valid(self):
        self.assertEqual(R.validate_dump_record(R.dump_template()), [])

    def test_malformed_values_are_rejected(self):
        base = R.dump_template()
        cases = [
            ({**base, "score": 1.5}, "score"),
            ({**base, "score": float("nan")}, "score"),
            ({**base, "score": "high"}, "score"),
            ({**base, "class": 18}, "class"),
            ({**base, "class": True}, "class"),
            ({**base, "boxArea": 0.0}, "boxArea"),
            ({**base, "boxArea": -0.1}, "boxArea"),
            ({**base, "aspect": 0.5}, "aspect"),
            ({**base, "reason": "bogus"}, "reason"),
            ({**base, "decision": "mask", "reason": "skin"}, "decision"),
            ({**base, "decision": "no-mask", "reason": "mask"}, "decision"),
            ({**base, "dumpVersion": 99}, "dumpVersion"),
            ({**base, "skinShare": None, "skinAvailable": True}, "skinShare"),
            ({**base, "skinShare": 2.0}, "skinShare"),
            ({**base, "unknownField": 1}, "unknown"),
            ({**base, "seq": -1}, "seq"),
        ]
        for rec, needle in cases:
            errs = R.validate_dump_record(rec)
            self.assertTrue(errs, f"expected errors for {needle}")
            self.assertTrue(any(needle in e for e in errs), f"{needle}: {errs}")

    def test_missing_required_fields(self):
        errs = R.validate_dump_record({"dumpVersion": 1})
        self.assertTrue(any("score" in e for e in errs))
        self.assertTrue(any("decision" in e for e in errs))

    def test_unavailable_skin_is_valid_not_fabricated(self):
        rec = {**R.dump_template(), "skinShare": None, "skinAvailable": False,
               "decision": "no-mask", "reason": "unavailable"}
        self.assertEqual(R.validate_dump_record(rec), [])

    def test_read_dump_reports_line_numbers_and_skips_comments(self):
        path = write_tmp("# comment\n\n" + json.dumps(R.dump_template()) + "\nnot json\n",
                         suffix=".ndjson")
        try:
            records, errors = R.read_dump(path)
        finally:
            os.unlink(path)
        self.assertEqual(len(records), 1)
        self.assertEqual(len(errors), 1)
        self.assertIn("line 4", errors[0])


# ---------------------------------------------------------------------------
# Matrix format, runner and generation
# ---------------------------------------------------------------------------

class MatrixTest(unittest.TestCase):
    def test_starter_matrix_validates_and_runs_clean(self):
        with open(STARTER_MATRIX, encoding="utf-8") as f:
            matrix = json.load(f)
        self.assertEqual(R.validate_matrix(matrix), [])
        report = R.run_matrix(matrix, rules())
        self.assertEqual(report["counts"]["falseMasks"], 0)
        self.assertEqual(report["counts"]["missedCovers"], 0)
        self.assertEqual(report["counts"]["notEvaluable"], 2)  # the two intentional cases
        self.assertEqual(report["mismatches"], [])
        self.assertIn("unavailable", report["evidence"]["recall"])

    def test_validation_errors(self):
        with open(STARTER_MATRIX, encoding="utf-8") as f:
            good = json.load(f)
        bad_cases = [
            ({**good, "matrixVersion": 99}, "matrixVersion"),
            ({**good, "cases": []}, "cases"),
            ({**good, "cases": [{**good["cases"][0], "kind": "explicit"}]}, "kind"),
            ({**good, "cases": [{**good["cases"][0], "expect": "maybe"}]}, "expect"),
            ({**good, "cases": [{**good["cases"][0], "score": 2.0}]}, "score"),
            ({**good, "cases": [{**good["cases"][0], "id": good["cases"][1]["id"]},
                                good["cases"][1]]}, "duplicate"),
            ({**good, "cases": [{**good["cases"][0], "zzz": 1}]}, "unknown"),
        ]
        for matrix, needle in bad_cases:
            errs = R.validate_matrix(matrix)
            self.assertTrue(errs, f"expected errors for {needle}")
            self.assertTrue(any(needle in e for e in errs), f"{needle}: {errs}")

    def test_false_mask_and_missed_cover_counting(self):
        matrix = {
            "matrixVersion": 1, "name": "t",
            "cases": [
                {"id": "a", "kind": "harmless", "class": 3, "score": 0.80, "boxArea": 0.05,
                 "skinShare": 0.9, "expect": "no-mask"},   # rules mask it -> false mask
                {"id": "b", "kind": "hard-negative", "class": 16, "score": 0.70, "boxArea": 0.03,
                 "haloTop": 0.1, "haloBottom": 0.8, "expect": "mask"},  # rules skip -> missed cover
                {"id": "c", "kind": "harmless", "class": 3, "score": 0.10, "boxArea": 0.05,
                 "skinShare": 0.9, "expect": "no-mask"},   # below -> match
            ],
        }
        report = R.run_matrix(matrix, rules())
        self.assertEqual(report["counts"]["falseMasks"], 1)
        self.assertEqual(report["counts"]["missedCovers"], 1)
        self.assertEqual(report["counts"]["matches"], 1)
        self.assertEqual(len(report["mismatches"]), 2)
        self.assertEqual(report["perClass"]["FEMALE_BREAST_EXPOSED"]["falseMasks"], 1)
        self.assertEqual(report["perReason"]["mask"], 1)
        self.assertEqual(report["perReason"]["below"], 1)

    def test_generation_is_deterministic(self):
        a = R.generate_cases(60, 7)
        b = R.generate_cases(60, 7)
        c = R.generate_cases(60, 8)
        self.assertEqual(json.dumps(a, sort_keys=True), json.dumps(b, sort_keys=True))
        self.assertNotEqual(json.dumps(a, sort_keys=True), json.dumps(c, sort_keys=True))
        self.assertEqual(R.validate_matrix(a), [])
        ids = [case["id"] for case in a["cases"]]
        self.assertEqual(len(ids), len(set(ids)))

    def test_generated_swimwear_and_tshirt_patterns_match_their_expectations(self):
        matrix = R.generate_cases(200, 11)
        report = R.run_matrix(matrix, rules())
        # The clear-pattern generated cases (swimwear / T-shirt / covered) must not mismatch:
        # only the boundary-jitter stresses (floor, skin, gray, ...) may produce false masks.
        for m in report["mismatches"]:
            case = next(c for c in matrix["cases"] if c["id"] == m["id"])
            self.assertNotIn("owner-intended", case.get("note", ""), m)


# ---------------------------------------------------------------------------
# CLI: matrix / dump / compare
# ---------------------------------------------------------------------------

class CliMatrixTest(unittest.TestCase):
    def test_starter_matrix_cli(self):
        code, report = run_cli(["matrix"])
        self.assertEqual(code, 0)
        self.assertEqual(report["reportKind"], "matrix")
        self.assertEqual(report["counts"]["falseMasks"], 0)
        self.assertEqual(report["evidence"]["measuredFalsePositives"], "synthetic-only")
        self.assertIn("unavailable", report["evidence"]["recall"])
        self.assertIn("unmeasured", report["evidence"]["phoneMetrics"])

    def test_gate_exit_codes(self):
        code, _ = run_cli(["matrix", "--max-false-masks", "0"])
        self.assertEqual(code, 0)  # starter matrix has no false masks
        matrix = {
            "matrixVersion": 1, "name": "g",
            "cases": [{"id": "a", "kind": "harmless", "class": 3, "score": 0.8, "boxArea": 0.05,
                       "skinShare": 0.9, "expect": "no-mask"}],
        }
        path = write_tmp(json.dumps(matrix))
        try:
            code, report = run_cli(["matrix", "--file", path, "--max-false-masks", "0"])
            self.assertEqual(code, 1)
            self.assertEqual(report["counts"]["falseMasks"], 1)
            code, _ = run_cli(["matrix", "--file", path])
            self.assertEqual(code, 0)  # no gate: report only
        finally:
            os.unlink(path)

    def test_invalid_matrix_exits_1_with_errors(self):
        path = write_tmp(json.dumps({"matrixVersion": 1, "name": "x", "cases": [
            {"id": "a", "kind": "harmless", "class": 3, "score": 5, "boxArea": 0.05, "expect": "no-mask"}]}))
        try:
            code, report = run_cli(["matrix", "--file", path])
        finally:
            os.unlink(path)
        self.assertEqual(code, 1)
        self.assertTrue(report["errors"])

    def test_generate_and_save_matrix(self):
        with tempfile.TemporaryDirectory() as d:
            out = os.path.join(d, "m.json")
            code, report = run_cli(["matrix", "--generate", "40", "--seed", "3", "--save-matrix", out])
            self.assertEqual(code, 0)
            with open(out, encoding="utf-8") as f:
                saved = json.load(f)
            self.assertEqual(R.validate_matrix(saved), [])
            self.assertEqual(len(saved["cases"]), 40)
            self.assertEqual(report["matrix"]["cases"], 40)


class CliDumpTest(unittest.TestCase):
    def test_template(self):
        code, report = run_cli(["dump", "--template"])
        self.assertEqual(code, 0)
        self.assertEqual(R.validate_dump_record(report["record"]), [])
        self.assertIn("mask", report["reasons"])

    def test_valid_dump_summary(self):
        recs = [R.dump_template(),
                {**R.dump_template(), "seq": 2, "decision": "no-mask", "reason": "skin",
                 "skinShare": 0.2}]
        path = write_tmp("\n".join(json.dumps(r) for r in recs), suffix=".ndjson")
        try:
            code, report = run_cli(["dump", "--file", path])
        finally:
            os.unlink(path)
        self.assertEqual(code, 0)
        self.assertEqual(report["records"], 2)
        self.assertEqual(report["decisions"], {"mask": 1, "no-mask": 1})
        self.assertEqual(report["perReason"].get("skin"), 1)

    def test_malformed_dump_exits_1(self):
        path = write_tmp(json.dumps({**R.dump_template(), "score": 9}) + "\n", suffix=".ndjson")
        try:
            code, report = run_cli(["dump", "--file", path])
        finally:
            os.unlink(path)
        self.assertEqual(code, 1)
        self.assertEqual(report["records"], 0)
        self.assertTrue(report["errors"])


class CliCompareTest(unittest.TestCase):
    def _dump(self, recs):
        return write_tmp("\n".join(json.dumps(r) for r in recs), suffix=".ndjson")

    def test_shadow_replay_parity(self):
        path = self._dump([R.dump_template()])
        try:
            code, report = run_cli(["compare", "--dump", path, "--rules", "default"])
        finally:
            os.unlink(path)
        self.assertEqual(code, 0)
        self.assertEqual(report["parity"], "parity")
        self.assertEqual(report["flips"], {"dropped": 0, "added": 0})
        self.assertEqual(report["agreed"], 1)

    def test_shadow_replay_detects_dropped_and_added(self):
        recs = [
            # default rules mask this (0.50 >= 0.45 floor, skin passes); a 0.60 floor drops it
            {**R.dump_template(), "seq": 1, "class": 3, "score": 0.50, "skinShare": 0.9,
             "decision": "mask", "reason": "mask"},
            # default rules skip this on skin (0.30 < 0.70); the 3.1.0 rules (minSkin 0.20) add it
            {**R.dump_template(), "seq": 2, "class": 3, "score": 0.50, "skinShare": 0.30,
             "decision": "no-mask", "reason": "skin"},
        ]
        path = self._dump(recs)
        stricter = write_tmp(json.dumps({"minMaskScore": 0.60}))
        try:
            code, report = run_cli(["compare", "--dump", path, "--rules", stricter])
            self.assertEqual(report["flips"], {"dropped": 1, "added": 0})
            self.assertEqual(report["parity"], "differs")
            self.assertEqual(report["transitions"], {"mask->below": 1})
            code, report = run_cli(["compare", "--dump", path, "--rules", "3.1.0", "--gate-added"])
            self.assertEqual(code, 1)  # the candidate ADDS a mask and the gate is on
            self.assertEqual(report["flips"]["added"], 1)
        finally:
            os.unlink(path)
            os.unlink(stricter)

    def test_shadow_replay_reason_drift_without_flip(self):
        rec = {**R.dump_template(), "class": 3, "score": 0.50, "skinShare": 0.30,
               "decision": "no-mask", "reason": "skin"}
        path = self._dump([rec])
        stricter = write_tmp(json.dumps({"minMaskScore": 0.60}))
        try:
            code, report = run_cli(["compare", "--dump", path, "--rules", stricter])
        finally:
            os.unlink(path)
            os.unlink(stricter)
        self.assertEqual(report["flips"], {"dropped": 0, "added": 0})
        self.assertEqual(report["reasonDrift"], {"skin->below": 1})

    def test_report_diff(self):
        with tempfile.TemporaryDirectory() as d:
            a = os.path.join(d, "a.json")
            b = os.path.join(d, "b.json")
            run_cli(["matrix", "--out", a])
            run_cli(["matrix", "--rules", "3.4.0", "--out", b])
            code, report = run_cli(["compare", "--report-a", a, "--report-b", b])
            self.assertEqual(code, 0)
            self.assertEqual(report["reportKind"], "report-diff")
            # the 0.60 floor of the 3.4.0 preset misses the two 0.45-0.55 expect-mask cases
            self.assertEqual(report["deltaCounts"]["missedCovers"], 2)
            self.assertEqual(report["parity"], "differs")

    def test_compare_rejects_malformed_dump(self):
        path = write_tmp(json.dumps({**R.dump_template(), "score": 7}) + "\n", suffix=".ndjson")
        try:
            code, report = run_cli(["compare", "--dump", path])
        finally:
            os.unlink(path)
        self.assertEqual(code, 1)
        self.assertTrue(report["errors"])


# ---------------------------------------------------------------------------
# CLI: mst and sim
# ---------------------------------------------------------------------------

class MstTest(unittest.TestCase):
    def test_share_range_and_gray(self):
        gray = [(128, 128, 128)] * 144
        self.assertEqual(pe.skin_share(gray, "skin"), -1.0)
        blue = [(30, 60, 160)] * 144
        for rule in ("strict", "fair", "skin32", "skin"):
            s = pe.skin_share(blue, rule)
            self.assertTrue(-1.0 <= s <= 1.0)
            self.assertLess(s, 0.70, f"{rule}: a blue shirt must not pass the 0.70 skin minimum")

    def test_mst_report_structure_and_determinism(self):
        argv = ["mst", "--rules", "skin,skin32", "--reps", "1", "--seed", "5"]
        code1, r1 = run_cli(argv)
        code2, r2 = run_cli(argv)
        self.assertEqual(code1, 0)
        self.assertEqual(json.dumps(r1, sort_keys=True), json.dumps(r2, sort_keys=True))
        for rule in ("skin", "skin32"):
            per = r1["perRule"][rule]
            self.assertEqual(sorted(per["mstDropRateAll"], key=int), [str(i) for i in range(1, 11)])
            for v in per["mstDropRateAll"].values():
                self.assertTrue(0.0 <= v <= 1.0)
            # clearly non-skin boxes are still dropped (not masked) under both rules
            for v in per["nonSkinStillMaskedRate"].values():
                self.assertEqual(v, 0.0)
        self.assertIn("unavailable", r1["evidence"]["recall"])

    def test_unknown_rule_rejected(self):
        code, report = run_cli(["mst", "--rules", "bogus"])
        self.assertEqual(code, 1)
        self.assertTrue(report["errors"])


class SimTest(unittest.TestCase):
    def test_geometry_passes_and_is_deterministic(self):
        code1, r1 = run_cli(["sim", "geometry", "--seed", "7", "--frames", "10"])
        code2, r2 = run_cli(["sim", "geometry", "--seed", "7", "--frames", "10"])
        self.assertEqual(code1, 0)
        self.assertTrue(r1["allPassed"])
        self.assertEqual(json.dumps(r1, sort_keys=True), json.dumps(r2, sort_keys=True))
        self.assertEqual(len(r1["checks"]), 3)

    def test_temporal_pattern_checks(self):
        code, report = run_cli(["sim", "temporal", "--seed", "7", "--trials", "50", "--fps", "5"])
        self.assertEqual(code, 0)
        patterns = {p["pattern"]: p for p in report["patternChecks"]}
        alt = patterns["alternating hit/miss (A,-,A,-)"]
        self.assertIsNone(alt["window1FirstPlateMs"])       # previous frame alone never confirms
        self.assertEqual(alt["window2FirstPlateMs"], 400.0)  # 2 of the last 3 confirms at frame 2
        con = patterns["consecutive hits"]
        self.assertEqual(con["window1FirstPlateMs"], 200.0)
        self.assertEqual(con["window2FirstPlateMs"], 200.0)  # no earlier than window 1
        self.assertEqual(len(report["monteCarlo"]), 10)      # 5 p values x 2 windows

    def test_temporal_deterministic(self):
        _, r1 = run_cli(["sim", "temporal", "--seed", "7", "--trials", "50"])
        _, r2 = run_cli(["sim", "temporal", "--seed", "7", "--trials", "50"])
        self.assertEqual(json.dumps(r1, sort_keys=True), json.dumps(r2, sort_keys=True))


# ---------------------------------------------------------------------------
# CLI: perf (same-phone [PerfMetrics] canary)
# ---------------------------------------------------------------------------

PERF_LINE = ("01-01 12:00:0{n}.000  1234  5678 I SafeFrame: [METRIC] [PerfMetrics] "
             "CPU: 12.5% | RAM: 210MB (Free: 3400MB) | Akku: {watts} ({mv}mV, {ma}mA, {temp}°C) | "
             "FPS: 10/10 | Latency: {lat}ms | Mozgáskihagyás: 4% | Csempe: 2/2 (p90 48ms) | "
             "Termál: {thermal} | Csempe-újra: 30% | Szakasz p50/p90 ms: "
             "Másol 2.1/3.4, Pakol0 4.0/5.2, Pakol1 4.1/5.3, ORT0 {ort0}, ORT1 12.2/15.1, "
             "Utó 1.0/1.5, Overlay 0.5/0.8, UI 0.2/0.3 | Rács: search\n")


def perf_log(latencies, watts="1.23W", mv="3850", ma="420", temp="32.5", thermal="1", ort0="12.0/15.0"):
    return "".join(PERF_LINE.format(n=i, watts=watts, mv=mv, ma=ma, temp=temp, thermal=thermal,
                                    lat=lat, ort0=ort0) for i, lat in enumerate(latencies))


class PerfTest(unittest.TestCase):
    def _logs(self, base_lats, cand_lats, **kw):
        d = tempfile.mkdtemp()
        a = os.path.join(d, "a.log")
        b = os.path.join(d, "b.log")
        with open(a, "w", encoding="utf-8") as f:
            f.write(perf_log(base_lats, **kw))
        with open(b, "w", encoding="utf-8") as f:
            f.write(perf_log(cand_lats, **kw))
        return a, b

    def test_same_phone_comparison(self):
        a, b = self._logs([35.2, 36.0, 35.5], [30.1, 30.5, 30.2])
        try:
            code, report = run_cli(["perf", "--baseline", a, "--candidate", b,
                                    "--device-a", "Pixel-7", "--device-b", "Pixel-7",
                                    "--version-code-a", "105", "--version-code-b", "106"])
        finally:
            os.unlink(a); os.unlink(b)
        self.assertEqual(code, 0)
        self.assertTrue(report["device"]["samePhone"])
        self.assertEqual(report["versionCode"], {"baseline": 105, "candidate": 106})
        lat = report["fields"]["latency_ms"]
        self.assertEqual(lat["verdict"], "improved")
        self.assertLess(lat["deltaPct"], -5.0)
        self.assertTrue(report["evidence"]["phoneMetrics"].startswith("measured-same-phone-canary"))
        self.assertIn("not a fleet claim", report["evidence"]["phoneMetrics"])

    def test_different_devices_are_refused(self):
        a, b = self._logs([35.2], [30.1])
        try:
            code, report = run_cli(["perf", "--baseline", a, "--candidate", b,
                                    "--device-a", "Pixel-7", "--device-b", "Pixel-8"])
        finally:
            os.unlink(a); os.unlink(b)
        self.assertEqual(code, 1)
        self.assertIn("same-phone", report["errors"][0])

    def test_unavailable_sensors_are_never_compared(self):
        # every battery current/power sample is the `?` token: unavailable, not 0
        a, b = self._logs([35.2, 36.0], [30.1, 30.5], watts="?W", ma="?")
        try:
            code, report = run_cli(["perf", "--baseline", a, "--candidate", b,
                                    "--device-a", "P", "--device-b", "P"])
        finally:
            os.unlink(a); os.unlink(b)
        self.assertEqual(code, 0)
        self.assertEqual(report["fields"]["battery_watts"]["verdict"], "unavailable")
        self.assertEqual(report["fields"]["battery_current_ma"]["verdict"], "unavailable")
        self.assertIsNone(report["fields"]["battery_watts"]["delta"])
        self.assertIn("battery_watts", report["unavailableFields"])
        # voltage and temperature are still real and comparable
        self.assertEqual(report["fields"]["battery_voltage_mv"]["verdict"], "parity")

    def test_parity_within_tolerance(self):
        a, b = self._logs([35.2, 36.0], [35.4, 35.8])
        try:
            code, report = run_cli(["perf", "--baseline", a, "--candidate", b,
                                    "--device-a", "P", "--device-b", "P"])
        finally:
            os.unlink(a); os.unlink(b)
        self.assertEqual(report["fields"]["latency_ms"]["verdict"], "parity")
        self.assertEqual(report["regressions"], [])

    def test_regression_gate(self):
        a, b = self._logs([30.1, 30.5], [40.2, 40.8])
        try:
            code, report = run_cli(["perf", "--baseline", a, "--candidate", b,
                                    "--device-a", "P", "--device-b", "P", "--gate-regressions"])
        finally:
            os.unlink(a); os.unlink(b)
        self.assertEqual(code, 1)
        self.assertIn("latency_ms", report["regressions"])

    def test_malformed_perfmetrics_line_is_counted(self):
        a, b = self._logs([35.2], [30.1])
        with open(a, "a", encoding="utf-8") as f:
            f.write("01-01 12:00:09.000  1234  5678 I SafeFrame: [METRIC] [PerfMetrics] "
                    "Akku: 1.23W (3850mV, 420mA) | FPS: 10/10\n")  # known segment, malformed
        try:
            code, report = run_cli(["perf", "--baseline", a, "--candidate", b,
                                    "--device-a", "P", "--device-b", "P"])
        finally:
            os.unlink(a); os.unlink(b)
        self.assertEqual(code, 0)
        self.assertEqual(report["malformedLines"]["baseline"], 1)

    def test_summary_json_input(self):
        d = tempfile.mkdtemp()
        dpc = pe._load_dpc()
        paths = []
        for name, lats in (("sa", [35.2, 36.0]), ("sb", [30.1, 30.5])):
            raw = os.path.join(d, name + ".log")
            with open(raw, "w", encoding="utf-8") as f:
                f.write(perf_log(lats))
            with open(raw, encoding="utf-8") as f:
                samples, malformed, perf_lines = dpc.parse_lines(f.read().splitlines())
            summary = os.path.join(d, name + ".summary.json")
            with open(summary, "w", encoding="utf-8") as f:
                json.dump(dpc.summarize(samples, malformed, perf_lines), f)
            paths.append(summary)
        try:
            code, report = run_cli(["perf", "--baseline", paths[0], "--candidate", paths[1],
                                    "--device-a", "P", "--device-b", "P"])
            self.assertEqual(code, 0)
            self.assertEqual(report["sources"], {"baseline": "summary", "candidate": "summary"})
            self.assertEqual(report["fields"]["latency_ms"]["verdict"], "improved")
        finally:
            for p in paths:
                os.unlink(p)


if __name__ == "__main__":
    unittest.main()
