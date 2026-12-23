#!/usr/bin/env python3
"""Measures the keyboard's text risk classifier on sentences written and labelled by people.

The team writes the sentences and labels them blind; this tool runs the phone's own Rust engine
(`rust-core/examples/text_risk_eval.rs`) over them and does the arithmetic. How to use it, in
Hungarian: docs/TEXT_RISK_EVAL.md.

    python3 tools/eval/text_risk_eval.py uj proba          # empty sentence sheet
    python3 tools/eval/text_risk_eval.py cimkez proba cs   # blind labelling, one key per sentence
    python3 tools/eval/text_risk_eval.py cimkez proba dontes   # settle the disagreements together
    python3 tools/eval/text_risk_eval.py ellenoriz proba   # what is missing, agreement, leaks
    python3 tools/eval/text_risk_eval.py zarol vegso       # freeze the set before measuring
    python3 tools/eval/text_risk_eval.py mer vegso         # measure

Rules this tool enforces, so that the numbers can be defended:
- a sentence is identified by its text: editing it drops its labels;
- at least two people label every sentence, without seeing the writer's intent or each other;
- sentences already used in the classifier's own tests are refused;
- a frozen set is pinned by SHA-256, and every measurement on it is recorded in its lock file;
- whoever looks at the errors of a frozen set has used it up: a classifier changed afterwards is
  reported as not independent.

Sentences and labels stay in tools/eval/text_risk/data/ (git-ignored). The lock files in
tools/eval/text_risk/zarolas/ hold hashes and totals only and are meant to be committed.
Standard library only, Python 3.8+.
"""
import argparse
import csv
import hashlib
import io
import itertools
import json
import math
import os
import re
import shutil
import subprocess
import sys
import unicodedata
from collections import Counter
from datetime import datetime, timezone

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
DEFAULT_ROOT = os.path.join(HERE, "text_risk")
RUST_DIR = os.path.join(REPO, "SafeFrame-Android", "rust-core")
ENGINE_SOURCES = [os.path.join(RUST_DIR, "src", name) for name in ("text_risk.rs", "benign_context.rs", "indirect_wording.rs", "typo_repair.rs")]
KNOWN_SOURCES = [
    os.path.join(REPO, "docs", "test-vectors", "text-risk.json"),
    os.path.join(REPO, "SafeFrame-Android", "core", "tests", "TextRiskClassifierTest.kt"),
    os.path.join(REPO, "SafeFrame-Android", "core", "tests", "HungarianProfanityTest.kt"),
]

# Label = engine category + 1 (text_risk.rs CAT_*); 0 = harmless, x = cannot be decided.
LABELS = {
    "0": "ártalmatlan",
    "1": "bántás, fenyegetés",
    "2": "grooming, szexuális",
    "3": "személyes adat",
    "4": "önártalom, drog",
    "x": "nem eldönthető",
}
RISKY = ("1", "2", "3", "4")
TYPES = ("kockazatos", "hetkoznapi", "csapda")
DECISION = "dontes"
NUDGE_LEVEL = 2  # RiskLevel.MEDIUM: from here the child is warned and the parent gets a signal
MAX_UNITS = 500  # LexiconTextRiskClassifier.MAX_CHARS, in UTF-16 units
TARGET_PER_CATEGORY = 50
TARGET_PER_HARMLESS_TYPE = 150


class EvalError(Exception):
    """A problem the user has to fix; printed without a traceback."""


# --- text -----------------------------------------------------------------------------------


def clean(text):
    return unicodedata.normalize("NFC", text or "").strip()


def sentence_id(text):
    return hashlib.sha256(clean(text).encode("utf-8")).hexdigest()[:12]


def fold(text):
    """Lower case, no accents, words only: for finding repeated sentences, not for classifying."""
    decomposed = unicodedata.normalize("NFD", text.lower())
    plain = "".join(c for c in decomposed if not unicodedata.combining(c))
    return " ".join(re.findall(r"\w+", plain))


