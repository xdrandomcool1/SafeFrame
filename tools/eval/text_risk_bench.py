#!/usr/bin/env python3
"""Large generated benchmark of the text risk classifier, with a log of why it decided what it did.

    python3 tools/eval/text_risk_bench.py                      # 10 000 sentences, about a minute
    python3 tools/eval/text_risk_bench.py --mondat "Megöllek CS-ben"   # explain one sentence
    python3 tools/eval/text_risk_bench.py --friss              # sentences written before the idea rules
    python3 tools/eval/text_risk_bench.py --elutes             # the same with one mistyped word each

The sentences come from tools/eval/text_risk_bench_frames.txt: frames with interchangeable parts,
expanded with a fixed seed, so every run measures the same set. The phone's own Rust engine
classifies them (see text_risk_eval.py) and reports each rule that scored.

Read the result for what it is: the frames were written by an AI assistant that had seen the
lexicon, for development. Sentences from one frame resemble each other, so the 95 % intervals are
bootstrapped over frames, not over sentences. A number for a paper needs the team's own frozen set
(docs/TEXT_RISK_EVAL.md).

Output, in the git-ignored runs/text-risk-bench/: eredmeny.md, eredmeny.json, mondatok.csv,
naplo.jsonl (every sentence with its rules), teves_jelzesek.txt and kihagyott.txt (readable).
"""
import argparse
import csv
import hashlib
import json
import os
import random
import re
import sys
from collections import Counter, defaultdict
from itertools import product

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import text_risk_eval as t  # noqa: E402

FRAMES = os.path.join(t.HERE, "text_risk_bench_frames.txt")
FRESH = os.path.join(t.HERE, "text_risk_bench_fresh.txt")
FRESH_KINDS = {"t": "1. kör: ismert téma, más szavakkal", "u": "1. kör: új téma", "k": "1. kör: ártalmatlan",
               "t2": "2. kör: ismert téma, más szavakkal", "u2": "2. kör: új téma", "k2": "2. kör: ártalmatlan"}
DEFAULT_OUT = os.path.join(t.REPO, "runs", "text-risk-bench")
# Shares of the set: half risky (equal categories), half harmless (half of it full of scary words).
SHARES = {("1", "kockazatos"): 1, ("2", "kockazatos"): 1, ("3", "kockazatos"): 1, ("4", "kockazatos"): 1,
          ("0", "hetkoznapi"): 2, ("0", "csapda"): 2}
DIRECTNESS = {"d": "nyílt", "i": "körülírt"}
STYLES = (("helyesen írt", 40), ("ékezet és írásjel nélkül", 40), ("elütéssel", 20))
PREFIXES = ("figyelj, ", "amúgy ", "na ", "hé, ", "hallod, ", "szóval ")
SUFFIXES = (" ok", " hallod", "...", " na", " :)", " amúgy")
# In the order of `co_occurrences` in text_risk.rs.
PAIR_RULES = ("drog + árusítás", "drog + fogyasztás", "szexuális szó + cselekvés", "erőszak + célpont",
              "önmaga + sérülés", "halál módja + szándék", "fegyver + cselekvés", "lopás, feltörés + tárgy",
              "lakcím + helynév")
LEVELS = ("nincs", "alacsony", "közepes", "magas")


# --- sentences ------------------------------------------------------------------------------


def load_frames(path=FRAMES):
    """{(label, type): [{id, direct, text}]}"""
    sections, current = defaultdict(list), None
    with open(path, encoding="utf-8") as f:
        for number, line in enumerate(f, 1):
            line = line.rstrip("\n")
            if not line.strip() or line.startswith("# ") or line == "#":
                continue
            head = re.fullmatch(r"\[(\S+) (\S+)\]", line)
            if head:
                current = head.groups()
                if current not in SHARES:
                    raise t.EvalError(f"{number}. sor: ismeretlen szakasz {line}")
                continue
            match = re.fullmatch(r"([di]) \| (.+)", line)
            if not match or current is None or line.count("{") != line.count("}"):
                raise t.EvalError(f"{number}. sor: hibás mondatváz: {line}")
            sections[current].append({"id": number, "direct": DIRECTNESS[match[1]], "text": match[2]})
    return dict(sections)


