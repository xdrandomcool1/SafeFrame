#!/usr/bin/env python3
"""Checks for accuracy_diff.py's rule mirror and log replay (no model, no image).

    python tools/eval/test_accuracy_diff.py
"""
import io
import json
import os
import sys
import tempfile
import unittest
from contextlib import redirect_stdout

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import accuracy_diff as ad  # noqa: E402


def cfg(spec="default", **over):
    if not over:
        return ad.load_config(spec)[1]
    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8") as f:
        json.dump(over, f)
    try:
        return ad.load_config(f.name)[1]
    finally:
        os.unlink(f.name)


class ConfigTest(unittest.TestCase):
    def test_clamps_like_detection_tuning(self):
        c = cfg(smallBoxBoost=0.9, minSkin=0.95, tiles=3, confirmWindow=5, maxArea=0.01, skinRule=7)
        self.assertEqual(c["smallBoxBoost"], 0.30)
        self.assertEqual(c["minSkin"], 0.70)
        self.assertEqual(c["tiles"], 2)
        self.assertEqual(c["confirmWindow"], 2)
        self.assertEqual(c["maxArea"], 0.10)
        self.assertEqual(c["skinRule"], 3)

    def test_app_boost_never_for_bare_genitalia_or_anus(self):
        c = cfg(apps={"x": {"4": 0.2, "16": 0.5}})
        self.assertEqual(c["apps"]["x"], {16: 0.30})

    def test_unknown_field_is_refused(self):
        with self.assertRaises(SystemExit):
            cfg(threshold=0.9)

    def test_presets(self):
        self.assertEqual(cfg("default")["minMaskScore"], 0.45)
        self.assertEqual(cfg("3.4.0")["minMaskScore"], 0.60)
        self.assertEqual(cfg("3.3.0")["skinVersion"], "3.2")
        self.assertEqual(cfg("default")["skinVersion"], "3.4")
        old = cfg("3.1.0")
        self.assertTrue(old["coveredClasses"])
        self.assertEqual((old["minSkin"], old["minSkinTorso"], old["minMaskScore"]), (0.20, 0.30, 0.0))


class DecideTest(unittest.TestCase):
    def setUp(self):
        self.c = cfg()

    def test_floor_and_explicit(self):
        self.assertEqual(ad.decide(3, 0.44, 0.05, 0.9, self.c), "below")  # 0.45 floor over 0.32
        self.assertEqual(ad.decide(3, 0.45, 0.05, 0.9, self.c), "mask")   # 0.45 floor met
        self.assertEqual(ad.decide(4, 0.85, 0.0001, 0.0, self.c), "mask")  # explicit >= 0.80, any size/skin

    def test_size_huge_shape_skin(self):
        self.assertEqual(ad.decide(3, 0.50, 0.001, 0.9, self.c), "size")  # small box (< 0.2%) needs 0.55
        self.assertEqual(ad.decide(3, 0.70, 0.40, 0.9, self.c), "huge")
        self.assertEqual(ad.decide(3, 0.70, 0.05, 0.9, self.c, aspect=7), "shape")
        self.assertEqual(ad.decide(3, 0.70, 0.05, 0.9, self.c, aspect=5), "aspect")
        self.assertEqual(ad.decide(3, 0.70, 0.05, 0.5, self.c), "skin")
        self.assertEqual(ad.decide(3, 0.70, 0.05, -1.0, self.c), "mask")  # gray box keeps the mask

    def test_covered_classes(self):
        self.assertEqual(ad.decide(16, 0.9, 0.05, 0.9, self.c), "covered")
        self.assertEqual(ad.decide(16, 0.9, 0.05, 0.9, cfg("3.1.0")), "mask")

    def test_weak(self):
        self.assertTrue(ad.weak(3, 0.55, 0.05, self.c))   # under 0.45 + 0.15
        self.assertFalse(ad.weak(3, 0.65, 0.05, self.c))
        self.assertFalse(ad.weak(14, 0.81, 0.05, self.c))


class LogTest(unittest.TestCase):
    def test_replay_counts_and_never_prints_phone_ids(self):
        lines = [
            {"type": "det", "d": "PHONE-SECRET", "v": "3.3.0", "t": 1, "cls": 3, "s": 0.70, "a": 0.05, "m": True, "k": 0.9},
            {"type": "det", "d": "PHONE-SECRET", "v": "3.3.0", "t": 2, "cls": 13, "s": 0.70, "a": 0.08, "m": True, "k": 0.5},
            {"type": "det", "d": "PHONE-SECRET", "v": "3.3.0", "t": 3, "cls": 2, "s": 0.65, "a": 0.20, "m": False, "why": "wait"},
        ]
        with tempfile.NamedTemporaryFile("w", suffix=".ndjson", delete=False, encoding="utf-8") as f:
            f.write("\n".join(json.dumps(l) for l in lines))
        out = io.StringIO()
        try:
            with redirect_stdout(out):
                ad.log_part([f.name], cfg(), cfg(minSkinTorso=0.40), no_dedup=False)
        finally:
            os.unlink(f.name)
        text = out.getvalue()
        self.assertNotIn("PHONE-SECRET", text)
        self.assertRegex(text, r"BELLY_EXPOSED\s+0\s+1\s+0\s+0\s+1")
        self.assertRegex(text, r"FEMALE_BREAST_EXPOSED\s+1\s+1\s+1\s+0\s+0")
        self.assertIn("wait 1", text)


if __name__ == "__main__":
    unittest.main()