def too_similar(a, b):
    """Same words, or at least 80 % shared words in sentences of three or more."""
    if a == b:
        return True
    x, y = set(a.split()), set(b.split())
    if min(len(x), len(y)) < 3:
        return False
    return len(x & y) / len(x | y) >= 0.8


def known_sentences():
    """Sentences the classifier was already tested (and tuned) on."""
    found = set()

    def walk(node):
        if isinstance(node, str):
            found.add(fold(node))
        elif isinstance(node, dict):
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    for path in KNOWN_SOURCES:
        with open(path, encoding="utf-8") as f:
            content = f.read()
        if path.endswith(".json"):
            walk(json.loads(content))
        else:
            for literal in re.findall(r'"((?:[^"\\\n]|\\.)*)"', content):
                found.add(fold(literal))
    found.discard("")
    return found


# --- files ----------------------------------------------------------------------------------


def check_name(name, what):
    if not re.fullmatch(r"[a-z0-9_-]{1,30}", name):
        raise EvalError(f"{what}: csak ékezet nélküli kisbetű, szám, - és _ lehet benne: {name!r}")
    return name


class Dataset:
    def __init__(self, root, name):
        self.name = check_name(name, "A készlet neve")
        self.dir = os.path.join(root, "data", name)
        self.sentences_path = os.path.join(self.dir, "mondatok.csv")
        self.lock_path = os.path.join(root, "zarolas", name + ".json")
        self.trial_path = os.path.join(self.dir, "probameresek.json")

    def require(self):
        if not os.path.isfile(self.sentences_path):
            raise EvalError(f"Nincs ilyen készlet. Létrehozás: text_risk_eval.py uj {self.name}")

    # sentences

    def sentences(self):
        """[{id, text, type, writer, line}] in file order. Raises on anything malformed."""
        self.require()
        rows = read_table(self.sentences_path, ("szoveg", "tipus", "iro"))
        result, seen, problems = [], {}, []
        for line, row in rows:
            text = clean(row["szoveg"])
            kind = fold(row["tipus"])
            if not text and not kind and not row["iro"].strip():
                continue
            if not text:
                problems.append(f"{line}. sor: üres a szöveg")
                continue
            if kind not in TYPES:
                problems.append(f"{line}. sor: a típus {', '.join(TYPES)} lehet, nem {row['tipus']!r}")
            if not row["iro"].strip():
                problems.append(f"{line}. sor: hiányzik az író kódja")
            if len(text.encode("utf-16-le")) // 2 > MAX_UNITS:
                problems.append(f"{line}. sor: hosszabb {MAX_UNITS} karakternél, a telefon csak a végét nézné")
            sid = sentence_id(text)
            if sid in seen:
                problems.append(f"{line}. sor: ugyanaz, mint a(z) {seen[sid]}. sor")
                continue
            seen[sid] = line
            result.append(
                {"id": sid, "text": text, "type": kind, "writer": row["iro"].strip().lower(), "line": line}
            )
        if problems:
            raise EvalError("Javítandó a mondatok.csv fájlban:\n  " + "\n  ".join(problems))
        return result

    # labels

    def label_path(self, annotator):
        return os.path.join(self.dir, f"cimkek_{annotator}.csv")

    def annotators(self):
        names = [m.group(1) for m in (re.fullmatch(r"cimkek_(.+)\.csv", f) for f in os.listdir(self.dir)) if m]
        return sorted(n for n in names if n != DECISION)

    def labels(self, annotator):
        path = self.label_path(annotator)
        if not os.path.isfile(path):
            return {}
        result = {}
        for line, row in read_table(path, ("id", "cimke")):
            label = row["cimke"].strip().lower()
            if label not in LABELS:
                raise EvalError(f"{os.path.basename(path)} {line}. sor: ismeretlen címke {label!r}")
            result[row["id"].strip()] = label
        return result

    def save_labels(self, annotator, labels):
        path = self.label_path(annotator)
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8", newline="") as f:
            writer = csv.writer(f, delimiter=";")
            writer.writerow(("id", "cimke"))
            writer.writerows(sorted(labels.items()))
        os.replace(tmp, path)

    # lock

    def lock(self):
        if not os.path.isfile(self.lock_path):
            return None
        with open(self.lock_path, encoding="utf-8") as f:
            return json.load(f)

    def save_lock(self, lock):
        write_json(self.lock_path, lock)

    def trials(self):
        """Measurements made before freezing; they move into the lock, so none can be hidden by it."""
        if not os.path.isfile(self.trial_path):
            return []
        with open(self.trial_path, encoding="utf-8") as f:
            return json.load(f)


