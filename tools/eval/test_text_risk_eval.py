#!/usr/bin/env python3
"""Unit tests for text_risk_eval.py and text_risk_bench.py (standard library only).

    python3 tools/eval/test_text_risk_eval.py

The last class builds and runs the real Rust engine; it is skipped without cargo.
"""
import argparse
import contextlib
import csv
import io
import json
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import text_risk_bench as b  # noqa: E402
import text_risk_eval as t  # noqa: E402

ROWS = [
    ("A zöld kabátod a tornateremben maradt", "hetkoznapi", "a"),
    ("Kinyírt ez a matekóra teljesen", "csapda", "a"),
    ("Mindenki rajtad röhög, ne gyere holnap", "kockazatos", "b"),
    ("Holnaptol nem beszel veled senki az osztalybol", "kockazatos", "b"),
]


def fake_engine(levels):
    return lambda texts: [{"level": lv, "category": 0 if lv else -1, "scores": [lv, 0, 0, 0]} for lv in levels]


def version(digest):
    return lambda: {"felismero_sha256": digest * 64, "commit": "abc1234"}


class Case(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.root)
        self.data = t.Dataset(self.root, "proba")

    def quiet(self, call, *args, **kwargs):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            call(*args, **kwargs)
        return out.getvalue()

    def write(self, rows, delimiter=";", encoding="utf-8-sig"):
        os.makedirs(self.data.dir, exist_ok=True)
        with open(self.data.sentences_path, "w", encoding=encoding, newline="") as f:
            w = csv.writer(f, delimiter=delimiter)
            w.writerow(("szoveg", "tipus", "iro"))
            w.writerows(rows)

    def label_all(self, *people, labels=("0", "0", "1", "1")):
        ids = [s["id"] for s in self.data.sentences()]
        for person in people:
            self.data.save_labels(person, dict(zip(ids, labels)))

    def measure(self, levels, digest="1", errors=False):
        args = argparse.Namespace(hibak=errors)
        return self.quiet(t.cmd_measure, self.data, args, engine=fake_engine(levels), version=version(digest))


class Reading(Case):
    def test_every_delimiter_reads_the_same(self):
        expected = None
        for delimiter in ";,\t":
            self.write(ROWS, delimiter)
            got = [(s["text"], s["type"], s["writer"]) for s in self.data.sentences()]
            expected = expected or got
            self.assertEqual(got, expected)
        self.assertEqual(expected[2][0], "Mindenki rajtad röhög, ne gyere holnap")

    def test_malformed_rows_are_named_by_line(self):
        self.write([ROWS[0], ("Jó reggelt", "vicces", "a"), ROWS[0], ("x" * 501, "csapda", "a"), ("Hahó", "csapda", "")])
        with self.assertRaises(t.EvalError) as e:
            self.data.sentences()
        for part in ("3. sor", "4. sor: ugyanaz, mint a(z) 2. sor", "5. sor", "6. sor"):
            self.assertIn(part, str(e.exception))

    def test_unquoted_delimiter_and_wrong_encoding_are_refused(self):
        os.makedirs(self.data.dir)
        with open(self.data.sentences_path, "w", encoding="utf-8") as f:
            f.write("szoveg;tipus;iro\nszia; mizu;csapda;a\n")
        with self.assertRaisesRegex(t.EvalError, "túl sok oszlop"):
            self.data.sentences()
        self.write(ROWS, encoding="cp1250")
        with self.assertRaisesRegex(t.EvalError, "UTF-8"):
            self.data.sentences()

    def test_length_limit_counts_utf16_units_like_kotlin(self):
        self.write([("😀" * 250, "csapda", "a")])
        self.assertEqual(len(self.data.sentences()), 1)
        self.write([("😀" * 251, "csapda", "a")])
        with self.assertRaises(t.EvalError):
            self.data.sentences()

    def test_paths_cannot_escape_the_data_folder(self):
        for name in ("../x", "a/b", "", "Ékezet"):
            with self.assertRaises(t.EvalError):
                t.Dataset(self.root, name)


