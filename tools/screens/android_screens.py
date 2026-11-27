#!/usr/bin/env python3
"""Screenshots of the Android parent screens in demo state, for design comparison (iOS parent app).

Runs against any adb device (a phone on USB or an emulator) with the debug APK installed; it
does not run on Codemagic's macOS machines (no nested virtualisation for the emulator):
starts MainActivity with `--ez sf_demo true` (debug builds only, MainActivity.demoUsage), then
walks the parent tabs and a few sub-pages by tapping accessibility labels found with uiautomator.
Writes PNGs to the directory given as the first argument.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "com.childsafety.engine"
OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "screens")
OUT.mkdir(parents=True, exist_ok=True)


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, capture_output=True)


def shot(name):
    png = adb("exec-out", "screencap", "-p").stdout
    (OUT / f"{name}.png").write_bytes(png)
    print("saved", name, len(png))


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
    xml = adb("shell", "cat", "/sdcard/ui.xml").stdout.decode("utf-8", "replace")
    xml = xml[xml.find("<?xml"):] if "<?xml" in xml else xml
    try:
        return list(ET.fromstring(xml).iter("node"))
    except ET.ParseError:
        return []


def tap(label, contains=False):
    for n in nodes():
        for attr in ("content-desc", "text"):
            v = n.get(attr) or ""
            if v == label or (contains and label.lower() in v.lower()):
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                time.sleep(2.5)
                return True
    print("not found:", label)
    return False


def scroll(times=1):
    for _ in range(times):
        adb("shell", "input", "swipe", "540", "1700", "540", "600", "400")
        time.sleep(1.5)


def back():
    adb("shell", "input", "keyevent", "4")
    time.sleep(2)


adb("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS", check=False)
adb("shell", "am", "force-stop", PKG)
adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--ez", "sf_demo", "true")
time.sleep(10)

shot("01-ma")
scroll(); shot("02-ma-2")
scroll(); shot("03-ma-3")
scroll(2); shot("04-ma-4")

if tap("Bence 25 percet kér", contains=True) or tap("25 perc", contains=True):
    shot("05-kerés-lap")
    back()

for i, tab in enumerate(["Hol van?", "Korlátok", "Megállapodás", "Beállítások"]):
    if tap(tab):
        shot(f"1{i}-{tab.replace('?', '').replace(' ', '_').lower()}")
        scroll(); shot(f"1{i}-{tab.replace('?', '').replace(' ', '_').lower()}-2")
        scroll(2); shot(f"1{i}-{tab.replace('?', '').replace(' ', '_').lower()}-3")

# Settings sub-pages: the AI protection page and the PIN page.
tap("Beállítások")
for label in ["AI képernyővédelem", "Képernyővédelem"]:
    if tap(label, contains=True):
        shot("20-ai-vedelem")
        scroll(); shot("21-ai-vedelem-2")
        back()
        break
print("done")