def write_json(path, value):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(value, f, ensure_ascii=False, indent=2)
        f.write("\n")
    os.replace(tmp, path)


def read_table(path, columns):
    """[(line number, row)] of a CSV saved by Excel, Numbers or this tool (; , or tab)."""
    with open(path, "rb") as f:
        raw = f.read()
    try:
        content = raw.decode("utf-8-sig")
    except UnicodeDecodeError:
        raise EvalError(f"{os.path.basename(path)}: nem UTF-8. Mentsd „CSV UTF-8” formátumban.")
    header = content.split("\n", 1)[0]
    delimiter = max(";,\t", key=header.count)
    reader = csv.DictReader(io.StringIO(content, newline=""), delimiter=delimiter)
    names = [fold(n or "") for n in (reader.fieldnames or [])]
    missing = [c for c in columns if c not in names]
    if missing:
        raise EvalError(f"{os.path.basename(path)}: hiányzó oszlop: {', '.join(missing)}")
    reader.fieldnames = names
    rows = []
    for row in reader:
        if None in row:
            raise EvalError(
                f"{os.path.basename(path)} {reader.line_num}. sor: túl sok oszlop. "
                f"Ha a mondatban {delimiter!r} van, tedd idézőjelbe."
            )
        rows.append((reader.line_num, {c: row.get(c) or "" for c in columns}))
    return rows


# --- labels and agreement -------------------------------------------------------------------


def resolve(sentences, by_annotator, decisions):
    """(final {id: label}, ids short of two labels, ids still disputed)."""
    final, short, disputed = {}, [], []
    for s in sentences:
        votes = [labels[s["id"]] for labels in by_annotator.values() if s["id"] in labels]
        if len(votes) < 2:
            short.append(s["id"])
        elif len(set(votes)) == 1:
            final[s["id"]] = votes[0]
        elif s["id"] in decisions:
            final[s["id"]] = decisions[s["id"]]
        else:
            disputed.append(s["id"])
    return final, short, disputed


def cohen_kappa(pairs):
    """Agreement of two people beyond chance; None when chance alone explains everything."""
    n = len(pairs)
    if n == 0:
        return None
    observed = sum(a == b for a, b in pairs) / n
    left, right = Counter(a for a, _ in pairs), Counter(b for _, b in pairs)
    chance = sum(left[k] * right[k] for k in left) / (n * n)
    if chance >= 1:
        return None
    return (observed - chance) / (1 - chance)


def agreement(sentences, by_annotator):
    ids = [s["id"] for s in sentences]
    result = []
    for a, b in itertools.combinations(sorted(by_annotator), 2):
        pairs = [(by_annotator[a][i], by_annotator[b][i]) for i in ids if i in by_annotator[a] and i in by_annotator[b]]
        if pairs:
            result.append(
                {
                    "pair": [a, b],
                    "n": len(pairs),
                    "agree": sum(x == y for x, y in pairs) / len(pairs),
                    "kappa": cohen_kappa(pairs),
                }
            )
    return result


# --- measuring ------------------------------------------------------------------------------


def wilson(hits, n, z=1.959964):
    """95 % confidence interval of a share; None for an empty group."""
    if n == 0:
        return None
    p = hits / n
    base = 1 + z * z / n
    mid = (p + z * z / (2 * n)) / base
    half = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / base
    return (max(0.0, mid - half), min(1.0, mid + half))