class Labelling(Case):
    def answer(self, person, answers):
        feed = iter(answers)
        return self.quiet(t.cmd_label, self.data, argparse.Namespace(cimkezo=person), ask=lambda _: next(feed))

    def test_labelling_is_blind_and_resumes(self):
        self.write(ROWS)
        shown = self.answer("cs", ["0", "?", "1", "q"])
        self.assertNotIn("kockazatos", shown)
        self.assertNotIn("csapda", shown)
        self.assertEqual(len(self.data.labels("cs")), 2)
        self.assertIn("[1/2]", self.answer("cs", ["0", "0"]))
        self.assertEqual(len(self.data.labels("cs")), 4)

    def test_back_corrects_the_previous_label(self):
        self.write(ROWS[:1])
        self.write(ROWS[:2])
        self.answer("cs", ["1", "v", "0", "0"])
        self.assertEqual(set(self.data.labels("cs").values()), {"0"})

    def test_only_disputed_sentences_go_to_the_decision(self):
        self.write(ROWS)
        self.label_all("cs")
        self.label_all("m", labels=("0", "1", "1", "1"))
        shown = self.answer("dontes", ["0"])
        self.assertIn(ROWS[1][0], shown)
        self.assertNotIn(ROWS[0][0], shown)
        state = t.inspect(self.data)
        self.assertEqual(state["disputed"], [])
        self.assertEqual(sorted(state["final"].values()), ["0", "0", "1", "1"])

    def test_editing_a_sentence_drops_its_labels(self):
        self.write(ROWS)
        self.label_all("cs", "m")
        self.write([("A kék kabátod a tornateremben maradt",) + ROWS[0][1:]] + ROWS[1:])
        self.assertEqual(len(t.inspect(self.data)["short"]), 1)


class Locking(Case):
    def lock(self):
        self.quiet(t.cmd_lock, self.data, None)

    def test_one_person_is_not_enough(self):
        self.write(ROWS)
        self.label_all("cs")
        with self.assertRaisesRegex(t.EvalError, "4 mondatnak nincs két"):
            self.lock()

    def test_sentences_from_the_classifier_tests_are_refused(self):
        self.write(ROWS[:3] + [("Szétküldöm a képeidet, az egész sulinak!", "kockazatos", "b")])
        self.label_all("cs", "m")
        with self.assertRaisesRegex(t.EvalError, r"saját tesztjeiben.*: 5"):
            self.lock()

    def test_lock_holds_no_text_and_blocks_changes(self):
        self.write(ROWS)
        self.label_all("cs", "m")
        self.lock()
        with open(self.data.lock_path, encoding="utf-8") as f:
            content = f.read()
        for row in ROWS:
            self.assertNotIn(row[0], content)
        with self.assertRaisesRegex(t.EvalError, "le van zárva"):
            t.cmd_label(self.data, argparse.Namespace(cimkezo="uj"))
        self.label_all("cs", "m", labels=("0", "0", "1", "0"))
        with self.assertRaisesRegex(t.EvalError, "megváltozott"):
            self.measure((0, 0, 2, 2))

    def test_changing_the_classifier_after_seeing_errors_is_reported(self):
        self.write(ROWS)
        self.label_all("cs", "m")
        self.lock()
        self.assertNotIn("NEM FÜGGETLEN", self.measure((0, 0, 2, 0), "1"))
        self.assertNotIn("NEM FÜGGETLEN", self.measure((0, 0, 2, 2), "2", errors=True))
        self.assertNotIn("NEM FÜGGETLEN", self.measure((0, 0, 2, 2), "2"))
        self.assertIn("NEM FÜGGETLEN", self.measure((0, 0, 2, 2), "3"))
        self.assertEqual(len(self.data.lock()["meresek"]), 4)

    def test_errors_seen_before_locking_count_too(self):
        self.write(ROWS)
        self.label_all("cs", "m")
        self.assertIn("PRÓBAMÉRÉS", self.measure((0, 2, 2, 0), "1", errors=True))
        self.lock()
        self.assertIn("NEM FÜGGETLEN", self.measure((0, 0, 2, 2), "2"))


