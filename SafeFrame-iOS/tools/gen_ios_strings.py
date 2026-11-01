"""Build Resources/Localizable.xcstrings (source language: Hungarian) from every L("…"),
LF("…"), NSLocalizedString("…") and LocalizedStringResource literal in the iOS sources, with the
English translations from tools/strings_en.json. Missing translations are listed and fail the run.

    python SafeFrame-iOS/tools/gen_ios_strings.py
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
EN = json.loads((ROOT / "tools/strings_en.json").read_text(encoding="utf-8"))

STRING = r'"((?:[^"\\]|\\.)*)"'
PATTERNS = [
    re.compile(r"(?:\bL|\bLF|NSLocalizedString|LocalizedStringResource)\(\s*" + STRING),
    re.compile(r"LocalizedStringResource\s*=\s*" + STRING),
]


def keys():
    found = set()
    for f in ROOT.rglob("*.swift"):
        if "SafeFrameKit" in f.parts or "tools" in f.parts:
            continue
        text = f.read_text(encoding="utf-8")
        for p in PATTERNS:
            found.update(m.encode().decode("unicode_escape").encode("latin-1").decode("utf-8") if "\\u" in m else m
                         for m in p.findall(text))
    return sorted(found)


def main():
    all_keys = keys()
    missing = [k for k in all_keys if k not in EN]
    catalog = {"sourceLanguage": "hu", "version": "1.0", "strings": {}}
    for k in all_keys:
        entry = {"extractionState": "manual", "localizations": {"hu": {"stringUnit": {"state": "translated", "value": k}}}}
        if k in EN:
            entry["localizations"]["en"] = {"stringUnit": {"state": "translated", "value": EN[k]}}
        catalog["strings"][k] = entry
    out = ROOT / "Resources/Localizable.xcstrings"
    out.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"{len(all_keys)} keys, {len(all_keys) - len(missing)} translated")
    if missing:
        print("missing English:")
        for k in missing:
            print("  " + k)
        sys.exit(1)


if __name__ == "__main__":
    main()