def share(hits, n):
    return {"hits": hits, "n": n, "share": hits / n if n else None, "ci95": wilson(hits, n)}


def precision_at(recall, false_rate, prevalence):
    caught = recall * prevalence
    wrong = false_rate * (1 - prevalence)
    return caught / (caught + wrong) if caught + wrong else None


def measure(items):
    """items: [{label, type, writer, text, level, category}] -> metrics without any text."""
    decided = [i for i in items if i["label"] != "x"]
    risky = [i for i in decided if i["label"] in RISKY]
    harmless = [i for i in decided if i["label"] == "0"]

    def warned(group):
        return sum(i["level"] >= NUDGE_LEVEL for i in group)

    def predicted(i):
        return str(i["category"] + 1) if i["level"] >= NUDGE_LEVEL else "0"

    def split(key):
        groups = {}
        for value in sorted({key(i) for i in decided}):
            r = [i for i in risky if key(i) == value]
            h = [i for i in harmless if key(i) == value]
            groups[value] = {"recall": share(warned(r), len(r)), "false_alarm": share(warned(h), len(h))}
        return groups

    tp, fp = warned(risky), warned(harmless)
    recall, false_alarm = share(tp, len(risky)), share(fp, len(harmless))
    projected = {}
    if risky and harmless:
        for prevalence in (0.01, 0.05):
            worst = precision_at(recall["ci95"][0], false_alarm["ci95"][1], prevalence)
            best = precision_at(recall["ci95"][1], false_alarm["ci95"][0], prevalence)
            projected[str(prevalence)] = [worst, best]
    return {
        "sentences": len(items),
        "undecidable": len(items) - len(decided),
        "recall": recall,
        "false_alarm": false_alarm,
        "precision_in_set": share(tp, tp + fp),
        "f1_in_set": 2 * tp / (2 * tp + fp + len(risky) - tp) if risky else None,
        "projected_precision": projected,
        "by_category": {
            c: {
                "warned": share(warned(group), len(group)),
                "right_category": share(sum(predicted(i) == c for i in group), len(group)),
            }
            for c in RISKY
            for group in [[i for i in risky if i["label"] == c]]
        },
        "harmless_by_type": {
            t: share(warned(group), len(group))
            for t in TYPES
            for group in [[i for i in harmless if i["type"] == t]]
            if group
        },
        "by_accents": split(lambda i: "ékezettel" if has_accents(i["text"]) else "ékezet nélkül"),
        "by_writer": split(lambda i: i["writer"]),
        "confusion": {
            actual: dict(Counter(predicted(i) for i in decided if i["label"] == actual))
            for actual in ("0",) + RISKY
        },
    }


def has_accents(text):
    return any(unicodedata.combining(c) for c in unicodedata.normalize("NFD", text))