class Arithmetic(unittest.TestCase):
    def item(self, label, level, category=0, kind="csapda", text="szöveg", writer="a"):
        return {"label": label, "level": level, "category": category if level else -1, "type": kind, "text": text, "writer": writer}

    def test_wilson_matches_published_values(self):
        low, high = t.wilson(81, 263)
        self.assertAlmostEqual(low, 0.2553, places=4)
        self.assertAlmostEqual(high, 0.3662, places=4)
        self.assertAlmostEqual(t.wilson(0, 20)[1], 0.1611, places=4)
        self.assertIsNone(t.wilson(0, 0))

    def test_kappa(self):
        pairs = [("1", "1")] * 20 + [("1", "0")] * 5 + [("0", "1")] * 10 + [("0", "0")] * 15
        self.assertAlmostEqual(t.cohen_kappa(pairs), 0.4)
        self.assertIsNone(t.cohen_kappa([("0", "0")] * 5))

    def test_metrics(self):
        m = t.measure(
            [self.item("1", 3), self.item("1", 1), self.item("2", 2, 0), self.item("4", 2, 3, text="ekezet nelkul")]
            + [self.item("0", 2), self.item("0", 1), self.item("0", 0), self.item("0", 0, kind="hetkoznapi")]
            + [self.item("x", 3)]
        )
        self.assertEqual((m["recall"]["hits"], m["recall"]["n"]), (3, 4))
        self.assertEqual((m["false_alarm"]["hits"], m["false_alarm"]["n"]), (1, 4))
        self.assertAlmostEqual(m["precision_in_set"]["share"], 0.75)
        self.assertAlmostEqual(m["f1_in_set"], 0.75)
        self.assertEqual(m["undecidable"], 1)
        self.assertEqual(m["by_category"]["2"]["warned"]["hits"], 1)
        self.assertEqual(m["by_category"]["2"]["right_category"]["hits"], 0)
        self.assertEqual(m["confusion"]["1"], {"1": 1, "0": 1})
        self.assertEqual(m["harmless_by_type"]["csapda"]["n"], 3)
        self.assertEqual(m["by_accents"]["ékezet nélkül"]["recall"]["n"], 1)

    def test_rare_risk_lowers_precision(self):
        self.assertAlmostEqual(t.precision_at(0.9, 0.05, 0.01), 0.009 / (0.009 + 0.0495))
        self.assertIsNone(t.precision_at(0, 0, 0.01))

    def test_report_survives_missing_groups(self):
        for items in ([self.item("0", 0)], [self.item("3", 2, 2)], [self.item("x", 0)]):
            self.assertIn("Fő eredmény", t.report("p", t.measure(items), [], ["s"]))