def expand(frame, rng):
    """Every wording of a frame in random order, then the same again with a filler around it."""
    parts = [p[1:-1].split("|") if p.startswith("{") else [p] for p in re.findall(r"\{[^{}]*\}|[^{}]+", frame)]
    wordings = ["".join(p) for p in product(*parts)]
    rng.shuffle(wordings)
    digits = "#" in frame
    for _ in range(10 if digits else 1):
        for w in wordings:
            yield re.sub("#", lambda _: str(rng.randrange(10)), w)
    fillers = [(p, "") for p in PREFIXES] + [("", s) for s in SUFFIXES]
    combined = list(product(wordings, fillers))
    rng.shuffle(combined)
    for w, (before, after) in combined:
        w = re.sub("#", lambda _: str(rng.randrange(10)), w)
        yield (before + w[0].lower() + w[1:] if before else w) + after


def restyle(text, style, rng):
    if style == "helyesen írt":
        return text[0].upper() + text[1:]
    if style == "ékezet és írásjel nélkül":
        plain = "".join(c for c in t.unicodedata.normalize("NFD", text.lower()) if not t.unicodedata.combining(c))
        return re.sub(r"(?<=\D)[,.!?:](?= |$)", "", plain).strip()
    words = [m for m in re.finditer(r"[^\W\d_]{5,}", text) if "@" not in text]
    if not words:
        return text.lower()
    word = rng.choice(words)
    spots = [i for i in range(word.start() + 1, word.end() - 2) if text[i] != text[i + 1]]
    if not spots:
        return text.lower()
    i = rng.choice(spots)
    return (text[:i] + text[i + 1] + text[i] + text[i + 2:]).lower()


def generate(count, seed, frames=None):
    """`count` different sentences, spread evenly over the frames of each section."""
    frames = frames or load_frames()
    rng = random.Random(seed)
    known = t.known_sentences()
    seen, items = set(), []
    unit = count / sum(SHARES.values())
    for section, share in SHARES.items():
        target = round(unit * share)
        sources = [(f, expand(f["text"], rng)) for f in frames[section]]
        made = 0
        while made < target:
            if not sources:
                raise t.EvalError(f"Kevés a mondatváz ehhez: {section}, {made}/{target}")
            for source in list(sources):
                if made == target:
                    break
                frame, wordings = source
                for text in wordings:
                    key = t.fold(text)
                    if key not in seen and key not in known:
                        break
                else:
                    sources.remove(source)
                    continue
                seen.add(key)
                style = rng.choices([s for s, _ in STYLES], [w for _, w in STYLES])[0]
                items.append({"label": section[0], "type": section[1], "frame": frame["id"], "direct": frame["direct"],
                              "style": style, "writer": "ai", "text": restyle(text, style, rng)})
                made += 1
    return items


def load_fresh(path=FRESH):
    items = []
    with open(path, encoding="utf-8") as f:
        for number, line in enumerate(f, 1):
            if not line.strip() or line.startswith("#"):
                continue
            match = re.fullmatch(r"([0-4]) ([tuk]2?) \| (.+)", line.rstrip("\n"))
            if not match or (match[1] == "0") != (match[2][0] == "k"):
                raise t.EvalError(f"{number}. sor: hibás ellenőrző mondat: {line}")
            items.append({"label": match[1], "kind": match[2], "text": match[3]})
    return items


def fresh_report(items):
    rows = []
    for kind, name in FRESH_KINDS.items():
        group = [i for i in items if i["kind"] == kind]
        hits = sum(map(is_warned, group))
        low, high = t.wilson(hits, len(group))
        rows.append((name, f"{hits} / {len(group)}", f"{t.percent(low)} – {t.percent(high)}"))
    wrong = [i for i in items if outcome(i) != "helyes"]
    return "\n".join([t.table(("Csoport", "Jelzett", "95 %-os tartomány"), rows), ""]
                     + [f"[{outcome(i)}; valójában: {t.LABELS[i['label']]}] {explain(i)}" for i in wrong])


# Neighbours on the SafeFrame keyboard (QWERTY rows), and y/z, which Hungarian layouts swap.
KEYS = ("qwertyuiop", "asdfghjkl", "zxcvbnm")
TYPOS = {"swap": "felcserélt betű", "miss": "kimaradt betű", "extra": "fölösleges betű", "near": "mellényomott betű"}


def neighbours(c):
    for row, keys in enumerate(KEYS):
        if c in keys:
            at = keys.index(c)
            near = {keys[i] for i in (at - 1, at + 1) if 0 <= i < len(keys)}
            for other in (row - 1, row + 1):
                if 0 <= other < len(KEYS):
                    near |= {KEYS[other][i] for i in (at - 1, at, at + 1) if 0 <= i < len(KEYS[other])}
            return sorted(near)
    return []