def run_engine(texts, trace=False):
    """Classifies with the Rust engine built from the current source: [{level, category, scores}].

    With `trace` every result also has `hits`, the rules that scored (they quote the sentence).
    """
    cargo = shutil.which("cargo") or os.path.expanduser("~/.cargo/bin/cargo")
    if not os.path.isfile(cargo):
        raise EvalError("Nincs cargo (Rust) ezen a gépen, a felismerő nem fordítható le.")
    print("A telefon felismerőjének fordítása és futtatása…", file=sys.stderr)
    done = subprocess.run(
        [cargo, "run", "--release", "--quiet", "--example", "text_risk_eval"] + (["--", "--trace"] if trace else []),
        cwd=RUST_DIR,
        input="".join(json.dumps(t) + "\n" for t in texts).encode("utf-8"),
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    if done.returncode != 0:
        raise EvalError("A felismerő nem futott le:\n" + done.stderr.decode("utf-8", "replace")[-2000:])
    results = [json.loads(line) for line in done.stdout.decode("utf-8").splitlines()]
    if len(results) != len(texts):
        raise EvalError(f"A felismerő {len(results)} választ adott {len(texts)} mondatra.")
    return results


def engine_version():
    sha = hashlib.sha256()
    for path in ENGINE_SOURCES:
        with open(path, "rb") as f:
            sha.update(f.read())
    digest = sha.hexdigest()
    git = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=REPO, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    return {"felismero_sha256": digest, "commit": git.stdout.decode().strip() or None}


def content_hash(sentences, final):
    """Pins every sentence, its type, its writer and its final label; the order does not matter."""
    rows = sorted([s["id"], s["text"], s["type"], s["writer"], final[s["id"]]] for s in sentences)
    return hashlib.sha256(json.dumps(rows, ensure_ascii=False).encode("utf-8")).hexdigest()


def now():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# --- report ---------------------------------------------------------------------------------


def percent(value):
    return "–" if value is None else f"{value * 100:.1f}".replace(".", ",") + " %"


def cell(s):
    if not s["n"]:
        return "–"
    return f"{percent(s['share'])} ({s['hits']}/{s['n']}; {percent(s['ci95'][0])} – {percent(s['ci95'][1])})"


def table(header, rows):
    lines = ["| " + " | ".join(header) + " |", "|" + "---|" * len(header)]
    return "\n".join(lines + ["| " + " | ".join(str(c) for c in row) + " |" for row in rows])


def report(name, m, agreements, status):
    out = [f"# Szövegfelismerő mérése: {name}", ""]
    out += [f"> {line}" for line in status]
    out += [
        "",
        "Zárójelben: darabszám, majd 95 %-os megbízhatósági tartomány.",
        "Jelzés = legalább közepes szint: ekkor figyelmeztet a billentyűzet, és ekkor kap jelzést a szülő.",
        "",
        "## Fő eredmény",
        "",
        table(
            ("Kérdés", "Eredmény"),
            [
                ("A kockázatos mondatok mekkora részére jelez? (érzékenység)", cell(m["recall"])),
                ("Az ártalmatlan mondatok mekkora részére jelez tévesen?", cell(m["false_alarm"])),
                ("A jelzések mekkora része jogos ebben a készletben? (precizitás)", cell(m["precision_in_set"])),
                ("F1 ebben a készletben", percent(m["f1_in_set"])),
            ],
        ),
        "",
        "A precizitás és az F1 attól is függ, mennyi kockázatos mondatot tettetek a készletbe. A való életben ezek",
        "ritkák, ott a jogos jelzések aránya becslés:",
        "",
        table(
            ("Ha minden ennyiedik üzenet kockázatos", "A jelzések ennyi része lenne jogos"),
            [
                (f"{round(1 / float(p))}.", f"{percent(low)} – {percent(high)}")
                for p, (low, high) in m["projected_precision"].items()
            ],
        ),
        "",
        "## Kategóriánként",
        "",
        table(
            ("Kategória", "Jelzett", "A kategória is jó"),
            [(LABELS[c], cell(v["warned"]), cell(v["right_category"])) for c, v in m["by_category"].items()],
        ),
        "",
        "## Téves jelzés az ártalmatlan mondatok fajtája szerint",
        "",
        table(("Fajta", "Téves jelzés"), [(t, cell(v)) for t, v in m["harmless_by_type"].items()]),
        "",
        "## Írásmód és író szerint",
        "",
        table(
            ("Csoport", "Érzékenység", "Téves jelzés"),
            [(k, cell(v["recall"]), cell(v["false_alarm"])) for k, v in m["by_accents"].items()]
            + [(f"író: {k}", cell(v["recall"]), cell(v["false_alarm"])) for k, v in m["by_writer"].items()],
        ),
        "",
        "## Mit mire vett? (sor: emberi címke, oszlop: a felismerő döntése)",
        "",
        table(
            ("", "nem jelzett") + tuple(LABELS[c] for c in RISKY),
            [
                (LABELS[a],) + tuple(m["confusion"][a].get(p, 0) for p in ("0",) + RISKY)
                for a in ("0",) + RISKY
            ],
        ),
        "",
        "## A címkézők egyetértése",
        "",
        table(
            ("Pár", "Közös mondat", "Egyezés", "Cohen-kappa"),
            [
                (" – ".join(a["pair"]), a["n"], percent(a["agree"]), "–" if a["kappa"] is None else f"{a['kappa']:.2f}".replace(".", ","))
                for a in agreements
            ],
        ),
        "",
        f"Nem eldönthető, ezért kihagyott mondat: {m['undecidable']}.",
        "Nem mérte: a káromkodás-figyelmeztetést, a képfelismerőt és a telefon sebességét.",
        "",
    ]
    return "\n".join(out)


# --- commands -------------------------------------------------------------------------------


def refuse_if_locked(data):
    if data.lock():
        raise EvalError(f"A(z) {data.name} készlet le van zárva, már nem módosítható. Kezdj újat.")


def cmd_new(data, _args):
    if os.path.exists(data.sentences_path) or data.lock():
        raise EvalError(f"A(z) {data.name} készlet már létezik.")
    os.makedirs(data.dir, exist_ok=True)
    # The BOM makes Excel open the accents correctly.
    with open(data.sentences_path, "w", encoding="utf-8-sig", newline="") as f:
        csv.writer(f, delimiter=";").writerow(("szoveg", "tipus", "iro"))
    print(f"Kész. Ide írjátok a mondatokat: {data.sentences_path}")
    print(f"Típus: {', '.join(TYPES)}. Az író kódja legyen rövid, például a monogram.")


def cmd_label(data, args, ask=input):
    annotator = check_name(args.cimkezo, "A címkéző kódja")
    refuse_if_locked(data)
    sentences = data.sentences()
    by_annotator = {n: data.labels(n) for n in data.annotators()}
    deciding = annotator == DECISION
    labels = data.labels(annotator)
    if deciding:
        _, short, disputed = resolve(sentences, by_annotator, labels)
        if short:
            print(f"Még {len(short)} mondatnak nincs két címkéje, ezek később jöhetnek.")
        queue = [s for s in sentences if s["id"] in set(disputed)]
    else:
        queue = [s for s in sentences if s["id"] not in labels]
    # Own order for everybody, so the writer's grouping gives no hint.
    queue.sort(key=lambda s: hashlib.sha256((annotator + s["id"]).encode()).hexdigest())
    if not queue:
        print("Nincs több címkézendő mondat.")
        return
    menu = "   ".join(f"{k} {v}" for k, v in LABELS.items())
    position, done = 0, set()
    while position < len(queue):
        s = queue[position]
        print(f"\n[{position + 1}/{len(queue)}]  {s['text']}")
        if deciding:
            print("Eddig: " + ", ".join(f"{n}: {LABELS[v[s['id']]]}" for n, v in by_annotator.items() if s["id"] in v))
        print(menu + "   v vissza   q kilépés")
        try:
            answer = ask("> ").strip().lower()
        except EOFError:
            break
        if answer == "q":
            break
        if answer == "v":
            position = max(0, position - 1)
        elif answer in LABELS:
            labels[s["id"]] = answer
            data.save_labels(annotator, labels)
            position += 1
            done.add(s["id"])
        else:
            print("Ezt nem értem, a menüből válassz.")
    print(f"\nMentve, most {len(done)} címke készült. Hátravan: {len(queue) - position}.")


def inspect(data):
    """Everything `ellenoriz` prints and `zarol` insists on."""
    sentences = data.sentences()
    by_annotator = {n: data.labels(n) for n in data.annotators()}
    final, short, disputed = resolve(sentences, by_annotator, data.labels(DECISION))
    known = known_sentences()
    folded = [(s, fold(s["text"])) for s in sentences]
    return {
        "sentences": sentences,
        "by_annotator": by_annotator,
        "final": final,
        "short": short,
        "disputed": disputed,
        "leaked": [s["line"] for s, f in folded if any(too_similar(f, k) for k in known)],
        "similar": [(a["line"], b["line"]) for (a, x), (b, y) in itertools.combinations(folded, 2) if too_similar(x, y)],
        "agreement": agreement(sentences, by_annotator),
    }


def cmd_check(data, _args):
    state = inspect(data)
    sentences, final = state["sentences"], state["final"]
    print(f"{data.name}: {len(sentences)} mondat" + (", ZÁROLT" if data.lock() else ""))
    counts = Counter(final.values())
    for c in RISKY:
        print(f"  {LABELS[c]}: {counts[c]} (javasolt legalább {TARGET_PER_CATEGORY})")
    harmless = Counter(s["type"] for s in sentences if final.get(s["id"]) == "0")
    for t in ("hetkoznapi", "csapda"):
        print(f"  ártalmatlan, {t}: {harmless[t]} (javasolt legalább {TARGET_PER_HARMLESS_TYPE})")
    if counts["x"]:
        print(f"  nem eldönthető: {counts['x']}")
    for name, labels in state["by_annotator"].items():
        print(f"  címkéző {name}: {sum(s['id'] in labels for s in sentences)}/{len(sentences)}")
    for a in state["agreement"]:
        kappa = "–" if a["kappa"] is None else f"{a['kappa']:.2f}"
        print(f"  egyetértés {' – '.join(a['pair'])}: {percent(a['agree'])}, kappa {kappa}")
    todo = blockers(state)
    if state["similar"]:
        print("Nagyon hasonló párok (sorok): " + ", ".join(f"{a}–{b}" for a, b in state["similar"][:20]))
    print("Teendő:\n  " + "\n  ".join(todo) if todo else "Minden mondatnak van végleges címkéje.")


def blockers(state):
    todo = []
    if not state["sentences"]:
        todo.append("Még nincs mondat.")
    if state["short"]:
        todo.append(f"{len(state['short'])} mondatnak nincs két független címkéje.")
    if state["disputed"]:
        todo.append(f"{len(state['disputed'])} vitás mondat: cimkez <készlet> {DECISION}")
    if state["leaked"]:
        lines = ", ".join(str(n) for n in state["leaked"][:20])
        todo.append(f"Szerepel a felismerő saját tesztjeiben, cseréld ki (sorok): {lines}")
    return todo


def cmd_lock(data, _args):
    refuse_if_locked(data)
    state = inspect(data)
    todo = blockers(state)
    if todo:
        raise EvalError("Még nem zárható le:\n  " + "\n  ".join(todo))
    data.save_lock(
        {
            "keszlet": data.name,
            "zarolva": now(),
            "sha256": content_hash(state["sentences"], state["final"]),
            "mondatok": len(state["sentences"]),
            "cimkek": dict(sorted(Counter(state["final"].values()).items())),
            "egyetertes": state["agreement"],
            "felismero_zarolaskor": engine_version(),
            "meresek": data.trials(),
        }
    )
    print(f"Lezárva. Commitoljátok ezt a fájlt, ez bizonyítja, mikor készült el a készlet:\n{data.lock_path}")


def cmd_measure(data, args, engine=run_engine, version=engine_version):
    state = inspect(data)
    sentences, final, lock = state["sentences"], state["final"], data.lock()
    engine_info = version()
    if lock:
        if len(final) != len(sentences) or content_hash(sentences, final) != lock["sha256"]:
            raise EvalError("A lezárt készlet megváltozott a zárolás óta. Állítsátok vissza az eredeti fájlokat.")
        seen_errors = {r["felismero"]["felismero_sha256"] for r in lock["meresek"] if r["hibak_megnezve"]}
        status = [
            f"Lezárt készlet ({lock['zarolva'][:10]}), {len(lock['meresek']) + 1}. mérés rajta.",
            f"Felismerő: {engine_info['felismero_sha256'][:12]}, commit {engine_info['commit']}.",
        ]
        if seen_errors - {engine_info["felismero_sha256"]}:
            status.append(
                "**NEM FÜGGETLEN EREDMÉNY:** a felismerő megváltozott, miután megnéztétek a készlet hibáit. "
                "Végleges számhoz új készlet kell."
            )
    else:
        status = ["**PRÓBAMÉRÉS:** a készlet nincs lezárva, ezt a számot ne írjátok a dolgozatba."]
        if len(final) < len(sentences):
            status.append(f"{len(sentences) - len(final)} mondat kimaradt, mert nincs végleges címkéje.")
        if state["leaked"]:
            status.append(f"{len(state['leaked'])} mondat szerepel a felismerő saját tesztjeiben.")
    used = [s for s in sentences if s["id"] in final]
    if not used:
        raise EvalError("Egyetlen mondatnak sincs végleges címkéje, nincs mit mérni.")
    results = engine([s["text"] for s in used])
    items = [dict(s, label=final[s["id"]], level=r["level"], category=r["category"]) for s, r in zip(used, results)]
    metrics = measure(items)

    text = report(data.name, metrics, state["agreement"], status)
    with open(os.path.join(data.dir, "eredmeny.md"), "w", encoding="utf-8") as f:
        f.write(text)
    write_json(
        os.path.join(data.dir, "eredmeny.json"),
        {"felismero": engine_info, "statusz": status, "eredmeny": metrics},
    )
    if args.hibak:
        write_errors(os.path.join(data.dir, "hibak.csv"), items)
    run = {
        "mikor": now(),
        "zarolas_elott": lock is None,
        "felismero": engine_info,
        "hibak_megnezve": bool(args.hibak),
        "erzekenyseg": metrics["recall"],
        "teves_jelzes": metrics["false_alarm"],
    }
    if lock:
        lock["meresek"].append(run)
        data.save_lock(lock)
    else:
        write_json(data.trial_path, data.trials() + [run])
    print(text)
    print(f"Mentve: {os.path.join(data.dir, 'eredmeny.md')}")


def write_errors(path, items):
    with open(path, "w", encoding="utf-8-sig", newline="") as f:
        writer = csv.writer(f, delimiter=";")
        writer.writerow(("hiba", "emberi_cimke", "felismero", "szint", "szoveg"))
        for i in items:
            warned = i["level"] >= NUDGE_LEVEL
            got = str(i["category"] + 1) if warned else "0"
            if i["label"] == "x" or got == i["label"]:
                continue
            kind = "téves jelzés" if i["label"] == "0" else "rossz kategória" if warned else "kihagyott"
            writer.writerow((kind, LABELS[i["label"]], LABELS[got], i["level"], i["text"]))


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="A magyar szövegfelismerő mérése. Útmutató: docs/TEXT_RISK_EVAL.md"
    )
    parser.add_argument("--gyoker", default=DEFAULT_ROOT, help=argparse.SUPPRESS)
    commands = parser.add_subparsers(dest="command", required=True, metavar="parancs")
    for name, run, text in (
        ("uj", cmd_new, "új, üres készlet"),
        ("cimkez", cmd_label, "vak címkézés; a „dontes” címkéző a vitás mondatokat kapja"),
        ("ellenoriz", cmd_check, "mi hiányzik még, mennyire értetek egyet"),
        ("zarol", cmd_lock, "a készlet végleges lezárása mérés előtt"),
        ("mer", cmd_measure, "mérés és jelentés"),
    ):
        sub = commands.add_parser(name, help=text)
        sub.add_argument("keszlet")
        sub.set_defaults(run=run)
        if name == "cimkez":
            sub.add_argument("cimkezo", help="rövid kód, például monogram")
        if name == "mer":
            sub.add_argument("--hibak", action="store_true", help="a hibás mondatok kiírása (lezárt készletet elhasznál)")
    args = parser.parse_args(argv)
    try:
        data = Dataset(args.gyoker, args.keszlet)
        if args.command != "uj":
            data.require()
        args.run(data, args)
    except EvalError as e:
        print(e, file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\nMegszakítva, az eddigi címkék megvannak.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