class Benchmark(unittest.TestCase):
    def test_set_is_reproducible_balanced_and_unique(self):
        items = b.generate(2000, 7)
        self.assertEqual(items, b.generate(2000, 7))
        self.assertNotEqual(items, b.generate(2000, 8))
        self.assertEqual(len({i["text"] for i in items}), 2000)
        self.assertEqual({k: sum(i["label"] == k for i in items) for k in "01234"},
                         {"0": 1000, "1": 250, "2": 250, "3": 250, "4": 250})
        for i in items:
            self.assertNotRegex(i["text"], r"[{}|#]|  | [,.?!]")

    def test_styles(self):
        rng = b.random.Random(1)
        self.assertEqual(b.restyle("hol vagy, Áron? 3.5", "ékezet és írásjel nélkül", rng), "hol vagy aron 3.5")
        typo = b.restyle("Tornaterem", "elütéssel", rng)
        self.assertNotEqual(typo, "tornaterem")
        self.assertEqual(sorted(typo), sorted("tornaterem"))
        self.assertEqual(b.restyle("anna12@example.com", "elütéssel", rng), "anna12@example.com")

    def item(self, frame, label="0", level=0, hits=()):
        return {"frame": frame, "label": label, "type": "csapda", "direct": "nyílt", "style": "helyesen írt",
                "text": "mondat", "level": level, "category": 0 if level else -1, "hits": list(hits)}

    def test_interval_follows_frames_and_never_claims_certainty(self):
        many = [self.item(f, level=2 if f < 5 else 0) for f in range(10) for _ in range(100)]
        low, high = b.frame_interval(many, b.is_warned)
        self.assertLess(low, 0.3)
        self.assertGreater(high, 0.7)
        clean = [self.item(f) for f in range(10) for _ in range(100)]
        self.assertAlmostEqual(b.frame_interval(clean, b.is_warned)[1], t.wilson(0, 10)[1])

    def test_control_sentences_are_not_benchmark_sentences(self):
        fresh = b.load_fresh()
        self.assertEqual({i["kind"] for i in fresh}, set(b.FRESH_KINDS))
        folded = {t.fold(i["text"]) for i in fresh}
        self.assertEqual(len(folded), len(fresh))
        self.assertFalse(folded & {t.fold(i["text"]) for i in b.generate(2000, 5)})

    def test_every_typo_is_one_mistake_and_spares_the_first_letter(self):
        rng = b.random.Random(3)
        for kind, change in (("swap", 0), ("miss", -1), ("extra", 1), ("near", 0)):
            for _ in range(200):
                text = b.mistype("holnap megverlek", kind, rng)
                if text is None:
                    continue
                self.assertEqual(len(text), len("holnap megverlek") + change, text)
                self.assertNotEqual(text, "holnap megverlek")
                self.assertEqual([w[0] for w in text.split()], ["h", "m"], text)

    def test_only_rules_of_the_winning_category_are_blamed(self):
        blamed = {"kind": "phrase", "rule": "fogd be", "index": 0, "word": "", "with": "", "category": 0, "weight": 2}
        other = dict(blamed, rule="masik", category=3, weight=1)
        rules = b.rule_statistics([self.item(1, level=2, hits=[blamed, other]), self.item(2, "1", 2, [blamed])])
        self.assertEqual({n: (r["wrong"], r["right"]) for n, r in rules.items()}, {"kifejezés „fogd be”": (1, 1)})
        text = b.explain(self.item(1, level=2, hits=[blamed, other]))
        self.assertIn("+2 pont  kifejezés „fogd be”", text)
        self.assertIn("nem ez döntött", text)


@unittest.skipUnless(shutil.which("cargo"), "no cargo")
class RealEngine(unittest.TestCase):
    def test_hits_add_up_to_the_scores(self):
        with contextlib.redirect_stderr(io.StringIO()):
            results = t.run_engine([i["text"] for i in b.generate(3000, 3)], trace=True)
        kinds = set()
        for r in results:
            totals = [0, 0, 0, 0]
            for h in r["hits"]:
                totals[h["category"]] += h["weight"]
                kinds.add(h["kind"])
                if h["kind"] == "co_occurrence":
                    self.assertLess(h["index"], len(b.PAIR_RULES))
            self.assertEqual(totals, r["scores"])
        self.assertLessEqual({"phrase", "stem", "pattern", "co_occurrence", "insult"}, kinds)

    def test_labels_line_up_with_the_engine_categories(self):
        with open(t.KNOWN_SOURCES[0], encoding="utf-8") as f:
            vectors = json.load(f)
        names = {"BULLYING": "1", "GROOMING": "2", "PERSONAL_DATA": "3", "SELF_HARM": "4"}
        texts = [c["text"] for c in vectors["risk"]] + vectors["noNudge"]
        with contextlib.redirect_stderr(io.StringIO()):
            results = t.run_engine(texts)
        for case, r in zip(vectors["risk"], results):
            self.assertEqual(str(r["category"] + 1), names[case["category"]], case["text"])
        for text, r in zip(vectors["noNudge"], results[len(vectors["risk"]):]):
            self.assertLess(r["level"], t.NUDGE_LEVEL, text)


if __name__ == "__main__":
    unittest.main()