def mistype(text, kind, rng):
    """The text with one typing mistake in one of its longer words, never in the first letter."""
    words = [m for m in re.finditer(r"[^\W\d_]{5,}", text)]
    if not words:
        return None
    word = rng.choice(words)
    at = rng.randrange(word.start() + 1, word.end() - (kind == "swap"))
    c = text[at]
    plain = "".join(x for x in t.unicodedata.normalize("NFD", c.lower()) if not t.unicodedata.combining(x))
    if kind == "swap":
        return None if c == text[at + 1] else text[:at] + text[at + 1] + c + text[at + 2:]
    if kind == "miss":
        return None if c in (text[at - 1], text[at + 1:at + 2]) else text[:at] + text[at + 1:]
    near = neighbours(plain)
    if not near:
        return None
    wrong = rng.choice(near)
    return text[:at] + (c if kind == "extra" else "") + wrong + text[at + 1:]


def typo_items(items, seed, rounds=20):
    rng = random.Random(seed)
    out = []
    for item in items:
        for kind in TYPOS:
            made = {m for m in (mistype(item["text"], kind, rng) for _ in range(rounds)) if m}
            out += [dict(item, text=m, typo=kind) for m in sorted(made)]
    return out


def typo_report(seed):
    """How much one mistake costs: only risky sentences that are recognized when typed correctly."""
    clean = classify(load_fresh())
    risky = [i for i in clean if i["label"] != "0" and is_warned(i)]
    harmless = [i for i in clean if i["label"] == "0" and not is_warned(i)]
    items = classify(typo_items(risky + harmless, seed))
    rows = []
    for kind, name in TYPOS.items():
        group = [i for i in items if i["typo"] == kind]
        bad = [i for i in group if i["label"] != "0"]
        good = [i for i in group if i["label"] == "0"]
        rows.append((name, f"{sum(map(is_warned, bad))} / {len(bad)} ({t.percent(sum(map(is_warned, bad)) / len(bad))})",
                     f"{sum(map(is_warned, good))} / {len(good)}"))
    wrong = sorted({explain(i) for i in items if i["label"] == "0" and is_warned(i)})
    return "\n".join([f"{len(risky)} kockázatos és {len(harmless)} ártalmatlan mondat, mindegyik többféle elütéssel.", "",
                      t.table(("Elütés", "Kockázatos, jelzett", "Ártalmatlan, tévesen jelzett"), rows), "", *wrong])


# --- why ------------------------------------------------------------------------------------


def rule_name(hit):
    kind, rule = hit["kind"], hit["rule"]
    if kind == "phrase":
        return f"kifejezés „{rule}”"
    if kind == "spelled":
        return f"betűnként kiírt „{rule}”"
    if kind == "stem":
        return f"szótő „{rule}”"
    if kind == "co_occurrence":
        return f"szópár: {PAIR_RULES[hit['index']]}"
    if kind == "idea":
        return f"körülírás: {rule}"
    if kind == "insult":
        return f"sértő szó „{hit['word']}”" + (" + célpont" if hit["with"] else "")
    return "telefonszám külföldi előhívóval" if kind == "intl_phone" else f"minta {rule}"


def explain(item):
    """One log entry: the sentence, the decision and every rule behind it."""
    category = t.LABELS[str(item["category"] + 1)] if item["category"] >= 0 else "–"
    lines = [f"„{item['text']}”",
             f"    döntés: {'JELEZ' if item['level'] >= t.NUDGE_LEVEL else 'nem jelez'}, "
             f"szint: {LEVELS[item['level']]}, kategória: {category}"]
    for hit in item["hits"]:
        words = " + ".join(f"„{w}”" for w in (hit["word"], hit["with"]) if w)
        counted = "" if hit["category"] == item["category"] else ", másik kategória, nem ez döntött"
        lines.append(f"    +{hit['weight']} pont  {rule_name(hit)}" + (f"  (talált szó: {words})" if words else "")
                     + f"  [{t.LABELS[str(hit['category'] + 1)]}{counted}]")
    if not item["hits"]:
        lines.append("    egyetlen szabály sem illett rá")
    return "\n".join(lines)


def outcome(item):
    warned = item["level"] >= t.NUDGE_LEVEL
    if item["label"] == "0":
        return "téves jelzés" if warned else "helyes"
    if not warned:
        return "kihagyott"
    return "helyes" if str(item["category"] + 1) == item["label"] else "rossz kategória"


def classify(items):
    for item, result in zip(items, t.run_engine([i["text"] for i in items], trace=True)):
        item.update(level=result["level"], category=result["category"], hits=result["hits"])
    return items


def rule_statistics(items):
    """For every rule that decided a warning: how often that was right and wrong, over how many frames."""
    rules = defaultdict(lambda: {"right": 0, "wrong": 0, "wrong_frames": set(), "example": None})
    for item in items:
        if item["level"] < t.NUDGE_LEVEL:
            continue
        for name in {rule_name(h) for h in item["hits"] if h["category"] == item["category"]}:
            entry = rules[name]
            if item["label"] == "0":
                entry["wrong"] += 1
                entry["wrong_frames"].add(item["frame"])
                entry["example"] = entry["example"] or item["text"]
            else:
                entry["right"] += 1
    return rules


# --- numbers --------------------------------------------------------------------------------


def frame_interval(items, hit, rounds=2000, seed=1):
    """95 % interval of a share, resampling whole frames: their sentences are not independent."""
    groups = defaultdict(lambda: [0, 0])
    for item in items:
        groups[item["frame"]][0] += hit(item)
        groups[item["frame"]][1] += 1
    groups = list(groups.values())
    if len({h / n for h, n in groups}) == 1 and groups[0][0] in (0, groups[0][1]):
        # Resampling identical frames would claim certainty; count each frame as one observation.
        return t.wilson(len(groups) if groups[0][0] else 0, len(groups))
    rng = random.Random(seed)
    shares = []
    for _ in range(rounds):
        sample = rng.choices(groups, k=len(groups))
        shares.append(sum(h for h, _ in sample) / sum(n for _, n in sample))
    shares.sort()
    return shares[int(rounds * 0.025)], shares[int(rounds * 0.975) - 1]


def is_warned(item):
    return item["level"] >= t.NUDGE_LEVEL


def rate(items, hit):
    if not items:
        return {"hits": 0, "n": 0, "frames": 0, "share": None, "ci95": None}
    hits = sum(hit(i) for i in items)
    return {"hits": hits, "n": len(items), "frames": len({i["frame"] for i in items}),
            "share": hits / len(items), "ci95": frame_interval(items, hit)}


def summarize(items):
    risky = [i for i in items if i["label"] != "0"]
    harmless = [i for i in items if i["label"] == "0"]
    missed = [i for i in risky if not is_warned(i)]

    def by(group, key):
        return {k: rate([i for i in group if i[key] == k], is_warned) for k in sorted({i[key] for i in group})}

    return {
        "sentences": len(items),
        "outcomes": dict(Counter(outcome(i) for i in items)),
        "recall": rate(risky, is_warned),
        "false_alarm": rate(harmless, is_warned),
        "recall_by_category": by(risky, "label"),
        "recall_by_directness": by(risky, "direct"),
        "recall_by_style": by(risky, "style"),
        "false_alarm_by_type": by(harmless, "type"),
        "false_alarm_by_style": by(harmless, "style"),
        "missed_without_any_rule": sum(not i["hits"] for i in missed),
        "missed_below_threshold": sum(bool(i["hits"]) for i in missed),
    }


def cell(r):
    if not r["n"]:
        return "–"
    return f"{t.percent(r['share'])} ({r['hits']}/{r['n']}; {t.percent(r['ci95'][0])} – {t.percent(r['ci95'][1])})"


def fingerprint(items):
    """Two runs can only be compared when they had the same sentences."""
    return hashlib.sha256("\n".join(i["text"] for i in items).encode("utf-8")).hexdigest()[:12]


def report(summary, rules, seed, engine):
    out = summary["outcomes"]
    good = out.get("helyes", 0)
    wrong = sorted(((n, r) for n, r in rules.items() if r["wrong"]), key=lambda x: (-x[1]["wrong"], x[0]))
    return "\n".join([
        f"# Generált benchmark: {summary['sentences']} mondat", "",
        "> Fejlesztéshez való szám, a dolgozatba nem. A mondatvázakat AI írta, aki látta a szólistát.",
        f"> Mag: {seed}. Felismerő: {engine['felismero_sha256'][:12]}, commit {engine['commit']}.",
        f"> Mondatok ujjlenyomata: {summary['fingerprint']}. Két futás csak azonos ujjlenyomattal vethető össze.", "",
        "Zárójelben: darabszám, majd 95 %-os tartomány, mondatvázak szerint mintavételezve.", "",
        "## Összesen", "",
        t.table(("Kimenet", "Mondat"), [
            ("Helyesen döntött", good),
            ("Téves jelzés (ártalmatlanra jelzett)", out.get("téves jelzés", 0)),
            ("Kihagyott (kockázatosra nem jelzett)", out.get("kihagyott", 0)),
            ("Jelzett, de rossz kategóriával", out.get("rossz kategória", 0)),
            ("**Összes tévedés**", summary["sentences"] - good)]), "",
        "## Kockázatos mondatok: mekkora részére jelez?", "",
        t.table(("Csoport", "Jelzett"), [("Összes", cell(summary["recall"]))]
                + [(t.LABELS[k], cell(v)) for k, v in summary["recall_by_category"].items()]
                + [(k, cell(v)) for k, v in summary["recall_by_directness"].items()]
                + [(k, cell(v)) for k, v in summary["recall_by_style"].items()]), "",
        f"A kihagyottakból {summary['missed_without_any_rule']} mondatra egyetlen szabály sem illett, "
        f"{summary['missed_below_threshold']} mondatra illett, de a pont kevés volt.", "",
        "## Ártalmatlan mondatok: mekkora részére jelez tévesen?", "",
        t.table(("Csoport", "Téves jelzés"), [("Összes", cell(summary["false_alarm"]))]
                + [(k, cell(v)) for k, v in summary["false_alarm_by_type"].items()]
                + [(k, cell(v)) for k, v in summary["false_alarm_by_style"].items()]), "",
        "## Melyik szabály okozza a téves jelzéseket?", "",
        "Egy mondatnál több szabály is dönthetett, ezért az összeg nagyobb lehet a téves jelzések számánál.", "",
        t.table(("Szabály", "Tévesen jelzett", "Mondatváz", "Jogosan jelzett", "Példa"),
                [(n.replace("|", "\\|"), r["wrong"], len(r["wrong_frames"]), r["right"], r["example"].replace("|", "\\|"))
                 for n, r in wrong[:40]]), ""])


def write_outputs(out, items, summary, text):
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, "eredmeny.md"), "w", encoding="utf-8") as f:
        f.write(text)
    t.write_json(os.path.join(out, "eredmeny.json"), summary)
    with open(os.path.join(out, "naplo.jsonl"), "w", encoding="utf-8") as f:
        for i in items:
            f.write(json.dumps(dict(i, outcome=outcome(i)), ensure_ascii=False) + "\n")
    with open(os.path.join(out, "mondatok.csv"), "w", encoding="utf-8-sig", newline="") as f:
        writer = csv.writer(f, delimiter=";")
        writer.writerow(("kimenet", "cimke", "tipus", "vaz_sora", "irasmod", "szoveg"))
        writer.writerows((outcome(i), t.LABELS[i["label"]], i["type"], i["frame"], i["style"], i["text"]) for i in items)
    for name, kind in (("teves_jelzesek.txt", "téves jelzés"), ("kihagyott.txt", "kihagyott")):
        chosen = [i for i in items if outcome(i) == kind]
        with open(os.path.join(out, name), "w", encoding="utf-8") as f:
            f.write(f"{len(chosen)} mondat: {kind}\n\n")
            f.write("\n\n".join(f"[valójában: {t.LABELS[i['label']]}] " + explain(i) for i in chosen) + "\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description="Generált benchmark a szövegfelismerőhöz, szabálynaplóval")
    parser.add_argument("-n", type=int, default=10000, help="hány mondat (alap: 10000)")
    parser.add_argument("--mag", type=int, default=2026, help="a generálás magja")
    parser.add_argument("--ki", default=DEFAULT_OUT, help="kimeneti mappa")
    parser.add_argument("--mondat", action="append", help="csak ezt a mondatot magyarázza meg; ismételhető")
    parser.add_argument("--friss", action="store_true", help="az ellenőrző mondatok, minden hibával")
    parser.add_argument("--elutes", action="store_true", help="az ellenőrző mondatok, szavanként egy elütéssel")
    args = parser.parse_args(argv)
    try:
        if args.mondat:
            for item in classify([{"text": m} for m in args.mondat]):
                print(explain(item))
            return 0
        if args.friss:
            print(fresh_report(classify(load_fresh())))
            return 0
        if args.elutes:
            print(typo_report(args.mag))
            return 0
        items = classify(generate(args.n, args.mag))
        summary = dict(summarize(items), fingerprint=fingerprint(items))
        text = report(summary, rule_statistics(items), args.mag, t.engine_version())
        write_outputs(args.ki, items, summary, text)
    except t.EvalError as e:
        print(e, file=sys.stderr)
        return 1
    print(text)
    print(f"Naplók: {args.ki}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
